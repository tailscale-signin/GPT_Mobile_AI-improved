package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

@Serializable
internal data class BatchDraftInfo(
    val name: String = "",
    val modelId: String? = null,
    val level: Int = 2,
    val outputTokens: Int = 512
)

@Serializable
internal data class BatchCheckpoint(
    val text: String,
    val info: BatchDraftInfo,
    val sources: Map<String, String> = emptyMap(),
    val pending: Int = 0,
    val planner: Boolean = false,
    val acquisition: BatchAcquisition? = null,
    val rowSources: Map<String, String> = emptyMap()
) {
    fun references(): Map<String, String> = if (rowSources.isNotEmpty()) rowSources else indexedBatchSources(text, sources)
}

@Serializable
internal data class BatchPart(
    val runId: String,
    val jobId: String,
    val name: String,
    val part: Int,
    val jobs: Int,
    val rows: Map<String, String>,
    val sources: Map<String, String>,
    val estimate: String,
    val created: Long,
    val level: Int,
    val plannedRows: Int,
    val privateBatch: Boolean = jobId.startsWith("private-")
)

/** Provider custom IDs restart at each job. Keep original physical line numbers across blank lines and out-of-order responses. */
internal class BatchRunPlan(
    private val review: BatchModeReview,
    text: String,
    sources: Map<String, String> = emptyMap(),
    private val runId: String = UUID.randomUUID().toString(),
    private val rowSources: Map<String, String> = indexedBatchSources(text, sources)
) {
    private val originals = batchOriginals(text).entries.toList()
    private val created = System.currentTimeMillis()
    private var offset = 0

    fun receipt(id: String, part: Int, payload: String): BatchPart {
        val local = batchOriginals(payload)
        val mapping = linkedMapOf<String, String>()
        val provenance = linkedMapOf<String, String>()
        var input = 0L
        local.forEach { (key, prompt) ->
            val original = originals[offset++]
            check(original.value == prompt)
            mapping[key] = original.key
            rowSources[original.key]?.let { provenance[original.key] = it }
            input += 4L + (batchPromptText(prompt).encodeToByteArray().size + 3L) / 4
        }
        val output = review.outputTokens.toLong() * local.size
        val cost = review.model.inputPrice.toBigDecimal() * input.toBigDecimal() +
            review.model.outputPrice.toBigDecimal() * output.toBigDecimal()
        val title = review.name.trim().ifEmpty { "New batch" }.take(80)
        return BatchPart(
            runId, id, title, part, review.jobs,
            mapping, provenance, cost.movePointLeft(6).stripTrailingZeros().toPlainString(), created, review.level, originals.size,
            privateBatch = review.execution == BatchExecution.PRIVATE
        )
    }
}

internal class BatchDraftConflict :
    IllegalStateException(
        "Another screen changed or is submitting this draft. Copy any edits, then reopen Batch Mode and check Jobs."
    )

/** A manifest is published last. Interruption can leave unused pages but never a mix of two revisions. */
internal class BatchWorkspace(private val vault: SecretVault) {
    private companion object {
        const val PAGE = 60 * 1024
        const val MAX_PAGES = 64
        val lock = Mutex()
        val dispatches = mutableMapOf<String, Dispatch>()
    }

    class Dispatch internal constructor(internal val key: String)

    private data class Version(val manifest: String?, val pending: Boolean)

    private val observed = mutableMapOf<String, Version>()

    private fun owner(revision: String) = OpenRouterIdentity.digest(revision).take(36)
    private fun ref(revision: String, id: String) = "part-" + owner(revision) + "-" + OpenRouterIdentity.digest(id).take(36)

    private suspend fun manifest(ref: String) = vault.read(ref)?.decodeToString()

    private suspend fun read(ref: String, marker: String): String {
        val manifest = marker.split('-')
        val pages = manifest.last().toInt()
        require(pages in 1..MAX_PAGES && manifest.first() in listOf("a", "b"))
        val data = ByteArrayOutputStream()
        repeat(pages) { index ->
            val chunk = checkNotNull(vault.read("${ref}_${manifest.first()}_$index"))
            data.write(chunk)
            chunk.fill(0)
        }
        return data.toString("UTF-8")
    }

    private suspend fun delete(ref: String) {
        vault.delete(ref)
        vault.references().filter { it.startsWith("${ref}_") }.forEach { vault.delete(it) }
    }

    private suspend fun publish(ref: String, marker: String, pending: Boolean?) {
        vault.put(ref, marker.encodeToByteArray())
        if (pending != null) observed[ref] = Version(marker, pending)
    }

