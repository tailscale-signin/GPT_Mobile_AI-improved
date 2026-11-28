package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject

internal data class ReplayControl(
    val continuationMemory: JsonObject?,
    val requiredAnnotations: List<JsonObject>
)

internal data class ReplayProjection(
    val exchanges: List<AgentToolExchange>,
    val rawTokens: Int,
    val compactedTokens: Int,
    val compactionMicros: Long,
    val continuationMemory: JsonObject?,
    val requiredAnnotations: List<JsonObject>
)

/** Fit source replay together with the exact mandatory provider-facing annotations. */
internal object ToolReplayPreparation {
    private const val MAX_MEASURED_REFITS = 2

    suspend fun prepare(
        exchanges: List<AgentToolExchange>,
        maxReplayTokens: Int,
        maxResultTokens: Int,
        githubTask: Boolean,
        taskRequest: String?,
        consumedCallIds: Set<String> = emptySet(),
        deliveredResultDigests: Map<String, String> = emptyMap(),
        requiredSavedPageDigests: Map<String, String?> = emptyMap(),
        priorityCallIds: Set<String> = emptySet(),
        cache: ToolExchangeCompactor.RenderCache = ToolExchangeCompactor.RenderCache(),
        retainedControl: ReplayControl? = null
    ): ReplayProjection {
        val memory = if (retainedControl != null) {
            retainedControl.continuationMemory
        } else if (githubTask) {
            GitHubContinuationMemory.snapshot(exchanges, taskRequest, includeFinding = true)
        } else {
            null
        }
        val requiredAnnotations = retainedControl?.requiredAnnotations ?: GitHubContinuationMemory.project(exchanges, memory).flatMap { it.results }.flatMap { it.assistMetadata }
            .filter(GitHubContinuationMemory::isRequiredAnnotation).distinct()
        val memoryTokens = GitHubContinuationMemory.reservation(memory)
        var sourceBudget = (maxReplayTokens.toLong() - memoryTokens).coerceAtLeast(0).toInt()
        val rawTokens = (ToolExchangeCompactor.estimateTokens(exchanges, cache).toLong() + memoryTokens).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val consumed = ToolResultDeliveryProof.qualifiedConsumed(exchanges, consumedCallIds, deliveredResultDigests, cache)
        val started = System.nanoTime()
        var result: Pair<List<AgentToolExchange>, Int>
        var refits = 0
        val protectedCallIds = ToolReplayEnvelopeBudget.pendingCallIds(exchanges) + requiredSavedPageDigests.keys + priorityCallIds
        while (true) {
            val compacted = ToolExchangeCompactor.compact(
                exchanges,
                sourceBudget,
                if (rawTokens <= maxReplayTokens) sourceBudget else maxResultTokens,
                consumed,
                cache,
                if (githubTask) GitHubReplayRecovery.savedPageResultAllowances(exchanges, consumed, sourceBudget, maxResultTokens) else emptyMap(),
                taskRequest = taskRequest.takeIf { githubTask },
                priorityCallIds = priorityCallIds,
                requiredSavedPageDigests = requiredSavedPageDigests
            )
            // This uses the same wrapper/escaping measurement as the final delivery
            // guard. Optional annotations lose space before any source is compacted
            // again; answered choices and runner instructions remain mandatory.
            result = SavedPageReading.providerProjection(
                retainRequiredAnnotations(compacted, requiredAnnotations),
                reading = null,
                noteBytes = null,
                allowance = maxReplayTokens,
                cache = cache,
                protectedCallIds = protectedCallIds,
                continuationMemory = memory,
                ready = { it }
            )
            if (result.second <= maxReplayTokens || refits == MAX_MEASURED_REFITS) break
            val bodyTokens = ToolExchangeCompactor.estimateTokens(result.first, cache)
            val measuredOverhead = (result.second.toLong() - bodyTokens).coerceAtLeast(0)
            val nextBudget = (maxReplayTokens.toLong() - measuredOverhead).coerceAtLeast(0).toInt()
            // Original arguments and indivisible pending results can exceed their
            // allowance. Do not rewrite their identities or raise the accepted cap.
            if (nextBudget >= sourceBudget) break
            sourceBudget = nextBudget
            refits++
        }
        return ReplayProjection(
            exchanges = result.first,
            rawTokens = rawTokens,
            compactedTokens = result.second,
            compactionMicros = ((System.nanoTime() - started) / 1000).coerceAtLeast(0),
            continuationMemory = memory,
            requiredAnnotations = requiredAnnotations
        )
    }

    /** Source-pair eviction cannot discard accepted task choices or app instructions. */
    fun retainRequiredAnnotations(exchanges: List<AgentToolExchange>, required: List<JsonObject>): List<AgentToolExchange> {
        if (required.isEmpty()) return exchanges
        val present = exchanges.flatMap { it.results }.flatMap { it.assistMetadata }.toSet()
        val missing = required.filterNot { it in present }
        if (missing.isEmpty()) return exchanges
        val carrier = exchanges.indexOfLast { it.results.isNotEmpty() }
        require(carrier >= 0) { "Mandatory replay control has no paired tool result." }
        return exchanges.mapIndexed { index, exchange ->
            if (index != carrier) {
                exchange
            } else {
                exchange.copy(
                    results = exchange.results.mapIndexed { resultIndex, result ->
                        if (resultIndex != exchange.results.lastIndex) result else result.copy(assistMetadata = result.assistMetadata + missing)
                    }
                )
            }
        }
    }
}
