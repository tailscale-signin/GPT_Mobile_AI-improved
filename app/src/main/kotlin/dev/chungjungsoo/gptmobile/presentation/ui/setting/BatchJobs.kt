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
import androidx.compose.runtime.retain.retain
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
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.data.openrouter.BatchHistory
import dev.chungjungsoo.gptmobile.data.openrouter.BatchMeta
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeModels
import dev.chungjungsoo.gptmobile.data.openrouter.batchRefreshDelay
import dev.chungjungsoo.gptmobile.data.openrouter.batchRetryModel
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

private class BatchResults(val json: String, val history: BatchHistory, val model: String?, val partial: Boolean)

@Composable
internal fun BatchJobs(
    state: OpenRouterWorkspaceState,
    vm: OpenRouterSettingsViewModel,
    level: Int,
    enabled: Boolean,
    ultraEnabled: Boolean,
    stage: (String, BatchModeModel?, Int, Boolean) -> Unit,
    create: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val revision = state.revision ?: return
    val haptics = LocalHapticFeedback.current
    var resolving by remember(revision, state.unconfirmedRequests) { mutableStateOf(false) }
    var reading by remember(revision) { mutableStateOf(false) }
    var unavailable by remember(revision) { mutableStateOf(false) }
    var partialUnavailable by remember(revision) { mutableStateOf(false) }
    // Keep a verified export in memory through rotation. Never write provider data to the saved-state bundle.
    var results by retain(revision) { mutableStateOf<BatchResults?>(null) }
    var pending by remember(revision) { mutableStateOf<BatchMeta?>(null) }
    val paused by rememberUpdatedState(reading || results != null || pending != null)
    val active = state.batches.firstOrNull { !it.finished }
    val failures = state.batches.firstOrNull { it.hasResults && it.failedRequests > 0 }
    val explore: (BatchMeta) -> Unit = { job ->
        if (!reading) {
            reading = true
            unavailable = false
            scope.launch {
                try {
                    val json = vm.exportBatch(job.id)
                    val history = if (json != null) vm.batchHistory(job.id) else BatchHistory()
                    if (json != null && vm.state.value.revision == revision && vm.state.value.unlocked && job in vm.state.value.batches) {
                        results = BatchResults(json, history, job.model, job.mayHavePartialResults)
                    } else {
                        partialUnavailable = job.mayHavePartialResults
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
                    if (current.batchUpdatedAt == null || current.pendingListings.isNotEmpty() || last.any { !it.privateBatch && !it.finished } || current.batchError) {
                        vm.refreshBatches()
                    }
                }
                delay(batchRefreshDelay(idle, current.batchError))
            }
        }
    }
    LaunchedEffect(owner, revision, enabled, state.batches.any { it.privateBatch && !it.finished }) {
        if (!enabled || state.batches.none { it.privateBatch && !it.finished }) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                if (!paused) vm.refreshPrivateJobs()
                delay(2_000)
            }
        }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.batchNotice?.let { notice -> item { Text(notice, color = batchAccent()) } }
        if (state.batchError || unavailable) {
            item {
                val message = when {
                    unavailable && partialUnavailable -> "No verified partial results are available. Check OpenRouter usage before retrying missing prompts."
                    unavailable -> "Couldn’t verify the complete results. Check the job in OpenRouter or refresh Jobs."
                    else -> "Couldn’t update jobs. Check your connection."
                }
                Text(message, color = MaterialTheme.colorScheme.error)
            }
        }
        if (state.batchUnconfirmed) {
            item {
                BatchPanel {
                    Text("Did the last job go through?", fontWeight = FontWeight.Bold)
                    Text("Check OpenRouter for the first ${state.unconfirmedRequests} requests in your remaining list. Refreshing alone cannot confirm a charge.")
                    Button(onClick = { resolving = true }, enabled = !state.batchLoading, modifier = Modifier.testTag("batch_resolve")) {
                        Text("Review submission")
                    }
                }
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
            Text("This device and OpenRouter" + (state.batchUpdatedAt?.let { " · " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) } ?: ""), style = MaterialTheme.typography.bodySmall)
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
                        Text(if (job.privateBatch) "Private Batch · This device" else "OpenRouter Batch", style = MaterialTheme.typography.labelMedium, color = batchAccent())
                        Text("${job.status.replace('_', ' ')} · ${job.completedRequests} complete · ${job.failedRequests} failed", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row {
                    if (job.hasResults || job.mayHavePartialResults) {
                        TextButton(onClick = { explore(job) }, enabled = !reading && !state.batchLoading) {
                            Text(if (job.mayHavePartialResults) "Check partial results" else "View results")
                        }
                    }
                    if (job.finished || job.canRequestCancellation) {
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
            text = {
                Text(
                    when {
                        !job.finished && !job.privateBatch -> "OpenRouter cancellation depends on your account and provider. Completed work may still be billed."
                        !job.finished -> "Completed work may still be billed. Remaining prompts will be cancelled."
                        job.privateBatch -> "This removes the encrypted results and retry history from this device."
                        else -> "This removes the job, any remaining remote results and local retry history."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.cancelBatch(job.id, job.finished)
                    pending = null
                }, enabled = !state.batchLoading) { Text("$verb job") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Keep job") } }
        )
    }
    if (resolving && state.batchUnconfirmed) {
        FadingAlertDialog(
            onDismissRequest = { resolving = false },
            title = { Text("Resolve the last submission") },
            text = { Text("If OpenRouter accepted this job, skip its ${state.unconfirmedRequests} prompts to avoid paying twice. Otherwise keep them for review. Later prompts stay in your draft. Neither option submits a job.") },
            confirmButton = {
                TextButton(enabled = !state.batchLoading, onClick = {
                    vm.resolveBatchSubmission(revision, alreadySubmitted = true)
                    resolving = false
                    create()
                }) { Text("Accepted · skip prompts") }
            },
            dismissButton = {
                TextButton(enabled = !state.batchLoading, onClick = {
                    vm.resolveBatchSubmission(revision, alreadySubmitted = false)
                    resolving = false
                    create()
                }) { Text("Keep for review") }
            }
        )
    }
    results?.let { value ->
        val effort = (value.history.effort ?: batchEffort(level)).availableWhen(ultraEnabled).ordinal
        val model = remember(state.catalog, value) {
            batchRetryModel(batchModeModels(state.catalog, BatchExecution.PRIVATE), value.history.modelId ?: value.model)
        }
        BatchExplorer(
            value.json,
            value.history.prompts,
            effort,
            retry = { text ->
                stage(text, model, effort, true)
                results = null
            },
            close = { results = null },
            onUseAsPrompts = { text ->
                stage(text, null, effort, false)
                results = null
            },
            retryModel = model?.title,
            canStage = !state.batchUnconfirmed && !state.batchLoading,
            partial = value.partial
        )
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
