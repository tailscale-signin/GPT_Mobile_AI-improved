package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.Serializable

/** Numerators and populations travel with score exports; these axes are intentionally not additive. */
@Serializable
data class BenchmarkScorePopulation(
    val strictPassed: Int,
    val strictObservedCases: Int,
    val plannedNonWarmupCases: Int?,
    val excludedWarmups: Int,
    val excludedDuplicateCaseIds: Int,
    val engineeringStrictPassed: Int,
    val engineeringStrictObserved: Int,
    val engineeringWorkflowsCompleted: Int,
    val engineeringWorkflowsObserved: Int,
    val engineeringWorkflowUnknown: Int,
    val basicToolCategoryPlanned: Int,
    val weightsPercent: Map<String, Int>,
    val policy: String = "benchmark-score-population-v1",
    val scope: String = "original unique terminal non-warmup fixtures; assisted deliveries and warmups do not change original strict grades",
    val aggregation: String = "weighted category percentages; categories overlap and mix case and question observations, so their denominators are not independent task counts"
)

internal fun benchmarkScorePopulation(run: BenchmarkRun): BenchmarkScorePopulation {
    val groups = run.samples.filterNot { it.warmup || it.dispositionOnly }.groupBy { it.testId }
    val samples = groups.values.mapNotNull { it.singleOrNull() }
    val terminal = samples.filter { it.terminalReceived == true && it.outcome in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.FAILED) }
    val engineering = samples.filter { it.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD }
    val engineeringTerminal = terminal.filter { it.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD }
    return BenchmarkScorePopulation(
        strictPassed = terminal.count { it.outcome == BenchmarkOutcome.PASSED },
        strictObservedCases = terminal.size,
        plannedNonWarmupCases = benchmarkPlannedMeasuredTrials(run),
        excludedWarmups = run.samples.count { it.warmup },
        excludedDuplicateCaseIds = groups.count { it.value.size != 1 },
        engineeringStrictPassed = engineeringTerminal.count { it.outcome == BenchmarkOutcome.PASSED },
        engineeringStrictObserved = engineeringTerminal.size,
        engineeringWorkflowsCompleted = engineering.count { it.toolAssessment?.workflowCompleted == true },
        engineeringWorkflowsObserved = engineering.count { it.toolAssessment?.workflowCompleted != null },
        engineeringWorkflowUnknown = engineering.count { it.toolAssessment?.workflowCompleted == null },
        basicToolCategoryPlanned = UnifiedProfileBenchmarkSuite.toolCaseIds.size,
        weightsPercent = UnifiedBenchmarkCategory.entries.associate { it.name to it.weight }
    )
}

internal fun benchmarkCategoryPopulation(category: UnifiedBenchmarkCategory): String = when (category) {
    UnifiedBenchmarkCategory.REASONING -> "Individual math, logic, reading, planning, code and language questions."
    UnifiedBenchmarkCategory.INSTRUCTIONS -> "Task format cases and one output-format observation per reasoning batch."
    UnifiedBenchmarkCategory.TOOLS -> "${UnifiedProfileBenchmarkSuite.toolCaseIds.size} basic tool cases. Engineering workflows have their own category observations."
    UnifiedBenchmarkCategory.RESEARCH -> "Knowledge and grounded-reasoning questions plus the research tool case."
    UnifiedBenchmarkCategory.REPOSITORY -> "Strict offline repository pagination workflow."
    UnifiedBenchmarkCategory.CODING -> "Strict offline release-gate and security-review workflows."
    UnifiedBenchmarkCategory.AUTONOMY -> "Strict offline Copilot and agent-merge workflows."
    UnifiedBenchmarkCategory.RECOVERY -> "Strict recovery tool cases and offline unknown-dispatch/disabled-feature workflows."
    UnifiedBenchmarkCategory.EFFICIENCY -> "Quality-qualified short delivery case with fixed latency anchors."
}
