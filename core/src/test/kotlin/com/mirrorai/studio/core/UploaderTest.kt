package com.mirrorai.studio.core

import com.mirrorai.studio.core.api.MirrorApi
import com.mirrorai.studio.core.api.MirrorConfig
import com.mirrorai.studio.core.api.MirrorUploader
import com.mirrorai.studio.core.api.RelayTarget
import com.mirrorai.studio.core.ftp.FtpEventListener
import com.mirrorai.studio.core.ftp.FtpServerConfig
import com.mirrorai.studio.core.ftp.ReceivedFile
import com.mirrorai.studio.core.ftp.RelayFtpServer
import com.mirrorai.studio.core.ingest.IngestQueue
import com.mirrorai.studio.core.ingest.IngestState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A stand-in for Supabase + R2 that records what the app sends. Never touches production. */
class FakeMirrorBackend : Dispatcher() {
    val server = MockWebServer()
    val requests = CopyOnWriteArrayList<Pair<String, String>>()
    val storedObjects = mutableMapOf<String, ByteArray>()
    val photoRows = CopyOnWriteArrayList<String>()
    var uploadUrlStatus = 200
    var uploadUrlBody = ""
    var insertStatus = 201
    var nextSort = 7

    init { server.dispatcher = this; server.start() }
    val url: String get() = server.url("").toString().trimEnd('/')

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.requestUrl!!.encodedPath
        val body = request.body.readByteArray()
        requests += "${request.method} $path" to String(body)
        fun json(code: Int, s: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(s)
        return when {
            path == "/auth/v1/token" -> json(200, """{"access_token":"jwt-1","refresh_token":"r-1","expires_in":3600,"user":{"id":"user-1","email":"a@b.c"}}""")
            path == "/rest/v1/photos" && request.method == "GET" -> json(200, "[]")
            path == "/functions/v1/get-upload-url" -> {
                if (uploadUrlStatus != 200) return json(uploadUrlStatus, uploadUrlBody)
                val key = Json.parseToJsonElement(String(body)).jsonObject["filePath"]!!.jsonPrimitive.content
                json(200, """{"signedUrl":"$url/r2/$key","publicUrl":"https://pub.example/$key","storageKey":"$key","contentType":"image/jpeg"}""")
            }
            path.startsWith("/r2/") && request.method == "PUT" -> { storedObjects[path.removePrefix("/r2/")] = body; MockResponse().setResponseCode(200) }
            path == "/functions/v1/verify-r2-upload" -> json(200, """{"ok":true}""")
            path == "/rest/v1/rpc/reserve_photo_sort_orders" -> json(200, (nextSort++).toString())
            path == "/rest/v1/photos" && request.method == "POST" -> {
                if (insertStatus == 201) photoRows += String(body)
                if (insertStatus == 409) json(409, """{"code":"23505","message":"duplicate key value violates unique constraint \"photos_event_storage_key\" (storage_key)"}""")
                else MockResponse().setResponseCode(insertStatus)
            }
            path == "/rest/v1/rpc/repair_missing_display_derivatives" -> json(200, "null")
            else -> json(404, """{"message":"unexpected $path"}""")
        }
    }
}

class UploaderTest {
    private val dir: File = Files.createTempDirectory("up").toFile()
    private val backend = FakeMirrorBackend()
    private val target = RelayTarget(studioId = "11111111-1111-4111-8111-111111111111", eventId = "22222222-2222-4222-8222-222222222222", liveSessionId = "live-9")

    @AfterTest fun tearDown() { backend.server.shutdown() }

    private fun api() = MirrorApi(MirrorConfig(backend.url, "anon-key")).apply { signIn("a@b.c", "pw") }

