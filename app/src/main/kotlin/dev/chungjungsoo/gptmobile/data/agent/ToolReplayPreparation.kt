package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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

    /** Only native durable owners can replace an unread large body with its recovery envelope. */
    internal fun hasDurableProjection(result: AgentToolResult): Boolean {
        val body = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return false
        // Native page admission may reserve more than the ordinary result allowance.
        // Leave its exact bytes to the existing owed-page/delivery-proof machinery.
        if (body["source_page"] == JsonPrimitive(true) ||
            result.executionReceipt?.let { "saved_view_body_bytes" in it || "initial_source_page" in it } == true
        ) {
            return false
        }
        return result.executionReceipt?.get("retained_original_complete") == JsonPrimitive(true) &&
            (result.executionReceipt["semantic_summary"] as? JsonObject)?.get("schema") == JsonPrimitive("github.semantic-summary.v1")
    }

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
        retainedControl: ReplayControl? = null,
        index: ToolReplayIndex? = null
    ): ReplayProjection {
        val preparationStarted = System.nanoTime()
        val indexed = index?.snapshot(exchanges, cache)
        val request = indexed?.takeIf { index?.canCache(it.version) == true }?.let {
            ToolReplayIndex.Request(it.version, maxReplayTokens, maxResultTokens, githubTask, taskRequest, consumedCallIds.toSet(), deliveredResultDigests.toMap(), requiredSavedPageDigests.toMap(), priorityCallIds.toSet(), retainedControl?.copy(requiredAnnotations = retainedControl.requiredAnnotations.toList()))
        }
        request?.let { key -> index?.projection(key)?.let { return it.copy(compactionMicros = ((System.nanoTime() - preparationStarted) / 1000).coerceAtLeast(0)) } }
        fun control(): ReplayControl {
            val memory = if (githubTask) GitHubContinuationMemory.snapshot(exchanges, taskRequest, includeFinding = true) else null
            val annotations = GitHubContinuationMemory.project(exchanges, memory).flatMap { it.results }.flatMap { it.assistMetadata }
                .filter(GitHubContinuationMemory::isRequiredAnnotation).distinct()
            return ReplayControl(memory, annotations)
        }
        val control = retainedControl ?: indexed?.let { index?.control(it.version, githubTask, taskRequest, ::control) } ?: control()
        val memory = control.continuationMemory
        val requiredAnnotations = control.requiredAnnotations
        val memoryTokens = GitHubContinuationMemory.reservation(memory)
        var sourceBudget = (maxReplayTokens.toLong() - memoryTokens).coerceAtLeast(0).toInt()
        val rawTokens = ((indexed?.tokens ?: ToolExchangeCompactor.estimateTokens(exchanges, cache)).toLong() + memoryTokens).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val consumed = ToolResultDeliveryProof.qualifiedConsumed(exchanges, consumedCallIds, deliveredResultDigests, cache)
        val boundedOriginals = githubTask &&
            exchanges.any { exchange ->
                exchange.results.any { result ->
                    result.callId !in requiredSavedPageDigests &&
                        hasDurableProjection(result) &&
                        !ReplayContentEncoding.fitsCharacters(result.content, maxResultTokens.coerceIn(64, Int.MAX_VALUE / 3) * 3)
                }
            }
        val started = System.nanoTime()
        var result: Pair<List<AgentToolExchange>, Int>
        var refits = 0
        val protectedCallIds = ToolReplayEnvelopeBudget.pendingCallIds(exchanges) + requiredSavedPageDigests.keys + priorityCallIds
        while (true) {
            val compacted = if (githubTask && !boundedOriginals && refits == 0 && GitHubRoundPolicy.keepReplay(rawTokens, maxReplayTokens)) {
                exchanges
            } else {
                ToolExchangeCompactor.compact(
                    exchanges,
                    sourceBudget,
                    if (!boundedOriginals && rawTokens <= maxReplayTokens) sourceBudget else maxResultTokens,
                    consumed,
                    cache,
                    if (githubTask) GitHubReplayRecovery.savedPageResultAllowances(exchanges, consumed, sourceBudget, maxResultTokens) else emptyMap(),
                    taskRequest = taskRequest.takeIf { githubTask },
                    priorityCallIds = priorityCallIds,
                    requiredSavedPageDigests = requiredSavedPageDigests,
                    indexed = indexed
                )
            }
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
        // The body allocator can compact a required page before the final
        // serializer has evicted optional history. Try one exact, measured refit
        // without adding a provider round or discarding the pending handoff.
        result = restoreSingleRequiredPage(exchanges, result, requiredSavedPageDigests, maxReplayTokens, cache, protectedCallIds, ReplayControl(memory, requiredAnnotations))
        return ReplayProjection(
            exchanges = result.first,
            rawTokens = rawTokens,
            compactedTokens = result.second,
            compactionMicros = ((System.nanoTime() - started) / 1000).coerceAtLeast(0),
            continuationMemory = memory,
            requiredAnnotations = requiredAnnotations
        ).also { projection -> if (request != null) index?.retain(request, projection) }
    }

    /** A body alone cannot fit a provider request: its original call and result framing are mandatory. */
    internal fun minimumRequiredPairTokens(
        exchanges: List<AgentToolExchange>,
        id: String,
        expectedDigest: String?,
        cache: ToolExchangeCompactor.RenderCache,
        control: ReplayControl? = null
    ): Int? {
        val expected = expectedDigest?.takeIf(ToolResultDeliveryProof::valid) ?: return null
        val call = exchanges.flatMap { it.calls }.singleOrNull { it.callId == id } ?: return null
        val result = exchanges.flatMap { it.results }.singleOrNull { it.callId == id } ?: return null
        if (!ToolResultDeliveryProof.matches(result, mapOf(id to expected), cache)) return null
        // Count mandatory controls even when their original carrier would be
        // evicted. An otherwise valid page can fail solely on this framing.
        val mandatory = result.copy(assistMetadata = result.assistMetadata.filter(GitHubContinuationMemory::isRequiredAnnotation))
        val pair = listOf(AgentToolExchange(listOf(call), listOf(mandatory)))
        val annotated = retainRequiredAnnotations(pair, control?.requiredAnnotations.orEmpty())
        return SavedPageReading.projectionTokens(GitHubContinuationMemory.project(annotated, control?.continuationMemory), cache)
    }

    internal suspend fun restoreSingleRequiredPage(
        originals: List<AgentToolExchange>,
        current: Pair<List<AgentToolExchange>, Int>,
        required: Map<String, String?>,
        allowance: Int,
        cache: ToolExchangeCompactor.RenderCache,
        protectedCallIds: Set<String>,
        control: ReplayControl
    ): Pair<List<AgentToolExchange>, Int> {
        val entry = required.entries.singleOrNull() ?: return current
        val digest = entry.value?.takeIf(ToolResultDeliveryProof::valid) ?: return current
        val id = entry.key
        val expected = mapOf(id to digest)
        val originalResult = originals.flatMap { it.results }.singleOrNull { it.callId == id } ?: return current
        val originalCall = originals.flatMap { it.calls }.singleOrNull { it.callId == id } ?: return current
        if (!ToolResultDeliveryProof.matches(originalResult, expected, cache)) return current
        val currentCalls = current.first.flatMap { it.calls }
        val currentResults = current.first.flatMap { it.results }
        val callsById = currentCalls.associateBy { it.callId }
        val resultsById = currentResults.associateBy { it.callId }
        if (callsById.size != currentCalls.size || resultsById.size != currentResults.size || callsById.keys != resultsById.keys) return current
        if (resultsById[id]?.let { ToolResultDeliveryProof.matches(it, expected, cache) } == true) return current
        val pendingIds = ToolReplayEnvelopeBudget.pendingCallIds(originals)
        if (!(callsById.keys + id).containsAll(pendingIds)) return current
        val candidate = originals.mapNotNull { exchange ->
            val calls = exchange.calls.mapNotNull { call -> if (call.callId == id) originalCall else callsById[call.callId] }
            if (calls.isEmpty()) return@mapNotNull null
            val results = calls.map { call -> if (call.callId == id) originalResult else resultsById.getValue(call.callId) }
            AgentToolExchange(calls, results)
        }
        val candidateIds = candidate.flatMap { it.calls }.map { it.callId }
        if (candidateIds.size != candidateIds.distinct().size || candidateIds.toSet() != callsById.keys + id) return current
        val fitted = SavedPageReading.providerProjection(
            retainRequiredAnnotations(candidate, control.requiredAnnotations),
            reading = null,
            noteBytes = null,
            allowance = allowance,
            cache = cache,
            protectedCallIds = protectedCallIds + pendingIds + id,
            continuationMemory = control.continuationMemory,
            ready = { it }
        )
        val finalCalls = fitted.first.flatMap { it.calls }.associateBy { it.callId }
        val finalResults = fitted.first.flatMap { it.results }.associateBy { it.callId }
        if (
            fitted.second > allowance ||
            finalCalls[id] != originalCall ||
            finalResults[id]?.let { ToolResultDeliveryProof.matches(it, expected, cache) } != true ||
            pendingIds.any { finalCalls[it] != callsById[it] && it != id }
        ) {
            return current
        }
        return fitted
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
