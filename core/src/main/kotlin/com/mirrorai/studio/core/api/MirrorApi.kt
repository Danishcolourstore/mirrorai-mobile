package com.mirrorai.studio.core.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.buffer
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Talks to the same MirrorAI backend the web Studio uses: Supabase Auth and
 * PostgREST for data, the `get-upload-url` / `verify-r2-upload` Edge Functions
 * for signed R2 uploads. No new server is needed for the mobile app.
 */
class MirrorApi(
    private val config: MirrorConfig,
    private val http: OkHttpClient = defaultClient(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonType = "application/json".toMediaType()

    @Volatile var session: AuthSession? = null

    fun signIn(email: String, password: String): AuthSession {
        val body = buildJsonObject { put("email", email); put("password", password) }
        val res = call(authRequest("password", body), authed = false)
        return parseSession(res).also { session = it }
    }

    fun refresh(): AuthSession {
        val current = session ?: throw ApiException(401, "Not signed in", permanent = true)
        val body = buildJsonObject { put("refresh_token", current.refreshToken) }
        val res = call(authRequest("refresh_token", body), authed = false)
        return parseSession(res).also { session = it }
    }

    private fun authRequest(grant: String, body: JsonObject) = Request.Builder()
        .url("${config.supabaseUrl}/auth/v1/token?grant_type=$grant")
        .post(body.toString().toRequestBody(jsonType))

    private fun parseSession(res: JsonElement): AuthSession {
        val o = res.jsonObject
        val expiresIn = o["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600
        return AuthSession(
            accessToken = o.getValue("access_token").jsonPrimitive.content,
            refreshToken = o.getValue("refresh_token").jsonPrimitive.content,
            userId = o.getValue("user").jsonObject.getValue("id").jsonPrimitive.content,
            email = o["user"]?.jsonObject?.get("email")?.jsonPrimitive?.contentOrNull,
            expiresAtMs = System.currentTimeMillis() + expiresIn * 1000,
        )
    }

    fun ownStudio(): Studio? {
        val uid = requireSession().userId
        val url = rest("studios").newBuilder()
            .addQueryParameter("select", "id,name")
            .addQueryParameter("owner_id", "eq.$uid")
            .addQueryParameter("limit", "1").build()
        val arr = call(Request.Builder().url(url).get()).jsonArray
        return arr.firstOrNull()?.jsonObject?.let {
            Studio(it.getValue("id").jsonPrimitive.content, it["name"]?.jsonPrimitive?.contentOrNull ?: "")
        }
    }

    fun weddings(studioId: String, limit: Int = 60): List<Wedding> {
        val url = rest("events").newBuilder()
            .addQueryParameter("select", "id,couple_names,date_start,slug")
            .addQueryParameter("studio_id", "eq.$studioId")
            .addQueryParameter("order", "date_start.desc.nullslast")
            .addQueryParameter("limit", limit.toString()).build()
        return call(Request.Builder().url(url).get()).jsonArray.map {
            val o = it.jsonObject
            Wedding(
                id = o.getValue("id").jsonPrimitive.content,
                coupleNames = o["couple_names"]?.jsonPrimitive?.contentOrNull ?: "",
                date = o["date_start"]?.jsonPrimitive?.contentOrNull,
                slug = o["slug"]?.jsonPrimitive?.contentOrNull,
            )
        }
    }

    /** The running Mirror Live session for a wedding, if the photographer started one. */
    fun runningLiveSession(eventId: String): String? {
        val url = rest("live_sessions").newBuilder()
            .addQueryParameter("select", "id")
            .addQueryParameter("event_id", "eq.$eventId")
            .addQueryParameter("status", "eq.running")
            .addQueryParameter("limit", "1").build()
        return call(Request.Builder().url(url).get()).jsonArray.firstOrNull()
            ?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
    }

    fun photoExists(eventId: String, storageKey: String): Boolean {
        val url = rest("photos").newBuilder()
            .addQueryParameter("select", "id")
            .addQueryParameter("event_id", "eq.$eventId")
            .addQueryParameter("storage_key", "eq.$storageKey")
            .addQueryParameter("limit", "1").build()
        return call(Request.Builder().url(url).get()).jsonArray.isNotEmpty()
    }

    fun getUploadUrl(storageKey: String, bytes: Long, contentType: String): SignedUpload {
        val body = buildJsonObject {
            put("filePath", storageKey); put("contentType", contentType); put("fileSize", bytes)
        }
        val o = call(function("get-upload-url", body)).jsonObject
        return SignedUpload(
            signedUrl = o.getValue("signedUrl").jsonPrimitive.content,
            publicUrl = o["publicUrl"]?.jsonPrimitive?.contentOrNull,
            storageKey = o["storageKey"]?.jsonPrimitive?.contentOrNull ?: storageKey,
            contentType = o["contentType"]?.jsonPrimitive?.contentOrNull ?: contentType,
        )
    }

    /** PUT the original straight to R2 (no auth header: the URL is pre-signed). */
    fun putFile(upload: SignedUpload, file: File, onProgress: (Long) -> Unit = {}) {
        val body = ProgressBody(file.asRequestBody(upload.contentType.toMediaType()), onProgress)
        val req = Request.Builder().url(upload.signedUrl).put(body).build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw ApiException(res.code, "Storage refused the file (${res.code})", permanent = res.code in 400..499 && res.code != 408 && res.code != 429)
        }
    }

    fun verifyUpload(storageKey: String, bytes: Long) {
        val body = buildJsonObject { put("storageKey", storageKey); put("expectedSize", bytes) }
        call(function("verify-r2-upload", body))
    }

    fun reserveSortOrder(eventId: String, chapterId: String?): Int {
        val body = buildJsonObject {
            put("p_event_id", eventId); put("p_chapter_id", chapterId); put("p_count", 1)
        }
        val res = call(Request.Builder().url(rest("rpc/reserve_photo_sort_orders")).post(body.toString().toRequestBody(jsonType)))
        return res.jsonPrimitive.intOrNull ?: throw ApiException(500, "Invalid sort order response", permanent = false)
    }

    /** Insert the photo row. Returns false when the same file was already saved (idempotent retry). */
    fun insertPhoto(row: JsonObject): Boolean {
        val req = Request.Builder().url(rest("photos"))
            .header("Prefer", "return=minimal")
            .post(row.toString().toRequestBody(jsonType))
        return try {
            call(req); true
        } catch (e: ApiException) {
            if (e.status == 409 && e.message.contains("storage_key")) false else throw e
        }
    }

    fun wakeDisplayRepair(eventId: String) {
        val body = buildJsonObject { put("p_event_id", eventId) }
        runCatching { call(Request.Builder().url(rest("rpc/repair_missing_display_derivatives")).post(body.toString().toRequestBody(jsonType))) }
    }

    private fun function(name: String, body: JsonObject) = Request.Builder()
        .url("${config.supabaseUrl}/functions/v1/$name")
        .post(body.toString().toRequestBody(jsonType))

    private fun rest(path: String) = "${config.supabaseUrl}/rest/v1/$path".toHttpUrl()

    private fun requireSession(): AuthSession = session ?: throw ApiException(401, "Not signed in", permanent = true)

    private fun call(builder: Request.Builder, authed: Boolean = true): JsonElement {
        builder.header("apikey", config.anonKey)
        if (authed) {
            var s = requireSession()
            if (s.expiresAtMs - System.currentTimeMillis() < 60_000) s = refresh()
            builder.header("Authorization", "Bearer ${s.accessToken}")
        }
        val first = execute(builder.build())
        if (first.first == 401 && authed) {
            // One explicit refresh and retry, as the web client does.
            val s = refresh()
            builder.header("Authorization", "Bearer ${s.accessToken}")
            return parse(execute(builder.build()))
        }
        return parse(first)
    }

    private fun execute(req: Request): Pair<Int, String> = try {
        http.newCall(req).execute().use { res: Response -> res.code to (res.body?.string() ?: "") }
    } catch (e: IOException) {
        throw ApiException(0, "No connection: ${e.message}", permanent = false)
    }

    private fun parse(res: Pair<Int, String>): JsonElement {
        val (code, text) = res
        if (code in 200..299) return if (text.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(text)
        val message = runCatching {
            val o = json.parseToJsonElement(text).jsonObject
            (o["message"] ?: o["error"] ?: o["msg"] ?: o["error_description"])?.jsonPrimitive?.contentOrNull
        }.getOrNull() ?: text.take(200)
        val permanent = code in 400..499 && code != 401 && code != 408 && code != 429
        throw ApiException(code, message, permanent)
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}

private class ProgressBody(private val inner: RequestBody, private val onProgress: (Long) -> Unit) : RequestBody() {
    override fun contentType() = inner.contentType()
    override fun contentLength() = inner.contentLength()
    override fun writeTo(sink: okio.BufferedSink) {
        val counting = object : okio.ForwardingSink(sink) {
            var sent = 0L
            override fun write(source: okio.Buffer, byteCount: Long) {
                super.write(source, byteCount); sent += byteCount; onProgress(sent)
            }
        }
        val buffered = counting.buffer()
        inner.writeTo(buffered)
        buffered.flush()
    }
}

data class MirrorConfig(val supabaseUrl: String, val anonKey: String)

@Serializable
data class AuthSession(
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    val email: String? = null,
    val expiresAtMs: Long,
)

data class Studio(val id: String, val name: String)
data class Wedding(val id: String, val coupleNames: String, val date: String?, val slug: String?)
data class SignedUpload(val signedUrl: String, val publicUrl: String?, val storageKey: String, val contentType: String)

class ApiException(val status: Int, override val message: String, val permanent: Boolean) : Exception(message)
