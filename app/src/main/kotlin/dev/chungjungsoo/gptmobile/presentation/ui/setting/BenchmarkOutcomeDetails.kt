package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkAcceptanceTargets
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkOutcomeSummary
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

@Composable
internal fun BenchmarkOutcomeDetails(run: BenchmarkRun, expanded: Boolean = false) {
    val outcome = remember(run) { benchmarkOutcomeSummary(run) }
    val lines = remember(run) { benchmarkOutcomeLines(run, outcome) }
    lines.forEachIndexed { index, line -> Text(line, style = if (index == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodySmall) }
    if (expanded) {
        val targets = remember(run) { benchmarkAcceptanceTargets(run, outcome) }
        if (targets != null) {
            Text("Benchmark targets", style = MaterialTheme.typography.titleSmall)
            if (targets["evidenceBound"] != JsonPrimitive(true)) {
                Text("A completed full qualification with matching build and fixture evidence is required.", style = MaterialTheme.typography.bodySmall)
            } else {
                benchmarkTargetLabels.forEach { (key, label) ->
                    val metric = targets[key] as? JsonObject ?: return@forEach
                    val passed = (metric["met"] as? JsonPrimitive)?.booleanOrNull
                    val count = (metric["count"] as? JsonPrimitive)?.intOrNull
                    val total = (metric["plannedOrObserved"] as? JsonPrimitive)?.intOrNull
                    val goal = (metric["minimumPercent"] as? JsonPrimitive)?.intOrNull
                    val detail = if (passed == null || count == null || total == null || goal == null) {
                        "Insufficient evidence"
                    } else {
                        "$count/$total · goal $goal% · ${if (passed) "met" else "missed"}"
                    }
                    Text("$label · $detail", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val capabilities = remember(run) { benchmarkCapabilityLines(run) }
        Text("Independent capability observations", style = MaterialTheme.typography.titleSmall)
        capabilities.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        val timing = remember(run) { benchmarkTimingLines(run) }
        timing.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text("Qualified timing requires a compliant original answer. Raw timing includes failed or partial answers; a single observation has no measured variation.", style = MaterialTheme.typography.labelSmall)
        run.bookkeeping?.phases?.forEach { (phase, measurement) ->
            Text("${phase.replace('_', ' ')}: ${measurement.count} observations · total ${benchmarkMetricText(measurement.totalMs, "ms", 1)} · sample SD ${benchmarkMetricText(measurement.standardDeviationMs, "ms", 1)}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

private val benchmarkTargetLabels = mapOf(
    "strictSuccess" to "Strict case success",
    "engineeringStrict" to "Strict engineering workflows",
    "engineeringDelivered" to "Verified engineering deliveries",
    "relevantSuccessfulCalls" to "Relevant successful calls",
    "firstPassTools" to "First-pass tool workflows",
    "qualifiedSpeed" to "Qualified speed cases"
)
