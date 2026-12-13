package dev.chungjungsoo.gptmobile.data.agent

/** Optional assistance only. Source goals, required analysis and hard limits belong to the accepted plan. */
internal data class ResearchEffortAllocation(
    val readerConcurrency: Int,
    val gapAnalysisCalls: Int?
) {
    companion object {
        fun forEffort(effort: IntelligenceEffort?, configuredConcurrency: Int): ResearchEffortAllocation {
            require(configuredConcurrency in 1..6)
            val gapCalls = when (effort) {
                IntelligenceEffort.INSTANT -> 0
                IntelligenceEffort.FAST -> 1
                IntelligenceEffort.BALANCED -> 2
                IntelligenceEffort.DEEP -> 4
                IntelligenceEffort.PRO -> 8
                null -> null
            }
            // One reader always remains available for required work. Extra lanes
            // are optional and cannot exceed the original acquisition settings.
            val readers = effort?.let { minOf(configuredConcurrency, 1 + it.optionalSpecialists) } ?: configuredConcurrency
            return ResearchEffortAllocation(readers, gapCalls)
        }
    }
}
