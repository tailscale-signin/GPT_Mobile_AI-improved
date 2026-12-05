package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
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

internal fun researchProgressPresentation(execution: ResearchExecutionRecord): TaskProgressPresentation {
    val attempt = execution.attempt
    val goal = execution.accepted.targetSources.takeIf { it > 0 }
    return TaskProgressPresentation(
        headline = researchAttemptTitle(attempt.state),
        detail = if (goal == null) "${attempt.readableSources} readable sources retained" else "${attempt.readableSources} of $goal readable sources retained",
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
    }.takeLast(30)
}
