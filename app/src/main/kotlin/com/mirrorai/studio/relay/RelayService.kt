package com.mirrorai.studio.relay

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mirrorai.studio.MirrorApp
import com.mirrorai.studio.core.api.MirrorUploader
import com.mirrorai.studio.core.api.RelayTarget
import com.mirrorai.studio.core.ftp.FtpEventListener
import com.mirrorai.studio.core.ftp.FtpServerConfig
import com.mirrorai.studio.core.ftp.ReceivedFile
import com.mirrorai.studio.core.ftp.RelayFtpServer
import com.mirrorai.studio.core.ingest.IngestState
import com.mirrorai.studio.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** Live state the screens observe. */
data class RelayStatus(
    val running: Boolean = false,
    val port: Int = 0,
    val camerasConnected: Int = 0,
    val lastCamera: String? = null,
    val receivingName: String? = null,
    val uploading: Boolean = false,
    val online: Boolean = true,
    val message: String? = null,
)

/**
 * Keeps the camera link alive for the whole wedding: runs the FTP receiver,
 * holds Wi-Fi and CPU awake, and drains the upload queue whenever the phone
 * has internet. Stopping it never deletes anything on the phone.
 */
class RelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: RelayFtpServer? = null
    private var uploadLoop: Job? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        startForegroundCompat(notification("Waiting for your camera"))
        if (server == null) startRelay()
        return START_STICKY
    }

    private fun startRelay() {
        val app = MirrorApp.instance
        val prefs = app.prefs
        val listener = object : FtpEventListener {
            override fun onServerStarted(port: Int) = mutate { it.copy(running = true, port = port, message = null) }
            override fun onClientLoggedIn(address: String, user: String) {
                mutate { it.copy(camerasConnected = server?.connectedClients ?: 1, lastCamera = address) }
                updateNotification("Camera connected")
            }
            override fun onClientDisconnected(address: String) =
                mutate { it.copy(camerasConnected = (server?.connectedClients ?: 1) - 1) }
            override fun onTransferStarted(address: String, name: String) = mutate { it.copy(receivingName = name) }
            override fun onTransferFailed(address: String, name: String, reason: String) =
                mutate { it.copy(receivingName = null, message = "$name was cut off; the camera will send it again") }
            override fun onFileReceived(file: ReceivedFile) {
                app.queue.add(file.file, file.originalName, file.cameraUser, reviewFirst = prefs.reviewFirst)
                mutate { it.copy(receivingName = null) }
                val c = app.queue.counts()
                updateNotification("${c.values.sum()} received · ${c[IngestState.UPLOADED] ?: 0} in the gallery")
            }
            override fun onFileRenamed(from: File, to: File) = app.queue.renamed(from, to)
        }
        val s = RelayFtpServer(
            FtpServerConfig(inboxDir = app.inboxDir, username = prefs.ftpUser, password = prefs.ftpPassword, port = prefs.ftpPort),
            listener,
        )
        try {
            s.start(); server = s
        } catch (e: Exception) {
            mutate { it.copy(running = false, message = "Port ${prefs.ftpPort} is busy. Choose another port in settings.") }
            stopSelf(); return
        }
        acquireLocks()
        uploadLoop = scope.launch { uploadForever() }
    }

    private suspend fun uploadForever() {
        val app = MirrorApp.instance
        while (scope.isActive) {
            val prefs = app.prefs
            val online = isOnline()
            mutate { it.copy(online = online) }
            val studio = prefs.studioId; val wedding = prefs.weddingId
            if (online && !prefs.demoMode && studio != null && wedding != null) {
                mutate { it.copy(uploading = true) }
                val live = runCatching { app.api.runningLiveSession(wedding) }.getOrNull()
                runCatching {
                    MirrorUploader(app.api, app.queue, RelayTarget(studio, wedding, liveSessionId = live)).drain()
                }
                // Keep refreshed tokens so a restart doesn't need a new sign-in.
                app.api.session?.let { prefs.session = it }
                mutate { it.copy(uploading = false) }
            }
            delay(if (online) 3_000 else 10_000)
        }
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun acquireLocks() {
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wm.createWifiLock(mode, "mirror:relay").apply { setReferenceCounted(false); acquire() }
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mirror:relay").apply { setReferenceCounted(false); acquire() }
    }

    override fun onDestroy() {
        server?.stop(); server = null
        uploadLoop?.cancel()
        scope.cancel()
        runCatching { wifiLock?.release() }
        runCatching { wakeLock?.release() }
        mutate { it.copy(running = false, camerasConnected = 0, receivingName = null, uploading = false) }
        // Anything still waiting goes up later, even with the app closed.
        FlushWorker.schedule(applicationContext)
        super.onDestroy()
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else startForeground(NOTIFICATION_ID, n)
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RelayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, MirrorApp.CHANNEL_RELAY)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("MirrorAI relay")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, notification(text))
    }

    companion object {
        private const val NOTIFICATION_ID = 7
        private const val ACTION_STOP = "stop"
        private val _status = MutableStateFlow(RelayStatus())
        val status: StateFlow<RelayStatus> = _status
        private fun mutate(f: (RelayStatus) -> RelayStatus) = _status.update(f)

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, RelayService::class.java))
        fun stop(context: Context) = context.stopService(Intent(context, RelayService::class.java))
    }
}
