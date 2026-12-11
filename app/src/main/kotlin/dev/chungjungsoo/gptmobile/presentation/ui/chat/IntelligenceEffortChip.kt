package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** This selects a preference for future turns, never the settings of an active run. */
@Composable
internal fun IntelligenceEffortChip(
    effort: IntelligenceEffort?,
    onSelect: (IntelligenceEffort) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDeepenLastAnswer: (() -> Unit)? = null
) {
    val current = effort ?: IntelligenceEffort.BALANCED
    var open by rememberSaveable { mutableStateOf(false) }
    AssistChip(
        onClick = { open = true },
        enabled = enabled,
        label = { Text("Intelligence · ${effort?.title ?: "Profile default"}") },
        modifier = modifier
    )
    if (!open) return
    var pending by remember(current) { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Intelligence effort") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(pending.title, style = MaterialTheme.typography.titleLarge)
                Text("Illustrative time target: ${pending.targetLabel}")
                Slider(
                    value = pending.ordinal.toFloat(),
                    onValueChange = { pending = IntelligenceEffort.fromSlider(it.roundToInt()) },
                    valueRange = 0f..IntelligenceEffort.entries.lastIndex.toFloat(),
                    steps = IntelligenceEffort.entries.size - 2
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Instant", style = MaterialTheme.typography.labelMedium)
                    Text("Pro", style = MaterialTheme.typography.labelMedium)
                }
                Text(pending.description)
                if (onDeepenLastAnswer != null) {
                    TextButton(onClick = {
                        onDeepenLastAnswer()
                        open = false
                    }) { Text("Draft deeper follow-up (Deep)") }
                }
                if (effort == null) Text("This conversation retains its existing profile settings until you apply a level.", style = MaterialTheme.typography.bodySmall)
                Text(
                    "Applies to future messages. Actual time depends on the model and task. Required verification, permissions and configured limits are unchanged.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSelect(pending)
                    open = false
                }
            ) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } }
    )
}

/** Only observed active ownership and retained statuses contribute; no combined ETA is inferred. */
internal data class IntelligenceRunProgress(val headline: String, val estimateRun: ActiveAgentRun? = null)

internal fun intelligenceRunProgress(
    runs: List<ActiveAgentRun>,
    statuses: Map<String, String>,
    runningToolIds: Set<String>
): IntelligenceRunProgress? {
    val active = runs.filter { run ->
        val status = statuses[run.runId]
        status !in AgentRunStatus.terminal || status == AgentRunStatus.WAITING_FOR_APPROVAL
    }
    if (active.isEmpty() || active.none { it.acceptedIntelligenceEffort != null }) return null
    val levels = active.map { it.acceptedIntelligenceEffort }.distinct()
    val effort = if (levels.size == 1) requireNotNull(levels.single()).title else "Mixed intelligence settings"

    fun stage(run: ActiveAgentRun): String {
        val status = statuses[run.runId]
        return when {
            status == AgentRunStatus.WAITING_MEMORY -> "Waiting for available memory"
            status == AgentRunStatus.WAITING_FOR_APPROVAL -> "Waiting for your choice"
            status == AgentRunStatus.WAITING_PROVIDER_LIMIT -> "Waiting to resume"
            status == AgentRunStatus.WAITING_REMOTE_JOB -> "Waiting for the remote job"
            status == AgentRunStatus.QUEUED -> "Queued"
            status != AgentRunStatus.RUNNING -> "Awaiting run status"
            run.phase == LocalInferencePhase.CANCELLING -> "Stopping local inference"
            run.phase == LocalInferencePhase.RESETTING -> "Resetting local inference"
            run.phase == LocalInferencePhase.QUEUED -> "Waiting for local inference"
            run.runId in runningToolIds -> "Using tools"
            run.combinedStage != null -> run.combinedStage.label
            run.phase == LocalInferencePhase.INSPECTING -> "Inspecting local model"
            run.phase == LocalInferencePhase.LOADING -> "Loading local model"
            run.phase == LocalInferencePhase.PREFILL -> "Processing prompt"
            run.phase == LocalInferencePhase.GENERATING -> "Generating"
            else -> "Running"
        }
    }

    if (active.size > 1) {
        val stages = active.map(::stage).distinct()
        val summary = stages.singleOrNull() ?: "Mixed stages"
        return IntelligenceRunProgress("$effort · ${active.size} active runs · $summary · ETA unavailable")
    }

    val run = active.single()
    val mayEstimate = statuses[run.runId] == AgentRunStatus.RUNNING &&
        run.phase !in setOf(LocalInferencePhase.QUEUED, LocalInferencePhase.CANCELLING, LocalInferencePhase.RESETTING) &&
        run.combinedStage == null &&
        run.intelligenceForecast != null &&
        run.intelligenceEstimateStartedNanos != null
    return IntelligenceRunProgress(
        "$effort · ${stage(run)}" + if (mayEstimate) "" else " · ETA unavailable",
        run.takeIf { mayEstimate }
    )
}

/** An invalidated historical range never survives merely because the active run is unchanged. */
internal fun intelligenceRunEstimateText(progress: IntelligenceRunProgress, elapsedMillis: Long): String {
    val run = progress.estimateRun ?: return progress.headline
    val estimate = run.intelligenceForecast?.currentEstimate()
    return progress.headline + " · " + (estimate?.liveLabel(elapsedMillis) ?: "ETA unavailable")
}

/** The optional display timer never delays or controls inference. */
@Composable
internal fun IntelligenceRunEstimateLabel(progress: IntelligenceRunProgress, modifier: Modifier = Modifier) {
    val run = progress.estimateRun
    val forecast = run?.intelligenceForecast
    val start = run?.intelligenceEstimateStartedNanos
    if (run == null || forecast == null || start == null) {
        Text(
            text = progress.headline,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier
        )
        return
    }
    fun elapsedMillis(): Long = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(0L)
    var elapsed by remember(run.runId, start, forecast) { mutableStateOf(elapsedMillis()) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(run.runId, start, forecast, lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                elapsed = elapsedMillis()
                delay(1000L)
            }
        }
    }
    Text(
        text = intelligenceRunEstimateText(progress, elapsed),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}
