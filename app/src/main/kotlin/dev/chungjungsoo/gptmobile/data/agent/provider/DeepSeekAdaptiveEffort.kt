package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.dto.openai.common.Role
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import java.net.URI
import kotlinx.serialization.json.JsonObject

/** Native DeepSeek Chat Completions only; never infer capability from a proxy model name. */
internal object DeepSeekAdaptiveEffort {
    private val models = setOf("deepseek-flash", "deepseek-v4-pro")

    fun supports(apiUrl: String, model: String): Boolean = model in models &&
        runCatching { URI(apiUrl) }.getOrNull()?.let {
            it.scheme.equals("https", true) &&
                it.host.equals("api.deepseek.com", true) &&
                it.userInfo == null &&
                it.port in setOf(-1, 443) &&
                it.rawPath in setOf("", "/") &&
                it.query == null &&
                it.fragment == null
        } == true

    /** Native Off owns the reasoning controls; unrelated template options remain untouched. */
    private fun disabledRequest(request: ChatCompletionRequest): ChatCompletionRequest {
        val remainingTemplateOptions = request.chatTemplateKwargs?.filterKeys { it !in setOf("enable_thinking", "thinking") }
        return request.copy(
            reasoningEffort = "none",
            reasoning = null,
            chatTemplateKwargs = remainingTemplateOptions?.takeIf { it.isNotEmpty() }?.let(::JsonObject)
        )
    }

    fun apply(
        request: ChatCompletionRequest,
        apiUrl: String,
        profileReasoning: Boolean,
        constraints: RequestConstraints
    ): ChatCompletionRequest {
        if (!supports(apiUrl, request.model)) return request
        // The native endpoint defaults to thinking enabled. Merely omitting effort is not Off.
        if (!constraints.allowReasoning || constraints.reasoningModeOverride == ReasoningMode.OFF) {
            return disabledRequest(request)
        }
        if (!constraints.reasoningEnabled(profileReasoning)) {
            return disabledRequest(request)
        }
        // This adapter does not yet retain DeepSeek's complete reasoning_content tool replay.
        // Do not introduce a positive effort override into such a round.
        if (!request.tools.isNullOrEmpty() ||
            request.toolChoice !in setOf(null, "none") ||
            request.messages.any { it.role == Role.TOOL || !it.toolCalls.isNullOrEmpty() || it.toolCallId != null } ||
            request.reasoning != null ||
            request.chatTemplateKwargs != null ||
            constraints.maximizeReasoning ||
            constraints.gitHubEffort != null
        ) {
            return request
        }
        // On permits the selected intensity; without a slider keep the native default.
        if (constraints.reasoningModeOverride == ReasoningMode.ON &&
            constraints.preferredIntelligenceEffort() == null &&
            !constraints.sourceTranslation &&
            constraints.requestRole in setOf(null, "primary", "synthesis") &&
            request.reasoningEffort in setOf(null, "none")
        ) {
            return request.copy(reasoningEffort = "high")
        }
        if (request.reasoningEffort != null &&
            !(constraints.reasoningModeOverride == ReasoningMode.ON && request.reasoningEffort == "none") ||
            constraints.reasoningModeOverride == ReasoningMode.OFF ||
            constraints.preferredIntelligenceEffort() == null
        ) {
            return request
        }
        val effort = when (constraints.preferredIntelligenceEffort()) {
            dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort.LOW -> "low"
            dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort.MEDIUM,
            dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort.HIGH,
            dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort.MAXIMUM -> "high"
            else -> return request
        }
        // Low/high are soft provider controls, not a guaranteed visible-token reserve.
        // Do not request max or change a configured output cap.
        return request.copy(reasoningEffort = effort)
    }
}
