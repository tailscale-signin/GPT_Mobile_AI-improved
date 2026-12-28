package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val PIECE_BYTES = 60 * 1024
private const val MAX_JOB_BYTES = 8 * 1024 * 1024
private const val MAX_RATE_RETRIES = 3
private const val MAX_RATE_WAIT_MS = 86_400_000L
private const val UNCERTAIN = "Response interrupted. Check usage before retrying this prompt."

@Serializable
internal data class PrivateRow(
    val pieces: Int = 0,
    val error: String? = null,
    val retryable: Boolean = false,
    val notSent: Boolean = false,
    val rejected: Boolean = false,
    val chargedUsd: String? = null,
    val incomplete: Boolean = false
)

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
    val bytes: Int = 0,
    val paused: Boolean = false,
    val rateLimits: Int = 0,
    val retryAtMillis: Long? = null,
    val finishedAt: Long? = null,
    val backgroundBlocked: Boolean = false,
    val connectionId: String? = null
) {
    val done get() = rows.size == count

    // Never turn a missing receipt, a legacy row or a lost response into a zero-dollar charge.
    private fun reportedCost(): String? {
        val billable = rows.filterNot { it.retryable }
        if (billable.isEmpty() || inFlight) return null
        var total = BigDecimal.ZERO
        for (row in billable) total += row.chargedUsd?.toBigDecimalOrNull() ?: return null
        return total.stripTrailingZeros().toPlainString()
    }

    fun meta(forExport: Boolean = false): BatchMeta {
        // A truncated reply needs review, but its raw HTTP response is still a successful receipt.
        fun needsReview(row: PrivateRow) = row.error != null || (!forExport && row.incomplete)
        val failed = rows.count { needsReview(it) }
        return BatchMeta(
            id,
            when {
                cancelled -> "cancelled"
                done -> "completed"
                paused && inFlight -> "pausing"
                paused -> "paused"
                retryAtMillis != null -> "waiting"
                else -> "in_progress"
            },
            model = model,
            createdAt = created / 1000,
            totalRequests = count,
            completedRequests = rows.size - failed,
            failedRequests = failed,
            privateBatch = true,
            unsentRequests = rows.count { it.notSent },
            rejectedRequests = rows.count { it.rejected },
            uncertainRequests = rows.count { needsReview(it) && !it.retryable },
            retryAtMillis = retryAtMillis,
            chargedUsd = reportedCost(),
            backgroundBlocked = paused && backgroundBlocked
        )
    }
}

internal class PrivateBatchCapacityExceeded : IllegalStateException()

