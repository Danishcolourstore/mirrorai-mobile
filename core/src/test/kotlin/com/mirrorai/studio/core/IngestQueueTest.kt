package com.mirrorai.studio.core

import com.mirrorai.studio.core.ingest.IngestQueue
import com.mirrorai.studio.core.ingest.IngestState
import com.mirrorai.studio.core.ingest.JpegInspector
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IngestQueueTest {
    private val dir: File = Files.createTempDirectory("q").toFile()

    @Test fun `reads size, capture time and camera model from the JPEG`() {
        val f = TestJpegs.write(dir, "a.jpg", TestJpegs.jpeg(800, 533))
        val info = JpegInspector.inspect(f)
        assertTrue(info.isJpeg && info.isComplete)
        assertEquals(800, info.width); assertEquals(533, info.height)
        assertEquals("2026-12-16T18:04:11", info.capturedAt.toString())
        assertEquals("ILCE-7M4", info.cameraModel)
    }

    @Test fun `review mode holds frames until approved`() {
        val q = IngestQueue(File(dir, "j.json"))
        val a = q.add(TestJpegs.write(dir, "a.jpg", TestJpegs.jpeg(seed = 1)), "a.jpg", "cam", reviewFirst = true)
        assertEquals(IngestState.HELD, a.state)
        assertTrue(q.nextBatch(10).isEmpty())
        q.approve(listOf(a.id))
        assertEquals(listOf(a.id), q.nextBatch(10).map { it.id })
    }

    @Test fun `raw and truncated files stay on the phone`() {
        val q = IngestQueue(File(dir, "j.json"))
        val raw = q.add(TestJpegs.write(dir, "DSC1.ARW", ByteArray(4096) { 7 }), "DSC1.ARW", "cam", false)
        val good = TestJpegs.jpeg(seed = 2)
        val cut = q.add(TestJpegs.write(dir, "cut.jpg", good.copyOfRange(0, good.size / 2)), "cut.jpg", "cam", false)
        assertEquals(IngestState.KEPT_ON_PHONE, raw.state)
        assertEquals(IngestState.KEPT_ON_PHONE, cut.state)
        assertNull(raw.sha256)
    }

    @Test fun `queue survives a restart and in-flight uploads are retried`() {
        val journal = File(dir, "j.json")
        val q = IngestQueue(journal)
        val a = q.add(TestJpegs.write(dir, "a.jpg", TestJpegs.jpeg(seed = 3)), "a.jpg", "cam", false)
        q.nextBatch(1) // now UPLOADING, then the app is killed
        val reopened = IngestQueue(journal)
        assertEquals(IngestState.READY, reopened.get(a.id)!!.state)
    }

    @Test fun `retry waits with backoff`() {
        var now = 1_000L
        val q = IngestQueue(File(dir, "j.json")) { now }
        val a = q.add(TestJpegs.write(dir, "a.jpg", TestJpegs.jpeg(seed = 4)), "a.jpg", "cam", false)
        q.nextBatch(1); q.markRetry(a.id, "offline")
        assertTrue(q.nextBatch(1).isEmpty())
        now += 10_000
        assertEquals(1, q.nextBatch(1).size)
    }
}
