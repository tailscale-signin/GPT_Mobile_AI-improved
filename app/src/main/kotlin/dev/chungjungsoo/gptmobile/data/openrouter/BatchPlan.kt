package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort

internal const val MAX_BATCH_DRAFT_ROWS = 1000
internal const val MAX_BATCH_JOBS = 100

/** Keep the source line numbers within each submitted part, including internal blank lines. */
internal fun batchParts(text: String, limit: Int): List<String> {
    require(limit in 1..1000 && text.length <= BATCH_MODE_MAX_CHARS)
    val rows = text.lines()
    val indices = rows.indices.filter { rows[it].isNotBlank() }
    require(indices.size <= MAX_BATCH_DRAFT_ROWS && indices.size <= limit * MAX_BATCH_JOBS)
    if (indices.isEmpty()) return emptyList()
    if (indices.size <= limit) return listOf(text)
    return indices.chunked(limit).mapIndexed { index, chunk ->
        val start = if (index == 0) 0 else chunk.first()
        rows.subList(start, chunk.last() + 1).joinToString("\n")
    }
}

internal fun batchOriginals(text: String): Map<String, String> =
    text.lineSequence().mapIndexedNotNull { i, row -> if (row.isBlank()) null else "row-${i + 1}" to row }.toMap()

/** Old checkpoints keyed references by text. Ambiguous matches must never inherit an arbitrary source. */
internal fun indexedBatchSources(text: String, legacy: Map<String, String>): Map<String, String> {
    if (legacy.isEmpty()) return emptyMap()
    val rows = batchOriginals(text)
    val counts = rows.values.groupingBy { it }.eachCount()
    return rows.mapNotNull { (id, prompt) ->
        legacy[prompt]?.takeIf { counts[prompt] == 1 }?.let { id to it.take(512) }
    }.toMap()
}

/** Enrichment appends evidence without changing line numbers. Keep the original report or claim reference. */
internal fun PreparedBatch.referencesForRows(previous: Map<String, String>): Map<String, String> =
    batchOriginals(text).mapNotNull { (id, prompt) ->
        val original = previous[id]
        val added = sources[prompt]
        val reference = when {
            original == null -> added
            added == null || added == original -> original
            else -> "$original · $added"
        }
        reference?.let { id to it.take(512) }
    }.toMap()

/** The remaining draft can lose blank lines between parts. Bind by ordinal, checking every prompt. */
internal fun remainingBatchSources(text: String, remaining: String, sources: Map<String, String>): Map<String, String> {
    if (sources.isEmpty() || remaining.isBlank()) return emptyMap()
    if (text == remaining) return sources
    val tail = batchOriginals(remaining).entries.toList()
    val original = batchOriginals(text).entries.toList().takeLast(tail.size)
    if (original.size != tail.size || tail.indices.any { original[it].value != tail[it].value }) return emptyMap()
    return tail.mapIndexedNotNull { index, row -> sources[original[index].key]?.let { row.key to it } }.toMap()
}

/** A precise move, delete or insert preserves row identity even if two prompts have identical text. */
internal fun editedBatchSources(
    text: String,
    next: String,
    sources: Map<String, String>,
    index: Int = -1,
    position: Int? = null
): Map<String, String> {
    if (sources.isEmpty() || next.isBlank()) return emptyMap()
    if (index < 0) {
        if (text == next) return sources
        val rows = batchOriginals(text)
        val counts = rows.values.groupingBy { it }.eachCount()
        val unique = rows.mapNotNull { (id, prompt) ->
            sources[id]?.takeIf { counts[prompt] == 1 }?.let { prompt to it }
        }.toMap()
        return indexedBatchSources(next, unique)
    }
    val original = if (text.isEmpty()) emptyList() else text.lines()
    val order = original.indices.toMutableList()
    if (index in order.indices) order.removeAt(index)
    if (position != null) order.add(position, index)
    return next.lineSequence().mapIndexedNotNull { i, prompt ->
        val old = order.getOrNull(i) ?: return@mapIndexedNotNull null
        if (original.getOrNull(old) != prompt) return@mapIndexedNotNull null
        sources["row-${old + 1}"]?.let { "row-${i + 1}" to it }
    }.toMap()
}

