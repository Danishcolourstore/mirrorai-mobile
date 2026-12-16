package com.mirrorai.studio.core.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Base64

/**
 * Finds the public Supabase key that the MirrorAI website already ships to every
 * browser, so photographers sign in with only their email and password.
 *
 * Only a public key is ever accepted: a `sb_publishable_` key, or a JWT whose role
 * is `anon` and whose project ref matches the server. Secret and service-role keys
 * are rejected even if a page contained one. A candidate is used only after the
 * server itself accepts it.
 */
class PublicKeyFinder(private val http: OkHttpClient = MirrorApi.defaultClient()) {

    fun find(siteUrl: String, supabaseUrl: String): String? {
        val site = siteUrl.toHttpUrl()
        val ref = supabaseUrl.toHttpUrl().host.substringBefore('.')
        val html = get(siteUrl) ?: return null
        val scripts = SCRIPT.findAll(html).map { it.groupValues[1] }.distinct().take(MAX_SCRIPTS)
            .mapNotNull { site.resolve(it) }
            .filter { it.host == site.host }
            .toList()
        for (script in scripts) {
            val body = get(script.toString()) ?: continue
            for (key in candidates(body, ref)) {
                if (serverAccepts(supabaseUrl, key)) return key
            }
        }
        return null
    }

    internal fun candidates(text: String, ref: String): List<String> {
        val publishable = PUBLISHABLE.findAll(text).map { it.value }
        val jwts = JWT.findAll(text).map { it.value }.filter { isAnonFor(it, ref) }
        return (publishable + jwts).distinct().toList()
    }

    private fun isAnonFor(jwt: String, ref: String): Boolean = runCatching {
        val payload = String(Base64.getUrlDecoder().decode(jwt.split('.')[1].trimEnd('=')))
        val o = Json.parseToJsonElement(payload).jsonObject
        o["role"]?.jsonPrimitive?.contentOrNull == "anon" &&
            o["ref"]?.jsonPrimitive?.contentOrNull == ref
    }.getOrDefault(false)

    private fun serverAccepts(supabaseUrl: String, key: String): Boolean = runCatching {
        val req = Request.Builder().url("${supabaseUrl.trimEnd('/')}/auth/v1/settings")
            .header("apikey", key).get().build()
        http.newCall(req).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun get(url: String): String? = runCatching {
        http.newCall(Request.Builder().url(url).get().build()).execute().use { res ->
            if (!res.isSuccessful) return@use null
            val body = res.body ?: return@use null
            if (body.contentLength() > MAX_BYTES) return@use null
            body.source().let { src -> src.request(MAX_BYTES); src.buffer.clone().readUtf8() }
        }
    }.getOrNull()

    companion object {
        private const val MAX_SCRIPTS = 12
        private const val MAX_BYTES = 8L * 1024 * 1024
        private val SCRIPT = Regex("""<(?:script|link)[^>]+(?:src|href)=["']([^"']+\.js)["']""", RegexOption.IGNORE_CASE)
        private val PUBLISHABLE = Regex("""sb_publishable_[A-Za-z0-9_\-]{10,}""")
        private val JWT = Regex("""eyJ[A-Za-z0-9_\-]{10,}\.eyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}""")
    }
}
