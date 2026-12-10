package dev.chungjungsoo.gptmobile.data.nvidia

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import java.net.URI
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Only apply parameters documented for a specific NVIDIA-hosted model family.
 * Never apply these transforms to arbitrary OpenAI-compatible servers or unknown NIMs.
 */
object NvidiaRequestPolicy {
    fun prepare(request: ChatCompletionRequest, reasoningRequested: Boolean, reasoningAllowed: Boolean): ChatCompletionRequest {
        val enabled = reasoningRequested && reasoningAllowed
        return when (NvidiaModelCapabilities.forModel(request.model).reasoningControl) {
            NvidiaReasoningControl.EFFORT -> request.copy(
                // GPT-OSS cannot disable reasoning completely. 'low' is its lowest supported effort.
                reasoningEffort = if (enabled) "medium" else "low",
                topK = null
            )
            NvidiaReasoningControl.TEMPLATE -> request.copy(
                chatTemplateKwargs = JsonObject(
                    request.chatTemplateKwargs.orEmpty() + ("enable_thinking" to JsonPrimitive(enabled))
                )
            )
            NvidiaReasoningControl.UNKNOWN -> request
        }
    }

    /**
     * Apply the accepted turn preference only to documented hosted GPT-OSS controls.
     * Binary/template routes retain their existing switch; unknown endpoints do not
     * acquire new effort controls. Off still means minimum on mandatory GPT-OSS.
     */
    internal fun prepareForTurn(
        request: ChatCompletionRequest,
        apiUrl: String,
        profileReasoning: Boolean,
        constraints: RequestConstraints
    ): ChatCompletionRequest {
        val allowed = constraints.allowReasoning && constraints.reasoningModeOverride != ReasoningMode.OFF
        val requested = profileReasoning || constraints.maximizeReasoning || constraints.reasoningModeOverride == ReasoningMode.ON
        val base = prepare(request, requested, allowed)
        if (!allowed ||
            !requested ||
            constraints.reasoningModeOverride !in setOf(null, ReasoningMode.AUTO) ||
            constraints.maximizeReasoning ||
            constraints.gitHubEffort != null ||
            constraints.preferredIntelligenceEffort() == null ||
            request.reasoningEffort != null ||
            request.reasoning != null ||
            request.chatTemplateKwargs != null ||
            NvidiaModelCapabilities.forModel(request.model).reasoningControl != NvidiaReasoningControl.EFFORT ||
            !hostedChatEndpoint(apiUrl)
        ) {
            return base
        }
        val effort = when (constraints.intelligenceEffort) {
            IntelligenceEffort.INSTANT, IntelligenceEffort.FAST -> "low"
            IntelligenceEffort.DEEP, IntelligenceEffort.PRO -> "high"
            else -> return base
        }
        // A soft effort control cannot promise visible-token headroom. No cap is raised.
        return base.copy(reasoningEffort = effort)
    }

    private fun hostedChatEndpoint(apiUrl: String): Boolean = runCatching { URI(apiUrl) }.getOrNull()?.let {
        it.scheme.equals("https", true) &&
            it.host.equals("integrate.api.nvidia.com", true) &&
            it.port in setOf(-1, 443) &&
            it.rawUserInfo == null &&
            it.rawPath in setOf("/v1", "/v1/") &&
            it.rawQuery == null &&
            it.rawFragment == null
    } == true

    /** Describe *transmitted* control, not unobservable server-side reasoning. */
    fun effectiveControl(modelId: String, reasoningRequested: Boolean, reasoningAllowed: Boolean): String? =
        when (NvidiaModelCapabilities.forModel(modelId).reasoningControl) {
            NvidiaReasoningControl.EFFORT -> if (reasoningRequested && reasoningAllowed) "medium" else "low (mandatory reasoning)"
            NvidiaReasoningControl.TEMPLATE -> if (reasoningRequested && reasoningAllowed) "enable_thinking=true" else "enable_thinking=false"
            NvidiaReasoningControl.UNKNOWN -> null
        }
}
