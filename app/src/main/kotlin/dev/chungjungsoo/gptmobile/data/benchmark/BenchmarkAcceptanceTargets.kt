package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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
                (sample.outcome != BenchmarkOutcome.PASSED || sample.knownExecuted() && sample.terminalReceived == true && !sample.dispositionOnly)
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
            put("engineeringDelivered", ratio(workflow?.workflowAnswerDelivered?.toLong(), engineering.size.toLong(), 100, workflow?.workflowAnswerObserved == engineering.size))
            val efficiency = workflow?.verifiedEfficiency
            put("relevantSuccessfulCalls", ratio(efficiency?.relevantSuccessfulCalls, efficiency?.observedSuccessfulCalls ?: 0, 95, efficiency?.casesWithCompleteCallEvidence == engineering.size))
        }
        val tools = planned.count { it.category == "tools" }
        if (tools > 0) put("firstPassTools", ratio(outcomes.firstPassWorkflowCompleted.toLong(), tools.toLong(), 95, outcomes.firstPassWorkflowObserved == tools))
        val speed = planned.filter { it.category == "speed" }
        if (speed.isNotEmpty()) {
            put("qualifiedSpeed", ratio(speed.count { samples[it.id]?.timingEligible == true && samples[it.id]?.outcome == BenchmarkOutcome.PASSED }.toLong(), speed.size.toLong(), 100))
        }
        val failures = run.samples.count { (it.failure?.code ?: it.failureCategory) == BENCHMARK_OUTPUT_BUDGET_EXHAUSTED }
        put("observedVisibleBudgetFailures", failures)
        if (bound && (failures > 0 || run.samples.all { it.knownExecuted() && it.terminalReceived == true })) {
            put("visibleBudgetFailures", failures)
        } else {
            put("visibleBudgetFailures", JsonNull)
        }
        val questionSamples = planned.filter { it.intelligenceQuestions.isNotEmpty() }
        val observations = questionSamples.flatMap { test -> samples[test.id]?.intelligenceSemantics?.answerObservations?.values.orEmpty() }
        val completeQuestions = questionSamples.isNotEmpty() &&
            questionSamples.all { test ->
                val evidence = samples[test.id]?.intelligenceSemantics
                evidence != null &&
                    evidence.fixtureVersion == test.fixtureSetVersion &&
                    evidence.status == BenchmarkSemanticStatus.GRADED &&
                    evidence.answerObservations.keys == test.intelligenceQuestions.map { it.id }.toSet() &&
                    evidence.answerObservations.values.all { it.semanticValueMatch != null }
            }
        if (bound && completeQuestions) put("unexpectedUnits", observations.count { it.reason == "UNEXPECTED_UNIT" }) else put("unexpectedUnits", JsonNull)
    }
}
