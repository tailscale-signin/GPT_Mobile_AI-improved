package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import kotlinx.serialization.json.Json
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

    /** A later replay of a summary must not revoke an exact native delivery.
     * A summary is still consumable in its own scope and can be upgraded by a full page.
     */
    fun preserveNativeDelivery(
        results: Collection<AgentToolResult>,
        previous: Map<String, String>,
        incoming: Map<String, String>
    ): Map<String, String> {
        if (previous.isEmpty() || incoming.isEmpty()) return incoming
        val keep = results.mapNotNullTo(mutableSetOf()) { result ->
            val id = result.callId
            val prior = previous[id] ?: return@mapNotNullTo null
            val next = incoming[id] ?: return@mapNotNullTo null
            if (prior != next && result.executionReceipt?.get("saved_view_body_sha256") == JsonPrimitive(prior)) id else null
        }
        return if (keep.isEmpty()) incoming else incoming - keep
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

    internal fun incompleteProjection(content: ToolResultContent): Boolean {
        if (ToolExchangeCompactor.isReplayPlaceholder(content) || ToolExchangeCompactor.isTextExcerpt(content)) return true
        // A generic projection can arrive as JSON text without a github.*
        // schema. Inspect its root too, but never hydrate an oversized or
        // excessively nested structured string merely to acknowledge delivery.
        val body = when (content) {
            is ToolResultContent.Json -> content.value as? JsonObject
            is ToolResultContent.Text -> {
                if (content.text.firstOrNull { !it.isWhitespace() } != '{') return false
                if (!ToolObservationRetention.structuredTextCanBeParsed(content.text)) return true
                runCatching { Json.parseToJsonElement(content.text) as? JsonObject }.getOrNull()
            }
            is ToolResultContent.ResourceLinks -> null
        } ?: return false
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
        result.executionReceipt?.get("requires_reconciliation") != JsonPrimitive(true) &&
        result.executionReceipt?.get("requiresReconciliation") != JsonPrimitive(true) &&
        // Never certify the original source when a model received a masked copy.
        !withheld(result.content)

    /** The provider boundary replaces part of this exact body, so no later replay of it can ever be certified. */
    fun withheld(content: ToolResultContent): Boolean = !when (content) {
        is ToolResultContent.Text -> {
            // Credential projection also parses JSON-in-text. Do the lexical
            // bound first so an unreadable body can never earn a delivery proof.
            val text = content.text
            val first = text.firstOrNull { !it.isWhitespace() }
            ((first != '{' && first != '[') || ToolObservationRetention.structuredTextCanBeParsed(text)) &&
                ModelCredentialProjection.text(text) == text
        }
        is ToolResultContent.Json -> ModelCredentialProjection.project(content.value) == content.value
        is ToolResultContent.ResourceLinks -> content.links.all { ModelCredentialProjection.text(it.uri) == it.uri }
    }
}
