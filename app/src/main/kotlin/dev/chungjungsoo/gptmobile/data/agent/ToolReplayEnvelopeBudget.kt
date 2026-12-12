package dev.chungjungsoo.gptmobile.data.agent

/** Final replay fitting removes only complete historical pairs, never bytes from retained bodies. */
internal object ToolReplayEnvelopeBudget {
    private const val MAX_REPLANS = 32

    fun pendingCallIds(exchanges: List<AgentToolExchange>): Set<String> {
        val index = exchanges.indexOfLast { !SavedViewRecoveryBatch.isComplete(it) }.takeIf { it >= 0 } ?: exchanges.lastIndex
        return exchanges.getOrNull(index)?.calls?.mapTo(mutableSetOf()) { it.callId }.orEmpty()
    }

    /** Exact error results can be consumed, but never become successful body proofs. */
    fun retainedExactCallIds(exact: List<AgentToolResult>, projected: List<AgentToolExchange>): Set<String> {
        val expected = exact.associateBy { it.callId }
        return projected.flatMap { it.results }.filter { result ->
            expected[result.callId]?.let { it.content == result.content && it.isError == result.isError && it.errorCode == result.errorCode } == true
        }.mapTo(mutableSetOf()) { it.callId }
    }

    fun fit(
        exchanges: List<AgentToolExchange>,
        allowance: Int,
        cache: ToolExchangeCompactor.RenderCache,
        protectedCallIds: Set<String> = emptySet(),
        project: (List<AgentToolExchange>) -> List<AgentToolExchange> = { it }
    ): Pair<List<AgentToolExchange>, Int> {
        val first = project(exchanges)
        val requiredAnnotations = first.flatMap { it.results }.flatMap { it.assistMetadata }
            .filter(GitHubContinuationMemory::isRequiredAnnotation).distinct()
        fun measured(candidate: List<AgentToolExchange>): Pair<List<AgentToolExchange>, Int> {
            val projected = project(candidate)
            val present = projected.flatMap { it.results }.flatMap { it.assistMetadata }.toSet()
            val missing = requiredAnnotations.filterNot { it in present }
            val carrier = projected.indexOfLast { it.results.isNotEmpty() }
            // Rebind application-owned control metadata when its old historical
            // carrier leaves replay. Source bodies and invocation identities stay exact.
            val retained = if (missing.isEmpty() || carrier < 0) {
                projected
            } else {
                projected.mapIndexed { index, exchange ->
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
            return retained to SavedPageReading.projectionTokens(retained, cache)
        }
        var fitted = first to SavedPageReading.projectionTokens(first, cache)
        if (fitted.second <= allowance) return fitted
        val protected = protectedCallIds + pendingCallIds(exchanges)
        val calls = exchanges.flatMap { it.calls }.groupBy { it.callId }
        val results = exchanges.flatMap { it.results }.groupBy { it.callId }
        val removable = exchanges.flatMap { it.calls }.map { it.callId }.filter { id ->
            id !in protected && calls[id]?.size == 1 && results[id]?.size == 1
        }
        val removed = mutableSetOf<String>()
        for (index in 0 until minOf(removable.size, MAX_REPLANS)) {
            // Bound repeated serialization even for an unusually long retained
            // history. The last pass can evict the remaining optional whole pairs.
            if (index == MAX_REPLANS - 1) removed += removable.drop(index) else removed += removable[index]
            val candidate = exchanges.mapNotNull { exchange ->
                val retainedCalls = exchange.calls.filterNot { it.callId in removed }
                val retainedResults = exchange.results.filterNot { it.callId in removed }
                if (retainedCalls.isEmpty() && retainedResults.isEmpty()) null else exchange.copy(calls = retainedCalls, results = retainedResults)
            }
            fitted = measured(candidate)
            if (fitted.second <= allowance) return fitted
        }
        // An irreducible pending batch remains over budget so admission rejects
        // it; neither a tolerance nor a fabricated delivery proof is introduced.
        return fitted
    }
}
