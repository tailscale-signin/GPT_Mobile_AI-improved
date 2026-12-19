package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.agent.provider.DeepSeekAdaptiveEffort
import dev.chungjungsoo.gptmobile.data.agent.provider.GeminiAdaptiveEffort
import dev.chungjungsoo.gptmobile.data.agent.provider.OpenAiResponsesReasoning
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Adapter-declared disable support. The actual payload and provider acknowledgements have independent owners. */
internal object ProviderReasoningCapabilities {
    fun disableSupport(payload: JsonObject?, config: ProviderRequestConfig): Boolean? {
        val model = config.selectedModel ?: return null
        if (payload == null) return null
        val wireModel = (payload["model"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when {
            config.providerType == "OPENAI" && "input" in payload && wireModel == model ->
                OpenAiResponsesReasoning.disableSupport(config.apiUrl, model)
            config.providerType == "CUSTOM" && "messages" in payload && wireModel == model ->
                true.takeIf { DeepSeekAdaptiveEffort.supports(config.apiUrl, model) }
            config.providerType == "GOOGLE" && "contents" in payload && wireModel == null ->
                true.takeIf { GeminiAdaptiveEffort.supportsDisable(config.apiUrl, model) }
            else -> null
        }
    }
}