    private suspend fun write(ref: String, data: String, pending: Boolean? = null) {
        val slot = if (manifest(ref)?.startsWith("a-") == true) "b" else "a"
        val bytes = data.encodeToByteArray()
        try {
            val pages = (bytes.size + PAGE - 1) / PAGE
            require(pages in 1..MAX_PAGES)
            repeat(pages) { i ->
                val chunk = bytes.copyOfRange(i * PAGE, minOf(bytes.size, (i + 1) * PAGE))
                try {
                    vault.put("${ref}_${slot}_$i", chunk)
                } finally {
                    chunk.fill(0)
                }
            }
            // A slot and page count can repeat after just two edits. Keep the old first/last fields readable.
            val marker = if (pending == null) "$slot-$pages" else "$slot-${UUID.randomUUID()}-$pages"
            publish(ref, marker, pending)
            val prefix = "${ref}_${slot}_"
            vault.references().filter { it.startsWith("${ref}_") && (!it.startsWith(prefix) || it.removePrefix(prefix).toInt() >= pages) }
                .forEach { vault.delete(it) }
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun verify(key: String, dispatch: Dispatch?) {
        if (dispatches[key] !== dispatch || observed[key]?.manifest != manifest(key)) throw BatchDraftConflict()
    }

    // Reserve the entire run, including the gaps between receipts. No mutex is held during a network call.
    suspend fun beginDispatch(revision: String): Dispatch = lock.withLock {
        val key = "draft-" + owner(revision)
        withContext(Dispatchers.IO) { verify(key, null) }
        if (observed[key]?.pending == true) throw BatchDraftConflict()
        Dispatch(key).also { dispatches[key] = it }
    }

    suspend fun endDispatch(dispatch: Dispatch) = withContext(NonCancellable) {
        lock.withLock {
            if (dispatches[dispatch.key] === dispatch) dispatches.remove(dispatch.key)
        }
    }

    suspend fun save(revision: String, checkpoint: BatchCheckpoint, dispatch: Dispatch? = null) = lock.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            val key = "draft-" + owner(revision)
            verify(key, dispatch)
            if (checkpoint.text.isBlank() && checkpoint.pending == 0) {
                // Keep only a fresh generation so an older empty editor cannot resurrect a submitted draft.
                publish(key, "empty-${UUID.randomUUID()}", false)
                vault.references().filter { it.startsWith("${key}_") }.forEach { vault.delete(it) }
            } else {
                val rows = batchOriginals(checkpoint.text)
                val saved = checkpoint.copy(
                    sources = emptyMap(),
                    rowSources = checkpoint.references().filterKeys { it in rows }.mapValues { it.value.take(512) }
                )
                write(key, Json.encodeToString(saved), checkpoint.pending > 0)
            }
        }
    }

    suspend fun restore(revision: String): BatchCheckpoint? = withContext(Dispatchers.IO) {
        lock.withLock {
            val key = "draft-" + owner(revision)
            if (key in dispatches) throw BatchDraftConflict()
            val marker = manifest(key)
            val saved = marker?.takeUnless { it.startsWith("empty-") }?.let {
                Json.decodeFromString<BatchCheckpoint>(read(key, it))
            }
            observed[key] = Version(marker, (saved?.pending ?: 0) > 0)
            saved
        }
    }

    suspend fun record(revision: String, part: BatchPart) = withContext(Dispatchers.IO) {
        lock.withLock { write(ref(revision, part.jobId), Json.encodeToString(part)) }
    }

    suspend fun forget(revision: String, id: String) = withContext(Dispatchers.IO) {
        lock.withLock { delete(ref(revision, id)) }
    }

    /** Read just this encrypted part. Opening an archive must never prune another job. */
    suspend fun recoverPrivateRows(revision: String, id: String, json: String, history: BatchHistory): Pair<String, BatchHistory> = withContext(Dispatchers.IO) {
        val original = json to history
        try {
            val saved = lock.withLock {
                val key = ref(revision, id)
                manifest(key)?.let { read(key, it) }
            } ?: return@withContext original
            val part = Json.decodeFromString<BatchPart>(saved)
            require(part.privateBatch && part.jobId == id && part.part in 1..part.jobs)
            require(part.rows.isNotEmpty() && part.rows.keys == history.prompts.keys)
            require(part.plannedRows in part.rows.size..MAX_BATCH_DRAFT_ROWS)

            // Splitting preserves blank lines inside each part. All physical IDs
            // in a part shift by the same amount, including failed responses.
            fun line(key: String): Int {
                val value = key.removePrefix("row-").toInt()
                require(key == "row-$value" && value in 1..BATCH_MODE_MAX_CHARS)
                return value
            }
            val offset = part.rows.map { (local, full) -> line(full) - line(local) }.distinct().single()
            require(if (part.part == 1) offset == 0 else offset >= part.part - 1)
            if (offset == 0) return@withContext original

            val payload = Json.parseToJsonElement(json) as JsonObject
            require(payload["id"] == JsonPrimitive(id))
            val collector = BatchRunCollector()
            collector.add(json, history, part, incomplete = false)
            val mapped = collector.finish(incomplete = false)
            require(!mapped.partial)
            val rows = (Json.parseToJsonElement(mapped.json) as JsonObject).getValue("results")
            JsonObject(payload + ("results" to rows)).toString() to mapped.history
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A damaged or missing optional mapping leaves both local ID sets intact.
            original
        }
    }

