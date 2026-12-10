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
import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** This selects a preference for future turns, never the settings of an active run. */
@Composable
internal fun IntelligenceEffortChip(
    effort: IntelligenceEffort?,
    onSelect: (IntelligenceEffort) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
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

/** Update only this active estimate label; this timer never delays or controls inference. */
@Composable
internal fun IntelligenceRunEstimateLabel(run: ActiveAgentRun, modifier: Modifier = Modifier) {
    val estimate = run.intelligenceEstimate ?: return
    val start = run.intelligenceEstimateStartedNanos ?: return
    fun elapsedMillis(): Long = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(0L)
    var elapsed by remember(run.runId, start) { mutableStateOf(elapsedMillis()) }
    LaunchedEffect(run.runId, start) {
        while (true) {
            elapsed = elapsedMillis()
            delay(1000L)
        }
    }
    val accepted = run.acceptedIntelligenceEffort?.let { "${it.title} · " }.orEmpty()
    Text(
        text = accepted + estimate.liveLabel(elapsed),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}
