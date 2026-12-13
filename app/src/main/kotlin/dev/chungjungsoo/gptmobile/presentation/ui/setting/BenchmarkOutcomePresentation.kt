package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcome
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcomeSummary
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSample
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkComparisonBinding
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkIndependentTerminalCases
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkIntelligenceEvidence
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkIntelligenceSummary
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkMetricResults
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkOutcomeSummary
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkTaskEfficiency
import java.util.Locale

/** Human labels use the same denominator and evidence axes as the machine-readable export. */
internal fun benchmarkOutcomeLines(run: BenchmarkRun, outcome: BenchmarkOutcomeSummary = benchmarkOutcomeSummary(run)): List<String> {
    val binding = benchmarkComparisonBinding(run)
    val efficiency = benchmarkTaskEfficiency(run)
    fun percent(value: Double?) = value?.let { String.format(Locale.ROOT, "%.1f%%", it) }
    fun observation(value: Any?) = value?.toString() ?: "unknown"
    return buildList {
        add("Strict planned task success: ${outcome.strictPassed}/${observation(outcome.supportedPlanned)} supported cases" + (percent(outcome.plannedSuccessPercent)?.let { " · $it" } ?: " · percentage unavailable for an incomplete or unknown population"))
        add("Strict diagnostic scenario pass rate: ${outcome.evaluablePassed}/${outcome.evaluableAnswers} evaluable cases · ${percent(outcome.conditionalQualityPercent) ?: "not measured"}")
        outcome.independentEvidence?.let { evidence ->
            add("Validator factual-value match: ${evidence.factualValueMatched}/${evidence.factualValueObserved} observed · ${evidence.factualValueUnknown} unknown; separate from strict compliance.")
            if (evidence.verifiedWorkflowAnswerObserved > 0) {
                add("Verified workflow and matching original answer: ${evidence.verifiedWorkflowAnswerDelivered}/${evidence.verifiedWorkflowAnswerObserved} observed.")
            }
            if (evidence.nonProgressSuccessfulCalls > 0) {
                add("Successful calls without relevant progress: ${evidence.nonProgressSuccessfulCalls} · ${evidence.exclusivelyNonProgressRounds} exclusively non-progress model rounds; not a causal cost estimate.")
            }
            if (evidence.correctedFormatDeliveries > 0 || evidence.successfulFinalRepairs > 0) {
                add("Corrected delivery: ${evidence.correctedFormatDeliveries} format corrections · ${evidence.successfulFinalRepairs} successful final repairs (may overlap).")
            }
            if (evidence.duplicateCaseIdentities > 0) {
                add("Independent observations excluded ${evidence.duplicateCaseIdentities} ambiguous case identities.")
            }
            evidence.overlappingExecutionCases?.takeIf { it > 0 }?.let { count ->
                add("Independent observations excluded $count cases with overlapping execution identities.")
            }
        }
        add("Execution: ${outcome.executed}/${outcome.recorded} recorded cases executed · ${outcome.terminalObserved} terminal receipts. Warmups and readiness are separate.")
        if (outcome.workflowObserved + outcome.workflowUnknown > 0) {
            add("Workflow completion: ${outcome.workflowCompleted}/${outcome.workflowObserved} observed tool workflows · ${outcome.workflowUnknown} unknown")
            add("First-pass workflow completion: ${outcome.firstPassWorkflowCompleted}/${outcome.firstPassWorkflowObserved} observed · recovered workflow completion: ${outcome.recoveredWorkflowCompleted}/${outcome.recoveredWorkflowObserved} observed")
        }
        if (outcome.assistedDelivered > 0) add("Assisted delivery: ${outcome.assistedDelivered} verified format corrections or successful final repairs. Original strict grades are retained.")
        if (efficiency.assistedRepairAttempts > 0) add("Assisted final repair: ${efficiency.assistedRepairAttempts} attempts · ${observation(efficiency.assistedRepairInputTokens)} input tokens · ${observation(efficiency.assistedRepairOutputTokens)} output tokens · ${observation(efficiency.assistedRepairElapsedMs)} ms; included once in all-in usage")
        if (outcome.recoveryAdditionalRounds != null || outcome.recoveredWorkflowCompleted > 0) {
            add("Recovery work: ${observation(outcome.recoveryAdditionalRounds)} additional model rounds · ${observation(outcome.recoveryInputTokens)} input tokens · ${observation(outcome.recoveryOutputTokens)} output tokens · ${observation(outcome.recoveryElapsedMs)} ms")
            add("Recovery includes remaining necessary workflow work. These measurements do not establish avoidable overhead.")
        }
        add("Provider-confirmed settings: ${outcome.settingsConfirmed}/${outcome.recorded} cases · ${outcome.settingsUnconfirmed} unconfirmed")
        add("Observed model: ${binding.observedModels.joinToString().ifEmpty { "unknown" }} · serving route ${if (binding.observedRoutes.isEmpty()) "unconfirmed" else "recorded"}")
        add("Observed caching: ${binding.observedCacheRegime} · ${binding.sampleCacheCounts.entries.joinToString { "${it.key} ${it.value}" }.ifEmpty { "no observations" }}")
        if (efficiency.allInApiCostEstimateMicros == null) {
            add("All-in cost: unknown" + efficiency.allInCostExclusions.keys.takeIf { it.isNotEmpty() }?.joinToString(prefix = " · ") { it.replace('_', ' ') }.orEmpty())
        }
        benchmarkOutcomeNextAction(run)?.let { add("Next action: $it") }
    }
}

