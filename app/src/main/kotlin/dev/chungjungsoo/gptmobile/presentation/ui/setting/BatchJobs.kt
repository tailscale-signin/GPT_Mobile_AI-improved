package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.progressSemantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.data.openrouter.BatchMeta
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.BatchPart
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRun
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunCollector
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunExport
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeModels
import dev.chungjungsoo.gptmobile.data.openrouter.batchNotificationKey
import dev.chungjungsoo.gptmobile.data.openrouter.batchRefreshDelay
import dev.chungjungsoo.gptmobile.data.openrouter.batchRetryModel
import dev.chungjungsoo.gptmobile.data.openrouter.finished
import dev.chungjungsoo.gptmobile.data.openrouter.groupBatchRuns
import dev.chungjungsoo.gptmobile.data.openrouter.processed
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterSettingsViewModel
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class BatchResults(val export: BatchRunExport, val model: String?, val title: String)

@Composable
internal fun BatchJobs(
    state: OpenRouterWorkspaceState,
    vm: OpenRouterSettingsViewModel,
    level: Int,
    enabled: Boolean,
    ultraEnabled: Boolean,
    stage: (String, BatchModeModel?, Int, Boolean) -> Unit,
    create: () -> Unit,
    resultsTab: Boolean = false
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
    var results by retain(revision, resultsTab) { mutableStateOf<BatchResults?>(null) }
    var pending by remember(revision) { mutableStateOf<BatchMeta?>(null) }
    val paused by rememberUpdatedState(reading || results != null || pending != null)
    val parts by vm.batchParts.collectAsStateWithLifecycle()
    val runs = remember(state.batches, parts) { groupBatchRuns(state.batches, parts) }
    val target = LocalBatchController.current?.currentBackStackEntry?.savedStateHandle?.get<String>("batch_target")
    val preferred = remember(target, runs, revision) {
        target?.let { hash ->
            runs.firstOrNull { run -> run.jobs.any { job -> batchNotificationKey(revision, job.id) == hash } }
        }
    }
    val visible = remember(runs, resultsTab, preferred) {
        runs.filter { !resultsTab || it.reviewable.isNotEmpty() }.sortedByDescending { it == preferred }
    }
    val explore: (BatchRun, List<BatchMeta>) -> Unit = { run, jobs ->
        if (!reading && jobs.isNotEmpty()) {
            reading = true
            unavailable = false
            scope.launch {
                try {
                    val collector = BatchRunCollector()
                    var missing = run.missing > 0 || jobs.size < run.jobs.size
                    var available = 0
                    for (job in jobs) {
                        val json = vm.exportBatch(job.id)
                        if (json == null) {
                            missing = true
                            continue
                        }
                        val history = vm.batchHistory(job.id)
                        withContext(Dispatchers.Default) {
                            collector.add(json, history, parts[job.id], job.mayHavePartialResults)
                        }
                        available++
                    }
                    val snapshot = vm.state.value
                    if (available > 0 && snapshot.revision == revision && snapshot.unlocked && snapshot.batches.containsAll(jobs)) {
                        val export = withContext(Dispatchers.Default) { collector.finish(missing) }
                        if (vm.state.value.revision == revision && vm.state.value.unlocked) {
                            results = BatchResults(export, run.first.model, run.name)
                        }
                    } else {
                        partialUnavailable = missing
                        unavailable = true
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    partialUnavailable = false
                    unavailable = true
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
    // Opening Results can display a verified private run immediately. Remote downloads remain explicit.
    var openedLocal by remember(revision, resultsTab) { mutableStateOf(false) }
    LaunchedEffect(resultsTab, visible.firstOrNull()?.id, state.batchLoading) {
        val local = visible.firstOrNull()
        if (resultsTab && !openedLocal && results == null && !reading && !state.batchLoading && !state.batchUnconfirmed && local != null) {
            openedLocal = true
            if (local.first.privateBatch && local.active.isEmpty()) explore(local, local.reviewable)
        }
    }
    if (!resultsTab || results == null) {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            state.batchNotice?.let { notice -> item { Text(notice, color = batchAccent()) } }
            if (state.batchError || unavailable) {
                item {
                    val message = when {
                        unavailable && partialUnavailable -> "No verified partial results are available. Check OpenRouter usage before retrying missing prompts."
                        unavailable -> "Couldn’t verify the complete results. Try opening individual jobs or refresh Runs."
                        else -> "Couldn’t update jobs. Check your connection."
                    }
                    Text(message, color = MaterialTheme.colorScheme.error)
                }
            }
            if (state.batchUnconfirmed) {
                item {
                    BatchPanel {
                        Text("Did the last job go through?", fontWeight = FontWeight.Bold)
                        Text(if (vm.pendingPlanner) "Check the planning request in OpenRouter. Your draft is unchanged." else "Check OpenRouter for the first ${state.unconfirmedRequests} requests in your remaining list. Refreshing alone cannot confirm a charge.")
                        Button(onClick = { resolving = true }, enabled = !state.batchLoading, modifier = Modifier.testTag("batch_resolve")) {
                            Text("Review submission")
                        }
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (resultsTab) "Results" else "Runs", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    TextButton(onClick = {
                        unavailable = false
                        vm.refreshBatches()
                    }, enabled = !state.batchLoading && !reading, modifier = Modifier.testTag("batch_refresh")) {
                        Icon(Icons.Rounded.Refresh, null)
                        Text("Refresh")
                    }
                }
                if (state.batches.any { it.privateBatch }) {
                    Text("Private results stay on this device until you delete them. Export a copy before deleting a job or clearing app data.", style = MaterialTheme.typography.bodySmall)
                }
                if (reading) Text("Verifying results…")
                if (visible.isEmpty() && !state.batchLoading && !state.batchError && state.batchUpdatedAt != null) {
                    Text(if (resultsTab) "Results appear as jobs finish." else "No runs yet", Modifier.padding(top = 16.dp))
                    Button(onClick = create) { Text("Create batch") }
                }
            }
            items(visible, key = { it.id }) { run ->
                BatchRunCard(
                    run,
                    resultsTab,
                    !reading && !state.batchLoading,
                    run == preferred || run == visible.first(),
                    vm,
                    open = { explore(run, it) },
                    manage = { pending = it }
                )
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
                        job.privateBatch -> "This permanently deletes the encrypted results and retry history from this device. Export a copy first if you need it."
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
            text = { Text(if (vm.pendingPlanner) "Check the last planning request before trying again. Neither choice changes the draft." else "If OpenRouter accepted this job, skip its ${state.unconfirmedRequests} prompts to avoid paying twice. Otherwise keep them for review. Later prompts stay in your draft. Neither option submits a job.") },
            confirmButton = {
                TextButton(enabled = !state.batchLoading, onClick = {
                    vm.resolveBatchSubmission(revision, alreadySubmitted = true)
                    resolving = false
                    create()
                }) { Text(if (vm.pendingPlanner) "Accepted" else "Accepted · skip prompts") }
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
        val effort = (value.export.history.effort ?: batchEffort(level)).availableWhen(ultraEnabled).ordinal
        val model = remember(state.catalog, value) {
            batchRetryModel(batchModeModels(state.catalog, BatchExecution.PRIVATE), value.export.history.modelId ?: value.model)
        }
        BatchExplorer(
            value.export.json,
            value.export.history.prompts,
            effort,
            retry = { text ->
                vm.rememberBatchSources(
                    value.export.sources.mapNotNull { (id, source) ->
                        value.export.history.prompts[id]?.let { it to source }
                    }.toMap()
                )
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
            partial = value.export.partial,
            sources = value.export.sources,
            runName = value.title,
            embedded = resultsTab
        )
    }
}

@Composable
private fun BatchRunCard(
    run: BatchRun,
    resultsTab: Boolean,
    enabled: Boolean,
    expandedInitially: Boolean,
    vm: OpenRouterSettingsViewModel,
    open: (List<BatchMeta>) -> Unit,
    manage: (BatchMeta) -> Unit
) {
    var expanded by remember(run.id, resultsTab, expandedInitially) { mutableStateOf(expandedInitially) }
    val paused = run.active.any { it.status == "paused" }
    val waiting = run.active.any { it.status == "waiting" }
    val pausing = run.active.any { it.status == "pausing" }
    val state = when {
        pausing -> "Pausing"
        paused -> "Paused"
        waiting -> "Waiting for rate limit"
        run.active.any { it.status == "validating" } -> "Validating"
        run.active.any { it.status == "finalizing" } -> "Finalizing"
        run.active.isNotEmpty() -> "Running"
        run.missing > 0 || run.failed + run.uncertain + run.unsent > 0 || run.jobs.any { it.status != "completed" } -> "Needs review"
        else -> "Finished"
    }
    val type = if (run.first.privateBatch) "Private Batch" else "Discounted Batch"
    BatchPanel {
        BatchRunHeader(run.name, "$type · $state")
        if (run.total > 0) {
            Text(
                if (resultsTab) "${run.completed} completed" else "${run.processed} of ${run.total} processed",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            val fraction by animateFloatAsState((run.processed.toFloat() / run.total).coerceIn(0f, 1f), tween(300), label = "Run progress")
            val accent = batchAccent()
            val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
            Canvas(
                Modifier.fillMaxWidth().padding(vertical = 12.dp).height(12.dp)
                    .progressSemantics(fraction).testTag("batch_run_progress")
            ) {
                val n = minOf(run.total, 32)
                val gap = minOf(3.dp.toPx(), size.width / n / 3)
                val width = (size.width + gap) / n - gap
                repeat(n) { i ->
                    val start = Offset(i * (width + gap), 0f)
                    val radius = CornerRadius(2.dp.toPx())
                    drawRoundRect(track, start, Size(width, size.height), radius)
                    val filled = (fraction * n - i).coerceIn(0f, 1f)
                    if (filled > 0f) drawRoundRect(accent, start, Size(width * filled, size.height), radius)
                }
            }
        } else {
            Text("Waiting for request counts")
        }
        Text(
            listOfNotNull(
                "${run.completed} complete",
                "${run.failed} failed".takeIf { run.failed > 0 },
                "${run.unsent} not sent".takeIf { run.unsent > 0 },
                "${run.uncertain} check usage".takeIf { run.uncertain > 0 },
                "${run.missing} jobs unavailable".takeIf { run.missing > 0 }
            ).joinToString(" · "),
            color = if (state == "Needs review") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        )
        run.first.model?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (run.estimate != null || run.charged != null) {
            val estimate = run.estimate?.let { "Est. USD $it · " }.orEmpty()
            Text(estimate + (run.charged?.let { "Reported USD $it" } ?: "Awaiting usage"), style = MaterialTheme.typography.bodySmall)
        }
        if (run.first.privateBatch && run.active.isNotEmpty()) {
            OutlinedButton(
                onClick = { vm.controlPrivateBatch(run.active.mapTo(mutableSetOf()) { it.id }, paused) },
                enabled = enabled && !pausing,
                modifier = Modifier.fillMaxWidth().testTag("batch_pause_resume")
            ) {
                Text(
                    if (pausing) {
                        "Pausing…"
                    } else if (paused) {
                        "Resume unsent prompts"
                    } else {
                        "Pause after current prompt"
                    }
                )
            }
        }
        if (run.reviewable.isNotEmpty()) {
            Button(
                onClick = { open(run.reviewable) },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag("batch_open_run")
            ) {
                Text(if (run.active.isEmpty() && run.missing == 0) "View results" else "Review available results")
            }
        }
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
            Text((if (expanded) "Hide jobs" else "Show jobs") + " · ${run.jobs.size} of ${run.expectedJobs}")
        }
        if (expanded) {
            for (job in run.jobs) {
                BatchJobLine(job, run.parts[job.id], vm, enabled, { open(listOf(job)) }, { manage(job) })
            }
        }
    }
}

@Composable
private fun BatchJobLine(job: BatchMeta, part: BatchPart?, vm: OpenRouterSettingsViewModel, enabled: Boolean, open: () -> Unit, manage: () -> Unit) {
    val range = part?.rows?.values?.map { it.removePrefix("row-") }.orEmpty()
    val title = when (range.size) {
        0 -> job.id
        1 -> "Prompt ${range.first()}"
        else -> "Prompts ${range.first()}–${range.last()}"
    }
    val warning = job.failedRequests > 0 || job.status in setOf("expired", "failed")
    val owner = LocalLifecycleOwner.current
    var deleted by remember(job.id, part) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(owner, job, part, enabled) {
        if (!job.privateBatch && job.hasResults && part != null && enabled) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // A background worker can finish cleanup without changing the job status.
                while (isActive) {
                    deleted = try {
                        vm.batchCleanup(job.id)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    if (deleted != false) break
                    delay(15_000)
                }
            }
        }
    }
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            when {
                warning -> Icons.Rounded.WarningAmber
                job.finished -> Icons.Rounded.CheckCircle
                else -> Icons.Rounded.Schedule
            },
            null,
            tint = if (warning) MaterialTheme.colorScheme.error else batchAccent()
        )
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(job.status.replace('_', ' '), style = MaterialTheme.typography.bodySmall)
        }
        if (job.totalRequests > 0) Text("${job.processed - job.unsentRequests} / ${job.totalRequests}")
    }
    job.retryAtMillis?.let { Text("Next attempt after " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it))) }
    deleted?.let { Text(if (it) "Remote copy unavailable" else "Remote deletion pending", style = MaterialTheme.typography.bodySmall) }
    Row {
        if (job.hasResults || job.mayHavePartialResults) {
            TextButton(onClick = open, enabled = enabled) { Text(if (job.hasResults) "Open job" else "Check partial results") }
        }
        if (job.finished || job.canRequestCancellation) {
            TextButton(onClick = manage, enabled = enabled) { Text(if (job.finished) "Delete" else "Cancel job") }
        }
    }
}
