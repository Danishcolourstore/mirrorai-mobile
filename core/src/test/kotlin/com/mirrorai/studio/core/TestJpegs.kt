package com.mirrorai.studio.core

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Builds real JPEGs (with a camera-style EXIF block) for the tests. */
object TestJpegs {
    fun jpeg(width: Int = 640, height: Int = 427, seed: Int = 1, dateTimeOriginal: String? = "2026:12:16 18:04:11", model: String? = "ILCE-7M4"): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until height) for (x in 0 until width) img.setRGB(x, y, ((x * seed) and 0xff shl 16) or ((y * 3) and 0xff shl 8) or (seed * 40 and 0xff))
        val bos = ByteArrayOutputStream()
        ImageIO.write(img, "jpg", bos)
        val plain = bos.toByteArray()
        if (dateTimeOriginal == null && model == null) return plain
        val exif = exifSegment(dateTimeOriginal, model)
        // Insert APP1 right after SOI.
        return plain.copyOfRange(0, 2) + exif + plain.copyOfRange(2, plain.size)
    }

    fun write(dir: File, name: String, bytes: ByteArray): File = File(dir, name).apply { parentFile.mkdirs(); writeBytes(bytes) }

    private fun exifSegment(date: String?, model: String?): ByteArray {
        // Little-endian TIFF: IFD0 { Model, ExifIFDPointer } -> ExifIFD { DateTimeOriginal }
        val modelBytes = (model ?: "").toByteArray() + 0
        val dateBytes = (date ?: "0000:00:00 00:00:00").toByteArray() + 0
        val ifd0Count = 2
        val ifd0Off = 8
        val ifd0Size = 2 + ifd0Count * 12 + 4
        val exifOff = ifd0Off + ifd0Size
        val exifSize = 2 + 12 + 4
        val modelOff = exifOff + exifSize
        val dateOff = modelOff + modelBytes.size
        val tiff = ByteBuffer.allocate(dateOff + dateBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        tiff.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(ifd0Off)
        tiff.putShort(ifd0Count.toShort())
        tiff.putShort(0x0110).putShort(2).putInt(modelBytes.size).putInt(modelOff)
        tiff.putShort(0x8769.toShort()).putShort(4).putInt(1).putInt(exifOff)
        tiff.putInt(0)
        tiff.putShort(1)
        tiff.putShort(0x9003.toShort()).putShort(2).putInt(dateBytes.size).putInt(dateOff)
        tiff.putInt(0)
        tiff.put(modelBytes).put(dateBytes)
        val payload = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff.array()
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), (len and 0xff).toByte()) + payload
    }
}
