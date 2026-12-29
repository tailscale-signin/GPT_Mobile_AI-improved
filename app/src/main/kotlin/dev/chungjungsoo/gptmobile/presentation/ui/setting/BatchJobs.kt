package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.ActivityNotFoundException
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.data.openrouter.BatchMeta
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.BatchPart
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRun
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunCollector
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunExport
import dev.chungjungsoo.gptmobile.data.openrouter.PreviousBatchAccess
import dev.chungjungsoo.gptmobile.data.openrouter.PrivateJob
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeModels
import dev.chungjungsoo.gptmobile.data.openrouter.batchNotificationKey
import dev.chungjungsoo.gptmobile.data.openrouter.batchRefreshDelay
import dev.chungjungsoo.gptmobile.data.openrouter.batchRetryModel
import dev.chungjungsoo.gptmobile.data.openrouter.finished
import dev.chungjungsoo.gptmobile.data.openrouter.groupBatchRuns
import dev.chungjungsoo.gptmobile.data.openrouter.processed
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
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

private class BatchResults(val export: BatchRunExport, val model: String?, val title: String, val chatUnavailable: Boolean)

@Composable
internal fun BatchJobs(
    state: OpenRouterWorkspaceState,
    vm: OpenRouterSettingsViewModel,
    level: Int,
    enabled: Boolean?,
    ultraEnabled: Boolean,
    stage: (String, BatchModeModel?, Int, Boolean, Map<String, String>) -> Unit,
    create: () -> Unit,
    resultsTab: Boolean,
    hasDraft: Boolean,
    spendingLimited: Boolean,
    editConnection: () -> Unit
) {
    val owner = LocalLifecycleOwner.current
    val revision = state.revision ?: return
    // A filter change leaves this list on screen, but invalidates its in-flight destination.
    val scope = key(revision, resultsTab) { rememberCoroutineScope() }
    val verified = state.batchConnectionVerified
    val canSync = enabled == true && verified && !hasDraft && !state.loading && !state.validating && !state.saving
    val canResume = canSync && state.settings.batchingEnabled && !spendingLimited && !state.batchUnconfirmed
    val haptics = LocalHapticFeedback.current
    val nav = LocalBatchController.current
    val entry = remember(owner, nav) { owner as? NavBackStackEntry ?: nav?.currentBackStackEntry }
    val bridge: BatchBridgeViewModel = hiltViewModel()
    var chatIssue by remember(revision, resultsTab) { mutableStateOf<String?>(null) }
    var resolving by remember(revision, state.unconfirmedRequests) { mutableStateOf(false) }
    var reading by remember(revision, resultsTab) { mutableStateOf(false) }
    var unavailable by remember(revision, resultsTab) { mutableStateOf(false) }
    var partialUnavailable by remember(revision, resultsTab) { mutableStateOf(false) }
    // Keep a verified export in memory through rotation. Never write provider data to the saved-state bundle.
    var results by retain(revision, resultsTab) { mutableStateOf<BatchResults?>(null) }
    var pending by remember(revision) { mutableStateOf<BatchMeta?>(null) }
    val paused by rememberUpdatedState(reading || results != null || pending != null)
    val parts by vm.batchParts.collectAsStateWithLifecycle()
    val runs = remember(state.batches, parts) { groupBatchRuns(state.batches, parts) }
    val target = entry?.savedStateHandle?.get<String>("batch_target")
    val toolsTarget = entry?.savedStateHandle?.get<String>(BATCH_TOOLS_TARGET)
    val preferred = remember(target, runs, revision) {
        target?.let { hash ->
            runs.firstOrNull { run -> run.jobs.any { job -> batchNotificationKey(revision, job.id) == hash } }
        }
    }
    val visible = remember(runs, resultsTab, preferred) {
        runs.filter { !resultsTab || it.reviewable.isNotEmpty() }.sortedByDescending { it == preferred }
    }
    fun explore(run: BatchRun, jobs: List<BatchMeta>, chat: Boolean = false) {
        if (!reading && jobs.isNotEmpty()) {
            reading = true
            unavailable = false
            chatIssue = null
            scope.launch {
                try {
                    val connection = state.connection?.uid
                    fun current(): Boolean {
                        val live = vm.state.value
                        return scope.isActive &&
                            live.revision == revision &&
                            live.connection?.uid == connection &&
                            live.unlocked &&
                            jobs.all { job -> job in live.batches && vm.batchParts.value[job.id] == run.parts[job.id] }
                    }
                    val chatKey = if (chat && run.completedForChat) run.chatKey(revision) else null
                    val jobKeys = if (chatKey == null) emptySet() else run.jobChatKeys(revision)
                    if (chatKey != null && nav != null && connection != null) {
                        if (PrivacyModeStore.active()) {
                            chatIssue = "Leave the private conversation before saving a batch as a standard chat."
                            return@launch
                        }
                        val existing = bridge.savedConversation(chatKey, jobKeys)
                        if (!current() || entry != nav.currentBackStackEntry) return@launch
                        if (existing != null) {
                            nav.openBatchConversation(existing, chatKey)
                            return@launch
                        }
                    }
                    val collector = BatchRunCollector()
                    var missing = run.missing > 0 || jobs.size < run.jobs.size
                    var available = 0
                    for (job in jobs) {
                        val json = vm.exportBatch(job.id)
                        if (json == null) {
                            missing = true
                            continue
                        }
                        val history = withContext(Dispatchers.IO) { vm.batchHistory(job.id) }
                        withContext(Dispatchers.Default) {
                            collector.add(json, history, parts[job.id], job.mayHavePartialResults)
                        }
                        available++
                    }
                    val snapshot = vm.state.value
                    if (available > 0 && snapshot.revision == revision && snapshot.unlocked && snapshot.batches.containsAll(jobs)) {
                        val export = withContext(Dispatchers.Default) { collector.finish(missing) }
                        if (!current()) return@launch
                        if (chatKey != null && !missing && connection != null && nav != null) {
                            val destination = bridge.openCompleted(chatKey, jobKeys, connection, run, export) {
                                current() && !PrivacyModeStore.active()
                            }
                            if (!current() || entry != nav.currentBackStackEntry) return@launch
                            if (destination != null) {
                                nav.openBatchConversation(destination, chatKey)
                                return@launch
                            }
                        }
                        results = BatchResults(export, run.first.model, run.name, chatUnavailable = chatKey != null)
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
    LaunchedEffect(owner, revision, enabled != null, canSync) {
        if (!canSync) {
            if (enabled != null && state.unlocked) vm.refreshPrivateJobs()
            return@LaunchedEffect
        }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var idle = 0
            var last = vm.state.value.batches
            while (isActive) {
                val current = vm.state.value
                if (current.revision != revision) break
                if (current.batchConnectionVerified && !paused && !current.batchLoading && !current.batchUnconfirmed) {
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
        if (enabled != true || state.batches.none { it.privateBatch && !it.finished }) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                if (!paused) vm.refreshPrivateJobs()
                delay(2_000)
            }
        }
    }
    // A regular Back restores Jobs without reopening the last completed run.
    LaunchedEffect(toolsTarget, runs, state.batchLoading, state.batchUpdatedAt, reading) {
        if (toolsTarget == null || state.batchLoading || reading) return@LaunchedEffect
        val selected = runs.firstOrNull { it.chatKey(revision) == toolsTarget }
        if (selected == null && state.batchUpdatedAt == null) return@LaunchedEffect
        entry?.savedStateHandle?.remove<String>(BATCH_TOOLS_TARGET)
        if (selected != null && selected.reviewable.isNotEmpty()) {
            explore(selected, selected.reviewable)
        } else {
            chatIssue = "This job is no longer available. Refresh Jobs to check again."
        }
    }
    if (!resultsTab || results == null) {
        val accessNotice = when {
            enabled == null -> "Checking plugin settings…"
            !enabled -> "Turn on Batch Mode in Plugins & Tools to refresh or resume jobs."
            hasDraft -> "Save or discard your connection changes to refresh or resume jobs."
            !verified -> "Validate your OpenRouter key to refresh or resume jobs."
            !state.settings.batchingEnabled -> "Turn on the background queue to resume paused jobs."
            spendingLimited -> "Paused jobs can’t resume while app spending limits are on."
            else -> null
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (accessNotice != null) {
                item {
                    BatchPanel {
                        Text(accessNotice)
                        if (enabled == true && (hasDraft || !verified || !state.settings.batchingEnabled)) {
                            TextButton(onClick = editConnection, enabled = !state.batchLoading && !reading) { Text("Connection and routing") }
                        }
                    }
                }
            }
            state.batchNotice?.let { notice -> item { Text(notice, color = batchAccent()) } }
            chatIssue?.let { issue -> item { Text(issue, color = MaterialTheme.colorScheme.error) } }
            if (state.batchError || unavailable) {
                item {
                    val message = when {
                        unavailable && partialUnavailable -> "No verified partial results are available. Check OpenRouter usage before retrying missing prompts."
                        unavailable -> "Couldn’t verify the complete results. Try opening individual jobs or refresh Jobs."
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
                    Text(if (resultsTab) "Jobs with results" else "Recent jobs", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    TextButton(onClick = {
                        unavailable = false
                        chatIssue = null
                        vm.refreshBatches()
                    }, enabled = canSync && !state.batchLoading && !reading, modifier = Modifier.testTag("batch_refresh")) {
                        Icon(Icons.Rounded.Refresh, null)
                        Text("Refresh")
                    }
                }
                if (state.batches.any { it.privateBatch }) {
                    Text("Private results stay on this device until you delete them. Export a copy before deleting a job or clearing app data.", style = MaterialTheme.typography.bodySmall)
                }
                if (!resultsTab && state.unlocked) {
                    state.connection?.uid?.let { uid ->
                        key(uid, revision) { PreviousPrivateJobs(vm, uid, revision, !reading && !state.batchLoading) }
                    }
                }
                if (reading) Text("Verifying results…")
                if (visible.any { it.completedForChat }) {
                    Text("Opening a completed batch saves it in Chats.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (visible.isEmpty() && !state.batchLoading && !state.batchError && state.batchUpdatedAt != null) {
                    Text(if (resultsTab) "Results appear as jobs finish." else "No jobs yet", Modifier.padding(top = 16.dp))
                }
            }
            items(visible, key = { it.id }) { run ->
                BatchRunCard(
                    run,
                    !reading && !state.batchLoading,
                    vm,
                    canResume = canResume,
                    openChat = { explore(run, run.reviewable, chat = true) },
                    open = { explore(run, it) },
                    manage = { pending = it }
                )
            }
            item {
                Button(onClick = create, enabled = !reading, modifier = Modifier.fillMaxWidth().testTag("batch_new")) {
                    Icon(Icons.Rounded.Add, null)
                    Text("New batch")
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
                        job.privateBatch -> "This permanently deletes the encrypted results and retry history from this device. Export a copy first if you need it. Saved chats are kept."
                        else -> "This removes the job, any remaining remote results and local retry history. Saved chats are kept."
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
        fun retry(text: String, sources: Map<String, String>) {
            stage(text, model, effort, true, sources)
            results = null
        }
        BatchExplorer(
            value.export.json,
            value.export.history.prompts,
            effort,
            retry = { retry(it, emptyMap()) },
            retryWithSources = ::retry,
            close = { results = null },
            onUseAsPrompts = { text ->
                stage(text, null, effort, false, emptyMap())
                results = null
            },
            retryModel = model?.title,
            canStage = !state.batchUnconfirmed && !state.batchLoading,
            partial = value.export.partial,
            sources = value.export.sources,
            runName = value.title,
            embedded = resultsTab,
            chatUnavailable = value.chatUnavailable
        )
    }
}

@Composable
internal fun BatchQueueControl(paused: Boolean, pausing: Boolean, enabled: Boolean, canResume: Boolean, onAction: () -> Unit) {
    OutlinedButton(
        onClick = onAction,
        enabled = enabled && !pausing && (!paused || canResume),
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

@Composable
internal fun BatchJobActions(run: BatchRun, enabled: Boolean, expanded: Boolean, toggle: () -> Unit, tools: () -> Unit, manage: (BatchMeta) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = toggle, modifier = Modifier.testTag("batch_details")) {
            Text(
                if (expanded) {
                    "Hide details"
                } else if (run.expectedJobs == 1) {
                    "Details"
                } else {
                    "Details · ${run.jobs.size}/${run.expectedJobs} jobs"
                }
            )
        }
        if (run.completedForChat) {
            TextButton(onClick = tools, enabled = enabled, modifier = Modifier.testTag("batch_tools")) { Text("Batch tools") }
        }
        val single = run.jobs.singleOrNull()
        if (single != null && (single.finished || single.canRequestCancellation)) {
            TextButton(onClick = { manage(single) }, enabled = enabled) { Text(if (single.finished) "Delete" else "Cancel job") }
        }
    }
}

private class RecoveredPrivateResults(val json: String, val prompts: Map<String, String>, val rows: List<BatchOutput>)

@Composable
private fun PreviousPrivateJobs(vm: OpenRouterSettingsViewModel, uid: String, revision: String, enabled: Boolean) {
    val activity = LocalActivity.current ?: return
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var access by remember { mutableStateOf<PreviousBatchAccess?>(null) }
    var jobs by remember { mutableStateOf(emptyList<PrivateJob>()) }
    var selected by remember { mutableStateOf<PrivateJob?>(null) }
    var results by remember { mutableStateOf<RecoveredPrivateResults?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun lock() {
        access?.close()
        access = null
        jobs = emptyList()
        selected = null
        results = null
    }

    LifecycleStartEffect(uid, revision, lifecycleOwner = owner) {
        onStopOrDispose { lock() }
    }

    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                lock()
                message = "Couldn’t open the private archive. Check your device lock and try again."
            } finally {
                busy = false
            }
        }
    }

    // Only the explicitly requested export survives the document picker leaving the app.
    var pendingExport by retain(uid, revision) { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = pendingExport
        pendingExport = null
        if (uri != null && json == null) {
            message = "Export interrupted. Open the previous results and export again."
        } else if (uri != null && json != null) {
            perform {
                withContext(Dispatchers.IO) {
                    checkNotNull(activity.contentResolver.openOutputStream(uri, "wt")).use { it.write(json.encodeToByteArray()) }
                }
                message = "Saved private results."
            }
        }
    }

    TextButton(
        enabled = enabled && !busy,
        modifier = Modifier.testTag("batch_previous_keys"),
        onClick = {
            perform {
                val grant = PreviousBatchAccess.unlock(activity, uid, revision)
                if (grant == null) {
                    message = "Use your screen lock or biometrics to view previous results."
                } else if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    access = grant
                    val loaded = vm.previousPrivateJobs(grant)
                    if (grant.valid && access === grant) jobs = loaded
                } else {
                    grant.close()
                }
            }
        }
    ) { Text("Results from previous keys") }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    val grant = access ?: return
    val job = selected
    val output = results
    if (output != null) {
        FadingAlertDialog(
            onDismissRequest = { results = null },
            title = { Text("Previous private results") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(output.rows, key = { it.id }) { row ->
                        SelectionContainer {
                            Column {
                                Text(row.id, style = MaterialTheme.typography.labelSmall)
                                output.prompts[row.id]?.let { Text(it, fontWeight = FontWeight.Bold) }
                                if (!row.ready) Text(row.status, color = MaterialTheme.colorScheme.error)
                                Text(row.text)
                            }
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    try {
                        pendingExport = output.json
                        save.launch("private-batch.json")
                    } catch (_: ActivityNotFoundException) {
                        pendingExport = null
                        lock()
                        message = "Install a document picker to export results."
                    }
                }) { Text("Export JSON") }
            },
            dismissButton = { TextButton(onClick = { results = null }) { Text("Back") } }
        )
    } else if (job != null) {
        FadingAlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(if (job.done) "Delete this private job?" else "Cancel remaining prompts?") },
            text = {
                Text(
                    if (job.done) {
                        "This permanently deletes its local prompts, results and retry history."
                    } else {
                        "Completed answers stay on this device. A prompt already sent may have been billed."
                    }
                )
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    perform {
                        vm.removePreviousPrivateJob(grant, job)
                        selected = null
                        val loaded = vm.previousPrivateJobs(grant)
                        if (grant.valid && access === grant) jobs = loaded
                    }
                }) { Text(if (job.done) "Delete" else "Cancel job") }
            },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Keep job") } }
        )
    } else {
        FadingAlertDialog(
            onDismissRequest = { lock() },
            title = { Text("Previous private jobs") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (jobs.isEmpty()) item { Text(if (busy) "Loading…" else "No previous jobs on this device.") }
                    items(jobs, key = { it.id }) { item ->
                        Text(item.model, fontWeight = FontWeight.Bold)
                        val summary = item.meta()
                        Text(DateFormat.getDateTimeInstance().format(Date(item.created)), style = MaterialTheme.typography.bodySmall)
                        Text("${summary.completedRequests} of ${item.count} answered", style = MaterialTheme.typography.bodySmall)
                        if (summary.uncertainRequests > 0) {
                            Text("Check OpenRouter usage for ${summary.uncertainRequests} uncertain requests.", color = MaterialTheme.colorScheme.error)
                        }
                        if (item.connectionId == null) Text("Legacy device record · connection unknown", style = MaterialTheme.typography.bodySmall)
                        Row {
                            if (item.done) {
                                TextButton(enabled = !busy, onClick = {
                                    perform {
                                        val (json, history) = vm.previousPrivateResults(grant, item)
                                        val rows = withContext(Dispatchers.Default) { batchOutputs(json) }
                                        if (grant.valid && access === grant) results = RecoveredPrivateResults(json, history.prompts, rows)
                                    }
                                }) { Text("Open") }
                            }
                            TextButton(enabled = !busy, onClick = { selected = item }) { Text(if (item.done) "Delete" else "Cancel job") }
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = { TextButton(onClick = { lock() }) { Text("Lock") } }
        )
    }
}

@Composable
private fun BatchRunCard(
    run: BatchRun,
    enabled: Boolean,
    vm: OpenRouterSettingsViewModel,
    canResume: Boolean,
    openChat: () -> Unit,
    open: (List<BatchMeta>) -> Unit,
    manage: (BatchMeta) -> Unit
) {
    var expanded by rememberSaveable(run.id) { mutableStateOf(false) }
    val paused = run.active.any { it.status == "paused" }
    val pausing = run.active.any { it.status == "pausing" }
    BatchPanel {
        BatchJobSummary(run, enabled, openChat, tools = { open(run.reviewable) })
        if (run.active.any { it.backgroundBlocked }) {
            Text("Background processing stopped. Check any interrupted charges, then resume unsent prompts while the app is open.", color = MaterialTheme.colorScheme.error)
        }
        if (run.first.privateBatch && run.active.isNotEmpty()) {
            BatchQueueControl(paused, pausing, enabled, canResume) {
                vm.controlPrivateBatch(run.active.mapTo(mutableSetOf()) { it.id }, paused)
            }
        }
        BatchJobActions(run, enabled, expanded, { expanded = !expanded }, { open(run.reviewable) }, manage)
        if (expanded) {
            if (run.estimate != null || run.charged != null) {
                val estimate = run.estimate?.let { "Est. USD $it · " }.orEmpty()
                Text(estimate + (run.charged?.let { "Reported USD $it" } ?: "Awaiting usage"), style = MaterialTheme.typography.bodySmall)
            }
            for (job in run.jobs) {
                BatchJobLine(job, run.parts[job.id], vm, enabled, run.jobs.size > 1, { open(listOf(job)) }, { manage(job) })
            }
        }
    }
}

@Composable
private fun BatchJobLine(job: BatchMeta, part: BatchPart?, vm: OpenRouterSettingsViewModel, enabled: Boolean, individual: Boolean, open: () -> Unit, manage: () -> Unit) {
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
    if (!individual) return
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (job.hasResults || job.mayHavePartialResults) {
            TextButton(onClick = open, enabled = enabled) { Text(if (job.hasResults) "Job tools" else "Check partial results") }
        }
        if (job.finished || job.canRequestCancellation) {
            TextButton(onClick = manage, enabled = enabled) { Text(if (job.finished) "Delete" else "Cancel job") }
        }
    }
}
