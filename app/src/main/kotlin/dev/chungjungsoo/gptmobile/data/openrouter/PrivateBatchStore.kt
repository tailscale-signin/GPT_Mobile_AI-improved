package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val PIECE_BYTES = 60 * 1024
private const val MAX_JOB_BYTES = 8 * 1024 * 1024
private const val UNCERTAIN = "Response interrupted. Check usage before retrying this prompt."

@Serializable
internal data class PrivateRow(val pieces: Int = 0, val error: String? = null, val retryable: Boolean = false)

@Serializable
internal data class PrivateJob(
    val id: String,
    val revision: String,
    val settingsRevision: Long,
    val model: String,
    val level: Int,
    val alerts: Boolean,
    val created: Long,
    val prompts: Int,
    val count: Int,
    val rows: List<PrivateRow> = emptyList(),
    val inFlight: Boolean = false,
    val cancelled: Boolean = false,
    val bytes: Int = 0
) {
    val done get() = rows.size == count

    fun meta(): BatchMeta {
        val failed = rows.count { it.error != null }
        return BatchMeta(
            id,
            if (cancelled) {
                "cancelled"
            } else if (done) {
                "completed"
            } else {
                "in_progress"
            },
            model = model,
            createdAt = created / 1000,
            totalRequests = count,
            completedRequests = rows.size - failed,
            failedRequests = failed,
            privateBatch = true
        )
    }
}

/** All records live in a dedicated Android keystore vault outside backups. The header commits last. */
internal class PrivateBatchStore(private val vault: SecretVault) {
    private val lock = Mutex()

