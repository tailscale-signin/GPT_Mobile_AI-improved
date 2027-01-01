package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.dto.openai.request.ReasoningConfig

/** Official Responses endpoint and exact published model IDs. Custom proxies need their own qualification. */
internal object OpenAiResponsesReasoning {
    private val optional = setOf(
        "gpt-5.1", "gpt-5.1-2025-11-13", "gpt-5.2", "gpt-5.2-2025-12-11",
        "gpt-5.4", "gpt-5.4-2026-03-05", "gpt-5.5", "gpt-5.6", "gpt-5.6-sol",
        "gpt-6.3-astra", "gpt-6.2-astra", "gpt-6.2-sol", "gpt-6.1-terra", "gpt-6-luna"
    )
    private val mandatory = setOf("gpt-5-pro", "gpt-5-pro-2025-10-06", "gpt-5.2-pro", "gpt-5.2-pro-2025-12-11")
    private val nativeProMode = setOf("gpt-6.3-astra", "gpt-6.2-astra")

    fun disableSupport(apiUrl: String, model: String?): Boolean? {
        if (apiUrl.trim().trimEnd('/') != "https://api.openai.com/v1") return null
        return when (model) {
            in optional -> true
            in mandatory -> false
            else -> null
        }
    }

    fun request(apiUrl: String, model: String, enabled: Boolean, constraints: RequestConstraints, mechanical: Boolean): ReasoningConfig? {
        if (!constraints.reasoningEnabled(enabled)) {
            return if (disableSupport(apiUrl, model) == true) ReasoningConfig(effort = "none") else null
        }
        // Instant's accepted zero-reasoning policy also governs engineering and
        // mechanical recovery. Only an exact qualified route can transmit Off.
        if (constraints.intelligenceEffort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT &&
            disableSupport(apiUrl, model) == true
        ) {
            return ReasoningConfig(effort = "none")
        }
        val officialEndpoint = apiUrl.trim().trimEnd('/') == "https://api.openai.com/v1"
        val modelId = model.lowercase().substringAfterLast('/')
        // GPT-6 controls are enabled only for exact, reviewed IDs on the official API.
        // OpenAI-compatible proxies need their own route qualification.
        if (modelId.startsWith("gpt-6") && (!officialEndpoint || modelId !in optional)) return null
        val maximum = dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort.MAXIMUM
        if (!mechanical && officialEndpoint && modelId in nativeProMode && (constraints.preferredIntelligenceEffort() == maximum || constraints.gitHubEffort == maximum)) {
            return ReasoningConfig(mode = "pro", summary = "auto")
        }
        val effort = if (mechanical) "low" else GitHubReasoningPolicy.requestedOpenAiEffort(model, constraints)
        return ReasoningConfig(effort = effort, summary = "auto")
    }
}
