package dev.chungjungsoo.gptmobile.data.benchmark

import kotlin.math.sqrt
import kotlinx.serialization.Serializable

@Serializable
internal data class BenchmarkScoreRow(
    val profileUid: String,
    val revision: String,
    val cohort: String,
    val sourceRunIds: List<String>,
    val speed: Double?,
    val firstTextMs: Double?,
    val speedScore: Double?,
    val latencyScore: Double?,
    val quality: Double?,
    val reliability: Double?,
    val consistency: Double?,
    val overall: Double?,
    val verified: Boolean,
    val sampleCount: Int,
    val explanation: String,
    val speedByBand: Map<String, Double> = emptyMap(),
    val latencyByBand: Map<String, Double> = emptyMap(),
    val accuracyByCategory: Map<String, Double> = emptyMap(),
    val unsupportedCategories: Set<String> = emptySet(),
    val intelligence: IntelligenceScore? = null,
    val resultId: String = "",
    val backend: String? = null,
    val accelerator: String? = null,
    val latestAttemptStatus: String = "unknown",
    val latestAttemptRunId: String? = null,
    val availability: Double? = null,
    val capabilityManifest: Set<String> = emptySet(),
    val metrics: List<BenchmarkMetricResult> = emptyList(),
    val executionPolicy: BenchmarkExecutionPolicy? = null,
    val plannedTaskSuccess: BenchmarkMetricResult? = null,
    val outcomes: BenchmarkOutcomeSummary? = null,
    val comparisonCohort: String? = null
)

@Serializable
internal data class BenchmarkScoreSnapshot(
    val generation: Long,
    val createdAt: Long,
    val policy: String = "benchmark-score-v4",
    val rows: List<BenchmarkScoreRow>,
    val enrollment: Map<String, String>? = null
)

internal fun benchmarkScoreDimensions(row: BenchmarkScoreRow?, local: Boolean): List<BenchmarkDimension> {
    val weights = if (local) listOf(40, 25, 10, 10, 15) else listOf(35, 20, 20, 15, 10)
    return listOf(
        BenchmarkDimension("Strict diagnostic quality", row?.quality, weights[0], "Historical strict scenario passes / evaluable cases; independent answer and workflow observations are separate"),
        BenchmarkDimension("Request completion", row?.reliability, weights[1], "Completed requests / attempted requests"),
        BenchmarkDimension("Speed", row?.speedScore, weights[2], "Equal average of short, medium and long rates against verified cohort leaders"),
        BenchmarkDimension("First response", row?.latencyScore, weights[3], "First text latency against verified leaders in each workload band"),
        BenchmarkDimension("Consistency", row?.consistency, weights[4], "Timing variation within each of the three workload bands")
    )
}

