package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// Declared transport DTO ports; no AgentRunner or execution-budget behavior is claimed.
enum class AgentToolCapability { USER_DECISION }
data class AgentToolDefinition(val name: String, val description: String, val inputSchema: JsonObject, val capabilities: Set<AgentToolCapability> = emptySet())
sealed interface ToolResultContent {
    data class Json(val value: JsonElement) : ToolResultContent
}
data class AgentToolResult(val callId: String, val content: ToolResultContent, val isError: Boolean = false, val dispatched: Boolean = false, val sharedResult: Boolean = false, val errorCode: String? = null)
interface AgentTool {
    val managesExecutionBudget: Boolean get() = false
    val definition: AgentToolDefinition
    suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult
}
