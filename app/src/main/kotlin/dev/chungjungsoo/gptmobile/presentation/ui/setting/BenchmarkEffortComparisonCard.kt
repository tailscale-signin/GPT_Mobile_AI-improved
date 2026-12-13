package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEffortComparison

@Composable
internal fun BenchmarkEffortComparisonCard(comparison: BenchmarkEffortComparison?, enabled: Boolean, onRun: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Compare Instant–PRO", style = MaterialTheme.typography.titleMedium)
            Text("Run the same Standard tasks five times on this saved profile, once per effort level. The profile, reasoning permission and task set stay fixed. Normal provider charges apply.", style = MaterialTheme.typography.bodySmall)
            FilledTonalButton(onClick = onRun, enabled = enabled) { Text("Compare all five effort levels") }
            comparison?.let { result ->
                Text(if (result.allFiveLevelsComplete) "All five levels completed" else "Comparison in progress or incomplete", style = MaterialTheme.typography.titleSmall)
                result.observations.forEach { observation ->
                    Text("${observation.effort.title}: ${observation.passed}/${observation.planned} passed · ${observation.executed} executed · ${observation.physicalRequests} requests", style = MaterialTheme.typography.bodyMedium)
                    val elapsed = observation.allInElapsedMs?.let { "${it / 1000.0}s total" } ?: "Time not fully measured"
                    val cost = observation.estimatedCostMicros?.let { "${observation.currency.orEmpty()} ${it / 1_000_000.0} estimated" } ?: "Cost not fully measured"
                    Text("$elapsed · $cost", style = MaterialTheme.typography.bodySmall)
                    observation.serializedReasoningControls.takeIf { it.isNotEmpty() }?.let { Text("Sent reasoning controls: ${it.joinToString()}", style = MaterialTheme.typography.labelSmall) }
                    observation.limitations.forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
                }
                result.limitations.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(result.scope, style = MaterialTheme.typography.labelSmall)
                Text("Full measurements and comparison limits are included in benchmark export.", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