/** All records live in a dedicated Android keystore vault outside backups. The header commits last. */
internal class PrivateBatchStore(private val vault: SecretVault, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Mutex()
    private val running = mutableSetOf<String>()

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

    // The encrypted header is the commit record. Listing or resuming jobs must never evict results.
    private suspend fun savedJobs(refs: Set<String>): List<PrivateJob> =
        refs.filter { it.startsWith("private-") && '_' !in it }.mapNotNull { read(it) }

    private suspend fun requireSpace(revision: String, count: Int, connectionId: String?, refs: Set<String>) {
        require(count in 1..MAX_BATCH_JOBS)
        val used = savedJobs(refs).count { it.revision == revision || (connectionId != null && it.connectionId == connectionId) }
        if (used > MAX_BATCH_JOBS - count) throw PrivateBatchCapacityExceeded()
    }

    /** Check the whole plan before the first paid job. Each create rechecks under the same lock. */
    suspend fun requireSpace(revision: String, count: Int, connectionId: String? = null) = lock.withLock {
        requireSpace(revision, count, connectionId, vault.references())
    }

    suspend fun create(review: BatchModeReview, text: String, connectionId: String? = null): PrivateJob = lock.withLock {
        require(review.execution == BatchExecution.PRIVATE && review.level in 0..5)
        val count = batchOriginals(text).size
        require(count in 1..100 && text.length <= BATCH_MODE_MAX_CHARS)
        val refs = vault.references()
        requireSpace(review.revision, 1, connectionId, refs)
        // Only reclaim orphaned pieces left by an interrupted write or explicit deletion.
        for (ref in refs) {
            if (ref.startsWith("private-") && '_' in ref && ref.substringBefore('_') !in refs) vault.delete(ref)
        }
        val id = "private-" + UUID.randomUUID()
        val prompts = writePieces("${id}_input", encodeBatchHistory(text, review))
        save(PrivateJob(id, review.revision, review.settingsRevision, review.model.id, review.level, review.alerts, now(), prompts, count, connectionId = connectionId))
    }

    suspend fun jobs(revision: String): List<BatchMeta> = lock.withLock {
        savedJobs(vault.references()).filter { it.revision == revision }.sortedByDescending { it.finishedAt ?: it.created }.map { it.meta() }
    }

    // Only the device-authenticated recovery view can list prior revisions. Legacy encrypted
    // headers have no connection ID, so those are identified as device-only records in the UI.
    suspend fun previousJobs(connectionId: String, currentRevision: String): List<PrivateJob> = lock.withLock {
        require(connectionId.isNotBlank() && currentRevision.isNotBlank())
        savedJobs(vault.references())
            .filter { job ->
                val legacy = job.connectionId == null && (job.done || (job.paused && !job.inFlight))
                job.revision != currentRevision && (job.connectionId == connectionId || legacy)
            }
            .sortedByDescending { it.finishedAt ?: it.created }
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

    // Pause changes only the control flag. A row already dispatched still owns its result slot.
    suspend fun pause(revision: String, id: String, backgroundBlocked: Boolean = false): PrivateJob? = lock.withLock {
        val job = read(id)?.takeIf { it.revision == revision && !it.done } ?: return@withLock null
        if (job.paused) job else save(job.copy(paused = true, backgroundBlocked = backgroundBlocked))
    }

    suspend fun resumeJob(revision: String, id: String): PrivateJob? = lock.withLock {
        val job = read(id)?.takeIf { it.revision == revision && it.paused && !it.done && !it.inFlight } ?: return@withLock null
        save(job.copy(paused = false, backgroundBlocked = false))
    }

    suspend fun stop(revision: String, id: String, reason: String): PrivateJob? = lock.withLock {
        val job = read(id)?.takeIf { it.revision == revision } ?: return@withLock null
        stopLocked(job, reason)
    }

    private suspend fun stopLocked(job: PrivateJob, reason: String): PrivateJob {
        if (job.done) return job
        val unsent = List(job.count - job.rows.size) {
            if (it == 0 && job.inFlight) PrivateRow(error = UNCERTAIN) else PrivateRow(error = reason, retryable = true, notSent = true)
        }
        return save(job.copy(rows = job.rows + unsent, cancelled = true, inFlight = false, paused = false, retryAtMillis = null, finishedAt = now()))
    }

    /** An overlapping worker must never mistake a live request for interrupted work. */
    suspend fun execute(
        id: String,
        beforeDispatch: suspend () -> Boolean = { true },
        onInterrupted: (suspend (PrivateJob) -> Unit)? = null,
        prepare: suspend (PrivateJob) -> (suspend (String) -> String)?
    ): PrivateJob? {
        if (!synchronized(running) { running.add(id) }) return null
        return try {
            runJob(id, beforeDispatch, prepare)
        } catch (cancelled: CancellationException) {
            // Commit the stop before releasing the slot, even if Android
            // interrupted preparation between requests.
            if (onInterrupted != null) {
                withContext(NonCancellable) {
                    try {
                        recordWorkerStop(id)?.let { onInterrupted(it) }
                    } catch (_: Exception) {
                        // On a failed vault write the original in-flight marker still protects recovery.
                    }
                }
            }
            throw cancelled
        } finally {
            synchronized(running) { running.remove(id) }
        }
    }

    private suspend fun recordWorkerStop(id: String): PrivateJob? = lock.withLock {
        val job = read(id)?.takeUnless { it.done } ?: return@withLock null
        if (!job.inFlight) {
            // Keep explicit pauses and scheduled rate-limit waits intact.
            if (job.paused || (job.retryAtMillis ?: 0L) > now()) return@withLock null
            return@withLock save(job.copy(paused = true, backgroundBlocked = true))
        }
        val rows = job.rows + PrivateRow(error = UNCERTAIN)
        val remaining = rows.size < job.count
        save(
            job.copy(
                rows = rows,
                inFlight = false,
                paused = remaining,
                backgroundBlocked = remaining && !job.paused,
                rateLimits = 0,
                retryAtMillis = null,
                finishedAt = if (remaining) null else now()
            )
        )
    }

    /** Persist the dispatch boundary before HTTP. A restarted worker never replays an ambiguous charge. */
    private suspend fun runJob(
        id: String,
        beforeDispatch: suspend () -> Boolean,
        prepare: suspend (PrivateJob) -> (suspend (String) -> String)?
    ): PrivateJob? {
        val initial = get(id) ?: return null
        if (initial.done) return initial
        var job = initial
        if (job.inFlight) {
            job = finishRow(job, null, UNCERTAIN) ?: return null
        }
        if (job.done || job.paused || (job.retryAtMillis ?: 0L) > now()) return job
        // Reconcile any interrupted charge before requesting a new execution window.
        // A paused job or an early cooldown wake never needs a foreground service.
        if (!beforeDispatch()) return pause(job.revision, id, backgroundBlocked = true)
        val prompts = history(initial.revision, id).prompts.values.toList()
        check(prompts.size == initial.count)
        while (!job.done && !job.paused) {
            val send = prepare(job) ?: return lock.withLock {
                if (read(id) == job) stopLocked(job, "Not sent. Recheck the connection and Batch settings.") else null
            }
            val row = job.rows.size
            job = lock.withLock {
                if (read(id) != job) return null
                save(job.copy(inFlight = true, retryAtMillis = null))
            }
            var error: String? = null
            var chargedUsd: String? = null
            var incomplete = false
            var halt = false
            var retryable = false
            val response = try {
                val raw = send(batchPromptText(prompts[row]))
                val body = Json.parseToJsonElement(raw) as? JsonObject
                val usage = body?.get("usage") as? JsonObject
                chargedUsd = batchReportedCost((usage?.get("cost") as? JsonPrimitive)?.content)
                val answer = body?.let { batchAnswerText(it) }
                error = when {
                    body == null || batchResponseFailed(body) -> "OpenRouter returned a generation error."
                    else -> batchAnswerIssue(body) ?: if (answer == null) "OpenRouter returned no usable text." else null
                }
                incomplete = body != null && error == null && batchAnswerIncomplete(body)
                // Store partial text in bounded vault pages rather than in the job header.
                if (error == null) raw else answer
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BatchHttpException) {
                // Retry only an explicit rate-limit rejection. A timeout or lost response may have been billed.
                val requested = failure.retryAfterMs ?: 0L
                if (failure.status == 429 && job.rateLimits < MAX_RATE_RETRIES && requested in 0L..MAX_RATE_WAIT_MS) {
                    val backoff = 30_000L shl job.rateLimits.coerceIn(0, MAX_RATE_RETRIES - 1)
                    return deferRow(job, maxOf(requested, backoff))
                }
                retryable = failure.status in 400..499 && failure.status != 408
                halt = !retryable || failure.status in setOf(401, 402, 403, 404, 429)
                error = "OpenRouter returned HTTP ${failure.status}."
                null
            } catch (_: Exception) {
                error = UNCERTAIN
                halt = true
                null
            }
            job = finishRow(job, response, error, retryable, chargedUsd, incomplete) ?: return null
            if (halt || job.bytes >= MAX_JOB_BYTES) return stop(job.revision, id, "Not sent. Review the previous row before retrying.")
        }
        return job
    }

    // A pause may race the HTTP response. Any other change, including cancellation, invalidates the write.
    private suspend fun currentFlight(job: PrivateJob): PrivateJob? =
        read(job.id)?.takeIf { it.inFlight && it.copy(paused = job.paused) == job }

    private suspend fun deferRow(job: PrivateJob, waitMs: Long): PrivateJob? = lock.withLock {
        val current = currentFlight(job) ?: return@withLock null
        save(current.copy(inFlight = false, rateLimits = current.rateLimits + 1, retryAtMillis = now() + waitMs))
    }

    private suspend fun finishRow(
        job: PrivateJob,
        response: String?,
        error: String?,
        retryable: Boolean = false,
        chargedUsd: String? = null,
        incomplete: Boolean = false
    ): PrivateJob? = lock.withLock {
        val current = currentFlight(job) ?: return@withLock null
        val bytes = response?.encodeToByteArray()
        val total = job.bytes + (bytes?.size ?: 0)
        val result = when {
            bytes == null -> PrivateRow(error = requireNotNull(error), retryable = retryable, rejected = retryable)
            total > MAX_JOB_BYTES -> PrivateRow(error = "Result exceeded device storage limit. Check usage before retrying.")
            else -> PrivateRow(pieces = writePieces("${job.id}_${job.rows.size}", bytes), error = error)
        }
        val rows = job.rows + result.copy(chargedUsd = chargedUsd, incomplete = incomplete && result.error == null)
        val finishedAt = if (rows.size == job.count) now() else null
        save(current.copy(inFlight = false, rows = rows, bytes = total, rateLimits = 0, finishedAt = finishedAt))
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
                BatchResultEntry(
                    ids[index],
                    error = JsonPrimitive(detail).toString(),
                    checkUsage = !row.retryable,
                    notSent = row.notSent,
                    rejected = row.rejected
                )
            }
        }
        val receipt = job.meta(forExport = true)
        BatchStatusResponse(receipt, results).exportJson(receipt)
    }
}
