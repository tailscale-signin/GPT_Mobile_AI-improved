package dev.chungjungsoo.gptmobile.data.agent.tool
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import kotlinx.serialization.json.JsonObject
class CalculatorTool : AgentTool {
    override val definition: AgentToolDefinition get() = error("Excluded calculator path")
    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Excluded calculator path")
}