internal fun benchmarkOutcomeNextAction(run: BenchmarkRun): String? {
    if (!run.finished) return "Wait for this saved run to finish before comparing its planned success."
    val failed = run.samples.firstOrNull { !it.warmup && !it.dispositionOnly && it.outcome !in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.UNSUPPORTED, BenchmarkOutcome.SKIPPED) }
    return when {
        run.canceled -> "Start a new full qualification when ready; completed observations remain saved."
        failed?.finishReason in setOf("length", "max_tokens", "max_output_tokens") -> "Run the current visible-answer budget policy and inspect the recorded reasoning and output limits."
        failed?.failureCategory == "TOOL_ARGUMENTS_INVALID" -> "Use the first rejected call's field diagnostics and issued fixture identifiers, then rerun that workflow."
        failed?.failureCategory == "TOOL_NO_PROGRESS" -> "Satisfy the first missing workflow prerequisite shown in the call receipts before retrying."
        failed?.toolAssessment?.workflowCompleted == true -> "Correct the strict call or final-answer contract, then run a full qualification."
        run.stoppedReason != null -> "Resolve the recorded failure and run a new full qualification; no continuation is promised without a saved continuation."
        failed != null -> "Review the first failing case's validation and evidence, then rerun the current suite."
        run.resumedFromCheckpoint -> "Run an uninterrupted full qualification for a comparable score."
        else -> null
    }
}

internal fun benchmarkCapabilityLines(run: BenchmarkRun): List<String> {
    val recorded = run.samples.filterNot { it.warmup || it.dispositionOnly }
    val samples = benchmarkIndependentTerminalCases(run.samples)
    val intelligence = benchmarkIntelligenceSummary(run)
    fun axis(label: String, population: List<BenchmarkSample>, observed: (BenchmarkSample) -> Boolean?): String {
        val values = population.map(observed)
        return "$label: ${values.count { it == true }}/${values.count { it != null }} observed · ${values.count { it == null }} unknown"
    }
    val typedObservations = benchmarkIntelligenceEvidence(run).flatMap { it.answerObservations.values }
    val typedLines = if (typedObservations.isNotEmpty()) {
        listOf("Independent answer-value diagnostics: ${typedObservations.count { it.semanticValueMatch == true }}/${typedObservations.count { it.semanticValueMatch != null }} observed · ${typedObservations.count { it.reason == "UNEXPECTED_UNIT" }} matching values with extra units. Original fixture grades retained.")
    } else {
        emptyList()
    }
    return listOf(
        "Original question grades: ${intelligence.correctQuestions ?: "unknown"}/${intelligence.gradedQuestions} graded questions · ${intelligence.uniqueQuestionFamilies} independent task families",
        axis("Tool selection (qualified terminal cases)", samples.filter { it.category == "tools" }) { it.toolAssessment?.toolSelectionCorrect },
        axis("Engineering workflow (recorded evidence scope)", samples.filter { it.evidenceScope == "OFFLINE_ENGINEERING_SIMULATION" || it.engineeringVerification != null }) { it.toolAssessment?.workflowCompleted },
        axis("Visible answer delivery (terminal graded non-tool cases)", samples.filter { it.category != "tools" }) { sample ->
            sample.terminalReceived?.let { it && sample.outputCharacters > 0 }
        },
        "Independent capability population: ${samples.size}/${recorded.size} recorded scored receipts; ${recorded.size - samples.size} excluded (nonterminal, unexecuted or ambiguous evidence).",
        "Evidence classes: ${samples.map { it.evidenceScope }.distinct().sorted().joinToString().ifEmpty { "unknown" }}. Each dimension retains its own population; simulated workflows are not live engineering proof."
    ) + typedLines + benchmarkOutcomeSummary(run).independentEvidence?.workloadEvidence.orEmpty().map { evidence ->
        val label = "${evidence.category} / ${evidence.workload} [${evidence.evidenceScope}]"
        val workflow = if (evidence.category == "tools") {
            " · matching original answer and verified workflow ${evidence.workflowAnswerDelivered}/${evidence.workflowAnswerObserved} observed"
        } else {
            ""
        }
        val efficiency = evidence.verifiedEfficiency?.let { observed ->
            fun number(value: Double?) = value?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "unknown"
            " · verified-delivery timing median ${number(observed.medianEndToEndMs)} ms, p95 ${number(observed.p95EndToEndMs)} ms (n=${observed.timedCases}/${observed.verifiedCases})" +
                " · median recorded rounds ${number(observed.medianRecordedRounds)} (n=${observed.casesWithTerminalRounds})" +
                " · relevant successful calls ${observed.relevantSuccessfulCalls}/${observed.observedSuccessfulCalls} (${observed.casesWithCompleteCallEvidence} cases with complete call evidence)"
        }.orEmpty()
        "$label: strict ${evidence.strictPassed}/${evidence.terminalCases} terminal cases · factual value ${evidence.factualValueMatched}/${evidence.factualValueObserved} observed$workflow$efficiency"
    }
}

internal fun benchmarkTimingLines(run: BenchmarkRun): List<String> = benchmarkMetricResults(listOf(run)).filter {
    it.id in setOf("reference_decode_rate", "raw_reference_decode_rate", "first_visible_text", "raw_first_visible_text")
}.map { metric ->
    val label = when (metric.id) {
        "reference_decode_rate" -> "Qualified reference decode"
        "raw_reference_decode_rate" -> "Raw reference decode"
        "first_visible_text" -> "Qualified first visible text"
        else -> "Raw first visible text"
    }
    fun number(value: Double?) = value?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "unknown"
    "$label: ${number(metric.value)} ${metric.unit} · n=${metric.sampleCount} · sample SD ${number(metric.standardDeviation)} · p95 ${number(metric.p95)}"
}
