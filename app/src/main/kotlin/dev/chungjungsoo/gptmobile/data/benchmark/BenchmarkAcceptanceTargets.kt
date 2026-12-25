package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun benchmarkAcceptanceTerminalDispatch(sample: BenchmarkSample): Boolean =
    sample.requestDispatched == true &&
        sample.requestAdmitted != false &&
        sample.terminalReceived == true &&
        !sample.dispositionOnly

private fun benchmarkAcceptanceWorkflowAssessment(sample: BenchmarkSample): BenchmarkToolAssessment? {
    if (!benchmarkAcceptanceTerminalDispatch(sample) || sample.outcome !in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.FAILED)) return null
    val assessment = sample.toolAssessment ?: return null
    val completed = assessment.workflowCompleted ?: return null
    if (assessment.attemptedCalls < 0 ||
        assessment.successfulCalls !in 0..assessment.attemptedCalls ||
        (completed && assessment.attemptedCalls == 0) ||
        (assessment.firstPassWorkflowCompleted == true && !completed) ||
        (assessment.recoveredWorkflowCompleted == true && (!completed || assessment.firstPassWorkflowCompleted == true))
    ) {
        return null
    }
    return assessment
}

internal fun benchmarkAcceptanceSuccessfulTransport(sample: BenchmarkSample): Boolean =
    sample.providerHttpStatus?.let { it in 200..299 } != false

/** Target evidence is stricter than the historical diagnostic outcome projection. */
internal fun benchmarkAcceptanceFirstPass(sample: BenchmarkSample): Boolean? {
    val firstPass = benchmarkAcceptanceWorkflowAssessment(sample)?.firstPassWorkflowCompleted
    return if (firstPass == true && !benchmarkAcceptanceSuccessfulTransport(sample)) null else firstPass
}

internal fun benchmarkAcceptanceEngineeringDelivery(sample: BenchmarkSample): Boolean? {
    if (sample.evidenceScope != "OFFLINE_ENGINEERING_SIMULATION") return null
    val assessment = benchmarkAcceptanceWorkflowAssessment(sample) ?: return null
    if (assessment.workflowCompleted == false) return false
    if (!benchmarkAcceptanceSuccessfulTransport(sample) || benchmarkAcceptanceOutputCutoff(sample) != false) return null
    if (!benchmarkRepairFinishAllowed(sample.finishReason)) return null
    val validation = sample.validation ?: return null
    val checks = listOf(validation.factualCorrect, validation.formatCompliant, validation.protocolCompliant)
    return when {
        checks.any { it == false } -> false
        checks.all { it == true } -> true
        else -> null
    }
}

internal fun benchmarkAcceptanceSpeedMeasured(sample: BenchmarkSample): Boolean {
    val units = sample.referenceDecodeTokens ?: return false
    return sample.outcome == BenchmarkOutcome.PASSED &&
        sample.timingEligible == true &&
        benchmarkAcceptanceSuccessfulTransport(sample) &&
        benchmarkAcceptanceTerminalDispatch(sample) &&
        benchmarkAcceptanceOutputCutoff(sample) == false &&
        benchmarkRepairFinishAllowed(sample.finishReason) &&
        sample.validation?.gradePassed != false &&
        sample.timingExclusionReason == null &&
        (sample.firstTextMs ?: -1L) >= 0L &&
        sample.referenceTokens?.let { it >= units } != false &&
        sample.referenceSpeed != null
}

private val benchmarkOutputCutoffReasons = setOf("length", "max_tokens", "output_limit")

/** A later successful answer cannot erase a retained generation's output cutoff. */
internal fun benchmarkAcceptanceOutputCutoff(sample: BenchmarkSample): Boolean? {
    if (sample.failure?.code == BENCHMARK_OUTPUT_BUDGET_EXHAUSTED ||
        sample.failureCategory == BENCHMARK_OUTPUT_BUDGET_EXHAUSTED ||
        sample.finishReason?.trim()?.lowercase() in benchmarkOutputCutoffReasons ||
        sample.rounds.any { it.finishReason?.trim()?.lowercase() in benchmarkOutputCutoffReasons } ||
        sample.assistedOutcome?.repair?.finishReason?.trim()?.lowercase() in benchmarkOutputCutoffReasons
    ) {
        return true
    }
    val malformedCode = listOfNotNull(sample.failure?.code, sample.failureCategory).any { it.isBlank() || it != it.trim() }
    val blankFinish = sample.finishReason?.isBlank() == true ||
        sample.rounds.any { it.finishReason?.isBlank() == true } ||
        sample.assistedOutcome?.repair?.finishReason?.isBlank() == true
    return if (sample.answerTruncated || malformedCode || blankFinish) null else false
}

