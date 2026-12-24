package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoning

/** Permission does not select intensity. Optional intensity needs the exact routed capability. */
internal object OpenRouterTurnReasoning {
    fun request(
        profileReasoning: Boolean,
        constraints: RequestConstraints,
        advertised: OpenRouterCatalogLimits.Limits?,
        hasFallbackCandidates: Boolean,
        mechanical: Boolean = false,
        visibleOutput: Boolean = false,
        visibleOutputEffort: String? = null
    ): OpenRouterReasoning? {
        if (!constraints.reasoningEnabled(profileReasoning)) return OpenRouterReasoning(enabled = false)
        if (visibleOutput) return visibleOutputEffort?.let { OpenRouterReasoning(effort = it) }
        val advisory = constraints.gitHubEffort == null &&
            !constraints.maximizeReasoning &&
            !mechanical &&
            (constraints.intelligenceEffort != null || !profileReasoning || constraints.reasoningModeOverride == ReasoningMode.ON)
        if (advisory) {
            if (hasFallbackCandidates || advertised?.reasoningControlAdvertised != true) return null
            val selected = if (constraints.preferredIntelligenceEffort() != null) {
                GitHubReasoningPolicy.adaptiveRouterEffort(constraints, advertised, false)
            } else {
                // Balanced retains a moderate request only when that exact value is advertised.
                "medium".takeIf { it in advertised.reasoningEfforts }
            }
            if (selected != null) return OpenRouterReasoning(effort = selected)
            // A quick check has a small output allowance. On a route with only an on/off control,
            // hidden thinking can use all of it before the verdict, so turn it off where permitted.
            // An Ultra helper writes one short note while the user waits, so the same applies.
            val quickHelper = constraints.ultraHelper ||
                constraints.requestRole == "intelligence-review" &&
                constraints.intelligenceEffort in setOf(
                    dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.FAST,
                    dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED
                )
            if (quickHelper &&
                constraints.reasoningModeOverride != ReasoningMode.ON &&
                advertised.reasoningObjectAdvertised &&
                advertised.reasoningEfforts.isEmpty() &&
                advertised.reasoningMandatory != true
            ) {
                return OpenRouterReasoning(enabled = false)
            }
            // Boolean-only routes can enable reasoning, but cannot promise a specific intensity.
            return if (advertised.reasoningObjectAdvertised &&
                advertised.reasoningEfforts.isEmpty() &&
                (
                    constraints.reasoningModeOverride == ReasoningMode.ON ||
                        constraints.intelligenceEffort in setOf(
                            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED,
                            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP,
                            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO,
                            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA
                        ) &&
                        constraints.requestRole != "intelligence-plan" &&
                        (
                            constraints.requestRole != "intelligence-review" ||
                                constraints.intelligenceEffort in setOf(
                                    dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP,
                                    dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO,
                                    dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA
                                )
                            )
                    )
            ) {
                OpenRouterReasoning(enabled = true)
            } else {
                null
            }
        }
        // Existing engineering controls retain their own authority and admission policy.
        return OpenRouterReasoning(
            effort = when {
                mechanical -> "low"
                constraints.gitHubEffort != null && advertised?.reasoningControlAdvertised == true -> constraints.gitHubEffort.wire
                constraints.maximizeReasoning -> "high"
                else -> "medium"
            }
        )
    }
}
