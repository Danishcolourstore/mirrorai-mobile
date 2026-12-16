package com.mirrorai.studio.core.ftp

import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * A small FTP server that a camera uploads to over the venue's local network
 * (the photographer's phone hotspot, or the camera's own Wi-Fi).
 *
 * It implements exactly what in-camera FTP clients (Sony, Canon, Nikon, Fujifilm)
 * use: login, passive and active data connections, STOR with REST/APPE resume,
 * SIZE checks, MKD/CWD into folders, RNFR/RNTO and a simple LIST.
 *
 * Every file is first written as `name.mirror-partial` and only renamed into the inbox once
 * the data connection closes cleanly, so a dropped Wi-Fi link never produces a
 * half photo. Files are kept on the phone; nothing here needs the internet.
 */
class RelayFtpServer(
    private val config: FtpServerConfig,
    private val listener: FtpEventListener,
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val sessions = Executors.newCachedThreadPool { r -> Thread(r, "ftp-session").apply { isDaemon = true } }
    private val failedLogins = ConcurrentHashMap<String, AtomicInteger>()
    private val activeSessions = AtomicInteger(0)

    /** The port actually bound (useful when config.port is 0 in tests). */
    val boundPort: Int get() = serverSocket?.localPort ?: -1

    val connectedClients: Int get() = activeSessions.get()

    @Throws(IOException::class)
    fun start() {
        if (!running.compareAndSet(false, true)) return
        config.inboxDir.mkdirs()
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(config.bindAddress, config.port))
        serverSocket = ss
        Thread({ acceptLoop(ss) }, "ftp-accept").apply { isDaemon = true }.start()
        listener.onServerStarted(ss.localPort)
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        sessions.shutdownNow()
        listener.onServerStopped()
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get()) {
            val client = try {
                ss.accept()
            } catch (e: SocketException) {
                break
            } catch (e: IOException) {
                continue
            }
            if (activeSessions.get() >= config.maxSessions) {
                runCatching {
                    client.getOutputStream().write("421 Too many connections\r\n".toByteArray())
                    client.close()
                }
                continue
            }
            sessions.execute { FtpSession(client).run() }
        }
    }

    private inner class FtpSession(private val control: Socket) {
        private val remote = control.inetAddress.hostAddress ?: "unknown"
        private lateinit var out: Writer
        private var user: String? = null
        private var loggedIn = false
        private var cwd = "/"
        private var passive: ServerSocket? = null
        private var activeTarget: InetSocketAddress? = null
        private var restOffset = 0L
        private var renameFrom: File? = null

        fun run() {
            activeSessions.incrementAndGet()
            listener.onClientConnected(remote)
            try {
                control.soTimeout = config.idleTimeoutMs
                control.tcpNoDelay = true
                val reader = BufferedReader(InputStreamReader(control.getInputStream(), StandardCharsets.UTF_8))
                out = OutputStreamWriter(control.getOutputStream(), StandardCharsets.UTF_8)
                reply(220, "MirrorAI venue relay ready")
                while (running.get()) {
                    val line = try { reader.readLine() } catch (e: SocketTimeoutException) {
                        reply(421, "Idle timeout"); null
                    } ?: break
                    if (line.isBlank()) continue
                    val space = line.indexOf(' ')
                    val cmd = (if (space < 0) line else line.substring(0, space)).uppercase()
                    val arg = if (space < 0) "" else line.substring(space + 1).trim()
                    if (!handle(cmd, arg)) break
                }
            } catch (_: IOException) {
                // Camera dropped the link; partial uploads stay as .part and are cleaned later.
            } finally {
                closePassive()
                runCatching { control.close() }
                activeSessions.decrementAndGet()
                listener.onClientDisconnected(remote)
            }
        }

        /** Returns false when the session should end. */
        private fun handle(cmd: String, arg: String): Boolean {
            val preLogin = setOf("USER", "PASS", "QUIT", "SYST", "FEAT", "AUTH", "OPTS", "NOOP")
            if (!loggedIn && cmd !in preLogin) {
                reply(530, "Please log in"); return true
            }
            when (cmd) {
                "USER" -> { user = arg; reply(331, "Password required") }
                "PASS" -> return login(arg)
                "AUTH" -> reply(502, "TLS is not available on the local relay; use plain FTP on the hotspot")
                "SYST" -> reply(215, "UNIX Type: L8")
                "FEAT" -> multi(211, listOf("Features:", " UTF8", " PASV", " EPSV", " SIZE", " REST STREAM"), "End")
                "OPTS" -> reply(200, "OK")
                "NOOP" -> reply(200, "OK")
                "PWD", "XPWD" -> reply(257, "\"$cwd\" is the current directory")
                "CWD", "XCWD" -> { cwd = resolve(arg); dirFor(cwd).mkdirs(); reply(250, "OK") }
                "CDUP", "XCUP" -> { cwd = resolve(".."); reply(250, "OK") }
                "MKD", "XMKD" -> { val p = resolve(arg); dirFor(p).mkdirs(); reply(257, "\"$p\" created") }
                "RMD", "XRMD" -> reply(250, "OK")
                "TYPE", "MODE", "STRU" -> reply(200, "OK")
                "ALLO" -> reply(202, "No storage allocation needed")
                "PASV" -> openPassive(extended = false)
                "EPSV" -> openPassive(extended = true)
                "PORT" -> port(arg)
                "REST" -> rest(arg)
                "STOR", "STOU" -> store(arg.ifBlank { "upload-${System.currentTimeMillis()}.jpg" }, append = false)
                "APPE" -> store(arg, append = true)
                "SIZE" -> size(arg)
                "MDTM" -> {
                    val f = fileFor(arg)
                    if (f.isFile) reply(213, java.text.SimpleDateFormat("yyyyMMddHHmmss").apply {
                        timeZone = java.util.TimeZone.getTimeZone("UTC")
                    }.format(f.lastModified())) else reply(550, "No such file")
                }
                "LIST", "NLST", "MLSD" -> list(names = cmd == "NLST")
                "DELE" -> { fileFor(arg).delete(); reply(250, "OK") }
                "RNFR" -> {
                    val f = fileFor(arg)
                    if (f.exists()) { renameFrom = f; reply(350, "Ready for RNTO") } else reply(550, "No such file")
                }
                "RNTO" -> rename(arg)
                "ABOR" -> { closePassive(); reply(226, "Aborted") }
                "QUIT" -> { reply(221, "Goodbye"); return false }
                else -> reply(502, "Command not implemented")
            }
            return true
        }

        private fun login(password: String): Boolean {
            val key = remote
            val failures = failedLogins.getOrPut(key) { AtomicInteger(0) }
            if (failures.get() >= config.maxFailedLogins) {
                reply(421, "Too many failed logins"); return false
            }
            if (user == config.username && constantTimeEquals(password, config.password)) {
                loggedIn = true
                failures.set(0)
                listener.onClientLoggedIn(remote, user!!)
                reply(230, "Logged in")
            } else {
                failures.incrementAndGet()
                reply(530, "Login incorrect")
            }
            return true
        }

        private fun openPassive(extended: Boolean) {
            closePassive()
            activeTarget = null
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.soTimeout = config.dataTimeoutMs
            // Bind on the same interface the camera reached us on (hotspot address).
            ss.bind(InetSocketAddress(control.localAddress, 0))
            passive = ss
            val p = ss.localPort
            if (extended) {
                reply(229, "Entering Extended Passive Mode (|||$p|)")
            } else {
                val host = advertisedAddress().hostAddress.replace('.', ',')
                reply(227, "Entering Passive Mode ($host,${p shr 8},${p and 0xff})")
            }
        }

        private fun advertisedAddress(): InetAddress {
            val local = control.localAddress
            return if (local.address.size == 4) local else InetAddress.getByName("127.0.0.1")
        }

        private fun port(arg: String) {
            val parts = arg.split(',').mapNotNull { it.trim().toIntOrNull() }
            if (parts.size != 6) { reply(501, "Bad PORT"); return }
            val host = parts.take(4).joinToString(".")
            // Only connect back to the camera that is talking to us.
            if (host != remote) { reply(504, "PORT must point to the client"); return }
            closePassive()
            activeTarget = InetSocketAddress(host, parts[4] * 256 + parts[5])
            reply(200, "PORT OK")
        }

        private fun rest(arg: String) {
            val n = arg.toLongOrNull()
            if (n == null || n < 0) reply(501, "Bad offset") else { restOffset = n; reply(350, "Restarting at $n") }
        }

        private fun openData(): Socket? {
            passive?.let { ss ->
                return try { ss.accept().also { it.soTimeout = config.dataTimeoutMs } } catch (e: IOException) { null } finally { closePassive() }
            }
            activeTarget?.let { target ->
                return try {
                    Socket().apply { connect(target, config.dataTimeoutMs); soTimeout = config.dataTimeoutMs }
                } catch (e: IOException) { null } finally { activeTarget = null }
            }
            return null
        }

        private fun store(name: String, append: Boolean) {
            val target = fileFor(name)
            if (!isInside(target)) { reply(553, "Bad file name"); return }
            target.parentFile?.mkdirs()
            val part = File(target.parentFile, target.name + PART_SUFFIX)
            val offset = when {
                append -> if (part.exists()) part.length() else if (target.exists()) target.length() else 0L
                else -> restOffset
            }
            restOffset = 0
            if (offset > 0 && !part.exists() && target.exists()) target.renameTo(part)
            if (offset == 0L && part.exists()) part.delete()
            if (part.exists() && part.length() < offset) { reply(554, "Restart offset beyond file"); return }

            reply(150, "Opening data connection for ${target.name}")
            val data = openData()
            if (data == null) { reply(425, "Cannot open data connection"); return }
            listener.onTransferStarted(remote, target.name)
            var written = offset
            var complete = false
            try {
                java.io.RandomAccessFile(part, "rw").use { raf ->
                    raf.setLength(offset)
                    raf.seek(offset)
                    val buf = ByteArray(256 * 1024)
                    data.getInputStream().use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            written += n
                            if (written > config.maxFileBytes) throw IOException("File exceeds limit")
                            raf.write(buf, 0, n)
                        }
                    }
                }
                complete = true
            } catch (e: IOException) {
                reply(426, "Transfer interrupted; resume with REST")
                listener.onTransferFailed(remote, target.name, e.message ?: "interrupted")
            } finally {
                runCatching { data.close() }
            }
            if (!complete) return

            if (target.exists()) target.delete()
            if (!part.renameTo(target)) { reply(451, "Could not finalize file"); return }
            listener.onFileReceived(
                ReceivedFile(
                    file = target,
                    originalName = target.name,
                    remotePath = (if (cwd.endsWith("/")) cwd else "$cwd/") + target.name,
                    bytes = target.length(),
                    cameraAddress = remote,
                    cameraUser = user ?: "",
                    receivedAt = Instant.now(),
                ),
            )
            // Record the frame in the phone queue before telling the camera it is safe.
            reply(226, "Transfer complete")
        }

        private fun size(arg: String) {
            val f = fileFor(arg)
            val part = File(f.parentFile, f.name + PART_SUFFIX)
            when {
                f.isFile -> reply(213, f.length().toString())
                part.isFile -> reply(213, part.length().toString())
                else -> reply(550, "No such file")
            }
        }

        private fun list(names: Boolean) {
            reply(150, "Here comes the listing")
            val data = openData()
            if (data == null) { reply(425, "Cannot open data connection"); return }
            try {
                val dir = dirFor(cwd)
                val entries = dir.listFiles()?.filterNot { it.name.endsWith(PART_SUFFIX) }?.sortedBy { it.name }.orEmpty()
                val w = OutputStreamWriter(data.getOutputStream(), StandardCharsets.UTF_8)
                for (e in entries) {
                    if (names) w.write(e.name + "\r\n")
                    else {
                        val kind = if (e.isDirectory) "d" else "-"
                        w.write("${kind}rw-r--r-- 1 mirror mirror ${e.length()} Jan 01 00:00 ${e.name}\r\n")
                    }
                }
                w.flush()
            } finally {
                runCatching { data.close() }
            }
            reply(226, "Listing sent")
        }

        private fun rename(arg: String) {
            val from = renameFrom
            renameFrom = null
            val to = fileFor(arg)
            if (from == null || !isInside(to)) { reply(503, "RNFR first"); return }
            to.parentFile?.mkdirs()
            if (from.renameTo(to)) {
                listener.onFileRenamed(from, to)
                reply(250, "Renamed")
            } else reply(553, "Rename failed")
        }

        private fun resolve(path: String): String {
            val base = if (path.startsWith("/")) mutableListOf() else cwd.split('/').filter { it.isNotEmpty() }.toMutableList()
            for (seg in path.split('/')) {
                when (seg) {
                    "", "." -> {}
                    ".." -> if (base.isNotEmpty()) base.removeAt(base.size - 1)
                    else -> base.add(sanitize(seg))
                }
            }
            return "/" + base.joinToString("/")
        }

        private fun dirFor(virtual: String): File = File(config.inboxDir, virtual.trimStart('/'))
        private fun fileFor(name: String): File = dirFor(resolve(name))
        private fun isInside(f: File) = f.canonicalPath.startsWith(config.inboxDir.canonicalPath + File.separator)

        private fun closePassive() {
            runCatching { passive?.close() }
            passive = null
        }

        private fun reply(code: Int, text: String) {
            out.write("$code $text\r\n"); out.flush()
        }

        private fun multi(code: Int, lines: List<String>, last: String) {
            lines.forEachIndexed { i, l -> out.write(if (i == 0) "$code-$l\r\n" else "$l\r\n") }
            out.write("$code $last\r\n"); out.flush()
        }
    }

    companion object {
        /** Suffix for frames still being received; never shown to the camera or the queue. */
        const val PART_SUFFIX = ".mirror-partial"

        fun sanitize(segment: String): String =
            segment.replace(Regex("[\\\\:*?\"<>|\\u0000-\\u001f]"), "_").take(200).ifBlank { "_" }

        fun constantTimeEquals(a: String, b: String): Boolean {
            val x = a.toByteArray(); val y = b.toByteArray()
            var diff = x.size xor y.size
            for (i in 0 until maxOf(x.size, y.size)) diff = diff or ((x.getOrElse(i) { 0 }.toInt()) xor (y.getOrElse(i) { 0 }.toInt()))
            return diff == 0
        }
    }
}

data class FtpServerConfig(
    val inboxDir: File,
    val username: String,
    val password: String,
    val port: Int = 2121,
    val bindAddress: InetAddress? = null,
    val maxSessions: Int = 8,
    val maxFailedLogins: Int = 10,
    val idleTimeoutMs: Int = 10 * 60_000,
    val dataTimeoutMs: Int = 60_000,
    val maxFileBytes: Long = 262_144_000L, // matches the 250 MiB MirrorAI upload limit
)

data class ReceivedFile(
    val file: File,
    val originalName: String,
    val remotePath: String,
    val bytes: Long,
    val cameraAddress: String,
    val cameraUser: String,
    val receivedAt: Instant,
)

interface FtpEventListener {
    fun onServerStarted(port: Int) {}
    fun onServerStopped() {}
    fun onClientConnected(address: String) {}
    fun onClientLoggedIn(address: String, user: String) {}
    fun onClientDisconnected(address: String) {}
    fun onTransferStarted(address: String, name: String) {}
    fun onTransferFailed(address: String, name: String, reason: String) {}
    fun onFileReceived(file: ReceivedFile)
    fun onFileRenamed(from: File, to: File) {}
}
