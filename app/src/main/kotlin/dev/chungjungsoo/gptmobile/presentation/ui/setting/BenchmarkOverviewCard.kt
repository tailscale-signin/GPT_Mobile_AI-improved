package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessStatus
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.primaryFailure
import dev.chungjungsoo.gptmobile.data.benchmark.retryCondition
import dev.chungjungsoo.gptmobile.data.benchmark.unifiedProfileBenchmarkScore
import java.util.Locale

@Composable
internal fun BenchmarkStartPlan(
    plan: BenchmarkPlanPreview,
    setup: BenchmarkSetupInspection?,
    enabled: Boolean,
    onCheckSetup: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Before you run", style = MaterialTheme.typography.titleMedium)
        Text("1. Check configuration and available model files.\n2. Run readiness probes.\n3. Evaluate ${plan.cases} planned cases and save the evidence.", style = MaterialTheme.typography.bodyMedium)
        Text(
            "Readiness includes three successful probes for each of ${plan.schemaContracts} structured-output contracts" +
                (if (plan.hasToolWorkflow) ", plus a tool workflow when supported" else "") +
                ". A text probe and safe compatibility probes may also run. Tool cases can make several model requests, so the total request count is not known in advance.",
            style = MaterialTheme.typography.bodySmall
        )
        val elapsed = plan.previousElapsedMs?.let { "${(it / 1000.0).toInt()} seconds in the previous matching run" } ?: "Unknown until a matching run records complete timing"
        Text("Time: $elapsed", style = MaterialTheme.typography.bodySmall)
        Text("Requests: ${plan.previousPhysicalRequests?.let { "$it recorded in the previous matching run" } ?: "Unknown"}", style = MaterialTheme.typography.bodySmall)
        val cost = if (plan.previousCostMicros != null && !plan.previousCurrency.isNullOrBlank()) {
            "${plan.previousCurrency} ${String.format(Locale.ROOT, "%.4f", plan.previousCostMicros / 1_000_000.0)} estimated for the previous run"
        } else {
            "Unknown; final usage and route-specific prices are required"
        }
        Text("API cost: $cost", style = MaterialTheme.typography.bodySmall)
        if (plan.previousRunId != null) Text("Historical measurements include setup and recorded retries. This run may take longer or cost more; these are not spending limits.", style = MaterialTheme.typography.labelSmall)
        OutlinedButton(onClick = onCheckSetup, enabled = enabled && setup?.checking != true) {
            Text(if (setup?.checking == true) "Checking setup…" else "Check setup")
        }
        Text("Checks the selected configuration and model metadata without generating benchmark answers. Full readiness is measured when the run starts.", style = MaterialTheme.typography.labelSmall)
        setup?.let { observation ->
            val title = when {
                observation.checking -> "Checking this profile"
                observation.configurationPassed -> "Configuration check passed · execution not yet verified"
                else -> "Setup needs attention"
            }
            Text(title, style = MaterialTheme.typography.titleSmall)
            observation.failure?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            observation.receipt?.checks?.filter { it.id in setOf("configuration", "model_header") && it.status != BenchmarkReadinessStatus.NOT_REQUIRED }?.forEach { check ->
                Text("${if (check.id == "model_header") "Model files" else "Profile"}: ${check.status.name.lowercase().replace('_', ' ')}${check.detail?.let { " · $it" }.orEmpty()}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun BenchmarkOverviewRecovery(run: BenchmarkRun, enabled: Boolean, onRepair: (() -> Unit)?) {
    val failure = run.primaryFailure() ?: return
    if (!run.finished) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("What needs attention", style = MaterialTheme.typography.titleMedium)
        Text(failure.message, style = MaterialTheme.typography.bodyMedium)
        Text(failure.retryCondition(), style = MaterialTheme.typography.bodySmall)
        if (onRepair != null) {
            TextButton(onClick = onRepair, enabled = enabled) { Text("Run current suite after repair") }
            Text("Creates a linked attempt using the current profile. Earlier results and their failure remain available.", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun BenchmarkRepeatSummary(run: BenchmarkRun, history: List<BenchmarkRun>, onRepeat: (() -> Unit)?, repeatIssue: String?, enabled: Boolean, onQuickRetest: (() -> Unit)? = null, onMatchedMode: (() -> Unit)? = null, onReasoningTrial: (() -> Unit)? = null, reasoningTrialIssue: String? = null) {
    val matches = history.distinctBy { it.id }.filter { it.id != run.id && benchmarkRepeatComparisonIssue(run, it) == null }
    val scores = (listOf(run) + matches).mapNotNull { unifiedProfileBenchmarkScore(it)?.takeIf { score -> score.comparable }?.overall }.sorted()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Repeatability", style = MaterialTheme.typography.titleMedium)
        if (scores.isEmpty() || matches.isEmpty()) {
            Text("No complete matching repeat yet. Repeating the same test keeps its fixture rotation and settings for a controlled comparison.", style = MaterialTheme.typography.bodySmall)
            history.firstOrNull { it.id != run.id && it.profileUid == run.profileUid && it.executionPolicy == run.executionPolicy }
                ?.let { benchmarkRepeatComparisonIssue(run, it) }
                ?.let { Text("Comparison unavailable: $it", style = MaterialTheme.typography.bodySmall) }
        } else {
            val median = if (scores.size % 2 == 1) scores[scores.size / 2] else (scores[scores.size / 2 - 1] + scores[scores.size / 2]) / 2
            Text("${scores.size} matching runs · median ${String.format(Locale.ROOT, "%.1f", median)}/100 · observed range ${String.format(Locale.ROOT, "%.1f–%.1f", scores.first(), scores.last())}", style = MaterialTheme.typography.bodySmall)
            val elapsed = dev.chungjungsoo.gptmobile.data.benchmark.benchmarkDistribution((listOf(run) + matches).mapNotNull { dev.chungjungsoo.gptmobile.data.benchmark.benchmarkElapsedBetween(it.startedAt, it.endedAt)?.toDouble() })
            if (elapsed.p95 != null && elapsed.median != null) {
                Text(String.format(Locale.ROOT, "End-to-end duration across %d matched runs · median %.1f s · p95 %.1f s", elapsed.count, elapsed.median / 1000, elapsed.p95 / 1000), style = MaterialTheme.typography.bodySmall)
            }
            Text("Includes every complete run with matching test and execution evidence. This observed range is not a confidence interval.", style = MaterialTheme.typography.labelSmall)
        }
        if (onRepeat != null) {
            OutlinedButton(onClick = onRepeat, enabled = enabled && repeatIssue == null) { Text("Repeat same test · Full qualification") }
            Text(repeatIssue ?: "Starts a new billed run with new request identities and the original test manifest.", style = MaterialTheme.typography.labelSmall)
            onMatchedMode?.let { compare ->
                val target = if (run.executionPolicy == dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1) "deterministic" else "intelligent"
                OutlinedButton(onClick = compare, enabled = enabled && repeatIssue == null) { Text("Run same fixtures in $target mode") }
                Text("Change one declared execution policy. Collect at least three independent full runs per mode; exports retain exclusions and observed route/cache strata.", style = MaterialTheme.typography.labelSmall)
            }
            onReasoningTrial?.let { trial ->
                OutlinedButton(onClick = trial, enabled = enabled && reasoningTrialIssue == null) { Text("Repeat with current saved reasoning setting") }
                Text(reasoningTrialIssue ?: "Runs the original fixtures and execution policy with the setting you already saved, including Saved profile settings. Matched results require observed serving routes, controls and cache state; missing evidence is exported as an exclusion. Effective provider behavior remains unverified unless acknowledged.", style = MaterialTheme.typography.labelSmall)
            }
            onQuickRetest?.let { quick ->
                OutlinedButton(onClick = quick, enabled = enabled && repeatIssue == null) { Text("Quick retest") }
                Text("Reuses recent compatible setup after fresh text and schema canaries. If none remains, setup is refreshed. Every scored case runs again; quick results stay separate from full qualification.", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
