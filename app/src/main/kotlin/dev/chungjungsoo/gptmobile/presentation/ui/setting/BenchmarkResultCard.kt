package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMetricResult
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStopOrigin
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkTaskEfficiency
import dev.chungjungsoo.gptmobile.data.benchmark.DynamicScoreEngine
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkCoverage
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkObservedConditions
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkTaskEfficiency

/** The current attempt and any retained qualified population keep separate identities. */
@Composable
internal fun BenchmarkResultCard(result: BenchmarkResultPresentation) {
    val run = result.latestRun
    val efficiency = remember(run) { run?.let(::benchmarkTaskEfficiency) }
    var expanded by remember(result.identity, run?.id, result.latestQueueItem?.runId) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(result.profileName, style = MaterialTheme.typography.titleMedium)
            Text("Latest attempt: ${benchmarkAttemptStatus(run, result.status)}", style = MaterialTheme.typography.titleSmall)
            Text("${run?.model ?: result.latestQueueItem?.profile?.model ?: "No recorded attempt"} · ${benchmarkResultDate(run?.startedAt ?: result.latestQueueItem?.startedAt)}", style = MaterialTheme.typography.labelMedium)
            Text("${result.mode.label} · ${result.executionPolicy?.label ?: "Unknown request policy (historical)"}", style = MaterialTheme.typography.labelSmall)
            run?.let { BenchmarkOutcomeDetails(it) }
            if (result.setupFailure != null) {
                Text("Setup failed before benchmark cases started.", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
                Text("Readiness requests are recorded separately. Model quality and speed have not been measured.", style = MaterialTheme.typography.bodySmall)
            }
            BenchmarkRuntimeSummary(run)
            run?.let {
                BenchmarkPreparationDetails(it)
                BenchmarkSetupReuseDetails(it)
            }
            if (result.mode == BenchmarkMode.GITHUB_INTEGRATION) {
                val offlineContract = run?.samples?.count { it.workload == "github_ai_fixture_v1" } ?: 0
                val simulatedEngineering = run?.samples?.count { it.workload == "github_engineering_fixture_v1" } ?: 0
                Text(
                    "Offline GitHub audit: $offlineContract tool-contract cases and $simulatedEngineering " +
                        "simulated multi-step engineering cases recorded. Real Copilot cloud jobs, " +
                        "GitHub writes, CI and device recovery are NOT verified by these scores.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            val ranked = result.attemptScore?.takeIf { it.verified && it.overall?.isFinite() == true }
            Text(
                if (result.setupFailure != null) {
                    "Not measured · Unranked"
                } else if (ranked == null) {
                    "Provisional · Unranked"
                } else {
                    "Verified overall score"
                },
                style = MaterialTheme.typography.titleSmall
            )
            Text("Overall: ${ranked?.overall?.let { benchmarkMetricText(it, "/ 100", 1) } ?: "Not available"}", style = MaterialTheme.typography.bodyMedium)
            BenchmarkIntelligenceHeadline(result)
            result.scenarios?.takeIf { it.planned > 0 }?.let { scenarios ->
                Text("Diagnostic scenario pass rate: ${benchmarkMetricText(scenarios.passPercent, "%", 1)} (${scenarios.passed}/${scenarios.graded} graded scenarios; ${scenarios.planned} planned)", style = MaterialTheme.typography.bodySmall)
            }
            if (run != null) {
                val coverage = benchmarkCoverage(run)
                val planned = if (coverage.plannedKnown) coverage.planned.toString() else "unknown"
                Text("Planned $planned · executed ${coverage.executed} · passed ${coverage.passed} · failed ${coverage.failed} · skipped ${coverage.skipped}", style = MaterialTheme.typography.bodySmall)
                if (coverage.canceled > 0 || coverage.notStarted > 0) Text("Canceled ${coverage.canceled} · no fixture attempt ${coverage.notStarted}", style = MaterialTheme.typography.bodySmall)
                val delivery = result.attemptMetrics.firstOrNull { it.id == "delivery_completion" }
                if (delivery != null && delivery.denominator > 0) {
                    Text("Delivery: ${delivery.numerator}/${delivery.denominator} requests · $planned planned cases", style = MaterialTheme.typography.bodySmall)
                }
                efficiency?.let { BenchmarkTaskEfficiencyDetails(it) }
            } else {
                Text("Attempt coverage: not recorded", style = MaterialTheme.typography.bodySmall)
            }
            val lastFailure = run?.samples?.lastOrNull { !it.dispositionOnly && (it.failure != null || it.failureCategory != null) }
            val failure = result.failure
            if (run?.cancellationOrigin == BenchmarkStopOrigin.USER_STOP) {
                Text("Stopped by you. Retained evidence stays available; unstarted cases are not failed answers.", style = MaterialTheme.typography.bodySmall)
            } else if (failure != null || lastFailure != null || run?.stoppedReason != null) {
                Text("Current failure stage: ${failure?.stage ?: lastFailure?.runtimeStage ?: "Not recorded"} · ${failure?.code ?: lastFailure?.failureCategory ?: "No recorded code"}", color = MaterialTheme.colorScheme.error)
                (failure?.message ?: lastFailure?.error ?: run?.stoppedReason)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            result.lastVerified?.let { verified ->
                Text("Last verified result: ${benchmarkResultDate(result.verifiedAt)} · ${verified.resultId}", style = MaterialTheme.typography.labelSmall)
            }
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide details" else "Advanced evidence") }
            if (expanded) BenchmarkResultDetails(result, efficiency)
        }
    }
}

@Composable
internal fun BenchmarkPreparationDetails(run: BenchmarkRun) {
    benchmarkPreparationLines(run).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun BenchmarkRuntimeSummary(run: BenchmarkRun?, expanded: Boolean = false) {
    if (run == null) {
        if (!expanded) Text("Actual runtime: not recorded", style = MaterialTheme.typography.labelMedium)
        return
    }
    if (!run.local) {
        if (!expanded) Text("Remote provider: ${run.provider}", style = MaterialTheme.typography.labelMedium)
        return
    }
    val receipts = run.samples.flatMap { it.runtimeExecutions }
    val loads = receipts.mapNotNull { it.engineLoad }.distinctBy { it.receiptId }
    val requested = loads.map { it.requestedBackend }.distinct().joinToString().ifBlank { run.runtimeSnapshot?.preferredBackend?.name ?: "Not recorded" }
    if (expanded) Text("Requested engine/backend: $requested · profile accelerator ${run.requestedAccelerator ?: "Not recorded"}", style = MaterialTheme.typography.labelMedium)
    val actual = receipts.filter { it.knownDispatched }.mapNotNull { it.engineLoad?.actualBackend }.distinct()
    if (!expanded) Text("Actual executed backend: ${actual.joinToString().ifBlank { "Not confirmed by a native receipt" }}", style = MaterialTheme.typography.labelMedium)
    if (expanded && actual.isNotEmpty()) Text("Engine snapshot: ${run.runtimeSnapshot?.backend?.name ?: "Not recorded"}", style = MaterialTheme.typography.labelSmall)
    if (expanded && actual.isEmpty() && (run.backend != null || run.accelerator != null)) Text("Historical runtime report: ${listOfNotNull(run.backend, run.accelerator).joinToString(" / ")}", style = MaterialTheme.typography.bodySmall)
    val versions = loads.map { it.runtimeRevision }.filter { it.isNotBlank() }.distinct()
    if (expanded && versions.isNotEmpty()) Text("Runtime revision: ${versions.joinToString()}", style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun BenchmarkResultDetails(result: BenchmarkResultPresentation, efficiency: BenchmarkTaskEfficiency?) {
    val run = result.latestRun
    run?.let { BenchmarkOutcomeDetails(it, expanded = true) }
    BenchmarkRuntimeSummary(run, expanded = true)
    efficiency?.let { BenchmarkTaskEfficiencyDetails(it, expanded = true) }
    run?.let { recorded ->
        val coverage = benchmarkCoverage(recorded)
        Text("Admitted ${coverage.admitted} · terminal observed ${coverage.terminalized} · passed ${coverage.passed} · failed ${coverage.failed} · partial ${coverage.partial} · blocked ${coverage.blocked} · skipped ${coverage.skipped} · pending ${if (coverage.plannedKnown) coverage.pending else "unknown"}", style = MaterialTheme.typography.bodySmall)
        Text("Canceled ${coverage.canceled} · no fixture attempt ${coverage.notStarted}. Cases without a fixture attempt are a subset of recorded outcomes; pending planned cases are separate.", style = MaterialTheme.typography.bodySmall)
        Text("Unknown observations: admission ${coverage.admissionUnknown} · execution ${coverage.executionUnknown} · terminal ${coverage.terminalUnknown}", style = MaterialTheme.typography.bodySmall)
    }
    val metrics = result.attemptMetrics.associateBy { it.id }
    fun ratio(id: String) = metrics[id]?.let { "${benchmarkMetricText(it.value, "%", 1)} (${it.numerator}/${it.denominator})" } ?: "Not measured"
    Text("Answer accuracy ${ratio("answer_correctness")} · delivery ${ratio("delivery_completion")}", style = MaterialTheme.typography.bodySmall)
    metrics["planned_task_success"]?.let { progress ->
        Text(benchmarkPlanCompletionDescription(progress), style = MaterialTheme.typography.bodySmall)
    }
    Text("Answer accuracy here follows the retained fixture grade policy. Per-question semantic intelligence is reported separately.", style = MaterialTheme.typography.labelSmall)
    Text("Raw reference decode rate: ${benchmarkMetricText(metrics["raw_reference_decode_rate"]?.value, "reference text units/s", 1)} · first visible text ${benchmarkMetricText(metrics["raw_first_visible_text"]?.value, "ms", 0)}", style = MaterialTheme.typography.bodySmall)
    Text("Provider-reported decode rate: ${benchmarkMetricText(metrics["raw_reported_provider_decode_rate"]?.value, "provider tokens/s", 1)}", style = MaterialTheme.typography.bodySmall)
    val nativeRate = metrics["raw_native_decode_rate"]
    val nativeRateText = if (nativeRate?.applicable == false || run?.local == false) "Not applicable to remote provider execution" else benchmarkMetricText(nativeRate?.value, "tokens/s", 1)
    Text("Raw native rate (model tokenizer): $nativeRateText", style = MaterialTheme.typography.bodySmall)
    val qualified = result.attemptScore?.takeIf { it.verified }
    Text("Qualified timing for this attempt: ${qualified?.speed?.let { benchmarkMetricText(it, "reference text units/s", 1) } ?: "Not qualified"}", style = MaterialTheme.typography.bodySmall)
    if (qualified == null) Text(result.attemptScore?.explanation ?: "Timing qualification is not available for this attempt and measurement policy.", style = MaterialTheme.typography.bodySmall)
    BenchmarkIntelligenceDetails(result)
    BenchmarkPerformanceDetails(result.performance)
    BenchmarkCleanupMemoryDetails(result.cleanupMemory)
    run?.let {
        BenchmarkConfigurationDetails(it)
        BenchmarkFixtureTimeline(it)
        BenchmarkConditionsSummary(it)
    }
    if (result.attemptMetrics.isEmpty()) Text("No measured metric population is available for this attempt.")
    result.attemptMetrics.forEach { BenchmarkMetricDetails(it) }
    run?.let {
        Text("Attempt: ${it.id}\nConfiguration: ${it.configKey}\nSuite ${it.suiteVersion} · measurement ${it.measurementVersion} · scoring ${it.scoringVersion}", style = MaterialTheme.typography.labelSmall)
        Text("Comparison context: ${DynamicScoreEngine.cohort(it)}", style = MaterialTheme.typography.labelSmall)
        val last = it.samples.lastOrNull()
        last?.let { sample ->
            Text("Latest recorded case: ${sample.label} · ${sample.outcome.name.lowercase()}", style = MaterialTheme.typography.titleSmall)
            if (it.mode == BenchmarkMode.GITHUB_INTEGRATION) {
                Text(
                    "Evidence class: ${sample.evidenceScope} · " +
                        "${sample.toolAssessment?.workflowCompleted?.let { finished -> if (finished) "simulator workflow complete" else "simulator workflow incomplete" } ?: "workflow grade not recorded"}",
                    style = MaterialTheme.typography.labelSmall
                )
            }
            Text(
                "${benchmarkDispatchDescription(sample)} · cache ${sample.cacheRegime.replace('_', ' ')}",
                style = MaterialTheme.typography.labelSmall
            )
            sample.validation?.let { validation ->
                fun observation(value: Boolean?) = when (value) {
                    true -> "pass"
                    false -> "fail"
                    null -> "not measured"
                }
                Text("Accepted grade: ${if (validation.gradePassed) "pass" else "fail"} · factual ${observation(validation.factualCorrect)} · units ${observation(validation.unitsCompliant)} · format ${observation(validation.formatCompliant)} · length ${observation(validation.lengthCompliant)} · tool ${observation(validation.toolExecutionSuccessful)}", style = MaterialTheme.typography.bodySmall)
                if (validation.reasons.isNotEmpty()) Text(validation.reasons.joinToString("; "), style = MaterialTheme.typography.bodySmall)
            }
            if (it.local) {
                Text("Native decode rate: ${benchmarkMetricText(sample.nativeMetrics?.takeIf { it.isValid }?.decodeTokensPerSecond, "model tokenizer tokens/s")} · scope ${sample.nativeMetricScope}", style = MaterialTheme.typography.bodySmall)
                Text("Native tokenizer rates describe this runtime measurement; they are separate from reference text units and answer quality.", style = MaterialTheme.typography.labelSmall)
            } else {
                Text("Native device decode metrics: not applicable to remote provider execution.", style = MaterialTheme.typography.bodySmall)
            }
            val cleanup = sample.runtimeCleanup
            Text(
                "Cleanup: ${when {
                    cleanup == null -> "Not recorded"
                    cleanup.safeForSuccessor -> "Confirmed safe for the next request"
                    else -> cleanup.failureReason ?: "Awaiting required confirmation"
                }}",
                style = MaterialTheme.typography.bodySmall
            )
            if (cleanup?.terminationRequested == true) {
                Text(
                    "Worker termination requested · exit ${when (cleanup.workerExitConfirmed) {
                        true -> "confirmed (${cleanup.workerExitEvidence ?: "evidence not labeled"})"
                        false -> "not confirmed"
                        null -> "unknown"
                    }}",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        if (it.mode == BenchmarkMode.CPU_EXPERIMENT) BenchmarkCpuTrialDetails(it)
    }
    result.retainedScore?.takeIf { stored -> stored.sourceRunIds != listOf(run?.id) }?.let { stored ->
        Text("Retained scored population · ${stored.resultId}", style = MaterialTheme.typography.titleSmall)
        Text("These retained source runs have a separate population from the latest attempt: ${stored.sourceRunIds.joinToString()}", style = MaterialTheme.typography.bodySmall)
        stored.metrics.forEach { BenchmarkMetricDetails(it) }
    }
}

@Composable
private fun BenchmarkMetricDetails(metric: BenchmarkMetricResult) {
    val label = if (metric.id == "planned_task_success") "strict planned task success" else metric.id.replace('_', ' ')
    val value = if (metric.applicable == false) "Not applicable" else benchmarkMetricText(metric.value, metric.unit)
    Text("$label: $value", style = MaterialTheme.typography.titleSmall)
    val planned = if (metric.plannedKnown) metric.planned.toString() else "not recorded"
    val ratio = when {
        metric.applicable == false -> "no applicable population"
        metric.id == "planned_task_success" && !metric.plannedKnown -> "planned population unavailable"
        else -> "${metric.numerator}/${metric.denominator}"
    }
    Text("$ratio · planned $planned · ${metric.population} · ${metric.uniqueFixtureCount} unique fixtures · ${metric.runCount} runs · ${metric.aggregation} · ${metric.policyVersion}", style = MaterialTheme.typography.bodySmall)
    if (metric.sourceCohortIds.isNotEmpty()) Text("Source cohorts: ${metric.sourceCohortIds.joinToString()}", style = MaterialTheme.typography.labelSmall)
    if (metric.exclusions.isNotEmpty()) Text("Excluded: ${metric.exclusions.entries.joinToString { "${it.key.lowercase()} ${it.value}" }}", style = MaterialTheme.typography.bodySmall)
    metric.rootIncidentCount?.let { Text("$it root incidents · ${metric.affectedCaseCount} affected cases", style = MaterialTheme.typography.bodySmall) }
    Text("Runs: ${metric.sourceRunIds.joinToString()}\nAttempts: ${metric.sourceAttemptIds.joinToString().ifBlank { "Historical identifiers unavailable" }}\nMeasured: ${benchmarkResultDate(metric.timestamp)}", style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun BenchmarkCpuTrialDetails(run: BenchmarkRun) {
    Text("CPU thread comparison", style = MaterialTheme.typography.titleSmall)
    Text("Device experiments keep cold and cache-hot trials separate and do not change ordinary model quality scores.", style = MaterialTheme.typography.bodySmall)
    run.samples.forEach { sample ->
        val configuration = sample.runtimeExecution?.configuration
        val trial = configuration?.experiment
        Text("${sample.label}: ${sample.outcome.name.lowercase()} · requested threads ${trial?.threadCount ?: "not recorded"} · observed threads ${configuration?.cpuThreads ?: "not recorded"} · ${trial?.cacheRegime ?: "cache regime not recorded"} · reused prompt tokens ${configuration?.reusedPromptTokens ?: "not measured"} · generation ${benchmarkMetricText(sample.generationDurationMs?.toDouble(), "ms", 0)}", style = MaterialTheme.typography.bodySmall)
    }
}

/** Bounded, opt-in timeline for each measured fixture; the full receipt list is exported. */
@Composable
internal fun BenchmarkFixtureTimeline(run: BenchmarkRun) {
    val samples = remember(run) { run.samples.filter { it.fixtureCallReceipts.isNotEmpty() } }
    if (samples.isEmpty()) return
    var expanded by remember(run.id) { mutableStateOf(false) }
    var selected by remember(run.id) { mutableStateOf<String?>(null) }
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "Hide tool execution timeline" else "Tool execution timeline · ${samples.sumOf { it.fixtureCallReceipts.size }} requests")
    }
    if (expanded) {
        samples.forEach { sample ->
            val receipts = sample.fixtureCallReceipts
            TextButton(onClick = { selected = if (selected == sample.testId) null else sample.testId }) {
                Text("${sample.label} · ${receipts.size} requests · ${sample.outcome.name.lowercase()}")
            }
            if (selected == sample.testId) {
                if (sample.firstPublicProgressMs != null || sample.firstFinalAnswerMs != null) {
                    Text("First progress: ${sample.firstPublicProgressMs?.let { "$it ms" } ?: "not observed"} · first final answer: ${sample.firstFinalAnswerMs?.let { "$it ms" } ?: "not observed"}", style = MaterialTheme.typography.bodySmall)
                }
                val modelIds = sample.rounds.flatMap { it.reportedModelIds }.distinct()
                Text("Provider-reported model: ${modelIds.joinToString().ifBlank { "not observed" }} · immutable serving revision not established", style = MaterialTheme.typography.labelSmall)
                sample.rounds.take(16).forEach { round ->
                    if (round.requestSettings.isNotEmpty() || round.cacheObservations.isNotEmpty()) {
                        Text("Round ${round.round + 1}: ${round.requestSettings.size} adapter settings observations · ${round.cacheObservations.size} cache observations · settings confirmation ${if (round.settingsConfirmedByProvider == true) "reported" else "unknown"}", style = MaterialTheme.typography.labelSmall)
                    }
                    if (round.providerTimingObservations.isNotEmpty()) {
                        Text("Round ${round.round + 1}: ${round.elapsedMs?.let { "$it ms" } ?: "elapsed unknown"} · ${round.providerTimingObservations.size} transport observations", style = MaterialTheme.typography.labelSmall)
                    }
                }
                sample.assistedOutcome?.let { outcome ->
                    Text("Assisted delivery: ${if (outcome.deliveredAnswerMatches) "verified" else "not verified"} · format correction ${if (outcome.correctedFormat) "applied" else "not applied"} · raw grade unchanged", style = MaterialTheme.typography.bodySmall)
                }
                if (sample.fixtureReplayReceipts.isNotEmpty()) {
                    val projected = sample.fixtureReplayReceipts.sumOf { it.projectedResults }
                    val characters = sample.fixtureReplayReceipts.sumOf { it.originalCharacters - it.projectedCharacters }
                    Text("Replay projection: $projected repeated error bodies, $characters fewer projected characters (not measured token savings)", style = MaterialTheme.typography.labelSmall)
                }
                receipts.groupingBy { it.disposition }.eachCount().forEach { (status, count) ->
                    Text("${status.replace('_', ' ').lowercase()}: $count", style = MaterialTheme.typography.labelSmall)
                }
                receipts.take(32).forEach { receipt ->
                    Text("#${receipt.ordinal} · round ${receipt.round + 1} · ${receipt.toolName ?: "unrecognized tool"} · ${receipt.disposition.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
                    val details = listOfNotNull(
                        receipt.errorCode,
                        receipt.schemaValid?.let { "schema ${if (it) "valid" else "invalid"}" },
                        receipt.missingFields.takeIf { it.isNotEmpty() }?.joinToString(prefix = "missing: "),
                        receipt.unexpectedFieldCount?.takeIf { it > 0 }?.let { "$it unexpected fields" }
                    )
                    if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                }
                if (receipts.size > 32) Text("Showing the first 32 requests. Export results for all ${receipts.size} receipts.", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
internal fun BenchmarkConditionsSummary(run: BenchmarkRun) {
    val conditions = remember(run) { benchmarkObservedConditions(run) }
    if (conditions.minimumBatteryPercent != null && conditions.minimumBatteryPercent <= 15) {
        Text("Low battery observed (${conditions.minimumBatteryPercent}%). Treat performance measurements as condition-dependent.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (conditions.maximumThermalStatus != null && conditions.maximumThermalStatus >= 3) {
        Text("Severe or higher Android thermal status observed; timing may not be comparable to cool-device runs.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    conditions.peakPssKb?.let { Text("Peak sampled client PSS: $it KiB · ${conditions.cleanupPssChangesKb.size} matched before/after cleanup observations. Memory changes alone do not establish a leak.", style = MaterialTheme.typography.labelSmall) }
}
