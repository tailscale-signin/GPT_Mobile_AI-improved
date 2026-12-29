package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.agent.ToolDefinitionsRejectedException
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
import dev.chungjungsoo.gptmobile.data.nvidia.NvidiaEndpoints

data class ProviderRequestConfig(
    val apiUrl: String,
    val token: String?,
    val anthropicBetaFeatures: Set<String> = emptySet(),
    val extraHeaders: Map<String, String> = emptyMap(),
    val freeProvider: FreeAiProvider? = null,
    val queueScope: String? = null,
    val queuePersistent: Boolean = false,
    val gatewayConversationKey: String? = null,
    val gatewayConversationId: String? = null,
    /** Suspends until the exact command identity is durable locally; failures prevent dispatch. */
    val onGatewayCommandPrepared: (suspend (String) -> Unit)? = null,
    /** Exact local proof when command reservation ends before any HTTP dispatch is possible. */
    val onGatewayCommandNotDispatched: (suspend (String) -> Unit)? = null,
    /** Monotonic command fence, committed immediately before HTTP becomes possible. */
    val onGatewayCommandDispatching: (suspend (String) -> Unit)? = null,
    /** Set only by verified capability negotiation, never from the profile label. */
    val gatewayConversationSync: Boolean = false,
    /** Set only after the selected Gateway advertises durable queued model preparation. */
    val gatewayQueuedModelLifecycle: Boolean = false,
    /** Explicit Gateway queue turns require a durable command before inference. */
    val requireGatewayConversation: Boolean = false,
    /** Non-null requires the negotiated Gateway exclusive contract. */
    val gatewayExclusiveLevel: String? = null,
    val openRouterReceipt: dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterReceiptContext? = null,
    val profileUid: String? = null,
    val profileRevision: String? = null,
    val configuredProfileReasoning: Boolean? = null,
    val providerType: String? = null,
    val requestRole: String = "primary",
    val lockedModel: String? = null,
    val lockedApiUrl: String? = null,
    val contextCeiling: Int? = null,
    val plannedContextCapacity: dev.chungjungsoo.gptmobile.data.context.PlannedContextCapacity? = null,
    val nextToolResultReserveTokens: Int = 0,
    val allowToolRequests: Boolean = true,
    val permissionRevision: String = "legacy-unverified",
    val requireKnownCapacity: Boolean = false,
    val reasoningMode: dev.chungjungsoo.gptmobile.data.context.ReasoningMode = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO,
    val allowReasoning: Boolean = true,
    val maximizeReasoning: Boolean = false,
    val intentionalAssistantPrefill: Boolean = false,
    val captureGenerationReceipt: Boolean = false,
    val continuationPrefixDigest: String? = null,
    internal val onSerializedOutputTokens: ((Int) -> Unit)? = null,
    internal val freeModelSnapshot: dev.chungjungsoo.gptmobile.data.free.FreeModelOption? = null,
    internal val freeDiagnostics: dev.chungjungsoo.gptmobile.data.free.FreeRequestDiagnostics? = null,
    /** Captured display label only; identity and authorization never depend on this value. */
    val profileName: String? = null,
    /** Actual request model, including when the selected route is not locked. */
    val selectedModel: String? = null,
    /** A provider allowlist containing one route, resolved from the outgoing request. */
    internal val openRouterPinnedProvider: String? = null,
    /** Explicit engineering selection only. Ordinary inference never acquires paired owner authority. */
    internal val gatewayOwnerControl: Boolean = false,
    /** Explicit saved-task GET selection. Mutations retain their original connection. */
    internal val gatewayReadRoute: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteSelection? = null,
    /** Accepted turn preference, independent of actual serialized controls. */
    val requestedIntelligenceEffort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    val reasoningPreferenceSource: String? = null,
    /** Adapter-owned optional Gemini budget; re-bounded against the actual serialized output allowance. */
    internal val geminiAdaptiveBudget: Int? = null,
    /** Soft Instant preference; never a new strict Off admission or a capability probe. */
    internal val preferCachedInstantReasoning: Boolean = false,
    /** Adapter context for explaining an omitted control; never a provider capability grant. */
    internal val reasoningCapabilityRouting: String? = null,
    internal val reasoningFallbackCandidatesPresent: Boolean = false,
    internal val reasoningControlIntentionallyOmitted: Boolean = false,
    internal val llamaReasoningOptions: dev.chungjungsoo.gptmobile.data.context.LlamaReasoningOptions? = null,
    internal val llamaReasoningHistory: dev.chungjungsoo.gptmobile.data.agent.provider.LlamaReasoningHistory? = null,
    /** Ephemeral binding after a masked local request has ruled out a Gateway. Never serialized. */
    internal val maskedDirectRoute: String? = null,
    /** True only for a negotiated, authenticated per-attempt telemetry contract. */
    internal val gatewayExecutionTelemetry: Boolean = false,
    internal val gatewayWebFilters: kotlinx.serialization.json.JsonObject? = null,
    internal val gatewayMarketplace: kotlinx.serialization.json.JsonObject? = null,
    internal val gatewayMarketplaceCallLimit: Int? = null,
    /** Nonzero only after the original Gateway negotiated the isolated photo contract. */
    internal val gatewayPhotoCount: Int = 0,
    /** In-memory counts per original user turn, excluding subsequent tool images. */
    internal val expectedUserImages: List<Int> = emptyList()
) {
    /**
     * Resolves an API endpoint path against the base apiUrl, normalizing any
     * leading/trailing slashes or whitespace so that custom endpoints (e.g. self-hosted
     * llama.cpp, Ollama, or custom OpenAI-compatible proxies) do not produce invalid
     * double slashes or malformed URLs.
     */
    fun buildEndpoint(subPath: String): String {
        check(freeProvider?.isRetired != true && FreeAiProvider.fromApiUrl(apiUrl)?.isRetired != true) { "PROVIDER_RETIRED: This provider has been removed. Saved conversations remain available." }
        if (freeProvider != null && subPath.trim('/') == "chat/completions") return freeProvider.chatCompletionsUrl
        val sanitizedBase = if (providerType == "NVIDIA") NvidiaEndpoints.normalize(apiUrl) else apiUrl.trim().trimEnd('/')
        val sanitizedSubPath = subPath.trim().trimStart('/')
        return if (sanitizedSubPath.isEmpty()) sanitizedBase else "$sanitizedBase/$sanitizedSubPath"
    }
}

