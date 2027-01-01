package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy

/** Adaptive guidance for a fresh research run. Explicit limits and grants remain authoritative. */
internal data class ResearchIntelligenceGuidance(
    val suggestedSources: IntRange,
    val readers: Int,
    val gapPasses: Int,
    val firstOutputTargetSeconds: Int
) {
    companion object {
        fun forEffort(effort: IntelligenceEffort): ResearchIntelligenceGuidance = when (effort) {
            IntelligenceEffort.INSTANT -> ResearchIntelligenceGuidance(1..2, 1, 0, 3)
            IntelligenceEffort.FAST -> ResearchIntelligenceGuidance(2..4, 2, 1, 6)
            IntelligenceEffort.MEDIUM -> ResearchIntelligenceGuidance(4..8, 4, 2, 10)
            IntelligenceEffort.BALANCED -> ResearchIntelligenceGuidance(6..12, 4, 2, 10)
            IntelligenceEffort.DEEP -> ResearchIntelligenceGuidance(10..20, 6, 4, 15)
            IntelligenceEffort.PRO -> ResearchIntelligenceGuidance(20..40, 6, 4, 20)
            IntelligenceEffort.ULTRA -> ResearchIntelligenceGuidance(40..100, 8, 8, 20)
        }
    }
}

/** Optional assistance only. Source goals, required analysis and hard limits belong to the accepted plan. */
internal data class ResearchEffortAllocation(
    val readerConcurrency: Int,
    val gapAnalysisCalls: Int?
) {
    /** Strategy affects optional gap planning only. Mandatory checks and hard limits stay unchanged. */
    fun withStrategy(strategy: RetrievalStrategy?) = copy(
        gapAnalysisCalls = when (strategy) {
            RetrievalStrategy.FAST -> 0
            RetrievalStrategy.DEEP -> maxOf(gapAnalysisCalls ?: 0, 8)
            RetrievalStrategy.ADAPTIVE, null -> gapAnalysisCalls
        }
    )

    companion object {
        fun useDeterministicPlan(effort: IntelligenceEffort?, hasPendingStage: Boolean): Boolean =
            effort == IntelligenceEffort.INSTANT && !hasPendingStage

        fun forEffort(effort: IntelligenceEffort?, configuredConcurrency: Int): ResearchEffortAllocation {
            require(configuredConcurrency in 1..6)
            val guidance = effort?.let(ResearchIntelligenceGuidance::forEffort)
            val gapCalls = guidance?.gapPasses
            // Accepted acquisition ceilings remain authoritative.
            val readers = guidance?.let { minOf(configuredConcurrency, it.readers) } ?: configuredConcurrency
            return ResearchEffortAllocation(readers, gapCalls)
        }
    }
}
