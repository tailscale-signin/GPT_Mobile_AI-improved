package dev.chungjungsoo.gptmobile.data.github
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonObject
object GitHubPartialReport {
    fun render(rows: Collection<JsonObject>) = ""
    fun observe(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? = null
}
object GitHubFailurePolicy {
    fun isRateLimited(code: String) = false
}

internal object GitHubEvidenceBook {
    fun digest(text: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
