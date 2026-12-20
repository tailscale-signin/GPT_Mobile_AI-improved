package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.EvidenceAcquisitionPolicy

/** The trace and the writer must agree about the same completed preparation. */
internal data class ResearchHandoffDecision(
    val complete: Boolean,
    val partial: Boolean,
    val failed: Boolean,
    val traceText: String
) {
    companion object {
        fun from(result: LocalResearchResult): ResearchHandoffDecision {
            val outcome = result.outcome
            val usable = result.handoff.isNotBlank() && outcome in setOf(LocalResearchOutcome.SUCCESS, LocalResearchOutcome.PARTIAL_USEFUL)
            val decision = EvidenceAcquisitionPolicy.decide(usable, outcome == LocalResearchOutcome.SUCCESS)
            val skipped = outcome == LocalResearchOutcome.NO_RESEARCH_NEEDED
            val trace = result.handoff.ifBlank {
                when {
                    skipped -> "No external research was needed for this task."
                    outcome == LocalResearchOutcome.FAILED -> "Delegated preparation failed before returning evidence. Check the selected model and its connection."
                    else -> "Delegated preparation returned no usable evidence."
                }
            }
            return ResearchHandoffDecision(
                complete = decision == EvidenceAcquisitionPolicy.Decision.COMPLETE,
                partial = decision == EvidenceAcquisitionPolicy.Decision.PARTIAL,
                failed = !skipped && decision == EvidenceAcquisitionPolicy.Decision.UNAVAILABLE,
                traceText = trace
            )
        }
    }
}
