package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.Serializable

@Serializable
data class BenchmarkEfficiencyObservations(
    val workflowCases: Int,
    val firstPassObserved: Int,
    val firstPassPassed: Int,
    val additionalCalls: Long,
    val verifiedStepCases: Int,
    val verifiedSteps: Long,
    val inputTokensPerVerifiedStep: Double?,
    val outputTokensPerVerifiedStep: Double?,
    val rawSpeedCases: Int,
    val qualifiedSpeedCases: Int,
    val qualifiedReferenceSpeedMedian: Double?,
    val unattributedCaseElapsedMs: Long?,
    val elapsedWindowScopes: Map<String, Int>,
    val incompleteElapsedCases: Int,
    val policy: String = "benchmark-efficiency-observations-v2",
    val criterionScope: String = "explicitly verified fixture workflow steps; includes subsequent necessary work and separately recorded repair usage; reasoning tokens are a subset of provider output",
    val speedScope: String = "quality-qualified reference units per second; median needs three valid cases in this run; failed answer timings remain raw"
)

internal fun benchmarkEfficiencyObservations(samples: List<BenchmarkSample>): BenchmarkEfficiencyObservations {
    val workflows = samples.filter { it.toolAssessment?.workflowCompleted != null }
    val stepCases = workflows.filter { sample ->
        val tool = requireNotNull(sample.toolAssessment)
        tool.verifiedSteps != null && tool.requiredSteps != null && tool.requiredSteps > 0 && tool.verifiedSteps in 0..tool.requiredSteps
    }
    val steps = stepCases.sumOf { requireNotNull(it.toolAssessment?.verifiedSteps).toLong() }
    val input = stepCases.takeIf { it.isNotEmpty() }?.let { benchmarkMeasuredTokenTotal(it, input = true) }
    val output = stepCases.takeIf { it.isNotEmpty() }?.let { benchmarkMeasuredTokenTotal(it, input = false) }
    val speed = samples.filter { it.category == "speed" }
    // Count the same measured population used by the distribution. A passing
    // answer alone cannot establish a decode rate, even with a retained eligibility flag.
    val qualifiedRates = speed.mapNotNull { sample ->
        if (sample.outcome != BenchmarkOutcome.PASSED ||
            sample.timingEligible != true ||
            sample.validation?.gradePassed == false ||
            sample.terminalReceived == false ||
            sample.dispositionOnly ||
            sample.timingExclusionReason != null ||
            (sample.firstTextMs ?: -1L) < 0L
        ) {
            null
        } else {
            sample.referenceSpeed
        }
    }
    val distribution = benchmarkDistribution(qualifiedRates)
    val intervals = samples.map(::benchmarkElapsedAccounting)
    var total: Long? = 0
    intervals.forEach { interval ->
        val value = interval.unattributedMs
        total = total?.let { previous -> value?.takeIf { interval.invalidIntervals == 0 && interval.clippedIntervals == 0 && !interval.truncated && Long.MAX_VALUE - previous >= it }?.plus(previous) }
    }
    return BenchmarkEfficiencyObservations(
        workflows.size,
        workflows.count { it.toolAssessment?.firstPassWorkflowCompleted != null },
        workflows.count { it.toolAssessment?.firstPassWorkflowCompleted == true },
        workflows.sumOf { it.toolAssessment?.additionalCalls?.coerceAtLeast(0)?.toLong() ?: 0 },
        stepCases.size, steps,
        input?.takeIf { steps > 0 }?.toDouble()?.div(steps),
        output?.takeIf { steps > 0 }?.toDouble()?.div(steps),
        speed.size, distribution.count, distribution.median?.takeIf { distribution.count >= 3 },
        total.takeIf { samples.isNotEmpty() },
        samples.groupingBy { it.endToEndScope }.eachCount().toSortedMap(),
        intervals.count { it.windowMs == null || it.invalidIntervals > 0 || it.clippedIntervals > 0 || it.truncated }
    )
}