internal fun throwIfToolDefinitionsRejected(
    statusCode: Int,
    hasTools: Boolean,
    errorBody: String
) {
    val normalizedError = errorBody.lowercase()
    val explicitlyUnsupported = listOf(
        "does not support tools",
        "doesn't support tools",
        "tools are not supported",
        "tools not supported",
        "tool use is not supported",
        "tool calling is not supported",
        "unsupported parameter: 'tools'",
        "unsupported parameter: \"tools\"",
        "'tools' is not supported",
        "\"tools\" is not supported",
        "unknown field: tools",
        "unrecognized field \"tools\"",
        "unknown name \"function_declarations\"",
        "function calling is not supported"
    ).any(normalizedError::contains)
    val noOpenRouterToolEndpoints = statusCode == 404 &&
        normalizedError.contains("no endpoints found that support tool use")
    if (hasTools && ((statusCode in setOf(400, 404, 422) && explicitlyUnsupported) || noOpenRouterToolEndpoints)) {
        throw ToolDefinitionsRejectedException("HTTP $statusCode rejected tool definitions")
    }
}

/** #4203: an address that the person entered can answer 404 for a wrong model name and for a wrong address. */
internal fun ProviderRequestConfig.customNotFound(status: Int, body: String, model: String, detail: String): String =
    if (providerType == "CUSTOM") ProviderRejectionDiagnostics.customNotFoundMessage(status, body, model, detail) ?: detail else detail

/** Keep authentication failures attributable to the AI connection, including after tool rounds. */
internal fun ProviderRequestConfig.readableProviderError(message: String, code: String?): String {
    if (code == "410" && providerType == "NVIDIA") {
        return "NVIDIA retired this model or endpoint (HTTP 410). Refresh the model list in the AI profile and select an available model before retrying."
    }
    if (code == "400" && providerType == "CUSTOM" && message.trim() in setOf("", "HTTP 400", "Bad Request")) {
        return "The custom endpoint rejected the chat request (HTTP 400) without naming a field. Check the selected model, chat completions URL, supported tools and output options in the AI profile."
    }
    if (code == "404" && !message.startsWith("POLICY_RESTRICTED:") && (message.contains("training violation", true) || message.contains("data policy", true) || message.contains("privacy settings", true))) {
        return "POLICY_RESTRICTED: OpenRouter has no endpoint for this model under your current data policy. Choose a model/provider endpoint compatible with your privacy settings. $message"
    }
    if (code != "401" && code != "403") return message
    if (freeProvider?.acceptsUserToken == true) {
        return if (token.isNullOrBlank()) "${freeProvider.displayName}: anonymous access was declined (HTTP $code). Add your own free token from https://dash.llm7.io in this AI profile’s settings, retry later, or choose another provider." else "${freeProvider.displayName}: Check API token in this AI profile’s settings (HTTP $code). The token may be rejected or lack permission."
    }
    if (freeProvider != null) return "${freeProvider.displayName} is not accepting anonymous requests (HTTP $code). Try later or choose another Free provider."
    val host = runCatching { java.net.URI(apiUrl.trim()).host }.getOrNull()
    val provider = if (host.equals("openrouter.ai", ignoreCase = true)) "OpenRouter" else "The AI provider"
    return if (code == "401") {
        "$provider could not authenticate the request (HTTP 401). Check the API key on the platform connection used by this AI profile in Settings → Platforms. " +
            "If this key worked recently, retry later or check the provider's service status."
    } else {
        "$provider denied access (HTTP 403). Check the API key permissions and account restrictions for this AI profile's platform connection."
    }
}