/** Each callback submits exactly one reviewed part. Record it before the next preflight. */
internal suspend fun dispatchBatchPlan(
    review: BatchModeReview,
    text: String,
    limit: Int,
    send: suspend (String) -> BatchMeta,
    accepted: suspend (BatchMeta, String, String) -> Unit
) {
    val parts = batchParts(text, limit)
    require(parts.isNotEmpty() && parts.size == review.jobs && review.level in 0..5)
    val acceptedIds = hashSetOf<String>()
    for ((index, part) in parts.withIndex()) {
        val receipt = send(part)
        check(receipt.id.isNotBlank() && receipt.status !in setOf("", "unknown"))
        // A repeated receipt cannot establish that a second billable job was accepted.
        check(acceptedIds.add(receipt.id)) { "Duplicate batch receipt." }
        accepted(receipt, part, parts.drop(index + 1).joinToString("\n"))
    }
}

internal val BatchMeta.finished: Boolean get() = status in setOf("completed", "failed", "cancelled", "expired")
internal val BatchMeta.processed: Int get() =
    (completedRequests.toLong() + failedRequests).coerceIn(0L, totalRequests.coerceAtLeast(0).toLong()).toInt()

internal fun batchRefreshDelay(idle: Int, error: Boolean): Long =
    if (error) 90_000L else (8_000L shl idle.coerceIn(0, 3)).coerceAtMost(60_000L)

/** An accepted job keeps the model and effort the user actually approved, including after a restart. */
internal class BatchHistory(
    val prompts: Map<String, String> = emptyMap(),
    val modelId: String? = null,
    val effort: IntelligenceEffort? = null
)

internal fun encodeBatchHistory(text: String, review: BatchModeReview): ByteArray {
    require(review.model.id.length in 1..4096 && review.model.id.none { it == '\n' || it == '\r' })
    return "${IntelligenceEffort.entries[review.level].name}\n${review.model.id}\n$text".encodeToByteArray()
}

internal fun decodeBatchHistory(payload: String, versioned: Boolean): BatchHistory {
    if (!versioned) return BatchHistory(batchOriginals(payload))
    val parts = payload.split('\n', limit = 3)
    require(parts.size == 3 && parts[1].isNotBlank())
    return BatchHistory(batchOriginals(parts[2]), parts[1], IntelligenceEffort.valueOf(parts[0]))
}

internal fun batchRetryModel(models: List<BatchModeModel>, id: String?): BatchModeModel? {
    if (id.isNullOrBlank()) return null
    val base = id.removeSuffix(":batch")
    val variant = if (models.any { it.id == base }) base else base + ":batch"
    return models.singleOrNull { it.id == variant }
}

/** Only remove the first, uncertain part when the user confirms it was already accepted. */
internal fun reconcileBatchDraft(text: String, uncertain: Int, alreadySubmitted: Boolean): String {
    require(uncertain in 1..MAX_BATCH_DRAFT_ROWS)
    if (!alreadySubmitted) return text
    val lines = text.lines()
    val rows = lines.indices.filter { lines[it].isNotBlank() }
    require(rows.size >= uncertain)
    val start = rows.getOrNull(uncertain) ?: return ""
    return lines.subList(start, lines.size).joinToString("\n")
}

/** A newly accepted job can take several polls to appear in the provider's first page. */
internal fun pendingBatchListings(accepted: Map<String, Long>, listed: List<BatchMeta>, now: Long): Map<String, Long> {
    val seen = listed.mapTo(hashSetOf()) { it.id }
    return accepted.filter { (id, at) -> id !in seen && now - at in 0..300_000L }
}

/** Local jobs take precedence over remote IDs. Never mistake a private job for a remote delete target. */
internal fun mergeBatchJobs(local: List<BatchMeta>, remote: List<BatchMeta>): List<BatchMeta> =
    (local + remote).distinctBy { it.id }.sortedByDescending { it.createdAt }
