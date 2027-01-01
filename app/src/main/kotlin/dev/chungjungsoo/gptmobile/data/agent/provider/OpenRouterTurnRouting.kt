package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Resolve after merging connection and profile restrictions. OpenRouter orders
 * eligible hosts and handles failover within a single submitted request. */
internal data class OpenRouterTurnRouting(
    val provider: OpenRouterProviderRouting,
    val fallbackModels: List<String>,
    val sessionId: String?
) {
    /** Recheck freshness at serialization. Sorting hosts never changes the accepted model. */
    fun reasoningLimits(apiUrl: String?, model: String, profile: String?): OpenRouterCatalogLimits.Limits? {
        if (fallbackModels.isNotEmpty()) return null
        return OpenRouterCatalogLimits.observation(
            "OPENROUTER",
            apiUrl,
            model,
            profile,
            reasoningProvider = Json.encodeToJsonElement(OpenRouterProviderRouting.serializer(), provider).jsonObject
        ).limits
    }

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
                constraints.intelligenceEffort?.isProOrUltra == true -> "price"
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
            // Pinning a race prevents model substitution and retries. It must still
            // let the first dispatch prefer the fastest (or cheapest) eligible host.
            val rankPinnedWorker = constraints.lockSelectedRoute &&
                constraints.rankedWorkerRole == role &&
                constraints.gitHubIntelligenceLevel == null &&
                constraints.combined == null &&
                !constraints.sourceTranslation &&
                !constraints.voiceLatencyRouting &&
                !constraints.requireGatewayConversation &&
                constraints.gatewayExclusiveLevel == null &&
                constraints.restoredGatewayJob == null
            val automatic = direct &&
                fixedModel &&
                requestedSort != null &&
                (!constraints.lockSelectedRoute || rankPinnedWorker) &&
                (!constraints.sourceTranslation || constraints.voiceLatencyRouting) &&
                policy.sort == null &&
                policy.order.isNullOrEmpty() &&
                !model.endsWith(":nitro") &&
                !model.endsWith(":floor")
            // Sorting hosts is a preference. Requiring every optional sampler as well
            // can leave no eligible host for a simple answer. Never relax an explicit
            // setting, a tool or schema contract, or a privacy restriction.
            val plainAnswer = !constraints.allowTools &&
                !constraints.voiceLatencyRouting &&
                constraints.finalResponseSchemaJson == null &&
                constraints.combined == null &&
                role in setOf("primary", "provider_output_limit_continuation")
            val hostFallback = constraints.allowSameModelHostFallback &&
                constraints.gitHubIntelligenceLevel != null &&
                (apiUrl.isNullOrBlank() || apiUrl.trim().trimEnd('/') in OpenRouterIdentity.endpoints) &&
                fixedModel &&
                policy.allowFallbacks != false &&
                constraints.combined == null &&
                !constraints.sourceTranslation &&
                !constraints.requireGatewayConversation &&
                constraints.gatewayExclusiveLevel == null &&
                constraints.restoredGatewayJob == null &&
                role in setOf("primary", "github-task-resume", "github-execution-continuation", "github-output-continuation")
            val provider = when {
                constraints.lockSelectedRoute && hostFallback -> policy.copy(
                    allowFallbacks = true,
                    requireParameters = policy.requireParameters ?: true.takeUnless { plainAnswer }
                )
                constraints.lockSelectedRoute -> policy.copy(
                    allowFallbacks = false,
                    sort = if (automatic) requestedSort else policy.sort
                )
                automatic -> policy.copy(
                    sort = requestedSort,
                    allowFallbacks = policy.allowFallbacks ?: true,
                    requireParameters = policy.requireParameters ?: true.takeUnless { plainAnswer }
                )
                else -> policy
            }
            val strictSchema = constraints.finalResponseSchemaJson != null && role in setOf("benchmark", "benchmark-readiness", "intelligence-plan", "intelligence-review", "intelligence-repair")
            val eligible = direct &&
                fixedModel &&
                (!constraints.lockSelectedRoute || rankPinnedWorker) &&
                !constraints.voiceLatencyRouting &&
                !constraints.sourceTranslation &&
                !constraints.requireGatewayConversation &&
                constraints.gatewayExclusiveLevel == null &&
                constraints.restoredGatewayJob == null &&
                constraints.gitHubIntelligenceLevel == null &&
                constraints.combined == null &&
                (role == "primary" || rankPinnedWorker) &&
                policy.order.isNullOrEmpty() &&
                policy.only.isNullOrEmpty() &&
                policy.sort == null &&
                policy.preferredMaxLatency == null &&
                policy.preferredMinThroughput == null &&
                !model.endsWith(":nitro") &&
                !model.endsWith(":floor")
            val ranked = if (eligible) performancePreference(provider, constraints.intelligenceEffort) else provider
            val effectiveProvider = if (strictSchema) ranked.copy(requireParameters = true) else ranked
            return OpenRouterTurnRouting(
                effectiveProvider,
                models,
                // Omitting session_id lets OpenRouter identify the old conversation
                // from its opening messages. Bind allowed affinity to this objective.
                if (automatic) objectiveSession(sessionId, model, apiUrl, constraints, role, effectiveProvider) else sessionId
            )
        }

        // Soft host preferences only. Price caps, data controls, model admission
        // and retries remain governed by the merged connection and turn policy.
        private fun performancePreference(provider: OpenRouterProviderRouting, level: IntelligenceEffort?): OpenRouterProviderRouting {
            val (seconds, throughput) = when (level) {
                IntelligenceEffort.INSTANT -> 1 to 0
                IntelligenceEffort.FAST -> 2 to 0
                IntelligenceEffort.MEDIUM -> 4 to 15
                IntelligenceEffort.BALANCED -> 4 to 20
                IntelligenceEffort.DEEP -> 5 to 25
                IntelligenceEffort.PRO -> 3 to 30
                IntelligenceEffort.ULTRA -> 3 to 40
                null -> return provider
            }
            return provider.copy(
                preferredMaxLatency = buildJsonObject { put("p90", seconds) },
                preferredMinThroughput = if (throughput > 0) buildJsonObject { put("p50", throughput) } else null
            )
        }

        private fun objectiveSession(sessionId: String?, model: String, apiUrl: String?, constraints: RequestConstraints, role: String, provider: OpenRouterProviderRouting): String? {
            if (sessionId.isNullOrBlank()) return null
            val binding = buildJsonObject {
                put("version", 1)
                put("session", sessionId)
                put("model", model)
                put("endpoint", apiUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: "https://openrouter.ai/api/v1")
                put("effort", constraints.intelligenceEffort?.name)
                put("voiceLatency", constraints.voiceLatencyRouting)
                put("role", role)
                put("sourceTranslation", constraints.sourceTranslation)
                put("tools", constraints.allowTools)
                put("schema", constraints.finalResponseSchemaJson != null)
                put("reasoningMode", constraints.reasoningModeOverride?.name)
                put("profileReasoningMode", constraints.profileReasoningPreference?.mode?.name)
                put("reasoningAllowed", constraints.allowReasoning)
                put("maximizeReasoning", constraints.maximizeReasoning)
                put("engineeringEffort", constraints.gitHubEffort?.name)
                put("outputLimit", constraints.maxOutputTokens)
                put("contextLimit", constraints.contextCeiling)
                put("provider", Json.encodeToJsonElement(OpenRouterProviderRouting.serializer(), provider))
            }
            return "gptmobile-objective-v1-" + MessageDigest.getInstance("SHA-256").digest(binding.toString().toByteArray(Charsets.UTF_8)).toHexString()
        }
    }
}
