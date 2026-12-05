package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.localruntime.OptimizationWorkload
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBenchmarkEngine
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBenchmarkReport
import dev.chungjungsoo.gptmobile.data.voice.workloadRecommendation

@Composable
internal fun VoiceWorkloadRecommendationPanel(report: VoiceSpeechBenchmarkReport) {
    var objective by rememberSaveable(report.startedAtMillis) { mutableStateOf(OptimizationWorkload.BALANCED) }
    val recommendation = report.workloadRecommendation(objective)
    Column(Modifier.testTag("voice_workload_recommendation"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Choose for your listening habits", style = MaterialTheme.typography.titleSmall)
        VoiceChoice("Optimize for", objective.name, OptimizationWorkload.entries.map { it.name to it.label }, { selected ->
            OptimizationWorkload.entries.firstOrNull { it.name == selected }?.let { objective = it }
        })
        Text(objective.description, style = MaterialTheme.typography.bodySmall)
        Text(recommendation.explanation, style = MaterialTheme.typography.bodyMedium)
        recommendation.backend?.let {
            Text("${recommendation.comparableRoutes} matching qualified routes. Voice and processor settings stay as selected; this does not enable fallback.", style = MaterialTheme.typography.bodySmall)
            recommendation.firstAudioMs?.let { value -> Text("Median first audio: ${value.toLong()} ms", style = MaterialTheme.typography.bodySmall) }
            recommendation.sustainedProductionRealTimeFactor?.let { value -> Text("Sustained PCM production: ${"%.2f".format(value)} seconds per second of audio", style = MaterialTheme.typography.bodySmall) }
            recommendation.deviceNanowattHoursPerAudioMinute?.let { value -> Text("Whole-device consumption: ${"%.3f".format(value / 1_000_000)} mWh per audio minute", style = MaterialTheme.typography.bodySmall) }
            if (report.configuration.engine != VoiceSpeechBenchmarkEngine.NATIVE_KOKORO) {
                Text("The SDK route was tested. Physical CPU, GPU or NPU placement remains unobserved.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (objective in setOf(OptimizationWorkload.BATTERY, OptimizationWorkload.BALANCED)) {
            Text("Battery comparisons use observed whole-device consumption across matched completed campaigns, including setup. Background load and counter resolution can affect the result; this is not speech-only energy or automatic processor selection.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