/** Pure scoring across all enrolled measurements. Presentation filters never enter this API. */
internal object DynamicScoreEngine {
    const val POLICY = "benchmark-score-v7"
    const val FRESHNESS_MS = 30L * 24 * 60 * 60 * 1000
    fun higher(value: Double?, anchor: Double?): Double? = if (valid(value) && valid(anchor)) (100.0 * value!! / anchor!!).coerceIn(0.0, 100.0) else null
    fun lower(value: Double?, anchor: Double?): Double? = if (valid(value) && valid(anchor)) (100.0 * anchor!! / value!!).coerceIn(0.0, 100.0) else null
    private fun valid(value: Double?) = value != null && value.isFinite() && value > 0
    fun median(values: List<Double>): Double? {
        val sorted = values.filter { it.isFinite() }.sorted()
        if (sorted.isEmpty()) return null
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[middle - 1] + sorted[middle]) / 2 else sorted[middle]
    }

    fun cohort(run: BenchmarkRun): String = executionCohort(run, if (run.suiteVersion >= 16) benchmarkComparisonBinding(run).identity else null)

    /** Repeat pooling uses [cohort]; cross-profile leaders retain workload and evidence compatibility. */
    internal fun comparisonCohort(run: BenchmarkRun): String = executionCohort(run, if (run.suiteVersion >= 16) benchmarkComparisonBinding(run).workloadIdentity else null)

    private fun executionCohort(run: BenchmarkRun, observedBinding: String?): String = listOf(
        run.mode.name,
        run.suiteVersion,
        run.measurementVersion,
        ReferenceTextTokenizer.VERSION,
        when {
            run.local -> "device:${run.device}:${run.powerPolicy}"
            run.provider in setOf("LLAMA", "OLLAMA") -> "self-hosted:${run.networkPolicy}"
            else -> "remote:${run.networkPolicy}"
        },
        "load:${run.loadRegime}|cache:${run.cacheRegime}|scoring:${run.scoringVersion}",
        "capabilities:${run.capabilityManifest.sorted().joinToString(",")}",
        "fixture-context:${run.fixtureContextTokens ?: "remote-standard"}",
        "actual:${run.backend ?: "unknown"}:${run.accelerator ?: "unknown"}",
        "runtime:${run.runtimeVersion}|fixture:${run.fixtureManifestHash ?: "legacy"}",
        "execution-policy:${run.executionPolicy?.name ?: "legacy_unknown"}",
        "deadline-policy:${run.deadlinePolicy ?: "legacy_unknown"}",
        "structured-policy:${run.structuredOutputMode}|schemas:${run.structuredSchemaModes.toSortedMap()}",
        "instrumentation:${if (run.suiteVersion >= 10) "native-metrics-requested-v1" else "historical"}"
    ).let { fields -> if (run.suiteVersion >= 15) fields + "structured-wire:${benchmarkStructuredFormatCohort(run)}" else fields }.let { fields -> run.fixtureExecutionPolicy?.let { fields + "fixture-execution:$it" } ?: fields }.let { fields -> if (run.resumedFromCheckpoint) fields + "resumed-checkpoint:unqualified" else fields }.let { fields -> run.engineeringPlan?.let { fields + "engineering:${it.cohortId}" } ?: fields }.let { fields -> if (run.local && run.measurementVersion >= 4) fields + "observed-execution:${benchmarkTimingRuntimeContexts(run).joinToString(",")}" else fields }.let { fields -> observedBinding?.let { fields + "observed-binding:$it" } ?: fields }.let { fields -> run.effortTrial?.let { fields + "effort-factor:${benchmarkEffortFactorIdentity(it)}" } ?: fields }.joinToString("|")

    fun snapshot(history: List<BenchmarkRun>, generation: Long, now: Long, activeRevisions: Map<String, String>? = null): BenchmarkScoreSnapshot {
        val fresh = benchmarkUniqueRuns(history).filter { it.targetedRetestOfRunId == null && it.engineeringPlan?.contextExperiment == null && it.suiteVersion in 3..BenchmarkSuiteRegistry.VERSION && it.measurementVersion in setOf(2, 3, 4) && it.mode !in setOf(BenchmarkMode.DELEGATION, BenchmarkMode.CPU_EXPERIMENT, BenchmarkMode.PERFORMANCE, BenchmarkMode.APP_AUDIT) && now - it.startedAt in 0..FRESHNESS_MS }
        // The most recently enrolled revision is active; previous revisions remain in history.
        val revisions = activeRevisions ?: fresh.groupBy { benchmarkEnrollmentKey(it.profileUid, it.executionPolicy) }.mapValues { (_, runs) -> runs.maxBy { it.startedAt }.configKey }
        val compatible = fresh.filter { benchmarkEnrolledRevision(revisions, it) == it.configKey }
        val cohorts = compatible.associate { it.id to cohort(it) }
        fun operationalKey(run: BenchmarkRun): List<Any?> = listOf(run.profileUid, run.configKey, run.mode, run.suiteVersion, run.measurementVersion, run.executionPolicy, run.fixtureExecutionPolicy, run.resumedFromCheckpoint, cohorts[run.id].takeIf { run.suiteVersion >= 16 }, run.effortTrial?.let(::benchmarkEffortFactorIdentity))
        val operationalGroups = compatible.groupBy(::operationalKey)
        val aggregated = compatible.groupBy { listOf(it.profileUid, it.configKey, cohorts[it.id], it.backend.orEmpty(), it.accelerator.orEmpty()) }.values.map { group -> aggregateGroup(group, operationalGroups.getValue(operationalKey(group.first()))) }
        val anchors = aggregated.filter { it.verified }.groupBy { it.comparisonCohort ?: it.cohort }.mapValues { (_, rows) ->
            CohortAnchors(
                rows.mapNotNull { it.speed }.filter(::valid).maxOrNull(),
                listOf("short", "medium", "long").associateWith { band -> rows.mapNotNull { it.speedByBand[band] }.filter(::valid).maxOrNull() },
                listOf("short", "medium", "long").associateWith { band -> rows.mapNotNull { it.latencyByBand[band] }.filter(::valid).minOrNull() },
                rows.map { it.profileUid to it.revision }.distinct().size
            )
        }
        val runsById = compatible.associateBy { it.id }
        val rows = aggregated.map { normalizeRow(it, anchors[it.comparisonCohort ?: it.cohort], runsById) }
        return BenchmarkScoreSnapshot(generation, now, policy = POLICY, rows = rows, enrollment = revisions)
    }

    private fun aggregateGroup(group: List<BenchmarkRun>, operational: List<BenchmarkRun>): BenchmarkScoreRow {
        val complete = group.filter { block ->
            val manifest = benchmarkSuiteForRun(block).associateBy { it.id }
            block.finished &&
                !block.canceled &&
                block.stoppedReason == null &&
                block.samples.size == block.plannedTrials &&
                block.plannedTrials == manifest.size &&
                block.samples.map { it.testId }.toSet() == manifest.keys &&
                block.samples.all { sample ->
                    manifest[sample.testId]?.let { case -> sample.category == case.category && sample.workload == case.workload && sample.warmup == case.warmup && sample.tokenBasis == ReferenceTextTokenizer.VERSION } == true
                }
        }.sortedByDescending { it.startedAt }.take(5)
        val run = group.maxBy { it.startedAt }
        val source = complete.ifEmpty { listOf(run) }
        val samples = source.flatMap { it.samples }.filterNot { it.warmup || it.outcome in setOf(BenchmarkOutcome.CANCELED, BenchmarkOutcome.QUOTA_BLOCKED, BenchmarkOutcome.POLICY_BLOCKED, BenchmarkOutcome.UNSUPPORTED, BenchmarkOutcome.SKIPPED) }
        val timingEligibleBlocks = complete.filter { block ->
            block.mode in setOf(BenchmarkMode.FULL, BenchmarkMode.AGENT) &&
                (block.measurementVersion < 4 || !block.local || block.cacheRegime in setOf("observed_uncached", "observed_cached_prefix")) &&
                benchmarkTimingExecutionExclusion(block) == null &&
                (block.suiteVersion < 16 || block.samples.none { !it.warmup && !it.dispositionOnly && benchmarkSampleObservedCache(it) == "contradictory" }) &&
                benchmarkReadinessExclusion(block) == null &&
                (block.suiteVersion < 10 || block.executionPolicy != null) &&
                listOf("short", "medium", "long").all { band ->
                    block.samples.count { !it.warmup && it.category == "speed" && it.workload == band && it.referenceSpeed != null && it.outcome == BenchmarkOutcome.PASSED && it.timingEligible != false } >= 5
                }
        }
        val verified = timingEligibleBlocks.isNotEmpty()
        val timingSource = timingEligibleBlocks.ifEmpty { listOf(run) }
        val speedByBand = listOf("short", "medium", "long").mapNotNull { band ->
            median(timingSource.mapNotNull { block -> median(block.samples.filter { !it.warmup && it.category == "speed" && it.workload == band && it.outcome == BenchmarkOutcome.PASSED && it.timingEligible != false }.mapNotNull { it.referenceSpeed }) })?.let { band to it }
        }.toMap()
        val latencyByBand = listOf("short", "medium", "long").mapNotNull { band ->
            median(timingSource.mapNotNull { block -> median(block.samples.filter { !it.warmup && it.category == "speed" && it.workload == band && it.outcome == BenchmarkOutcome.PASSED && it.timingEligible != false }.mapNotNull { it.firstTextMs?.toDouble() }) })?.let { band to it }
        }.toMap()
        val speed = median(
            timingSource.mapNotNull { block ->
                median(block.samples.filter { !it.warmup && it.category == "speed" && it.outcome == BenchmarkOutcome.PASSED && it.timingEligible != false }.mapNotNull { it.referenceSpeed })
            }
        )
        val latency = median(timingSource.flatMap { it.samples }.filter { !it.warmup && it.category == "speed" && it.outcome == BenchmarkOutcome.PASSED }.mapNotNull { it.firstTextMs?.toDouble() })
        val qualityCases = samples.filter { it.completed && it.category != "speed" && it.category != IntelligenceBenchmark.CATEGORY }
        val capabilityMetrics = benchmarkMetricResults(source)
        val quality = capabilityMetrics.first { it.id == "answer_correctness" }.value
        val operationalMetrics = benchmarkMetricResults(operational, operationalContexts = true)
        val reliability = operationalMetrics.first { it.id == "delivery_completion" }.value

        val consistency = timingSource.flatMap { it.samples }.filter { !it.warmup && it.category == "speed" && it.outcome == BenchmarkOutcome.PASSED && it.timingEligible != false }.groupBy { it.workload }.values.mapNotNull { band ->
            band.mapNotNull { it.referenceSpeed }.takeIf { it.size >= 3 && it.average() > 0 }?.let { values ->
                val mean = values.average()
                100.0 * (1 - sqrt(values.map { (it - mean) * (it - mean) }.average()) / mean).coerceIn(0.0, 1.0)
            }
        }.takeIf { it.size == 3 }?.average()
        val accuracy = qualityCases.groupBy { it.category }.mapValues { (_, cases) -> 100.0 * cases.count { it.outcome == BenchmarkOutcome.PASSED } / cases.size }
        val unsupported = source.flatMap { it.samples }.filter { it.outcome == BenchmarkOutcome.UNSUPPORTED }.map { it.category }.toSet()
        val reasoningRuns = source.filter { it.suiteVersion >= 5 }.map(::benchmarkIntelligenceScore)
        val intelligence = reasoningRuns.firstOrNull()?.let { base ->
            val scores = reasoningRuns.mapNotNull { it.score }
            base.copy(score = median(scores), domains = reasoningRuns.flatMap { it.domains.keys }.toSet().mapNotNull { domain -> median(reasoningRuns.mapNotNull { it.domains[domain] })?.let { domain to it } }.toMap(), runCount = scores.size, scoreMinimum = scores.minOrNull(), scoreMaximum = scores.maxOrNull(), uniqueQuestions = source.flatMap(::benchmarkIntelligenceEvidence).flatMap { it.questionDigests.values }.distinct().size)
        }
        val timingCoverage = listOf("short", "medium", "long").joinToString { band -> "$band ${run.samples.count { !it.warmup && it.workload == band && it.referenceSpeed != null && it.outcome == BenchmarkOutcome.PASSED }}/5" }
        return BenchmarkScoreRow(
            run.profileUid, run.configKey, cohort(run), source.map { it.id }, speed, latency, null, null, quality, reliability, consistency, null, verified, samples.size,
            if (run.mode == BenchmarkMode.GITHUB_INTEGRATION) {
                benchmarkGitHubScoreExplanation(run)
            } else if (run.mode == BenchmarkMode.STANDARD) {
                "Standard uses the nine-category profile score and retained observation coverage. Full-suite timing bands and cohort anchors do not apply."
            } else if (verified) {
                "Verified timing for ${run.loadRegime}/${run.cacheRegime}; median of ${timingEligibleBlocks.size} eligible complete blocks. Availability includes all applicable attempts; latest status is shown."
            } else {
                "Provisional timing: ${benchmarkTimingExecutionExclusion(run)?.let { "$it; " }.orEmpty()}$timingCoverage successful timed trials; each band requires five eligible trials in one complete Full block; ${run.samples.filter { it.failureCategory == "INSUFFICIENT_TIMING_SAMPLE" || it.timingExclusionReason != null }.mapNotNull { it.timingExclusionReason ?: it.error }.distinct().joinToString("; ")}"
            },
            speedByBand, latencyByBand, accuracy, unsupported, intelligence,
            resultId = benchmarkResultId(run), backend = run.backend, accelerator = run.accelerator,
            latestAttemptStatus = operational.maxBy { it.startedAt }.let {
                it.state.takeUnless { state -> state == "LEGACY_IMPORTED" } ?: if (!it.finished) {
                    "RUNNING"
                } else if (it.canceled) {
                    "CANCELED"
                } else if (it.stoppedReason != null) {
                    "FAILED"
                } else {
                    "COMPLETED"
                }
            },
            latestAttemptRunId = operational.maxBy { it.startedAt }.id,
            availability = operationalMetrics.first { it.id == "profile_availability" }.value,
            executionPolicy = run.executionPolicy, capabilityManifest = run.capabilityManifest,
            metrics = (capabilityMetrics.filter { it.id !in benchmarkOperationalMetricIds } + operationalMetrics.filter { it.id in benchmarkOperationalMetricIds }).sortedBy { if (it.id == "planned_task_success") 0 else 1 },
            plannedTaskSuccess = operationalMetrics.first { it.id == "planned_task_success" }, outcomes = benchmarkOutcomeSummary(run),
            comparisonCohort = if (run.suiteVersion >= 16) comparisonCohort(run) else null
        )
    }

    private data class CohortAnchors(val speed: Double?, val speeds: Map<String, Double?>, val latencies: Map<String, Double?>, val count: Int)

    private fun normalizeRow(row: BenchmarkScoreRow, anchors: CohortAnchors?, runsById: Map<String, BenchmarkRun>): BenchmarkScoreRow {
        val anchor = anchors?.speed
        val speedScore = row.speedByBand.mapNotNull { (band, value) -> higher(value, anchors?.speeds?.get(band)) }.takeIf { it.size == 3 }?.average()
        val latencyScore = row.latencyByBand.mapNotNull { (band, value) -> lower(value, anchors?.latencies?.get(band)) }.takeIf { it.size == 3 }?.average()
        val local = row.cohort.contains("device:")
        val weights = if (local) listOf(40, 25, 10, 10, 15) else listOf(35, 20, 20, 15, 10)
        val dimensions = listOf(row.quality, row.reliability, speedScore, latencyScore, row.consistency)
        val requiredQuality = row.sourceRunIds.mapNotNull(runsById::get).all { block ->
            val manifest = benchmarkSuiteForRun(block).filter { it.category != "speed" && it.category != IntelligenceBenchmark.CATEGORY }
            manifest.all { test -> block.samples.any { it.testId == test.id && it.outcome !in setOf(BenchmarkOutcome.CANCELED, BenchmarkOutcome.SKIPPED, BenchmarkOutcome.QUOTA_BLOCKED, BenchmarkOutcome.POLICY_BLOCKED, BenchmarkOutcome.UNSUPPORTED, BenchmarkOutcome.ERROR, BenchmarkOutcome.TIMED_OUT) } }
        }
        val overall = if (row.verified && requiredQuality && dimensions.all { it != null }) minOf(dimensions.zip(weights).sumOf { (value, weight) -> value!! * weight } / 100, row.quality!!, row.reliability!!) else null
        return row.copy(
            speedScore = speedScore,
            latencyScore = latencyScore,
            overall = overall,
            explanation = row.explanation + if (row.cohort.startsWith("GITHUB_INTEGRATION|") || row.cohort.startsWith("STANDARD|")) {
                ""
            } else if (anchor != null) {
                "; speed = equal mean of 100 × band rate / verified band leader${if (row.comparisonCohort != null) " for compatible workloads" else ""}; ${anchors?.count ?: 0} eligible profile${if (anchors?.count == 1) "" else "s"}"
            } else {
                "; no verified cohort anchor"
            }
        )
    }
}
