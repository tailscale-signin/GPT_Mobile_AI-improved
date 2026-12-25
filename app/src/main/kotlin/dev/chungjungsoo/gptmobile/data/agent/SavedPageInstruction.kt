package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Keep app control prose outside an immutable saved-page body and its journal digest. */
internal object SavedPageInstruction {
    private const val SCHEMA = "github.runner-instruction.v1"

    // Countdown guidance expires as soon as another batch settles. Carrying all
    // previous counts as mandatory control can displace even one exact page.
    fun retireCountdown(exchanges: MutableList<AgentToolExchange>) {
        for ((index, exchange) in exchanges.withIndex()) {
            if (exchange.results.none { result -> result.assistMetadata.any(::countdown) }) continue
            exchanges[index] = exchange.copy(
                results = exchange.results.map { result ->
                    if (result.assistMetadata.none(::countdown)) result else result.copy(assistMetadata = result.assistMetadata.filterNot(::countdown))
                }
            )
        }
    }

    private fun countdown(annotation: JsonObject): Boolean =
        annotation["schema"] == JsonPrimitive(SCHEMA) && annotation["kind"] == JsonPrimitive("REMAINING_TOOL_CALLS")

    fun append(result: AgentToolResult, instruction: String, countdown: Boolean = false): AgentToolResult? {
        val receipt = result.executionReceipt ?: return null
        if (receipt["saved_view_cursor_issued"] != JsonPrimitive(true) || receipt["saved_view_body_bytes"] == null) return null
        val body = GitHubReplayRecovery.envelope(result.content) ?: return null
        if (body["schema"] != JsonPrimitive("github.operation.v1") || body["replay_compacted"] == JsonPrimitive(true)) return null
        val addition = buildJsonObject {
            put("schema", SCHEMA)
            if (countdown) put("kind", "REMAINING_TOOL_CALLS")
            put("instruction", instruction)
        }
        if (addition in result.assistMetadata) return result
        return result.copy(assistMetadata = result.assistMetadata + addition)
    }
}