    private suspend fun read(id: String): PrivateJob? {
        val bytes = vault.read(id) ?: return null
        return try {
            Json.decodeFromString<PrivateJob>(bytes.decodeToString()).also { check(it.id == id) }
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun save(job: PrivateJob): PrivateJob {
        val bytes = Json.encodeToString(job).encodeToByteArray()
        try {
            vault.put(job.id, bytes)
        } finally {
            bytes.fill(0)
        }
        return job
    }

    private suspend fun writePieces(key: String, bytes: ByteArray): Int {
        val count = (bytes.size + PIECE_BYTES - 1) / PIECE_BYTES
        try {
            repeat(count) { part ->
                val piece = bytes.copyOfRange(part * PIECE_BYTES, minOf(bytes.size, (part + 1) * PIECE_BYTES))
                try {
                    vault.put("${key}_$part", piece)
                } finally {
                    piece.fill(0)
                }
            }
        } finally {
            bytes.fill(0)
        }
        return count
    }

    private suspend fun readPieces(key: String, count: Int): String {
        require(count in 1..(MAX_JOB_BYTES / PIECE_BYTES + 1))
        val output = ByteArrayOutputStream()
        repeat(count) { part ->
            val piece = checkNotNull(vault.read("${key}_$part"))
            output.write(piece)
            piece.fill(0)
        }
        return output.toString("UTF-8")
    }

    private suspend fun remove(id: String) {
        vault.delete(id)
        vault.references().filter { it.startsWith("${id}_") }.forEach { vault.delete(it) }
    }

    private suspend fun retained(reserve: Int = 0): List<PrivateJob> {
        val refs = vault.references()
        val jobs = refs.filter { it.startsWith("private-") && '_' !in it }.mapNotNull { read(it) }
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30)
        val (active, finished) = jobs.partition { !it.done }
        val keep = active + finished.filter { it.created >= cutoff }.sortedByDescending { it.created }
            .take((MAX_BATCH_JOBS - reserve - active.size).coerceAtLeast(0))
        val ids = keep.mapTo(hashSetOf()) { it.id }
        for (ref in refs) if (ref.startsWith("private-") && ref.substringBefore('_') !in ids) vault.delete(ref)
        return keep
    }

    suspend fun create(review: BatchModeReview, text: String): PrivateJob = lock.withLock {
        require(review.execution == BatchExecution.PRIVATE && review.level in 0..5)
        val count = batchOriginals(text).size
        require(count in 1..100 && text.length <= BATCH_MODE_MAX_CHARS)
        check(retained(1).size < MAX_BATCH_JOBS)
        val id = "private-" + UUID.randomUUID()
        val prompts = writePieces("${id}_input", encodeBatchHistory(text, review))
        save(PrivateJob(id, review.revision, review.settingsRevision, review.model.id, review.level, review.alerts, System.currentTimeMillis(), prompts, count))
    }

    suspend fun jobs(revision: String): List<BatchMeta> = lock.withLock {
        retained().filter { it.revision == revision }.map { it.meta() }
    }

    suspend fun get(id: String): PrivateJob? = lock.withLock { read(id) }

    private suspend fun originals(job: PrivateJob): BatchHistory = decodeBatchHistory(readPieces("${job.id}_input", job.prompts), true)

    suspend fun history(revision: String, id: String): BatchHistory = lock.withLock {
        read(id)?.takeIf { it.revision == revision }?.let { originals(it) } ?: BatchHistory()
    }

    suspend fun forget(revision: String, id: String) = lock.withLock {
        val job = read(id) ?: return@withLock
        require(job.revision == revision && job.done)
        remove(id)
    }

    suspend fun stop(revision: String, id: String, reason: String): PrivateJob? = lock.withLock {
        val job = read(id)?.takeIf { it.revision == revision } ?: return@withLock null
        if (job.done) return@withLock job
        val unsent = List(job.count - job.rows.size) {
            if (it == 0 && job.inFlight) PrivateRow(error = UNCERTAIN) else PrivateRow(error = reason, retryable = true)
        }
        save(job.copy(rows = job.rows + unsent, cancelled = true, inFlight = false))
    }

    /** Persist the dispatch boundary before HTTP. A restarted worker never replays an ambiguous charge. */
    suspend fun execute(
        id: String,
        prepare: suspend (PrivateJob) -> (suspend (String) -> String)?
    ): PrivateJob? {
        val initial = get(id) ?: return null
        if (initial.done) return initial
        val prompts = history(initial.revision, id).prompts.values.toList()
        check(prompts.size == initial.count)
        var job = initial
        if (job.inFlight) {
            job = finishRow(job, null, UNCERTAIN) ?: return null
        }
        while (!job.done) {
            val send = prepare(job) ?: return stop(job.revision, id, "Not sent. Recheck the connection and Batch settings.")
            val row = job.rows.size
            job = lock.withLock {
                if (read(id) != job) return null
                save(job.copy(inFlight = true))
            }
            var error: String? = null
            var halt = false
            var retryable = false
            val response = try {
                val raw = send(batchPromptText(prompts[row]))
                val body = Json.parseToJsonElement(raw) as? JsonObject
                val answer = body?.let { batchAnswerText(it) }
                error = when {
                    body == null || batchResponseFailed(body) -> "OpenRouter returned a generation error."
                    else -> batchAnswerIssue(body) ?: if (answer == null) "OpenRouter returned no usable text." else null
                }
                // Store partial text in bounded vault pages rather than in the job header.
                if (error == null) raw else answer
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BatchHttpException) {
                retryable = failure.status in 400..499 && failure.status != 408
                halt = !retryable || failure.status in setOf(401, 402, 403, 404, 429)
                error = "OpenRouter returned HTTP ${failure.status}."
                null
            } catch (_: Exception) {
                error = UNCERTAIN
                halt = true
                null
            }
            job = finishRow(job, response, error, retryable) ?: return null
            if (halt || job.bytes >= MAX_JOB_BYTES) return stop(job.revision, id, "Not sent. Review the previous row before retrying.")
        }
        return job
    }

    private suspend fun finishRow(job: PrivateJob, response: String?, error: String?, retryable: Boolean = false): PrivateJob? = lock.withLock {
        if (read(job.id) != job) return@withLock null
        val bytes = response?.encodeToByteArray()
        val total = job.bytes + (bytes?.size ?: 0)
        val result = when {
            bytes == null -> PrivateRow(error = requireNotNull(error), retryable = retryable)
            total > MAX_JOB_BYTES -> PrivateRow(error = "Result exceeded device storage limit. Check usage before retrying.")
            else -> PrivateRow(pieces = writePieces("${job.id}_${job.rows.size}", bytes), error = error)
        }
        save(job.copy(inFlight = false, rows = job.rows + result, bytes = total))
    }

    suspend fun export(revision: String, id: String): String? = lock.withLock {
        val job = read(id)?.takeIf { it.revision == revision && it.done } ?: return@withLock null
        val ids = originals(job).prompts.keys.toList()
        check(ids.size == job.rows.size)
        val results = job.rows.mapIndexed { index, row ->
            if (row.error == null) {
                BatchResultEntry(ids[index], response = readPieces("${id}_$index", row.pieces))
            } else {
                // Older records lack dispatch evidence. They remain available for individual review.
                val detail = if (row.pieces == 0) {
                    row.error
                } else {
                    row.error + "\n\nPartial answer\n" + readPieces("${id}_$index", row.pieces)
                }
                BatchResultEntry(ids[index], error = JsonPrimitive(detail).toString(), checkUsage = !row.retryable)
            }
        }
        BatchStatusResponse(job.meta(), results).exportJson(job.meta())
    }
}
