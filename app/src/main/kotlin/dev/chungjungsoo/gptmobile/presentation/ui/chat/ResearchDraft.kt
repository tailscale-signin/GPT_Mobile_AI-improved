package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchNextAction
import dev.chungjungsoo.gptmobile.presentation.ui.setting.RetrievalProfileItem
import dev.chungjungsoo.gptmobile.presentation.ui.setting.retrievalProfileChoices
import dev.chungjungsoo.gptmobile.presentation.ui.setting.retrievalProfileIssue
import kotlin.math.roundToInt

/** Legacy slider values snap to the nearest stop only when editing a new task. */
internal fun researchPresetForDepth(depth: Int): IntelligenceEffort =
    when ((depth.coerceIn(1, 100) / 25f).roundToInt()) {
        0 -> IntelligenceEffort.INSTANT
        1 -> IntelligenceEffort.FAST
        2 -> IntelligenceEffort.BALANCED
        3 -> IntelligenceEffort.DEEP
        else -> IntelligenceEffort.PRO
    }

internal fun MultiSearchResearchSelection.forResearchEditor(fallback: IntelligenceEffort? = null) =
    withEffortPreset(effortPreset ?: fallback ?: researchPresetForDepth(depth)).copy(researchToggle = researchToggle)

internal fun researchProfileChoices(profiles: List<PlatformV2>) =
    retrievalProfileChoices(profiles.map { RetrievalProfileItem(it.uid, it.name, it.model, it.enabled) }, allowNone = false)

/** Optional fallbacks must not force a Gateway connection before the first request. */
internal fun ResearchIntelligenceSettings.researchGatewayRoute(): RetrievalProfileSelection? =
    listOfNotNull(defaultProfile, writerProfile).firstOrNull { it.mode == RetrievalProfileMode.GATEWAY }

/** The button and keyboard shortcut must enforce the same profile eligibility. */
internal fun ResearchIntelligenceSettings.researchRouteIssue(profiles: List<PlatformV2>): String? {
    if (!supported) return "Update the app to use these research settings."
    val choices = researchProfileChoices(profiles)
    fun issue(route: RetrievalProfileSelection?): String? {
        if (route?.mode == RetrievalProfileMode.DEVICE_LOCAL) {
            val available = profiles.any { it.enabled && it.compatibleType == ClientType.LITERT_LM && it.uid.isNotBlank() && it.model.isNotBlank() }
            return if (available) null else "Choose an enabled on-device model or another profile."
        }
        if (route?.mode != RetrievalProfileMode.SAVED_PROFILE) return null
        retrievalProfileIssue(route, choices)?.let { return it }
        return if (profiles.singleOrNull { it.uid == route.profileUid }?.model.isNullOrBlank()) {
            "Choose a model for the saved profile."
        } else {
            null
        }
    }
    return issue(defaultProfile)?.let { "Processing · $it" } ?: issue(writerProfile)?.let { "Who answers · $it" }
}

/** A stopped scheduler cannot be reopened. Preserve delivery-only and reconciliation actions. */
internal fun ResearchExecutionRecord.requiresFreshDraft(now: Long): Boolean {
    if (!attempt.state.terminal ||
        attempt.state == ResearchAttemptState.COMPLETED ||
        attempt.nextAction == ResearchNextAction.RECONCILE_REQUESTS
    ) {
        return false
    }
    val policy = accepted.researchIntelligencePolicyJson?.let { runCatching { ResearchIntelligencePolicy.decode(it) }.getOrNull() }
    return policy?.enabled == true &&
        (
            attempt.state == ResearchAttemptState.CANCELLED ||
                attempt.nextAction != ResearchNextAction.RETRY_DELIVERY &&
                now >= policy.deadlineAtMillis
            )
}
