package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.CriterionHostPorts
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Type shapes only; full agent envelopes are explicitly outside this portable suite. */
internal class AgentToolExchange(val calls: List<HostToolCall>, val results: List<HostToolResult>) {
    init {
        CriterionHostPorts.unavailable("agent exchange envelope")
    }
}

internal class HostToolCall(val callId: String, val name: String, val arguments: JsonObject)
internal class HostToolResult(
    val callId: String,
    val executionReceipt: JsonObject?,
    val retainedContent: ToolResultContent?,
    val content: ToolResultContent,
    val isError: Boolean,
    val errorCode: String?
)

internal sealed interface ToolResultContent {
    data class Json(val value: JsonElement) : ToolResultContent
    data class Text(val text: String) : ToolResultContent
}
