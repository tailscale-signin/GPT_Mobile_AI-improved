package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Consumption of a call does not prove which of its replay projections was delivered. */
internal object ToolResultDeliveryProof {
    const val MAX_RESULTS = 1024
    private val sha256 = Regex("[a-f0-9]{64}")

    fun valid(digest: String): Boolean = sha256.matches(digest)

    fun digest(content: ToolResultContent, cache: ToolExchangeCompactor.RenderCache? = null): String =
        if (cache != null && content !is ToolResultContent.ResourceLinks) cache.measure(content).digest else GitHubEvidenceBook.digest(ToolHandoffReceipt.payload(content))

    fun capture(results: Collection<AgentToolResult>, cache: ToolExchangeCompactor.RenderCache? = null): Map<String, String> = buildMap {
        for (result in results) {
            if (!successful(result)) continue
            put(result.callId, digest(result.content, cache))
            while (size > MAX_RESULTS) remove(keys.first())
        }
    }

    /** Only the exact delivered projection may authorize consumption during replay. */
    fun qualifiedConsumed(exchanges: List<AgentToolExchange>, consumed: Set<String>, delivered: Map<String, String>, cache: ToolExchangeCompactor.RenderCache? = null): Set<String> = exchanges
        .asSequence()
        .flatMap { it.results.asSequence() }
        .filter { result ->
            // The exact digest proves delivery of this representation, not
            // delivery of the original source hidden by a projection.
            result.callId in consumed && !incompleteProjection(result.content) && matches(result, delivered, cache)
        }.mapTo(mutableSetOf()) { it.callId }

    private fun incompleteProjection(content: ToolResultContent): Boolean {
        if (ToolExchangeCompactor.isReplayPlaceholder(content)) return true
        // Generic observation and projection wrappers deliberately have no
        // github.* schema. Inspect the actual typed object before the native
        // envelope filter can discard its truncation markers.
        val body = (content as? ToolResultContent.Json)?.value as? JsonObject
            ?: GitHubReplayRecovery.envelope(content)
            ?: return false
        return body["schema"] == JsonPrimitive("github.repeat.v1") ||
            body["replay_compacted"] == JsonPrimitive(true) ||
            body["observationTruncated"] == JsonPrimitive(true) ||
            body["projection_only"] == JsonPrimitive(true) ||
            body["projection"] == JsonPrimitive("COMPACT") ||
            body["original_available_via_recovery"] == JsonPrimitive(true)
    }

    fun matches(result: AgentToolResult, delivered: Map<String, String>, cache: ToolExchangeCompactor.RenderCache? = null): Boolean =
        successful(result) && delivered[result.callId]?.let { valid(it) && it == digest(result.content, cache) } == true

    private fun successful(result: AgentToolResult): Boolean = !result.isError &&
        result.errorCode !in ToolResultEnvelope.unknownOutcomeCodes &&
        result.executionReceipt?.get("requires_reconciliation") != JsonPrimitive(true)
}
