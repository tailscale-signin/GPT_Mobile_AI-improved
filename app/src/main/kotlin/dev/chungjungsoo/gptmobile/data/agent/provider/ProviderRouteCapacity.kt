package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation
import dev.chungjungsoo.gptmobile.data.context.ReplayAllowance
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.free.FreeCatalogState
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider

/** One route decision shared by planning and serialization; presets are not server ceilings. */
internal object ProviderRouteCapacity {
    data class PrimaryContextDecision(
        val tokens: Int,
        val configuredTokens: Int?,
        val verifiedRouteTokens: Int?,
        val catalogTokens: Int?,
        val provenance: CapacityProvenance,
        /** The window for tool work while [tokens] is unknown. An assumption, never a reported limit. */
        val unknownToolWindow: Int = ReplayAllowance.UNKNOWN_TOOL_CONTEXT,
        val endpointFloor: Int? = null
    ) {
        /** The smaller of the sizes that the provider reported. A fallback or a saved limit is not one of them. */
        val publishedTokens: Int? get() = listOfNotNull(verifiedRouteTokens, catalogTokens).minOrNull()

        fun workingRoute(effort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort?) =
            dev.chungjungsoo.gptmobile.data.context.EngineeringWorkingWindow.Route(publishedTokens, effort, verifiedRouteTokens ?: endpointFloor)

        /** A finite task target narrows known capacity; the unknown-route fallback remains a conservative policy. */
        fun toolPlanningProvenance(resolvedContext: Int, toolPlanningContext: Int): CapacityProvenance = when {
            tokens == Int.MAX_VALUE && toolPlanningContext in 1 until Int.MAX_VALUE -> CapacityProvenance.CONSERVATIVE_POLICY
            tokens == toolPlanningContext && resolvedContext == tokens -> provenance
            resolvedContext in 1 until tokens && toolPlanningContext == resolvedContext -> CapacityProvenance.CONSERVATIVE_POLICY
            else -> CapacityProvenance.UNKNOWN
        }
    }

    fun key(profile: PlatformV2) = "${profile.compatibleType}|${profile.apiUrl}|${profile.model}|${profile.openRouterRouting.orEmpty()}"
    fun ceiling(profile: PlatformV2): Int? {
        val free = FreeAiProvider.fromApiUrl(profile.apiUrl).takeIf { profile.compatibleType == ClientType.FREE }
        return listOfNotNull(ProviderOutputLimits.ceiling(key(profile)), free?.enforcedOutputCeiling, free?.let { FreeCatalogState.model(it, profile.model)?.outputTokens }).minOrNull()
    }
    fun output(profile: PlatformV2, requested: Int?): Int = listOfNotNull(
        ProviderOutputLimits.effective(key(profile), requested),
        profile.maxTokens?.takeIf { it > 0 },
        ceiling(profile)
    ).minOrNull() ?: 2048
    fun context(profile: PlatformV2): Int? = if (profile.compatibleType == ClientType.FREE) {
        FreeAiProvider.fromApiUrl(profile.apiUrl)?.let { FreeCatalogState.model(it, profile.model)?.contextTokens }
    } else {
        dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits.forRequest(profile.compatibleType.name, profile.apiUrl, profile.model, profile.openRouterRouting.orEmpty())?.context
    }

    /**
     * GitHub work needs about 4,300 tokens before the first read, so the ordinary 4,096-token assumption can
     * never admit it. Plan for a modest window instead: a provider that has less rejects the request itself.
     * On-device models, unlisted free models and Ollama, which silently drops excess input, keep the small one.
     */
    private fun unverifiedGitHubContext(profile: PlatformV2): Int = when (profile.compatibleType) {
        ClientType.LITERT_LM, ClientType.FREE, ClientType.OLLAMA -> Int.MAX_VALUE
        else ->
            dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits.lastKnownContext(profile.compatibleType.name, profile.apiUrl, profile.model)
                ?.coerceAtMost(65_536) ?: 32_768
    }

    /**
     * An ordinary chat that needs a tool has the same problem: its instructions alone can pass 4,096 tokens.
     * A self-hosted llama.cpp server is measured before use, so an unmeasured one keeps the small window.
     */
    private fun unverifiedToolContext(profile: PlatformV2): Int =
        unverifiedGitHubContext(profile).takeIf { it != Int.MAX_VALUE && profile.compatibleType != ClientType.LLAMA } ?: ReplayAllowance.UNKNOWN_TOOL_CONTEXT

    /** The caller obtains readiness through check(profile, mode), which validates freshness and route epochs. */
    fun primaryContext(profile: PlatformV2, settings: TokenBudgetSettings, readiness: ReasoningCapabilityObservation?, githubMode: Boolean): Int =
        primaryContextDecision(profile, settings, readiness, githubMode).tokens

    /** Return the very observations consumed by this decision, without a second metadata lookup. */
    fun primaryContextDecision(profile: PlatformV2, settings: TokenBudgetSettings, readiness: ReasoningCapabilityObservation?, githubMode: Boolean, hostWindow: Int? = null): PrimaryContextDecision {
        val verified = readiness?.takeIf { profile.compatibleType == ClientType.LLAMA && it.routeVerified && it.profileUid == profile.uid && it.model == profile.model }
            ?.verifiedContextTokens?.takeIf { it > 0 }
        val hostFloor = hostWindow?.takeIf { githubMode && profile.compatibleType == ClientType.OPENROUTER && it in 1 until Int.MAX_VALUE }
        val catalog = listOfNotNull(context(profile), hostFloor).minOrNull()
        val route = listOfNotNull(catalog, verified).minOrNull()
        val configured = minOf(settings.contextTokens, settings.profileContextCeilings[profile.uid] ?: Int.MAX_VALUE)
        val fallback = if (githubMode) unverifiedGitHubContext(profile) else Int.MAX_VALUE
        val tokens = minOf(configured, route ?: fallback)
        return PrimaryContextDecision(
            tokens = tokens,
            configuredTokens = configured.takeIf { it in 1 until Int.MAX_VALUE },
            verifiedRouteTokens = verified,
            catalogTokens = catalog,
            provenance = when {
                tokens == verified -> CapacityProvenance.VERIFIED_ROUTE
                tokens != Int.MAX_VALUE && (tokens == configured || tokens == catalog) -> CapacityProvenance.DECLARED
                route == null && tokens == fallback && tokens != Int.MAX_VALUE -> CapacityProvenance.CONSERVATIVE_POLICY
                else -> CapacityProvenance.UNKNOWN
            },
            unknownToolWindow = unverifiedToolContext(profile),
            endpointFloor = hostFloor
        )
    }
}
