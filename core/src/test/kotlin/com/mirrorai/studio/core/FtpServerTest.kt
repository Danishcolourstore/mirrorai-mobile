package com.mirrorai.studio.core

import com.mirrorai.studio.core.ftp.FtpEventListener
import com.mirrorai.studio.core.ftp.FtpServerConfig
import com.mirrorai.studio.core.ftp.ReceivedFile
import com.mirrorai.studio.core.ftp.RelayFtpServer
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FtpServerTest {
    private lateinit var inbox: File
    private lateinit var server: RelayFtpServer
    private val received = CopyOnWriteArrayList<ReceivedFile>()
    private val renames = CopyOnWriteArrayList<Pair<File, File>>()

    @BeforeTest fun setUp() {
        inbox = Files.createTempDirectory("inbox").toFile()
        server = RelayFtpServer(
            FtpServerConfig(inbox, "camera1", "s3cret-pass", port = 0, bindAddress = InetAddress.getLoopbackAddress(), maxFailedLogins = 3),
            object : FtpEventListener {
                override fun onFileReceived(file: ReceivedFile) { received += file }
                override fun onFileRenamed(from: File, to: File) { renames += from to to }
            },
        )
        server.start()
    }

    @AfterTest fun tearDown() { server.stop(); inbox.deleteRecursively() }

    private fun client(passive: Boolean = true): FTPClient = FTPClient().apply {
        connect("127.0.0.1", server.boundPort)
        assertTrue(login("camera1", "s3cret-pass"), "login")
        setFileType(FTP.BINARY_FILE_TYPE)
        if (passive) enterLocalPassiveMode() else enterLocalActiveMode()
    }

    @Test fun `camera uploads a JPEG in passive mode into its own folder`() {
        val bytes = TestJpegs.jpeg()
        val c = client()
        assertTrue(c.makeDirectory("DCIM_A7IV"))
        assertTrue(c.changeWorkingDirectory("DCIM_A7IV"))
        assertTrue(c.storeFile("DSC01234.JPG", ByteArrayInputStream(bytes)), c.replyString)
        c.logout(); c.disconnect()
        val f = File(inbox, "DCIM_A7IV/DSC01234.JPG")
        assertContentEquals(bytes, f.readBytes())
        assertEquals(1, received.size)
        assertEquals("/DCIM_A7IV/DSC01234.JPG", received[0].remotePath)
        assertFalse(File(inbox, "DCIM_A7IV/DSC01234.JPG" + RelayFtpServer.PART_SUFFIX).exists())
    }

    @Test fun `active mode (PORT) works for cameras with passive off`() {
        val bytes = TestJpegs.jpeg(seed = 2)
        val c = client(passive = false)
        assertTrue(c.storeFile("IMG_0001.JPG", ByteArrayInputStream(bytes)), c.replyString)
        c.disconnect()
        assertContentEquals(bytes, File(inbox, "IMG_0001.JPG").readBytes())
    }

    @Test fun `wrong password is refused and repeated failures lock the address`() {
        val c = FTPClient().apply { connect("127.0.0.1", server.boundPort) }
        assertFalse(c.login("camera1", "nope"))
        assertFalse(c.login("camera1", "nope"))
        assertFalse(c.login("camera1", "nope"))
        // Locked: the server answers 421 and hangs up, even with the right password.
        val accepted = runCatching { c.login("camera1", "s3cret-pass") }.getOrDefault(false)
        assertFalse(accepted, "locked after 3 failures")
        assertEquals(0, received.size)
    }

    @Test fun `commands before login are refused`() {
        val c = FTPClient().apply { connect("127.0.0.1", server.boundPort) }
        assertEquals(530, c.sendCommand("PWD"))
    }

    @Test fun `interrupted upload resumes with REST and SIZE`() {
        val bytes = TestJpegs.jpeg(1600, 1067, seed = 3)
        val half = bytes.size / 2
        // First attempt: the link drops halfway (simulate by sending only the first half).
        val c = client()
        // Store first half under the final name, then move it to .part as a dropped transfer would leave it.
        assertTrue(c.storeFile("DSC09999.JPG", ByteArrayInputStream(bytes.copyOfRange(0, half))))
        File(inbox, "DSC09999.JPG").renameTo(File(inbox, "DSC09999.JPG" + RelayFtpServer.PART_SUFFIX))
        received.clear()
        assertEquals(213, c.sendCommand("SIZE", "DSC09999.JPG"))
        assertEquals(half.toString(), c.replyString.trim().substringAfter(' '))
        c.restartOffset = half.toLong()
        assertTrue(c.storeFile("DSC09999.JPG", ByteArrayInputStream(bytes.copyOfRange(half, bytes.size))), c.replyString)
        c.disconnect()
        assertContentEquals(bytes, File(inbox, "DSC09999.JPG").readBytes())
        assertEquals(1, received.size)
    }

    @Test fun `upload under temp name then rename is reported`() {
        val c = client()
        assertTrue(c.storeFile("DSC00001.tmp", ByteArrayInputStream(TestJpegs.jpeg(seed = 4))))
        assertTrue(c.rename("DSC00001.tmp", "DSC00001.JPG"))
        c.disconnect()
        assertTrue(File(inbox, "DSC00001.JPG").exists())
        assertEquals(1, renames.size)
        assertEquals("DSC00001.JPG", renames[0].second.name)
    }

    @Test fun `path traversal cannot escape the inbox`() {
        val c = client()
        assertTrue(c.storeFile("../../evil.JPG", ByteArrayInputStream(TestJpegs.jpeg(seed = 5))))
        c.disconnect()
        assertFalse(File(inbox.parentFile, "evil.JPG").exists())
        assertTrue(File(inbox, "evil.JPG").exists())
    }

    @Test fun `two cameras upload at the same time`() {
        val latch = CountDownLatch(2)
        val payloads = (1..2).map { TestJpegs.jpeg(1200, 800, seed = 10 + it) }
        payloads.forEachIndexed { i, bytes ->
            thread {
                val c = client()
                repeat(5) { n -> assertTrue(c.storeFile("CAM${i}_$n.JPG", ByteArrayInputStream(bytes))) }
                c.disconnect(); latch.countDown()
            }
        }
        assertTrue(latch.await(30, TimeUnit.SECONDS))
        assertEquals(10, received.size)
    }

    @Test fun `listing hides partial files`() {
        val c = client()
        c.storeFile("A.JPG", ByteArrayInputStream(TestJpegs.jpeg(seed = 6)))
        File(inbox, "B.JPG" + RelayFtpServer.PART_SUFFIX).writeBytes(byteArrayOf(1, 2, 3))
        val names = c.listNames().toList()
        c.disconnect()
        assertEquals(listOf("A.JPG"), names)
    }
}
