package com.mirrorai.studio.relay

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sends photos from this phone into its own relay over FTP, the same way a camera
 * does, so the whole path can be tried without a separate camera.
 */
object TestSender {
    fun send(context: Context, uris: List<Uri>, port: Int, user: String, password: String): Int {
        val ftp = FTPClient().apply { connectTimeout = 5_000; defaultTimeout = 15_000 }
        ftp.connect("127.0.0.1", port)
        try {
            if (!ftp.login(user, password)) throw IOException("The relay refused the test login")
            ftp.setFileType(FTP.BINARY_FILE_TYPE)
            ftp.enterLocalPassiveMode()
            val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())
            var sent = 0
            uris.forEachIndexed { i, uri ->
                val ext = context.contentResolver.getType(uri)
                    ?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) } ?: "jpg"
                val name = "S23_${stamp}_${i + 1}.${if (ext == "jpeg") "jpg" else ext}"
                val input = context.contentResolver.openInputStream(uri) ?: return@forEachIndexed
                input.use { if (ftp.storeFile(name, it)) sent++ }
            }
            return sent
        } finally {
            runCatching { ftp.logout() }
            runCatching { ftp.disconnect() }
        }
    }
}
