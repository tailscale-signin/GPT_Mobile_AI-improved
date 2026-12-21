package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import java.net.URI
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A conservative allowlist for the native Messages API; never assume a compatible proxy supports effort. */
internal object AnthropicAdaptiveEffort {
    private val supportedModels = setOf("claude-opus-4-6", "claude-opus-4-7", "claude-opus-4-8", "claude-sonnet-4-6")
    private val extendedModels = setOf("claude-opus-4-7", "claude-opus-4-8")

    fun outputConfig(
        existing: JsonObject?,
        apiUrl: String,
        model: String,
        adaptiveThinking: Boolean,
        outputTokens: Int,
        constraints: RequestConstraints
    ): JsonObject? {
        val direct = runCatching { URI(apiUrl) }.getOrNull()?.let {
            it.scheme.equals("https", true) &&
                it.host.equals("api.anthropic.com", true) &&
                it.userInfo == null &&
                it.port in setOf(-1, 443) &&
                it.rawPath in setOf("", "/", "/v1", "/v1/") &&
                it.rawQuery == null &&
                it.rawFragment == null
        } == true
        if (!direct ||
            model !in supportedModels ||
            !adaptiveThinking ||
            outputTokens <= 1024 ||
            constraints.gitHubEffort != null ||
            constraints.maximizeReasoning ||
            constraints.reasoningModeOverride == ReasoningMode.OFF ||
            constraints.preferredIntelligenceEffort() == null ||
            existing?.containsKey("effort") == true
        ) {
            return existing
        }
        val effort = if (constraints.requestRole in setOf("intelligence-plan", "intelligence-review")) {
            "low"
        } else {
            when (constraints.intelligenceEffort) {
                IntelligenceEffort.INSTANT -> "low"
                IntelligenceEffort.FAST -> "medium"
                IntelligenceEffort.DEEP -> "high"
                IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> {
                    if (model in extendedModels && outputTokens >= 65_536) "xhigh" else "high"
                }
                else -> return existing
            }
        }
        // Preserve structured response schema and all hard output/context limits.
        return JsonObject(existing.orEmpty() + ("effort" to JsonPrimitive(effort)))
    }
}
