package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchOperationalReceipt

internal fun researchAttemptTitle(state: ResearchAttemptState): String = when (state) {
    ResearchAttemptState.ACCEPTED -> "Research accepted"
    ResearchAttemptState.BLOCKED_CONFIGURATION -> "Research needs attention"
    ResearchAttemptState.WAITING_RESOURCE -> "Research waiting for resources"
    ResearchAttemptState.WAITING_PROVIDER_LIMIT -> "Research waiting for the provider limit to reset"
    ResearchAttemptState.SEARCHING -> "Research searching for sources"
    ResearchAttemptState.FETCHING -> "Research reading sources"
    ResearchAttemptState.ANALYZING -> "Research analyzing evidence"
    ResearchAttemptState.SYNTHESIZING -> "Research writing the report"
    ResearchAttemptState.VALIDATING -> "Research checking the report"
    ResearchAttemptState.COMPLETED -> "Research complete"
    ResearchAttemptState.PARTIAL -> "Partial research report delivered"
    ResearchAttemptState.FAILED_NO_EVIDENCE -> "Research could not collect readable evidence"
    ResearchAttemptState.FAILED_DELIVERY -> "Evidence retained · writing needs attention"
    ResearchAttemptState.CANCELLED -> "Research stopped"
    ResearchAttemptState.INTERRUPTED -> "Research interrupted"
}

/** Adaptive targets guide collection; they are not mandatory completion quotas. */
internal fun researchSourceProgressDetail(readable: Int, target: Int, effort: IntelligenceEffort?): String = when {
    target <= 0 -> "$readable readable sources retained"
    effort != null -> "$readable readable sources retained · adaptive target: $target"
    else -> "$readable of $target readable sources retained"
}

internal fun researchProgressPresentation(execution: ResearchExecutionRecord): TaskProgressPresentation {
    val attempt = execution.attempt
    val accepted = execution.accepted
    val policy = accepted.researchIntelligencePolicyJson?.let { raw ->
        runCatching { ResearchIntelligencePolicy.decode(raw) }.getOrNull()
    }
    val adaptiveEffort = policy?.takeIf { it.enabled }?.automaticEffortFor(accepted.taskText)
    return TaskProgressPresentation(
        headline = researchAttemptTitle(attempt.state),
        detail = researchSourceProgressDetail(attempt.readableSources, accepted.targetSources, adaptiveEffort),
        working = attempt.state in setOf(ResearchAttemptState.SEARCHING, ResearchAttemptState.FETCHING, ResearchAttemptState.ANALYZING, ResearchAttemptState.SYNTHESIZING, ResearchAttemptState.VALIDATING),
        needsAttention = attempt.state in setOf(ResearchAttemptState.BLOCKED_CONFIGURATION, ResearchAttemptState.PARTIAL, ResearchAttemptState.FAILED_NO_EVIDENCE, ResearchAttemptState.FAILED_DELIVERY, ResearchAttemptState.INTERRUPTED),
        showCollapsed = true
    )
}

/** Only retained receipts from this attempt can describe its stage history. */
internal fun researchActivityHistory(execution: ResearchExecutionRecord): List<ResearchOperationalReceipt> {
    val current = execution.receipts.filter {
        it.attemptId == execution.attempt.attemptId && it.generation == execution.attempt.generation
    }.sortedBy { it.sequence }.distinctBy { it.sequence }
    return current.filterIndexed { index, receipt ->
        index == 0 || current[index - 1].state != receipt.state || current[index - 1].dispatched != receipt.dispatched
    }
}
