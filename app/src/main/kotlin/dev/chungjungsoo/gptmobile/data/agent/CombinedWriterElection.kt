package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2

/** Selection never expands the accepted roster or changes a saved primary preference. */
internal object CombinedWriterElection {
    fun order(
        profiles: List<PlatformV2>,
        requested: CombinedRequestedPolicy,
        preferredUid: String?,
        unavailableUids: Set<String> = emptySet(),
        inputTokens: Int = 0,
        spendBudget: dev.chungjungsoo.gptmobile.data.accounting.SpendBudgetSettings? = null
    ): List<PlatformV2> {
        val accepted = profiles.filter {
            it.enabled && it.uid in requested.participantUids && it.uid !in unavailableUids
        }.distinctBy { it.uid }.map { profile ->
            profile.copy(
                model = requested.requestedModels[profile.uid] ?: profile.model,
                temperature = requested.temperatureFor(profile.uid, profile.temperature)
            )
        }
        val ranked = CombinedWriterPolicy.rank(accepted, requested.userPrompt, preferredUid, inputTokens, requested.appendContinuations)
        // Preserve an eligible explicit primary in single-pass mode; performance
        // observations break ties only after that route becomes unavailable.
        val ordered = if (requested.singlePass) ranked.sortedBy { it.uid != preferredUid } else ranked
        return spendBudget?.let { CombinedWriterEconomy.order(ordered, requested.copy(preferredOwnerUid = preferredUid), it, inputTokens) } ?: ordered
    }

    fun preflight(
        profiles: List<PlatformV2>,
        requested: CombinedRequestedPolicy,
        limits: TokenBudgetSettings,
        unavailableUids: Set<String> = emptySet(),
        spendBudget: dev.chungjungsoo.gptmobile.data.accounting.SpendBudgetSettings? = null
    ): PlatformV2? = order(profiles, requested, requested.preferredOwnerUid ?: requested.participantUids.firstOrNull(), unavailableUids, inputTokens = dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(requested.userPrompt), spendBudget = spendBudget)
        .firstOrNull { profile -> isReady(profile, requested, limits) }

    /** Pure readiness checks only; authority checks and cancellation must remain outside this filter. */
    fun isReady(profile: PlatformV2, requested: CombinedRequestedPolicy, limits: TokenBudgetSettings): Boolean =
        try {
            CombinedWriterPreflight.validate(profile, requested, limits)
            true
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
}
