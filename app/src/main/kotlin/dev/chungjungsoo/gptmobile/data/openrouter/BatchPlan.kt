package dev.chungjungsoo.gptmobile.data.openrouter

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
