package com.mirrorai.studio.core.api

import com.mirrorai.studio.core.ingest.IngestItem
import com.mirrorai.studio.core.ingest.IngestQueue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/** Where frames from this relay should land. */
data class RelayTarget(
    val studioId: String,
    val eventId: String,
    val chapterId: String? = null,
    val liveSessionId: String? = null,
)

/**
 * Sends approved frames from the queue into a MirrorAI wedding using the exact
 * steps the web Studio uses, so photos look identical to browser uploads:
 * content-hash key → signed R2 PUT → verify → reserve order → insert row →
 * wake the server display-derivative worker.
 */
class MirrorUploader(
    private val api: MirrorApi,
    private val queue: IngestQueue,
    private val target: RelayTarget,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastWakeMs = 0L

    data class DrainResult(val uploaded: Int, val retrying: Int, val blocked: Int)

    /** Upload everything that is ready right now. Safe to call repeatedly. */
    fun drain(batchSize: Int = 4, onProgress: (IngestItem, Long) -> Unit = { _, _ -> }): DrainResult {
        var up = 0; var retry = 0; var blocked = 0
        while (true) {
            val batch = queue.nextBatch(batchSize)
            if (batch.isEmpty()) break
            for (item in batch) {
                when (uploadOne(item, onProgress)) {
                    Outcome.UPLOADED -> up++
                    Outcome.RETRY -> retry++
                    Outcome.BLOCKED -> blocked++
                }
            }
            if (retry > 0) break // the connection is struggling; let the scheduler back off
        }
        if (up > 0 && clock() - lastWakeMs > 30_000) {
            lastWakeMs = clock()
            api.wakeDisplayRepair(target.eventId)
        }
        return DrainResult(up, retry, blocked)
    }

    private enum class Outcome { UPLOADED, RETRY, BLOCKED }

    private fun uploadOne(item: IngestItem, onProgress: (IngestItem, Long) -> Unit): Outcome {
        val file = File(item.localPath)
        val hash = item.sha256
        if (!file.isFile || hash == null) {
            queue.markBlocked(item.id, "The file is no longer on the phone"); return Outcome.BLOCKED
        }
        val key = "${target.studioId}/${target.eventId}/$hash.jpg"
        return try {
            if (api.photoExists(target.eventId, key)) {
                queue.markUploaded(item.id, key); return Outcome.UPLOADED
            }
            val signed = api.getUploadUrl(key, file.length(), "image/jpeg")
            api.putFile(signed, file) { sent -> onProgress(item, sent) }
            api.verifyUpload(signed.storageKey, file.length())
            val order = api.reserveSortOrder(target.eventId, target.chapterId)
            val w = item.width; val h = item.height
            val row = buildJsonObject {
                put("event_id", target.eventId)
                put("chapter_id", target.chapterId)
                put("storage_key", signed.storageKey)
                put("url", signed.publicUrl ?: "")
                put("size", file.length())
                if (w != null) put("width", w)
                if (h != null) put("height", h)
                put("orientation", when { w == null || h == null -> "square"; w > h -> "landscape"; h > w -> "portrait"; else -> "square" })
                put("blurhash", "")
                put("sort_order", order)
                put("favorited", false)
                put("derivative_status", "pending")
                put("live_preview_only", false)
                target.liveSessionId?.let { put("live_session_id", it) }
                item.capturedAt?.let { put("captured_at", it) }
                put("display_filename", item.originalName.replace(Regex("[/\\\\?%*:|\"<>]"), "_").take(255))
            }
            api.insertPhoto(row) // false = already saved by an earlier attempt whose reply was lost
            queue.markUploaded(item.id, signed.storageKey)
            Outcome.UPLOADED
        } catch (e: ApiException) {
            when {
                e.message.contains("STORAGE_LIMIT_REACHED") -> { queue.markBlocked(item.id, "Your MirrorAI storage is full"); Outcome.BLOCKED }
                e.message.contains("SUBSCRIPTION_RESTRICTED") -> { queue.markBlocked(item.id, "Uploads are paused until the subscription is paid"); Outcome.BLOCKED }
                e.permanent -> { queue.markBlocked(item.id, e.message.take(160)); Outcome.BLOCKED }
                else -> { queue.markRetry(item.id, if (e.status == 0) "Waiting for internet" else "Server busy (${e.status})"); Outcome.RETRY }
            }
        } catch (e: Exception) {
            queue.markRetry(item.id, "Will try again: ${e.message?.take(80)}"); Outcome.RETRY
        }
    }
}
