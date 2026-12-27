package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.openrouter.BatchMeta
import dev.chungjungsoo.gptmobile.data.openrouter.batchRefreshDelay
import dev.chungjungsoo.gptmobile.data.openrouter.finished
import dev.chungjungsoo.gptmobile.data.openrouter.processed
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterSettingsViewModel
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private class BatchResults(val json: String, val originals: Map<String, String>)

@Composable
internal fun BatchJobs(
    state: OpenRouterWorkspaceState,
    vm: OpenRouterSettingsViewModel,
    level: Int,
    enabled: Boolean,
    stage: (String) -> Unit,
    create: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val revision = state.revision ?: return
    val haptics = LocalHapticFeedback.current
    var reading by remember(revision) { mutableStateOf(false) }
    var unavailable by remember(revision) { mutableStateOf(false) }
    var results by remember(revision) { mutableStateOf<BatchResults?>(null) }
    var pending by remember(revision) { mutableStateOf<BatchMeta?>(null) }
    val paused by rememberUpdatedState(reading || results != null || pending != null)
    val active = state.batches.firstOrNull { !it.finished }
    val failures = state.batches.firstOrNull { it.status == "completed" && it.failedRequests > 0 }
    val explore: (BatchMeta) -> Unit = { job ->
        if (!reading) {
            reading = true
            unavailable = false
            scope.launch {
                try {
                    val json = vm.exportBatch(job.id)
                    val originals = if (json != null) vm.batchOriginals(job.id) else emptyMap()
                    if (json != null && vm.state.value.revision == revision && vm.state.value.unlocked && job in vm.state.value.batches) {
                        results = BatchResults(json, originals)
                    } else {
                        unavailable = true
                    }
                } finally {
                    reading = false
                }
            }
        }
    }
    LaunchedEffect(owner, revision, enabled) {
        if (!enabled) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var idle = 0
            var last = vm.state.value.batches
            while (isActive) {
                val current = vm.state.value
                if (current.revision != revision || !current.unlocked || current.stale) break
                if (!paused && !current.batchLoading && !current.batchUnconfirmed) {
                    if (last.any { old -> !old.finished && current.batches.any { it.id == old.id && it.finished } }) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                    idle = if (last == current.batches) idle + 1 else 0
                    last = current.batches
                    if (current.batchUpdatedAt == null || last.any { !it.finished } || current.batchError) vm.refreshBatches()
                }
                delay(batchRefreshDelay(idle, current.batchError))
            }
        }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.batchNotice?.let { notice -> item { Text(notice, color = batchAccent()) } }
        if (state.batchError || unavailable) {
            item {
                Text(if (unavailable) "Couldn’t verify the complete results. Refresh Jobs and try again." else "Couldn’t update jobs. Check your connection.", color = MaterialTheme.colorScheme.error)
            }
        }
        if (state.batchUnconfirmed) {
            item {
                Text("Check your account for the last request. Refresh manually before reviewing any remaining prompts.")
            }
        }
        if (active != null) item { BatchProgress(active) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Recent jobs", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                TextButton(onClick = {
                    unavailable = false
                    vm.refreshBatches()
                }, enabled = !state.batchLoading && !reading, modifier = Modifier.testTag("batch_refresh")) {
                    Icon(Icons.Rounded.Refresh, null)
                    Text("Refresh")
                }
            }
            Text("OpenRouter account · Up to 100 jobs" + (state.batchUpdatedAt?.let { " · " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) } ?: ""), style = MaterialTheme.typography.bodySmall)
            if (reading) Text("Verifying results…")
            if (state.batches.isEmpty() && !state.batchLoading && !state.batchError && state.batchUpdatedAt != null) {
                Text("No jobs yet", Modifier.padding(top = 16.dp))
                Button(onClick = create) { Text("Create batch") }
            }
        }
        if (failures != null) {
            item {
                OutlinedButton(onClick = { explore(failures) }, enabled = !reading && !state.batchLoading, modifier = Modifier.fillMaxWidth()) {
                    Text("Review ${failures.failedRequests} failed requests  →")
                }
            }
        }
        items(state.batches, key = { it.id }) { job ->
            BatchPanel {
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val warning = job.failedRequests > 0 || job.status in setOf("failed", "expired")
                    Icon(
                        when {
                            warning -> Icons.Rounded.WarningAmber
                            job.status == "completed" -> Icons.Rounded.CheckCircle
                            else -> Icons.Rounded.Schedule
                        },
                        null,
                        tint = if (warning) Color(0xFFE59E22) else batchAccent()
                    )
                    Column(Modifier.weight(1f)) {
                        Text(job.model ?: job.id, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (job.model != null) Text(job.id, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${job.status.replace('_', ' ')} · ${job.completedRequests} complete · ${job.failedRequests} failed", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row {
                    if (job.status == "completed") TextButton(onClick = { explore(job) }, enabled = !reading && !state.batchLoading) { Text("View results") }
                    if (job.finished || job.status == "in_progress") {
                        TextButton(onClick = { pending = job }, enabled = !reading && !state.batchLoading) { Text(if (job.finished) "Delete" else "Cancel job") }
                    }
                }
            }
        }
    }
    pending?.let { job ->
        val verb = if (job.finished) "Delete" else "Cancel"
        FadingAlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("$verb this job?") },
            text = { Text(if (job.finished) "This removes the job, its remote results and local retry history." else "Completed work may still be billed. Remaining prompts will be cancelled.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.cancelBatch(job.id, job.finished)
                    pending = null
                }, enabled = !state.batchLoading) { Text("$verb job") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Keep job") } }
        )
    }
    results?.let { value ->
        BatchExplorer(value.json, value.originals, level, { text ->
            results = null
            stage(text)
        }, { results = null })
    }
}

@Composable
internal fun BatchProgress(job: BatchMeta) {
    val accent = batchAccent()
    val fraction = if (job.totalRequests == 0) 0f else job.processed.toFloat() / job.totalRequests
    val progress by animateFloatAsState(fraction, tween(500), label = "Processed requests")
    BatchPanel(hero = true) {
        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (job.status == "in_progress") "Running" else job.status.replace('_', ' '), color = accent)
            Text(job.model ?: job.id, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (job.totalRequests > 0) {
                Box(Modifier.size(168.dp).padding(12.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(144.dp)) {
                        val stroke = Stroke(11.dp.toPx(), cap = StrokeCap.Round)
                        drawCircle(accent.copy(alpha = 0.13f), style = stroke)
                        drawArc(accent.copy(alpha = 0.09f), -90f, progress * 360, false, style = Stroke(21.dp.toPx(), cap = StrokeCap.Round))
                        drawArc(accent, -90f, progress * 360, false, style = stroke)
                    }
                    Text("${(progress * 100).roundToInt()}%", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                }
                Text("${job.processed} of ${job.totalRequests} processed")
            } else {
                CircularProgressIndicator(color = accent)
                Text("Waiting for request counts")
            }
        }
    }
}
