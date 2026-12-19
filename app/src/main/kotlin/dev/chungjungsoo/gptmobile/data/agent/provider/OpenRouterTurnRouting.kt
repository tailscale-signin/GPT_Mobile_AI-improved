package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity

/** Resolve after merging connection and profile restrictions. OpenRouter orders
 * eligible hosts and handles failover within a single submitted request. */
internal data class OpenRouterTurnRouting(
    val provider: OpenRouterProviderRouting,
    val fallbackModels: List<String>,
    val sessionId: String?
) {
    companion object {
        fun resolve(
            policy: OpenRouterProviderRouting,
            model: String,
            apiUrl: String?,
            constraints: RequestConstraints,
            configuredModels: List<String>,
            sessionId: String?
        ): OpenRouterTurnRouting {
            val globalCatalog = OpenRouterCatalogLimits.officialEndpoint(apiUrl)
            // The regional API supports sorting within its own region. Never substitute a global endpoint or catalog.
            val direct = globalCatalog || apiUrl.orEmpty().trim().trimEnd('/') in OpenRouterIdentity.endpoints
            val role = constraints.requestRole ?: "primary"
            val requestedSort = when {
                constraints.voiceLatencyRouting -> "latency"
                constraints.intelligenceEffort == IntelligenceEffort.INSTANT -> "latency"
                constraints.intelligenceEffort == IntelligenceEffort.PRO -> "price"
                else -> null
            }
            val selectedModelOnly = constraints.lockSelectedRoute || requestedSort != null
            val models = configuredModels.takeIf {
                globalCatalog &&
                    !selectedModelOnly &&
                    policy.allowFallbacks != false &&
                    !constraints.sourceTranslation &&
                    !constraints.requireGatewayConversation &&
                    constraints.gatewayExclusiveLevel == null &&
                    constraints.combined == null &&
                    role in setOf("primary", "github-output-continuation")
            }.orEmpty()
            val fixedModel = model.isNotBlank() &&
                !model.startsWith("~") &&
                model !in setOf("openrouter/auto", "openrouter/free")
            val automatic = direct &&
                fixedModel &&
                requestedSort != null &&
                !constraints.lockSelectedRoute &&
                (!constraints.sourceTranslation || constraints.voiceLatencyRouting) &&
                policy.sort == null &&
                policy.order.isNullOrEmpty() &&
                !model.endsWith(":nitro") &&
                !model.endsWith(":floor")
            val provider = when {
                constraints.lockSelectedRoute -> policy.copy(allowFallbacks = false)
                automatic -> policy.copy(sort = requestedSort, allowFallbacks = policy.allowFallbacks ?: true)
                else -> policy
            }
            val strictSchema = constraints.finalResponseSchemaJson != null && role in setOf("benchmark", "benchmark-readiness")
            return OpenRouterTurnRouting(
                if (strictSchema) provider.copy(requireParameters = true) else provider,
                models,
                // A cheap endpoint from a prior turn must not pin an Instant request, or vice versa.
                sessionId.takeUnless { automatic }
            )
        }
    }
}
