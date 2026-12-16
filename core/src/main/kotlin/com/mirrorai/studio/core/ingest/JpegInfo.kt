package com.mirrorai.studio.core.ingest

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** What we can learn about a received file without decoding the image. */
data class JpegInfo(
    val isJpeg: Boolean,
    val isComplete: Boolean,
    val width: Int?,
    val height: Int?,
    /** EXIF DateTimeOriginal as local camera time, e.g. 2026-12-16T18:04:11. */
    val capturedAt: LocalDateTime?,
    val cameraModel: String?,
)

object JpegInspector {
    private val RAW_EXTENSIONS = setOf("arw", "cr2", "cr3", "nef", "nrw", "raf", "dng", "orf", "rw2", "srw", "pef")

    fun isRaw(name: String) = name.substringAfterLast('.', "").lowercase() in RAW_EXTENSIONS

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun inspect(file: File): JpegInfo {
        if (file.length() < 4) return JpegInfo(false, false, null, null, null, null)
        RandomAccessFile(file, "r").use { raf ->
            if (raf.readUnsignedByte() != 0xFF || raf.readUnsignedByte() != 0xD8) {
                return JpegInfo(false, false, null, null, null, null)
            }
            val complete = hasEndMarker(raf)
            var width: Int? = null
            var height: Int? = null
            var captured: LocalDateTime? = null
            var model: String? = null
            raf.seek(2)
            // Walk the marker segments up to the first scan.
            while (raf.filePointer + 4 < raf.length()) {
                if (raf.readUnsignedByte() != 0xFF) break
                var marker = raf.readUnsignedByte()
                while (marker == 0xFF) marker = raf.readUnsignedByte()
                if (marker == 0xD9 || marker == 0xDA) break
                if (marker in 0xD0..0xD7 || marker == 0x01) continue
                val len = raf.readUnsignedShort()
                if (len < 2) break
                val segStart = raf.filePointer
                if (marker == 0xE1 && captured == null) {
                    val seg = ByteArray(len - 2); raf.readFully(seg)
                    runCatching { readExif(seg) }.getOrNull()?.let { (c, m) -> captured = c; model = m }
                } else if (marker in setOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF) && width == null) {
                    raf.readUnsignedByte() // precision
                    height = raf.readUnsignedShort()
                    width = raf.readUnsignedShort()
                }
                raf.seek(segStart + len - 2)
            }
            return JpegInfo(true, complete, width, height, captured, model)
        }
    }

    private fun hasEndMarker(raf: RandomAccessFile): Boolean {
        // Some bodies pad after EOI, so look at the tail rather than only the last two bytes.
        val tail = minOf(raf.length(), 64 * 1024L).toInt()
        val buf = ByteArray(tail)
        raf.seek(raf.length() - tail); raf.readFully(buf)
        for (i in tail - 2 downTo 0) if (buf[i] == 0xFF.toByte() && buf[i + 1] == 0xD9.toByte()) return true
        return false
    }

    /** Minimal EXIF reader: DateTimeOriginal (0x9003) and Model (0x0110). */
    private fun readExif(seg: ByteArray): Pair<LocalDateTime?, String?>? {
        if (seg.size < 14 || String(seg, 0, 4, Charsets.US_ASCII) != "Exif") return null
        val t = 6
        val little = seg[t] == 'I'.code.toByte()
        fun u16(o: Int) = if (little) (seg[o].toInt() and 0xff) or ((seg[o + 1].toInt() and 0xff) shl 8)
            else ((seg[o].toInt() and 0xff) shl 8) or (seg[o + 1].toInt() and 0xff)
        fun u32(o: Int): Int = if (little) u16(o) or (u16(o + 2) shl 16) else (u16(o) shl 16) or u16(o + 2)
        fun ascii(entry: Int): String? {
            val count = u32(entry + 4)
            val off = if (count <= 4) entry + 8 else t + u32(entry + 8)
            if (off < 0 || off + count > seg.size) return null
            return String(seg, off, count, Charsets.US_ASCII).trimEnd('\u0000', ' ')
        }
        var model: String? = null
        var exifIfd = -1
        val ifd0 = t + u32(t + 4)
        val n0 = u16(ifd0)
        for (i in 0 until n0) {
            val e = ifd0 + 2 + i * 12
            when (u16(e)) {
                0x0110 -> model = ascii(e)
                0x8769 -> exifIfd = t + u32(e + 8)
            }
        }
        var captured: LocalDateTime? = null
        if (exifIfd > 0 && exifIfd + 2 < seg.size) {
            val n = u16(exifIfd)
            for (i in 0 until n) {
                val e = exifIfd + 2 + i * 12
                if (u16(e) == 0x9003) {
                    captured = ascii(e)?.let {
                        runCatching { LocalDateTime.parse(it, DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")) }.getOrNull()
                    }
                }
            }
        }
        return captured to model
    }
}