    suspend fun parts(revision: String): Map<String, BatchPart> = withContext(Dispatchers.IO) {
        lock.withLock {
            val prefix = "part-" + owner(revision) + "-"
            val refs = vault.references().filter { it.startsWith(prefix) && '_' !in it }
            val entries = refs.mapNotNull { key ->
                val value = read(key, manifest(key) ?: return@mapNotNull null)
                Json.decodeFromString<BatchPart>(value).takeIf { ref(revision, it.jobId) == key }
            }.sortedByDescending { it.created }
            // Preserve private run grouping and original row IDs until the user deletes the job.
            val (local, remote) = entries.partition { it.privateBatch }
            val keep = local + remote.filter { System.currentTimeMillis() - it.created < 30L * 86_400_000 }
                .take((2 * MAX_BATCH_JOBS - local.size).coerceAtLeast(0))
            val retained = keep.mapTo(hashSetOf()) { it.jobId }
            entries.filterNot { it.jobId in retained }.forEach { delete(ref(revision, it.jobId)) }
            keep.associateBy { it.jobId }
        }
    }
}

internal data class BatchRun(val id: String, val jobs: List<BatchMeta>, val parts: Map<String, BatchPart>) {
    val first = jobs.first()
    val info = parts[first.id]
    val name = info?.name ?: first.model ?: first.id
    val expectedJobs = info?.jobs ?: jobs.size
    val total = info?.plannedRows ?: jobs.sumOf { it.totalRequests }
    val processed = jobs.sumOf { (it.processed - it.unsentRequests).coerceAtLeast(0) }
    val completed = jobs.sumOf { it.completedRequests }
    val failed = jobs.sumOf { it.failedRequests - it.unsentRequests - it.uncertainRequests }
    val uncertain = jobs.sumOf { it.uncertainRequests }
    val unsent = jobs.sumOf { it.unsentRequests }
    val missing = (expectedJobs - jobs.size).coerceAtLeast(0)
    val active = jobs.filterNot { it.finished }
    val reviewable = jobs.filter { it.hasResults || it.mayHavePartialResults }
    val estimate = totalCost { parts[it.id]?.estimate }
    val charged = totalCost { it.chargedUsd }

    private fun totalCost(cost: (BatchMeta) -> String?): String? {
        if (missing > 0) return null
        var total = BigDecimal.ZERO
        for (job in jobs) total += cost(job)?.toBigDecimalOrNull() ?: return null
        return total.stripTrailingZeros().toPlainString()
    }
}

internal fun groupBatchRuns(jobs: List<BatchMeta>, parts: Map<String, BatchPart>): List<BatchRun> =
    jobs.groupBy { parts[it.id]?.runId ?: "job:" + it.id }.map { (id, items) ->
        BatchRun(id, items.sortedBy { parts[it.id]?.part }, parts)
    }.sortedByDescending { it.info?.created ?: it.first.createdAt * 1000L }

internal data class BatchRunExport(val json: String, val history: BatchHistory, val sources: Map<String, String>, val partial: Boolean)

/** Only consume independently verified downloads. Never synthesize missing rows or retry them as ordinary failures. */
internal class BatchRunCollector {
    private val prompts = linkedMapOf<String, String>()
    private val sources = linkedMapOf<String, String>()
    private val results = linkedMapOf<String, JsonObject>()
    private var first: BatchHistory? = null
    private var bytes = 0L
    private var partial = false

    fun add(payload: String, history: BatchHistory, part: BatchPart?, incomplete: Boolean) {
        bytes += payload.encodeToByteArray().size
        require(bytes <= 12L * 1024 * 1024) { "Open each job separately." }
        if (first == null) first = history
        val rows = (Json.parseToJsonElement(payload) as JsonObject).getValue("results") as JsonArray
        partial = partial || incomplete
        val received = hashSetOf<String>()
        rows.forEach { value ->
            val row = value as JsonObject
            val local = (row.getValue("custom_id") as JsonPrimitive).content
            require(received.add(local))
            val original = if (part != null) part.rows.getValue(local) else local
            require(original !in results && results.size < MAX_BATCH_DRAFT_ROWS)
            results[original] = JsonObject(row + ("custom_id" to JsonPrimitive(original)))
            history.prompts[local]?.let { prompts[original] = it }
            part?.sources?.get(original)?.let { sources[original] = it }
        }
        // Counts can be omitted by the provider. Never drop trailing prompts from the completeness check.
        if (history.prompts.isNotEmpty() && received != history.prompts.keys) partial = true
        if (part != null && received != part.rows.keys) partial = true
    }

    fun finish(incomplete: Boolean): BatchRunExport {
        val seed = checkNotNull(first)
        val sorted = results.entries.sortedBy { it.key.removePrefix("row-").toIntOrNull() ?: Int.MAX_VALUE }
        val json = buildJsonObject {
            if (incomplete || partial) put("partial", JsonPrimitive(true))
            put("results", JsonArray(sorted.map { it.value }))
        }.toString()
        return BatchRunExport(json, BatchHistory(prompts, seed.modelId, seed.effort), sources, incomplete || partial)
    }
}
