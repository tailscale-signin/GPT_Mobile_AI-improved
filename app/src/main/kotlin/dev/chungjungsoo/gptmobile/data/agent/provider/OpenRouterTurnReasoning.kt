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
        visibleOutputEffort: String? = null,
        outputAllowance: Int? = constraints.maxOutputTokens
    ): OpenRouterReasoning? {
        if (!constraints.reasoningEnabled(profileReasoning)) return OpenRouterReasoning(enabled = false)
        if (constraints.intelligenceEffort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT &&
            !hasFallbackCandidates &&
            advertised?.reasoningControlAdvertised == true &&
            advertised.reasoningMandatory != true
        ) {
            if ("none" in advertised.reasoningEfforts) return OpenRouterReasoning(effort = "none")
            if (advertised.reasoningObjectAdvertised && advertised.reasoningMandatory == false) return OpenRouterReasoning(enabled = false)
        }
        // A GitHub strategy used to bypass capability negotiation and collapse PRO
        // and Ultra to "high". Preserve the admitted task and role when choosing a
        // wire value. Recheck the merged route for late pages and output repairs.
        if (constraints.gitHubEffort != null && constraints.intelligenceEffort != null) {
            if (hasFallbackCandidates || advertised?.reasoningControlAdvertised != true || constraints.sourceTranslation) return null
            if (visibleOutput) {
                return GitHubReasoningPolicy.visibleOutputEffort(constraints, advertised)?.let { OpenRouterReasoning(effort = it) }
            }
            if (mechanical) {
                return listOf("low", "minimal").firstOrNull { it in advertised.reasoningEfforts }?.let { OpenRouterReasoning(effort = it) }
            }
            val effort = GitHubReasoningPolicy.adaptiveRouterEffort(constraints, advertised, false)
            if (effort != null) return OpenRouterReasoning(effort = effort)
            // A switch alone cannot request a particular intensity. Avoid enabling
            // unbounded thinking for a quick read or short helper on Auto.
            val binary = advertised.reasoningObjectAdvertised && advertised.reasoningEfforts.isEmpty()
            val explicit = constraints.reasoningModeOverride == ReasoningMode.ON ||
                constraints.reasoningModeOverride == null &&
                constraints.profileReasoningPreference?.mode == ReasoningMode.ON
            return if (binary && (explicit || constraints.gitHubEffort != dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort.LOW)) {
                OpenRouterReasoning(enabled = true)
            } else {
                null
            }
        }
        if (visibleOutput) return visibleOutputEffort?.let { OpenRouterReasoning(effort = it) }
        val advisory = constraints.gitHubEffort == null &&
            !constraints.maximizeReasoning &&
            !mechanical &&
            (constraints.intelligenceEffort != null || !profileReasoning || constraints.reasoningModeOverride == ReasoningMode.ON)
        if (advisory) {
            if (hasFallbackCandidates || advertised?.reasoningControlAdvertised != true) return null
            // Thinking and visible text share a ceiling. Protect short answers and
            // structured verdicts without inventing a token control on effort-only routes.
            val shortOutput = when (constraints.requestRole ?: "primary") {
                "provider_output_limit_continuation" -> true
                "intelligence-review", "intelligence-plan", "intelligence-repair" -> outputAllowance != null && outputAllowance in 1..2048
                "primary" -> outputAllowance != null && outputAllowance in 1..1024
                else -> false
            }
            if (shortOutput &&
                constraints.intelligenceEffort != null &&
                constraints.reasoningModeOverride != ReasoningMode.ON &&
                constraints.profileReasoningPreference?.mode != ReasoningMode.ON
            ) {
                if (advertised.reasoningMandatory != true && "none" in advertised.reasoningEfforts) return OpenRouterReasoning(effort = "none")
                val effort = listOf("minimal", "low").firstOrNull { it in advertised.reasoningEfforts }
                if (effort != null) return OpenRouterReasoning(effort = effort)
                return if (advertised.reasoningObjectAdvertised && advertised.reasoningMandatory == false) OpenRouterReasoning(enabled = false) else null
            }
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
                    dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.MEDIUM,
                    dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED
                )
            if (quickHelper &&
                constraints.reasoningModeOverride != ReasoningMode.ON &&
                constraints.profileReasoningPreference?.mode != ReasoningMode.ON &&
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
                        constraints.profileReasoningPreference?.mode == ReasoningMode.ON ||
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
