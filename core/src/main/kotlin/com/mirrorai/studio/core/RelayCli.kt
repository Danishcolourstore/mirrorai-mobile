package com.mirrorai.studio.core

import com.mirrorai.studio.core.ftp.FtpEventListener
import com.mirrorai.studio.core.ftp.FtpServerConfig
import com.mirrorai.studio.core.ftp.ReceivedFile
import com.mirrorai.studio.core.ftp.RelayFtpServer
import com.mirrorai.studio.core.ingest.IngestQueue
import java.io.File

/**
 * Desktop test harness: runs the same relay the phone runs, so a camera can be
 * pointed at a laptop on the same Wi-Fi.
 *   java -cp core.jar:... com.mirrorai.studio.core.RelayCliKt <inbox> <port> <user> <password>
 */
fun main(args: Array<String>) {
    val inbox = File(args.getOrElse(0) { "relay-inbox" })
    val port = args.getOrElse(1) { "2121" }.toInt()
    val user = args.getOrElse(2) { "camera1" }
    val pass = args.getOrElse(3) { "mirror-relay" }
    val queue = IngestQueue(File(inbox, ".queue.json"))
    val server = RelayFtpServer(FtpServerConfig(inbox, user, pass, port = port), object : FtpEventListener {
        override fun onServerStarted(port: Int) = println("relay listening on port $port")
        override fun onClientConnected(address: String) = println("camera connected from $address")
        override fun onClientLoggedIn(address: String, user: String) = println("camera $user logged in")
        override fun onTransferFailed(address: String, name: String, reason: String) = println("transfer interrupted: $name ($reason)")
        override fun onFileReceived(file: ReceivedFile) {
            val item = queue.add(file.file, file.originalName, file.cameraUser, reviewFirst = false)
            println("received ${file.remotePath} ${file.bytes} bytes -> ${item.state} ${item.width}x${item.height} ${item.cameraModel ?: ""} ${item.capturedAt ?: ""} ${item.note ?: ""}")
        }
        override fun onFileRenamed(from: File, to: File) { queue.renamed(from, to); println("renamed ${from.name} -> ${to.name}") }
    })
    server.start()
    Runtime.getRuntime().addShutdownHook(Thread { server.stop() })
    Thread.currentThread().join()
}
