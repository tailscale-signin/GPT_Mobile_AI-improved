package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun

@Composable
internal fun BenchmarkOutcomeDetails(run: BenchmarkRun, expanded: Boolean = false) {
    val lines = remember(run) { benchmarkOutcomeLines(run) }
    lines.forEachIndexed { index, line -> Text(line, style = if (index == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodySmall) }
    if (expanded) {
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
