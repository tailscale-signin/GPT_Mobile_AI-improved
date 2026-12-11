package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ReasoningConfig

/** Official Responses endpoint and exact published model IDs. Custom proxies need their own qualification. */
internal object OpenAiResponsesReasoning {
    private val optional = setOf(
        "gpt-5.1", "gpt-5.1-2025-11-13", "gpt-5.2", "gpt-5.2-2025-12-11",
        "gpt-5.4", "gpt-5.4-2026-03-05", "gpt-5.5", "gpt-5.6", "gpt-5.6-sol"
    )
    private val mandatory = setOf("gpt-5-pro", "gpt-5-pro-2025-10-06", "gpt-5.2-pro", "gpt-5.2-pro-2025-12-11")

    fun disableSupport(apiUrl: String, model: String?): Boolean? {
        if (apiUrl.trim().trimEnd('/') != "https://api.openai.com/v1") return null
        return when (model) {
            in optional -> true
            in mandatory -> false
            else -> null
        }
    }

    fun request(apiUrl: String, model: String, enabled: Boolean, constraints: RequestConstraints, mechanical: Boolean): ReasoningConfig? {
        val profileDisabled = !enabled && constraints.reasoningModeOverride != ReasoningMode.ON
        if (!constraints.allowReasoning || constraints.reasoningModeOverride == ReasoningMode.OFF || profileDisabled) {
            return if (disableSupport(apiUrl, model) == true) ReasoningConfig(effort = "none") else null
        }
        val effort = if (mechanical) "low" else GitHubReasoningPolicy.requestedOpenAiEffort(model, constraints)
        return ReasoningConfig(effort = effort, summary = "auto")
    }
}
