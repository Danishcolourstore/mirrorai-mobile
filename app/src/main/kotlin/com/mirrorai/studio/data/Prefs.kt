package com.mirrorai.studio.data

import android.content.Context
import com.mirrorai.studio.BuildConfig
import com.mirrorai.studio.core.api.AuthSession
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom

/** Small settings store. The session holds tokens only, never the password. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("mirror", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    var supabaseUrl: String
        get() = sp.getString("supabaseUrl", null)?.takeIf { it.isNotBlank() }
            ?: BuildConfig.SUPABASE_URL.ifBlank { DEFAULT_SUPABASE_URL }
        set(v) = sp.edit().putString("supabaseUrl", v.trim().trimEnd('/')).apply()

    var anonKey: String
        get() = sp.getString("anonKey", null)?.takeIf { it.isNotBlank() }
            ?: BuildConfig.SUPABASE_ANON_KEY.ifBlank { null }
            ?: sp.getString("foundKey", null).orEmpty()
        set(v) = sp.edit().putString("anonKey", v.trim()).apply()

    /** Public key read from the MirrorAI website, kept apart from anything typed in Server. */
    var foundKey: String?
        get() = sp.getString("foundKey", null)
        set(v) = sp.edit().putString("foundKey", v).apply()

    var session: AuthSession?
        get() = sp.getString("session", null)?.let { runCatching { json.decodeFromString<AuthSession>(it) }.getOrNull() }
        set(v) = sp.edit().putString("session", v?.let { json.encodeToString(it) }).apply()

    var studioId: String?
        get() = sp.getString("studioId", null)
        set(v) = sp.edit().putString("studioId", v).apply()

    var weddingId: String?
        get() = sp.getString("weddingId", null)
        set(v) = sp.edit().putString("weddingId", v).apply()

    var weddingName: String?
        get() = sp.getString("weddingName", null)
        set(v) = sp.edit().putString("weddingName", v).apply()

    /** On by default: nothing reaches guests until the photographer approves it. */
    var reviewFirst: Boolean
        get() = sp.getBoolean("reviewFirst", true)
        set(v) = sp.edit().putBoolean("reviewFirst", v).apply()

    var ftpPort: Int
        get() = sp.getInt("ftpPort", 2121)
        set(v) = sp.edit().putInt("ftpPort", v).apply()

    val ftpUser: String get() = "mirror"

    /** Generated once per phone; shown to type into the camera's FTP settings. */
    val ftpPassword: String
        get() = sp.getString("ftpPassword", null) ?: generatePassword().also { sp.edit().putString("ftpPassword", it).apply() }

    fun resetFtpPassword() { sp.edit().putString("ftpPassword", generatePassword()).apply() }

    val demoMode: Boolean get() = session == null

    private fun generatePassword(): String {
        // No look-alike characters: it is typed on a camera's button keyboard.
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        val r = SecureRandom()
        return (1..10).map { alphabet[r.nextInt(alphabet.length)] }.joinToString("")
    }

    companion object {
        /** Public addresses of the live MirrorAI service. No keys live in the source. */
        const val DEFAULT_SUPABASE_URL = "https://eswwsuymbtelzuljvfar.supabase.co"
        const val MIRROR_SITE_URL = "https://mirror.colourstorepresets.com/"
    }
}
