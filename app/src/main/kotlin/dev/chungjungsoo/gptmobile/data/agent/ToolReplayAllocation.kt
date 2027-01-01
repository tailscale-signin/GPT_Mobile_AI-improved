package dev.chungjungsoo.gptmobile.data.agent

/** Reservation for this projection's work, not the configured future retention capacity. */
internal object ToolReplayAllocation {
    private const val BASE_BYTES = 1024L * 1024

    fun estimate(
        exchanges: List<AgentToolExchange>,
        maxReplayTokens: Int,
        maxResultTokens: Int,
        githubTask: Boolean,
        requiredSavedPageDigests: Map<String, String?> = emptyMap(),
        retainedControl: ReplayControl? = null
    ): Long {
        var bodyBytes = 0L
        var metadataBytes = 0L
        var rows = 0L
        for (exchange in exchanges) {
            for (call in exchange.calls) {
                metadataBytes += ReplayUtf8.byteCount(call.callId) + ReplayUtf8.byteCount(call.name) + ReplayJsonBytes.countUpTo(call.arguments, Int.MAX_VALUE)
                call.originalInvocation?.let { original ->
                    metadataBytes += ReplayUtf8.byteCount(original.name) + ReplayJsonBytes.countUpTo(original.arguments, Int.MAX_VALUE)
                }
                rows++
            }
            for (result in exchange.results) {
                val size = ReplayContentEncoding.bytes(result.content)
                bodyBytes += if (githubTask && result.callId !in requiredSavedPageDigests && ToolReplayPreparation.hasDurableProjection(result)) {
                    minOf(size, maxResultTokens.coerceAtLeast(64) * 3L)
                } else {
                    size
                }
                metadataBytes += result.assistMetadata.sumOf { ReplayJsonBytes.countUpTo(it, Int.MAX_VALUE) }
                rows++
            }
        }
        val controls = retainedControl?.let { control ->
            (control.continuationMemory?.let { ReplayJsonBytes.countUpTo(it, Int.MAX_VALUE) } ?: 0) +
                control.requiredAnnotations.sumOf { ReplayJsonBytes.countUpTo(it, Int.MAX_VALUE) }
        } ?: 0
        // Body hashing and excerpts are streamed. New strings/JSON nodes are bounded by
        // admitted projection bytes; immutable input bodies already belong to the caller.
        // Allow for UTF-16, escaping, a refit and the optional per-run index separately.
        val projectedBytes = minOf(bodyBytes + metadataBytes + controls, maxReplayTokens.coerceAtLeast(0) * 3L)
        return BASE_BYTES + projectedBytes * 8 + metadataBytes * 4 + controls * 4 + rows * 1024
    }
}