    @Test fun `uploads an approved frame exactly like the web Studio`() {
        val q = IngestQueue(File(dir, "j.json"))
        val bytes = TestJpegs.jpeg(1200, 800)
        val item = q.add(TestJpegs.write(dir, "DSC01234.JPG", bytes), "DSC01234.JPG", "cam", false)
        val result = MirrorUploader(api(), q, target).drain()
        assertEquals(1, result.uploaded)
        val key = "${target.studioId}/${target.eventId}/${item.sha256}.jpg"
        assertEquals(IngestState.UPLOADED, q.get(item.id)!!.state)
        assertTrue(backend.storedObjects[key]!!.contentEquals(bytes), "original bytes stored untouched")
        val row = Json.parseToJsonElement(backend.photoRows.single()).jsonObject
        assertEquals(key, row["storage_key"]!!.jsonPrimitive.content)
        assertEquals(7, row["sort_order"]!!.jsonPrimitive.int)
        assertEquals("landscape", row["orientation"]!!.jsonPrimitive.content)
        assertEquals("2026-12-16T18:04:11", row["captured_at"]!!.jsonPrimitive.content)
        assertEquals("live-9", row["live_session_id"]!!.jsonPrimitive.content)
        assertEquals("DSC01234.JPG", row["display_filename"]!!.jsonPrimitive.content)
        val order = backend.requests.map { it.first }
        assertEquals(
            listOf("POST /auth/v1/token", "GET /rest/v1/photos", "POST /functions/v1/get-upload-url", "PUT /r2/$key",
                "POST /functions/v1/verify-r2-upload", "POST /rest/v1/rpc/reserve_photo_sort_orders", "POST /rest/v1/photos",
                "POST /rest/v1/rpc/repair_missing_display_derivatives"),
            order,
        )
    }

    @Test fun `no internet keeps the frame queued for retry`() {
        val q = IngestQueue(File(dir, "j.json"))
        val item = q.add(TestJpegs.write(dir, "a.jpg", TestJpegs.jpeg(seed = 2)), "a.jpg", "cam", false)
        val a = api()
        backend.server.shutdown() // venue internet drops
        val r = MirrorUploader(a, q, target).drain()
        assertEquals(1, r.retrying)
        assertEquals(IngestState.RETRY_WAIT, q.get(item.id)!!.state)
    }

    @Test fun `full storage needs the photographer instead of retrying forever`() {
        val q = IngestQueue(File(dir, "j.json"))
        val item = q.add(TestJpegs.write(dir, "a.jpg", TestJpegs.jpeg(seed = 3)), "a.jpg", "cam", false)
        backend.uploadUrlStatus = 403
        backend.uploadUrlBody = """{"error":"STORAGE_LIMIT_REACHED: Your plan’s storage is full"}"""
        MirrorUploader(api(), q, target).drain()
        val s = q.get(item.id)!!
        assertEquals(IngestState.NEEDS_ATTENTION, s.state)
        assertEquals("Your MirrorAI storage is full", s.note)
    }

    @Test fun `a lost insert reply is treated as already saved`() {
        val q = IngestQueue(File(dir, "j.json"))
        val item = q.add(TestJpegs.write(dir, "a.jpg", TestJpegs.jpeg(seed = 4)), "a.jpg", "cam", false)
        backend.insertStatus = 409
        MirrorUploader(api(), q, target).drain()
        assertEquals(IngestState.UPLOADED, q.get(item.id)!!.state)
    }

    @Test fun `end to end - camera FTP to phone queue to MirrorAI`() {
        val q = IngestQueue(File(dir, "j.json"))
        val inbox = File(dir, "inbox")
        val ftp = RelayFtpServer(
            FtpServerConfig(inbox, "camera1", "pw123456", port = 0, bindAddress = InetAddress.getLoopbackAddress()),
            object : FtpEventListener {
                override fun onFileReceived(file: ReceivedFile) { q.add(file.file, file.originalName, file.cameraUser, reviewFirst = true) }
            },
        )
        ftp.start()
        try {
            val c = FTPClient().apply {
                connect("127.0.0.1", ftp.boundPort); login("camera1", "pw123456"); setFileType(FTP.BINARY_FILE_TYPE); enterLocalPassiveMode()
            }
            val frames = (1..6).map { TestJpegs.jpeg(900, 600, seed = 20 + it) }
            frames.forEachIndexed { i, b -> assertTrue(c.storeFile("DSC0${i}.JPG", ByteArrayInputStream(b))) }
            c.storeFile("DSC00.ARW", ByteArrayInputStream(ByteArray(2048) { 1 }))
            c.disconnect()
            val held = q.snapshot().filter { it.state == IngestState.HELD }
            assertEquals(6, held.size)
            // Photographer approves four, rejects one, leaves one on hold.
            q.approve(held.take(4).map { it.id }); q.reject(listOf(held[4].id))
            val r = MirrorUploader(api(), q, target).drain()
            assertEquals(4, r.uploaded)
            assertEquals(4, backend.photoRows.size)
            val counts = q.counts()
            assertEquals(4, counts[IngestState.UPLOADED]); assertEquals(1, counts[IngestState.HELD])
            assertEquals(1, counts[IngestState.REJECTED]); assertEquals(1, counts[IngestState.KEPT_ON_PHONE])
        } finally { ftp.stop() }
    }
}
