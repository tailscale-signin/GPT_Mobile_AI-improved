package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeQualificationResult
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeTrial
import dev.chungjungsoo.gptmobile.data.localruntime.phoneOptimizationSummary
import dev.chungjungsoo.gptmobile.data.localruntime.phoneWorkloadRecommendation

@Composable
internal fun PhoneOptimizationPanel(
    preview: PhoneOptimizationPreview?,
    hardware: DeviceHardwareState,
    trials: List<RuntimeTrial>,
    qualifications: List<RuntimeQualificationResult>,
    canStart: Boolean,
    start: () -> Unit,
    refreshHardware: () -> Unit
) {
    Column(Modifier.fillMaxWidth().testTag("phone_optimization"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(hardware.summary(), style = MaterialTheme.typography.bodySmall)
        if (!hardware.telemetryAvailable) {
            Text("Waiting for readings: ${hardware.unavailableReadings.joinToString(", ")}. Comparison and optional preparation wait until these readings are available.", style = MaterialTheme.typography.bodySmall)
        } else if (!hardware.allowsOptionalWork) {
            Text("Let the phone cool, charge it if needed, and review Battery Saver before measuring.", style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = refreshHardware) { Text("Refresh hardware readings") }
        if (preview != null) {
            Text("2. Review this comparison", style = MaterialTheme.typography.titleSmall)
            Text("Goal: ${preview.workload.label}", style = MaterialTheme.typography.bodyMedium)
            Text("${preview.candidates.size} configurations · ${preview.plannedTrials} initial trials, including warm-up · up to ${preview.maximumMinutes} minutes after resource admission", style = MaterialTheme.typography.bodySmall)
            preview.candidates.forEach { candidate ->
                Text("${candidate.label} · ${candidate.spec.maxTokens} context tokens", style = MaterialTheme.typography.bodySmall)
            }
            if (preview.omittedCandidates > 0) Text("${preview.omittedCandidates} additional configurations are outside this bounded comparison. Compare one processor at a time to measure its tuning choices.", style = MaterialTheme.typography.bodySmall)
            if (preview.sustained) Text("Sustained mode adds three 15-minute blocks per configuration. Stop is available throughout; completed trials stay saved.", style = MaterialTheme.typography.bodySmall)
            Text("NPU uses its native sampler; other processors use the controlled benchmark sampler. Different sampler cohorts do not establish a processor-only speedup.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = start, enabled = canStart && hardware.allowsOptionalWork, modifier = Modifier.testTag("start_phone_optimization")) {
                Text(if (preview.sustained) "Start sustained measurement" else "Start quick measurement")
            }
            val summary = phoneOptimizationSummary(preview.keys.toSet(), trials, qualifications)
            Text("3. Review matching evidence", style = MaterialTheme.typography.titleSmall)
            Text("${summary.completed} completed · ${summary.failed} failed · ${summary.interrupted} unfinished · ${summary.measuredPlans} measured configurations", style = MaterialTheme.typography.bodySmall)
            Text(summary.nextStep, style = MaterialTheme.typography.bodySmall)
            Text("Qualified configurations: ${summary.qualifiedPlans} · with measured energy: ${summary.energyMeasuredPlans}. Quick results never turn on automatic processor switching.", style = MaterialTheme.typography.bodySmall)
            val recommendation = phoneWorkloadRecommendation(preview.workload, preview.keys, trials, qualifications)
            Text(recommendation.explanation, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("phone_workload_recommendation"))
            recommendation.selected?.let { selected ->
                val candidate = preview.keys.indexOf(selected.key).takeIf { it >= 0 }?.let { preview.candidates.getOrNull(it) }
                candidate?.let { Text(it.label, style = MaterialTheme.typography.bodySmall) }
                Text("${recommendation.comparablePlans} comparable qualified configurations. Your saved processor and fallback choices are unchanged.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
