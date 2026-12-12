package dev.chungjungsoo.gptmobile.data.benchmark

internal data class BenchmarkComparisonMetric(
    val label: String,
    val first: Double?,
    val second: Double?,
    val comparable: Boolean,
    val unit: String = "pts",
    val higherIsBetter: Boolean = true
) {
    val difference: Double?
        get() = if (comparable && first != null && second != null && first.isFinite() && second.isFinite()) {
            (second - first).takeIf { it.isFinite() }
        } else {
            null
        }
}

/** Compare the same workload scale; strict subject identity still owns repeated-run pooling. */
internal fun benchmarkComparisonMetrics(first: BenchmarkScoreRow, second: BenchmarkScoreRow): List<BenchmarkComparisonMetric> {
    val compatible = (first.comparisonCohort ?: first.cohort) == (second.comparisonCohort ?: second.cohort) && first.capabilityManifest == second.capabilityManifest && first.backend == second.backend && first.accelerator == second.accelerator
    val samePolicy = compatible && first.executionPolicy == second.executionPolicy
    val qualifiedTiming = samePolicy && first.verified && second.verified
    fun metric(label: String, a: Double?, b: Double?, qualified: Boolean = samePolicy) = BenchmarkComparisonMetric(label, a?.takeIf { it.isFinite() }, b?.takeIf { it.isFinite() }, qualified)
    return listOf(
        metric("App rating", first.overall, second.overall, qualifiedTiming),
        metric("Reasoning accuracy", first.intelligence?.score, second.intelligence?.score),
        metric("Functional task compliance", first.quality, second.quality),
        metric("Delivery completion", first.reliability, second.reliability),
        metric("Profile availability", first.availability, second.availability),
        metric("Speed score", first.speedScore, second.speedScore, qualifiedTiming),
        metric("Response score", first.latencyScore, second.latencyScore, qualifiedTiming),
        metric("Consistency", first.consistency, second.consistency, qualifiedTiming),
        metric("Task accuracy", first.accuracyByCategory["task"], second.accuracyByCategory["task"]),
        metric("Structured output", first.accuracyByCategory["json"], second.accuracyByCategory["json"]),
        metric("Tool success", first.accuracyByCategory["tools"], second.accuracyByCategory["tools"]),
        BenchmarkComparisonMetric("Generation", first.speed?.takeIf { it.isFinite() && it > 0 }, second.speed?.takeIf { it.isFinite() && it > 0 }, qualifiedTiming, "reference units/s"),
        BenchmarkComparisonMetric("First response", first.firstTextMs?.takeIf { it.isFinite() && it >= 0 }, second.firstTextMs?.takeIf { it.isFinite() && it >= 0 }, qualifiedTiming, "ms", false)
    )
}