internal data class BenchmarkAcceptanceBudgetEvidence(val observedFailures: Int, val qualifiedFailures: Int?)

internal fun benchmarkAcceptanceBudgetEvidence(samples: List<BenchmarkSample>): BenchmarkAcceptanceBudgetEvidence {
    var observed = 0
    var uncertain = false
    for (sample in samples) {
        val cutoff = benchmarkAcceptanceOutputCutoff(sample)
        if (cutoff == true) {
            observed++
        } else if (cutoff == null ||
            !benchmarkAcceptanceTerminalDispatch(sample) ||
            sample.outcome !in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.FAILED, BenchmarkOutcome.PARTIAL, BenchmarkOutcome.ERROR)
        ) {
            uncertain = true
        }
    }
    return BenchmarkAcceptanceBudgetEvidence(observed, observed.takeUnless { uncertain && it == 0 })
}

internal fun benchmarkAcceptanceUnexpectedUnits(fixture: BenchmarkCase, sample: BenchmarkSample): Int? {
    if (!benchmarkAcceptanceTerminalDispatch(sample) ||
        !sample.completed ||
        !benchmarkAcceptanceSuccessfulTransport(sample) ||
        benchmarkAcceptanceOutputCutoff(sample) != false ||
        !benchmarkRepairFinishAllowed(sample.finishReason)
    ) {
        return null
    }
    val evidence = sample.intelligenceSemantics ?: return null
    if (evidence.status != BenchmarkSemanticStatus.GRADED ||
        evidence.fixtureVersion != fixture.fixtureSetVersion ||
        evidence.answerObservations.keys != fixture.intelligenceQuestions.map { it.id }.toSet()
    ) {
        return null
    }
    for (observation in evidence.answerObservations.values) {
        val expectedMatch = when (observation.reason) {
            null, "UNEXPECTED_JSON_TYPE", "BOX_LABEL_REPRESENTATION_MISMATCH", "NUMERIC_REPRESENTATION_MISMATCH",
            "UNEXPECTED_UNIT", "FRACTION_REPRESENTATION_MISMATCH", "QUANTITY_REPRESENTATION_MISMATCH" -> true
            "INCORRECT_OR_AMBIGUOUS_BOX_LABEL", "INCORRECT_VALUE", "INCORRECT_UNIT", "VALUE_OR_FORMAT_MISMATCH", "INVALID_FRACTION" -> false
            else -> return null
        }
        val expectedGrade = observation.reason == null || observation.reason == "UNEXPECTED_JSON_TYPE"
        if (observation.semanticValueMatch != expectedMatch || observation.originalValueGrade != expectedGrade) return null
    }
    return evidence.answerObservations.values.count { it.reason == "UNEXPECTED_UNIT" }
}

