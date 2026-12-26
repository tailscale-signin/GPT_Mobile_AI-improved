package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.agent.provider.anthropicSupportsSampling
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponsesRequest
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Omit incompatible sampling parameters before wire admission for the exact endpoint and model. */
internal fun ChatCompletionRequest.withEndpointSamplingPolicy(apiUrl: String): ChatCompletionRequest {
    if (openAIModelOmitsSampling(model)) return copy(temperature = null, topP = null)
    if (OpenRouterCatalogLimits.officialEndpoint(apiUrl) || apiUrl.trim().trimEnd('/') in OpenRouterIdentity.endpoints) {
        // On Mistral 5 Flash reasoning effort controls nucleus sampling even in Auto.
        if (model.substringBefore(':') == "mistralai/mistral-5-flash") return copy(topP = null)
        if (model.startsWith("anthropic/") && !anthropicSupportsSampling(model)) {
            return copy(temperature = null, topP = null, topK = null)
        }
    }
    val host = runCatching { URI(apiUrl).host }.getOrNull()
    if (!host.equals("integrate.api.nvidia.com", ignoreCase = true) || model != "moonshotai/kimi-k3") return this
    // https://docs.api.nvidia.com/nim/reference/moonshotai-kimi-k3-infer
    return copy(
        temperature = temperature?.coerceIn(0f, 1f),
        topP = null,
        topK = null,
        frequencyPenalty = null,
        presencePenalty = null
    )
}

/** Sampling is a model capability, independent of the user's reasoning toggle. */
internal fun openAIModelOmitsSampling(model: String): Boolean {
    val id = model.lowercase().removePrefix("openai/")
    return Regex("^(?:o[134](?:-|$)|gpt-5(?:[.-]|$))").containsMatchIn(id) && !id.contains("chat")
}

internal fun ResponsesRequest.withModelSamplingPolicy(): ResponsesRequest =
    if (openAIModelOmitsSampling(model)) copy(temperature = null, topP = null) else this

/** A direct, typed rejection can change the output field name, never raise the admitted cap or switch models. */
internal fun ChatCompletionRequest.repairCustomOutputField(errorBody: String, admittedPayload: String): ChatCompletionRequest? {
    val requested = maxTokens ?: return null
    if (maxCompletionTokens != null || errorBody.length > 16_384) return null
    val envelope = runCatching { Json.parseToJsonElement(errorBody) as? JsonObject }.getOrNull() ?: return null
    if (envelope.keys != setOf("error")) return null
    val error = envelope["error"] as? JsonObject ?: return null
    if (error.keys.any { it !in setOf("code", "type", "param", "message") } ||
        error["type"] != JsonPrimitive("invalid_request_error") ||
        error["code"] != JsonPrimitive("unsupported_parameter") ||
        error["param"] != JsonPrimitive("max_tokens")
    ) {
        return null
    }
    val message = (error["message"] as? JsonPrimitive)?.content ?: return null
    if (!message.contains("use 'max_completion_tokens' instead", ignoreCase = true)) return null
    val wire = Json.parseToJsonElement(admittedPayload) as? JsonObject ?: return null
    val cap = (wire["max_tokens"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
    if (cap !in 1..requested || "max_completion_tokens" in wire || wire["model"] != JsonPrimitive(model)) return null
    return copy(maxTokens = null, maxCompletionTokens = cap)
}

/** Only retry explicit unsupported-sampling errors; never strip tools or output budgets. */
internal fun rejectedSamplingParameter(error: String): String? {
    val message = error.lowercase()
    if ("top_p is controlled by reasoning_effort for this model" in message) return "top_p"
    if (!listOf("unsupported", "not supported", "does not support").any { it in message }) return null
    return listOf("temperature", "top_p").firstOrNull { parameter ->
        Regex("[\"']$parameter[\"']").containsMatchIn(message) || "parameter: $parameter" in message
    }
}
