package com.mirrorai.studio.core.ingest

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * The phone's durable list of every frame the camera sent.
 *
 * It is the source of truth while the venue internet comes and goes: frames are
 * recorded the moment they land, survive the app being killed or the phone
 * restarting, and only leave the queue once MirrorAI confirms the upload.
 */
class IngestQueue(private val journal: File, private val clock: () -> Long = System::currentTimeMillis) {

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false; encodeDefaults = true }
    private val items = LinkedHashMap<String, IngestItem>()
    private val listeners = mutableListOf<(List<IngestItem>) -> Unit>()

    init {
        if (journal.exists()) {
            runCatching { json.decodeFromString<List<IngestItem>>(journal.readText()) }.getOrNull()?.forEach {
                // An upload that was in flight when the app died is simply tried again.
                items[it.id] = if (it.state == IngestState.UPLOADING) it.copy(state = IngestState.READY) else it
            }
        }
    }

    @Synchronized fun snapshot(): List<IngestItem> = items.values.toList()

    @Synchronized fun get(id: String): IngestItem? = items[id]

    fun observe(listener: (List<IngestItem>) -> Unit) { synchronized(this) { listeners += listener }; listener(snapshot()) }

    /** Record a frame that just arrived from the camera. */
    @Synchronized
    fun add(file: File, originalName: String, cameraUser: String, reviewFirst: Boolean): IngestItem {
        items.values.firstOrNull { it.localPath == file.absolutePath && it.state != IngestState.UPLOADED }?.let { return it }
        val raw = JpegInspector.isRaw(originalName)
        val info = if (raw) null else JpegInspector.inspect(file)
        val state = when {
            raw -> IngestState.KEPT_ON_PHONE
            info == null || !info.isJpeg -> IngestState.KEPT_ON_PHONE
            !info.isComplete -> IngestState.KEPT_ON_PHONE
            reviewFirst -> IngestState.HELD
            else -> IngestState.READY
        }
        val note = when {
            raw -> "RAW stays on the phone; MirrorAI galleries take JPEG"
            info == null || !info.isJpeg -> "Not a JPEG"
            !info.isComplete -> "Incomplete JPEG"
            else -> null
        }
        val item = IngestItem(
            id = UUID.randomUUID().toString(),
            localPath = file.absolutePath,
            originalName = originalName,
            bytes = file.length(),
            sha256 = if (state == IngestState.KEPT_ON_PHONE) null else JpegInspector.sha256(file),
            width = info?.width,
            height = info?.height,
            capturedAt = info?.capturedAt?.toString(),
            cameraModel = info?.cameraModel,
            cameraUser = cameraUser,
            receivedAtMs = clock(),
            state = state,
            note = note,
        )
        items[item.id] = item
        persistAndNotify()
        return item
    }

    /** A camera uploaded under a temporary name and renamed it afterwards. */
    @Synchronized
    fun renamed(from: File, to: File) {
        val hit = items.values.firstOrNull { it.localPath == from.absolutePath } ?: return
        items[hit.id] = hit.copy(localPath = to.absolutePath, originalName = to.name)
        persistAndNotify()
    }

    @Synchronized fun approve(ids: Collection<String>) = transition(ids, IngestState.HELD, IngestState.READY)
    @Synchronized fun hold(ids: Collection<String>) = transition(ids, IngestState.READY, IngestState.HELD)
    @Synchronized fun reject(ids: Collection<String>) {
        ids.forEach { id -> items[id]?.takeIf { it.state == IngestState.HELD || it.state == IngestState.READY }
            ?.let { items[id] = it.copy(state = IngestState.REJECTED) } }
        persistAndNotify()
    }

    /** Frames whose turn it is to upload, oldest first. */
    @Synchronized
    fun nextBatch(limit: Int): List<IngestItem> {
        val now = clock()
        val batch = items.values.filter {
            (it.state == IngestState.READY || it.state == IngestState.RETRY_WAIT) && it.nextAttemptAtMs <= now
        }.sortedBy { it.receivedAtMs }.take(limit)
        batch.forEach { items[it.id] = it.copy(state = IngestState.UPLOADING) }
        if (batch.isNotEmpty()) persistAndNotify()
        return batch.map { items[it.id]!! }
    }

    @Synchronized
    fun markUploaded(id: String, storageKey: String) {
        items[id]?.let { items[id] = it.copy(state = IngestState.UPLOADED, storageKey = storageKey, note = null) }
        persistAndNotify()
    }

    /** Transient problem (no signal, timeout, 5xx): try again later with backoff. */
    @Synchronized
    fun markRetry(id: String, reason: String) {
        items[id]?.let {
            val attempts = it.attempts + 1
            val delay = minOf(5 * 60_000L, 2_000L * (1L shl minOf(attempts, 8)))
            items[id] = it.copy(state = IngestState.RETRY_WAIT, attempts = attempts, nextAttemptAtMs = clock() + delay, note = reason)
        }
        persistAndNotify()
    }

    /** Permanent problem (plan limit, rejected file): needs the photographer. */
    @Synchronized
    fun markBlocked(id: String, reason: String) {
        items[id]?.let { items[id] = it.copy(state = IngestState.NEEDS_ATTENTION, note = reason) }
        persistAndNotify()
    }

    /** Photographer tapped "try again" after fixing the cause. */
    @Synchronized
    fun retryBlocked() {
        items.values.filter { it.state == IngestState.NEEDS_ATTENTION }.forEach {
            items[it.id] = it.copy(state = IngestState.READY, nextAttemptAtMs = 0, note = null)
        }
        persistAndNotify()
    }

    @Synchronized
    fun counts(): Map<IngestState, Int> = items.values.groupingBy { it.state }.eachCount()

    private fun transition(ids: Collection<String>, from: IngestState, to: IngestState) {
        ids.forEach { id -> items[id]?.takeIf { it.state == from }?.let { items[id] = it.copy(state = to) } }
        persistAndNotify()
    }

    private fun persistAndNotify() {
        journal.parentFile?.mkdirs()
        val tmp = File(journal.parentFile, journal.name + ".tmp")
        tmp.writeText(json.encodeToString(items.values.toList()))
        if (!tmp.renameTo(journal)) { journal.delete(); tmp.renameTo(journal) }
        val snap = items.values.toList()
        listeners.forEach { it(snap) }
    }
}

@Serializable
enum class IngestState {
    /** Waiting for the photographer to approve it for the gallery. */
    HELD,
    /** Approved and waiting for a connection. */
    READY,
    UPLOADING,
    RETRY_WAIT,
    UPLOADED,
    REJECTED,
    /** RAW or unreadable files: kept safely on the phone, never sent. */
    KEPT_ON_PHONE,
    NEEDS_ATTENTION,
}

@Serializable
data class IngestItem(
    val id: String,
    val localPath: String,
    val originalName: String,
    val bytes: Long,
    val sha256: String?,
    val width: Int? = null,
    val height: Int? = null,
    val capturedAt: String? = null,
    val cameraModel: String? = null,
    val cameraUser: String = "",
    val receivedAtMs: Long,
    val state: IngestState,
    val attempts: Int = 0,
    val nextAttemptAtMs: Long = 0,
    val storageKey: String? = null,
    val note: String? = null,
)