/** Per-run measurements for the December targets. Release authorization and live integration have separate owners. */
internal fun benchmarkAcceptanceTargets(run: BenchmarkRun, outcomes: BenchmarkOutcomeSummary): JsonObject? {
    if (run.suiteVersion !in 17..BenchmarkSuiteRegistry.VERSION || run.mode !in setOf(BenchmarkMode.STANDARD, BenchmarkMode.DIAGNOSTIC)) return null
    val manifest = run.caseManifest.orEmpty()
    val canonical = run.fixtureRotationSeed?.let { BenchmarkWorkloadPlanner.adapt(benchmarkSuiteForVersion(run.suiteVersion, run.mode, it), run.fixtureContextTokens, 1280) }
    val samples = run.samples.associateBy { it.testId }
    val bound = run.appCommit.matches(Regex("[0-9a-f]{40}")) &&
        run.installedApkSetSha256?.matches(Regex("[0-9a-f]{64}")) == true &&
        run.targetedRetestOfRunId == null &&
        run.setupMode == BenchmarkSetupMode.FULL_QUALIFICATION &&
        run.readiness?.ready == true &&
        run.finished &&
        !run.canceled &&
        run.stoppedReason == null &&
        !run.resumedFromCheckpoint &&
        manifest.isNotEmpty() &&
        manifest == canonical &&
        samples.size == run.samples.size &&
        samples.keys == manifest.map { it.id }.toSet() &&
        outcomes.completePopulation &&
        outcomes.independentEvidence?.overlappingExecutionCases == 0 &&
        manifest.all { fixture ->
            val sample = samples.getValue(fixture.id)
            sample.fixtureContentHash == fixture.contentHash &&
                sample.validatorVersion == fixture.validatorVersion &&
                sample.category == fixture.category &&
                sample.workload == fixture.workload &&
                sample.warmup == fixture.warmup &&
                (sample.outcome != BenchmarkOutcome.PASSED || benchmarkAcceptanceTerminalDispatch(sample)) &&
                (sample.outcome != BenchmarkOutcome.PASSED || benchmarkAcceptanceSuccessfulTransport(sample))
        }
    val planned = manifest.filterNot { it.warmup }
    val engineering = planned.filter { it.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD }
    val workflow = outcomes.independentEvidence?.workloadEvidence?.singleOrNull {
        it.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD && it.evidenceScope == "OFFLINE_ENGINEERING_SIMULATION"
    }
    fun ratio(numerator: Long?, denominator: Long, minimum: Int, complete: Boolean = true) = buildJsonObject {
        put("plannedOrObserved", denominator)
        put("minimumPercent", minimum)
        numerator?.let { put("count", it) }
        if (bound && complete && denominator > 0 && numerator != null && numerator in 0..denominator) {
            put("met", numerator * 100.0 / denominator >= minimum)
        } else {
            put("met", JsonNull)
        }
    }
    return buildJsonObject {
        put("policy", "december-10-benchmark-targets-v1")
        put("suiteVersion", run.suiteVersion)
        put("scoringVersion", run.scoringVersion)
        put("fixtureSetVersion", run.fixtureSetVersion?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: JsonNull)
        put("commit", run.appCommit)
        run.installedApkSetSha256?.let { put("installedApkSetSha256", it) }
        put("evidenceBound", bound)
        if (run.mode == BenchmarkMode.DIAGNOSTIC || run.executionPolicy == BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1) {
            put("strictSuccess", ratio(outcomes.strictPassed.toLong(), planned.size.toLong(), if (run.mode == BenchmarkMode.DIAGNOSTIC) 98 else 95))
        }
        if (engineering.isNotEmpty()) {
            put("engineeringStrict", ratio(workflow?.strictPassed?.toLong(), engineering.size.toLong(), 100, workflow?.terminalCases == engineering.size))
            val delivered = engineering.map { fixture -> samples[fixture.id]?.let(::benchmarkAcceptanceEngineeringDelivery) }
            put("engineeringDelivered", ratio(delivered.count { it == true }.toLong(), engineering.size.toLong(), 100, delivered.all { it != null }))
            val efficiency = workflow?.verifiedEfficiency
            val completeCalls = delivered.all { it == true } && efficiency?.casesWithCompleteCallEvidence == engineering.size
            put("relevantSuccessfulCalls", ratio(efficiency?.relevantSuccessfulCalls, efficiency?.observedSuccessfulCalls ?: 0, 95, completeCalls))
        }
        val tools = planned.filter { it.category == "tools" }
        if (tools.isNotEmpty()) {
            val firstPass = tools.map { fixture -> samples[fixture.id]?.let(::benchmarkAcceptanceFirstPass) }
            put("firstPassTools", ratio(firstPass.count { it == true }.toLong(), tools.size.toLong(), 95, firstPass.all { it != null }))
        }
        val speed = planned.filter { it.category == "speed" }
        if (speed.isNotEmpty()) {
            put("qualifiedSpeed", ratio(speed.count { samples[it.id]?.let(::benchmarkAcceptanceSpeedMeasured) == true }.toLong(), speed.size.toLong(), 100))
        }
        val budget = benchmarkAcceptanceBudgetEvidence(run.samples)
        put("observedVisibleBudgetFailures", budget.observedFailures)
        if (bound && budget.qualifiedFailures != null) {
            put("visibleBudgetFailures", budget.qualifiedFailures)
        } else {
            put("visibleBudgetFailures", JsonNull)
        }
        val questionSamples = planned.filter { it.intelligenceQuestions.isNotEmpty() }
        val observations = questionSamples.map { test -> samples[test.id]?.let { benchmarkAcceptanceUnexpectedUnits(test, it) } }
        if (bound && observations.isNotEmpty() && observations.all { it != null }) {
            put("unexpectedUnits", observations.filterNotNull().sum())
        } else {
            put("unexpectedUnits", JsonNull)
        }
    }
}
