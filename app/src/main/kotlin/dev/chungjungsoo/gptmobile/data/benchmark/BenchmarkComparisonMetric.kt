package dev.chungjungsoo.gptmobile.data.benchmark

internal data class BenchmarkComparisonMetric(
    val label: String,
    val first: Double?,
    val second: Double?,
    val comparable: Boolean,
    val unit: String = "pts",
    val higherIsBetter: Boolean = true
) {
    val difference: Double? get() = if (comparable && first != null && second != null) second - first else null
}

/** Compare the same workload scale; strict subject identity still owns repeated-run pooling. */
internal fun benchmarkComparisonMetrics(first: BenchmarkScoreRow, second: BenchmarkScoreRow): List<BenchmarkComparisonMetric> {
    val compatible = (first.comparisonCohort ?: first.cohort) == (second.comparisonCohort ?: second.cohort) && first.capabilityManifest == second.capabilityManifest && first.backend == second.backend && first.accelerator == second.accelerator
    fun metric(label: String, a: Double?, b: Double?) = BenchmarkComparisonMetric(label, a, b, compatible)
    return listOf(
        metric("App rating", first.overall, second.overall),
        metric("Reasoning accuracy", first.intelligence?.score, second.intelligence?.score),
        metric("Functional task compliance", first.quality, second.quality),
        metric("Delivery completion", first.reliability, second.reliability),
        metric("Profile availability", first.availability, second.availability),
        metric("Speed score", first.speedScore, second.speedScore),
        metric("Response score", first.latencyScore, second.latencyScore),
        metric("Consistency", first.consistency, second.consistency),
        metric("Task accuracy", first.accuracyByCategory["task"], second.accuracyByCategory["task"]),
        metric("Structured output", first.accuracyByCategory["json"], second.accuracyByCategory["json"]),
        metric("Tool success", first.accuracyByCategory["tools"], second.accuracyByCategory["tools"]),
        BenchmarkComparisonMetric("Generation", first.speed, second.speed, compatible, "reference units/s"),
        BenchmarkComparisonMetric("First response", first.firstTextMs, second.firstTextMs, compatible, "ms", false)
    )
}
