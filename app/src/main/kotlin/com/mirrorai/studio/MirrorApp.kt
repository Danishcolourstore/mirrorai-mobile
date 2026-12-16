package com.mirrorai.studio

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.mirrorai.studio.core.api.MirrorApi
import com.mirrorai.studio.core.api.MirrorConfig
import com.mirrorai.studio.core.ingest.IngestQueue
import com.mirrorai.studio.data.Prefs
import java.io.File

class MirrorApp : Application() {
    lateinit var prefs: Prefs; private set
    lateinit var queue: IngestQueue; private set
    lateinit var api: MirrorApi; private set

    /** Originals from the camera live here (app-private, survives restarts). */
    val inboxDir: File get() = File(filesDir, "camera-inbox")

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        queue = IngestQueue(File(filesDir, "ingest-queue.json"))
        api = MirrorApi(MirrorConfig(prefs.supabaseUrl, prefs.anonKey)).also { it.session = prefs.session }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RELAY, "Camera relay", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows while MirrorAI is receiving photos from your camera"
            },
        )
    }

    /** Rebuild the client after the photographer changes the server settings. */
    fun rebuildApi() {
        api = MirrorApi(MirrorConfig(prefs.supabaseUrl, prefs.anonKey)).also { it.session = prefs.session }
    }

    companion object {
        const val CHANNEL_RELAY = "relay"
        lateinit var instance: MirrorApp; private set
    }
}
