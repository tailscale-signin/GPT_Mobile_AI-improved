package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringDecisions
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.budgetDescription
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.GatewayHistoryQuery
import dev.chungjungsoo.gptmobile.presentation.common.GatewayHistorySearchField
import kotlinx.coroutines.delay
import kotlinx.serialization.json.jsonPrimitive

/** Persisted host jobs are shown in the ordinary conversation, including notification deep links. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun GatewayEngineeringPanel(chatId: Int, context: GitHubConversationContext, profile: dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2?, debugMode: Boolean = false, model: GatewayEngineeringViewModel = hiltViewModel()) {
    GatewayEngineeringObservation(model, chatId)
    val state by model.state.collectAsStateWithLifecycle()
    var controlExpiry by remember(chatId) { androidx.compose.runtime.mutableLongStateOf(0L) }
    LaunchedEffect(state.bindings, controlExpiry) {
        state.bindings.mapNotNull { it.job?.controlRefreshAfterMillis }.minOrNull()?.let {
            delay(it)
            controlExpiry++
        }
    }
    var page by remember(chatId) { androidx.compose.runtime.mutableIntStateOf(0) }
    val jobs = remember(state.bindings, chatId) { gatewayChatJobs(state.bindings, chatId) }
    var historyOpen by androidx.compose.runtime.saveable.rememberSaveable(chatId) { mutableStateOf(false) }
    var historyQuery by remember(chatId, historyOpen) { mutableStateOf("") }
    val displayed = remember(jobs, historyOpen, historyQuery, chatId) {
        if (historyOpen) GatewayHistoryQuery(historyQuery).conversation(jobs.current + jobs.history, chatId) else jobs.current
    }
    val lastPage = (displayed.size - 1).coerceAtLeast(0) / 20
    val currentPage = page.coerceAtMost(lastPage)
    val visible = displayed.drop(currentPage * 20).take(20)
    val pendingDecisions = (jobs.current + jobs.history).mapNotNull { binding ->
        val job = binding.job ?: return@mapNotNull null
        val decisions = GatewayEngineeringDecisions.pending(
            job.state,
            job.controls,
            job.mergeReady,
            binding.workspaceCommand?.settled == false || binding.workspaceUnresolvedCommands.any { !it.settled },
            job.agentDecisions
        )
        decisions.takeIf { it.isNotEmpty() }?.let { binding to it }
    }
    var details by remember(chatId) { mutableStateOf<GatewayEngineeringBinding?>(null) }
    var detailsSection by remember(chatId) { mutableStateOf("Activity") }
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var wantedRequest by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var wantedOutput by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val saveOutput = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { destination ->
        val binding = state.bindings.firstOrNull { it.request.requestId == wantedRequest }
        val output = binding?.job?.workspaceOutputs?.singleOrNull { it.toString() == wantedOutput }
        wantedRequest = null
        wantedOutput = null
        if (binding != null && output != null && destination != null) model.exportOutput(binding, output, appContext, destination)
    }
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (displayed.isNotEmpty()) Text("Saved engineering work", style = MaterialTheme.typography.titleSmall)
        if (pendingDecisions.isNotEmpty()) {
            Card(Modifier.fillMaxWidth().testTag("gateway_pending_decisions")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Pending decisions (${pendingDecisions.size})", style = MaterialTheme.typography.titleSmall)
                    pendingDecisions.take(20).forEach { (binding, decisions) ->
                        val job = requireNotNull(binding.job)
                        Text(binding.request.objective, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text(decisions.joinToString(" · ") { it.label }, style = MaterialTheme.typography.bodySmall)
                        if (!job.controls.isCurrent) Text("Saved observation · Check status to refresh task controls.", style = MaterialTheme.typography.bodySmall)
                        job.agentDecisions.decisions.take(4).forEach { decision ->
                            Text("${decision.runId} · ${decision.kind.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (job.agentDecisions.decisions.size > 4) Text("${job.agentDecisions.decisions.size - 4} more agent decisions are retained in Agents.", style = MaterialTheme.typography.bodySmall)
                        if (job.agentDecisions.incomplete) {
                            val coverage = if (job.agentDecisions.omittedRuns > 0) {
                                "${job.agentDecisions.omittedRuns} agent run records were omitted or unavailable. Open Agents to refresh."
                            } else {
                                "The agent decision snapshot is not current. Open Agents to refresh."
                            }
                            Text(coverage, style = MaterialTheme.typography.bodySmall)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                detailsSection = "Activity"
                                details = binding
                                model.openWorkspace(binding)
                            }) { Text("Review saved task") }
                            if (job.agentDecisions.decisions.isNotEmpty() || job.agentDecisions.incomplete) {
                                TextButton(onClick = {
                                    detailsSection = "Agents"
                                    details = binding
                                    model.openWorkspace(binding)
                                }) { Text("Open Agents") }
                            }
                            if (job.controls.canWithdraw) TextButton(onClick = { model.resumeOrKeepRunning(binding, job) }, enabled = !state.busy) { Text("Keep running") }
                            if (job.controls.canResume) TextButton(onClick = { model.resumeOrKeepRunning(binding, job) }, enabled = !state.busy) { Text("Resume") }
                            TextButton(onClick = { model.check(binding) }, enabled = !state.busy) { Text("Check status") }
                        }
                    }
                    if (pendingDecisions.size > 20) Text("Showing 20 tasks. Earlier jobs retain the remaining decisions.", style = MaterialTheme.typography.bodySmall)
                    Text("Merge approval remains a separate review of the exact PR and commit.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (jobs.history.isNotEmpty() || historyOpen) {
            TextButton(onClick = {
                historyOpen = !historyOpen
                page = 0
            }) { Text(if (historyOpen) "Hide earlier jobs" else "Show earlier jobs (${jobs.history.size})") }
        }
        if (historyOpen) {
            GatewayHistorySearchField(historyQuery, displayed.size, jobs.current.size + jobs.history.size, partial = false) {
                historyQuery = it
                page = 0
            }
        }
        if (lastPage > 0) {
            Row {
                TextButton(onClick = { page = currentPage - 1 }, enabled = currentPage > 0) { Text("Newer jobs") }
                TextButton(onClick = { page = currentPage + 1 }, enabled = currentPage < lastPage) { Text("Earlier jobs") }
            }
        }
        visible.forEach { binding ->
            androidx.compose.runtime.key(binding.request.requestId) {
                val job = binding.job
                val recovery = gatewayRecoveryPresentation(binding)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${binding.request.repository} · ${job?.branch ?: binding.request.branch}", style = MaterialTheme.typography.titleSmall)
                        job?.let { Text(it.ownershipLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
                        Text(binding.request.objective, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        if (job == null || debugMode) {
                            Text("Profile · ${recovery.profileUid}\nRequested model · ${recovery.requestedModel}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (job == null || recovery.reason != null || debugMode) GatewayEngineeringBudgetStatus(binding)
                        job?.batchProgress?.let { progress ->
                            Text(
                                progress.readableLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("github_full_batch_progress")
                            )
                            progress.currentState?.let {
                                Text(
                                    it.replace('_', ' '),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        if (binding.profileUid != context.mainProfileUid || profile?.uid != binding.profileUid || profile?.enabled != true) {
                            Text("This job retains its original profile. Its saved progress remains available after a selection change.", style = MaterialTheme.typography.bodySmall)
                        }
                        recovery.reason?.let { Text("Blocked: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        if (job == null) {
                            Text("Submission has not been confirmed.")
                            Text(recovery.nextAction, style = MaterialTheme.typography.bodySmall)
                            if (recovery.canReconcileRequest) TextButton(onClick = { model.reconnect(binding) }, enabled = !state.busy) { Text("Reconcile saved request") }
                        } else {
                            if (LocalChatProgressInHeader.current) Text(job.progressMessage, style = MaterialTheme.typography.bodyMedium) else EngineeringJobProgress(job)
                            job.controls.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            if (recovery.reason != null || job.state == "NEEDS_INPUT") Text(recovery.nextAction, style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = {
                                    detailsSection = "Activity"
                                    details = binding
                                    model.openWorkspace(binding)
                                }) {
                                    val unread = binding.unreadUpdateCount ?: binding.updates.count { it.revision > binding.seenRevision }
                                    Text(if (unread > 0) "Workspace ($unread new)" else "Workspace")
                                }
                                TextButton(onClick = { model.checkpoints(binding) }, enabled = !state.busy) { Text("Checkpoints") }
                                job.prUrl?.takeIf { it.startsWith("https://") }?.let { url -> TextButton(onClick = { uri.openUri(url) }) { Text("Review PR") } }
                                TextButton(onClick = { model.check(binding) }, enabled = !state.busy) { Text("Check saved job") }
                                if (binding.executionAdmission?.binding != null) {
                                    TextButton(onClick = { model.readRoutes(binding) }, enabled = !state.busy) { Text("Read through another address") }
                                }
                                if (job.controls.canPause) TextButton(onClick = { model.pause(binding, job) }, enabled = !state.busy) { Text("Pause") }
                                if (job.controls.canWithdraw) TextButton(onClick = { model.resumeOrKeepRunning(binding, job) }, enabled = !state.busy) { Text("Keep running") }
                                if (job.controls.canResume) TextButton(onClick = { model.resumeOrKeepRunning(binding, job) }, enabled = !state.busy) { Text("Resume") }
                                if (recovery.canCancel) TextButton(onClick = { model.control(binding, job, "cancel") }, enabled = !state.busy) { Text("Stop") }
                            }
                            binding.readRouteHandoffs.lastOrNull()?.let { handoff ->
                                Text("Saved-task reads · ${handoff.selection.endpoint} · ${if (handoff.state == "OBSERVED") "Original task verified" else "Awaiting task readback"}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (state.readRouteRequestId == binding.request.requestId) {
                                if (state.readRouteChoices.isEmpty()) Text("Verify another address for this paired PC in Gateway settings first.", style = MaterialTheme.typography.bodySmall)
                                state.readRouteChoices.forEach { route ->
                                    TextButton(onClick = { model.handoffReads(binding, route.id) }, enabled = !state.busy) { Text("${if (route.originalRoute) "Use original address" else "Use alternate address"} · ${route.endpoint}") }
                                }
                            }
                            if (job.mergeReady) {
                                Text("Review the exact merge approval at the bottom of this conversation.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
    details?.let { selected ->
        val current = state.bindings.firstOrNull { it.request.requestId == selected.request.requestId } ?: selected
        val recovery = gatewayRecoveryPresentation(current)
        var tab by remember(current.request.requestId, detailsSection) { mutableStateOf(detailsSection) }
        var updatePage by remember(current.request.requestId) { androidx.compose.runtime.mutableIntStateOf(0) }
        val activityCursors = if (state.workspaceRequestId == current.request.requestId) state.activityCursors else listOf(null)
        val activity = state.activityPage?.takeIf { it.requestId == current.request.requestId && it.beforeRevision == activityCursors.last() }
        val activityUpdates = activity?.updates ?: current.updates
        val hasEarlierActivity = activity?.hasMore ?: ((current.retainedUpdateCount ?: current.updates.size) > current.updates.size)
        val lastUpdatePage = (activityUpdates.size - 1).coerceAtLeast(0) / 20
        AlertDialog(
            onDismissRequest = {
                model.markSeen(current)
                model.closeWorkspace()
                details = null
            },
            title = { Text("Coding workspace") },
            text = {
                Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val observed = state.workspace?.takeIf {
                        state.workspaceRequestId == current.request.requestId &&
                            it.jobId == current.job?.id &&
                            it.gatewayId == current.gatewayId &&
                            it.principalId == current.principalId &&
                            it.repository == current.request.repository &&
                            it.branch == current.job?.branch &&
                            (it.historicalObservation != null || it.headSha == current.job?.headSha && it.revision >= (current.job?.revision ?: Int.MAX_VALUE))
                    }
                    if (observed == null || observed.historicalObservation != null) {
                        TextButton(onClick = { model.openWorkspace(current) }, enabled = !state.busy) { Text("Refresh from Gateway") }
                        if (observed?.historicalObservation != null) {
                            GatewayHistoricalWorkspacePanel(observed)
                        } else {
                            Text(if (state.busy) "Reading the saved job and its workspace…" else "The current workspace could not be verified, and no matching saved task plan is available.")
                            Text("Reconnect to the original Gateway before viewing current checks or using workspace actions.", style = MaterialTheme.typography.bodySmall)
                        }
                        return@Column
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("Plan", "Workers", "Agents", "Review", "Changes", "Tests", "Environment", "Tools", "Activity").forEach { section ->
                            androidx.compose.material3.FilterChip(selected = tab == section, onClick = { tab = section }, label = { Text(section) })
                        }
                    }
                    Text("${current.request.taskScope.replaceFirstChar { it.uppercase() }} · ${current.request.repository} · ${current.job?.headSha?.take(12) ?: "Awaiting revision"}")
                    when (tab) {
                        "Workers", "Agents", "Review", "Environment", "Tools" -> GatewayAgentWorkspaceSection(current, tab, state, model)
                        "Plan" -> {
                            Text(current.request.objective)
                            current.job?.workspacePlan?.takeIf(String::isNotBlank)?.let { Text(it) }
                            current.job?.workspaceSteps.orEmpty().forEach { step ->
                                Text("${if (step["done"]?.jsonPrimitive?.content == "true") "✓" else "○"} ${step["name"]?.jsonPrimitive?.content.orEmpty()}")
                            }
                            current.request.acceptance.forEach { item -> Text("${item.id} · ${item.checks.joinToString()}") }
                            current.job?.workspaceNextAction?.let { Text("Next action · $it") }
                            if (current.job?.conversationId != null && current.job?.terminal == false && current.job?.mergeReady == false) {
                                var edit by remember(current.request.requestId) { mutableStateOf("") }
                                val command = androidx.compose.runtime.saveable.rememberSaveable(current.request.requestId, edit) { java.util.UUID.randomUUID().toString() }
                                androidx.compose.material3.OutlinedTextField(edit, { edit = it.take(16000) }, label = { Text("Update the plan or acceptance criteria") })
                                TextButton(enabled = edit.isNotBlank() && !state.busy, onClick = { model.queuePlanEdit(current, edit.trim(), command) }) { Text("Queue instruction") }
                            }
                        }
                        "Changes" -> {
                            current.job?.changedFileCoverage?.let { coverage ->
                                val observed = coverage["observed_unique"]?.jsonPrimitive?.content
                                val expected = coverage["expected"]?.jsonPrimitive?.content
                                if (observed != null && expected != null) Text("Changed files verified: $observed of $expected")
                            }
                            val changed = current.job?.changedFiles.orEmpty()
                            if (changed.isEmpty()) Text("No changed files recorded yet.")
                            changed.forEach { Text(it) }
                            TextButton(onClick = { model.checkpoints(current) }, enabled = !state.busy) { Text("Inspect candidate diffs and checkpoints") }
                            current.job?.activeInstructionFiles.orEmpty().forEach { Text("Instructions · $it") }
                        }
                        "Tests" -> {
                            val checks = current.job?.tests.orEmpty() + current.job?.workspaceTests.orEmpty()
                            if (checks.isEmpty()) Text("No test receipts recorded yet.")
                            checks.forEach { check ->
                                Text("${check["name"]?.jsonPrimitive?.content.orEmpty()} · ${check["status"]?.jsonPrimitive?.content.orEmpty()}")
                                check["revision"]?.jsonPrimitive?.content?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                            current.job?.workspaceOutputs.orEmpty().forEach { output ->
                                val path = output["path"]?.jsonPrimitive?.content.orEmpty()
                                val status = output["state"]?.jsonPrimitive?.content
                                Text("$path · $status", style = MaterialTheme.typography.bodySmall)
                                output["sha256"]?.jsonPrimitive?.content?.let { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                                if (status == "RETAINED") {
                                    val download = model.outputDownloadKey(current, output)?.let { state.outputDownloads[it] }
                                    download?.let {
                                        Text(
                                            when {
                                                it.damaged -> "The saved download is damaged. Discard it before retrying."
                                                it.verified -> "Verified download ready to save."
                                                else -> "Retained ${it.bytes / 1024} of ${(it.total + 1023) / 1024} KiB. Retry continues this download."
                                            },
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    TextButton(enabled = !state.busy && download?.damaged != true, onClick = {
                                        wantedRequest = current.request.requestId
                                        wantedOutput = output.toString()
                                        saveOutput.launch(path.substringAfterLast('/'))
                                    }) { Text(if (download == null) "Save ${path.substringAfterLast('/')}" else "Retry save ${path.substringAfterLast('/')}") }
                                    if (download != null) TextButton(enabled = !state.busy, onClick = { model.discardOutputDownload(current, output) }) { Text("Discard downloaded data") }
                                }
                            }
                            TextButton(enabled = !state.busy, onClick = { model.discardOutputDownloads(current) }) { Text("Discard this chat's retained downloads") }
                            current.job?.completionVerification?.let { Text(it.toString()) }
                        }
                        else -> {
                            current.job?.workspaceWorkers.orEmpty().forEach { worker ->
                                Text("${worker["role"]?.jsonPrimitive?.content} · ${worker["id"]?.jsonPrimitive?.content} · ${worker["state"]?.jsonPrimitive?.content} (${worker["calls"]}/${worker["budget"]})")
                            }
                            Text("Job ${current.job?.id ?: current.request.requestId}", style = MaterialTheme.typography.bodySmall)
                            Text("Owner: ${current.principalId ?: "Not recorded"}\nProfile: ${recovery.profileUid}\nRepository: ${current.request.repository}\nHead: ${current.job?.headSha ?: "Not observed"}", style = MaterialTheme.typography.bodySmall)
                            Text("Stage: ${recovery.stage}\nRequested model: ${recovery.requestedModel}\nObserved model: ${recovery.observedModel}", style = MaterialTheme.typography.bodySmall)
                            Text("Execution identity: ${recovery.executionIdentity}\nHardware: ${recovery.hardware}", style = MaterialTheme.typography.bodySmall)
                            GatewayEngineeringBudgetStatus(current)
                            Text("Check saved job retrieves retained progress on the original route. Confirmed operations and partial output are preserved.")
                            if (lastUpdatePage > 0 || activityCursors.size > 1 || hasEarlierActivity) {
                                Row {
                                    TextButton(onClick = {
                                        if (updatePage > 0) {
                                            updatePage--
                                        } else {
                                            model.activityPage(current, activityCursors[activityCursors.lastIndex - 1], newer = true)
                                        }
                                    }, enabled = !state.busy && (updatePage > 0 || activityCursors.size > 1)) { Text("Newer evidence") }
                                    TextButton(onClick = {
                                        if (updatePage < lastUpdatePage) {
                                            updatePage++
                                        } else {
                                            activityUpdates.firstOrNull()?.revision?.let { before ->
                                                updatePage = 0
                                                model.activityPage(current, before)
                                            }
                                        }
                                    }, enabled = !state.busy && (updatePage < lastUpdatePage || hasEarlierActivity)) { Text("Earlier evidence") }
                                }
                            }
                            activityUpdates.asReversed().drop(updatePage.coerceAtMost(lastUpdatePage) * 20).take(20).forEach { update ->
                                Text("${java.time.Instant.ofEpochSecond(update.createdAt.toLong())}\n${update.message}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (activityUpdates.isEmpty()) Text(if (activityCursors.size > 1) "No earlier activity is retained." else current.job?.message ?: "Connecting to saved request")
                            current.job?.completionVerification?.let { Text("Requirement verification\n$it", style = MaterialTheme.typography.bodySmall) }
                            current.job?.latestEvidence?.get("receipt_id")?.jsonPrimitive?.content?.let { receipt ->
                                TextButton(onClick = { model.evidence(current, receipt) }, enabled = !state.busy) { Text("Inspect latest evidence") }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    model.markSeen(current)
                    model.closeWorkspace()
                    details = null
                }) { Text("Close") }
            }
        )
    }
    state.checkpoints?.let { (binding, history) ->
        var baseline by remember(history.jobId, history.revision) { mutableStateOf<String?>(null) }
        var selected by remember(history.jobId, history.revision) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = model::closeCheckpoints,
            title = { Text("Patch checkpoints") },
            text = {
                Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                    Text("${history.state} · ${history.headSha?.take(12).orEmpty()}")
                    history.candidates.forEach { candidate ->
                        TextButton(onClick = { selected = candidate.checkId }) {
                            Text("${if (selected == candidate.checkId) "Selected · " else ""}${candidate.checkIndex?.let { "Check $it" } ?: "Unvalidated candidate"}: ${candidate.status} · ${candidate.patchIdentity.take(12)}")
                        }
                    }
                    TextButton(onClick = { selected?.let { model.inspectCandidate(binding, it) } }, enabled = selected != null && !state.busy) { Text("Inspect patch and test output") }
                    if (history.candidates.size >= 2) {
                        TextButton(enabled = selected != null && !state.busy, onClick = { baseline = selected }) { Text("Use selected candidate as baseline") }
                        baseline?.let { first ->
                            Text("Baseline · ${first.take(12)}")
                            TextButton(enabled = selected != null && selected != first && !state.busy, onClick = { selected?.let { model.inspectCandidate(binding, it, left = first) } }) { Text("Compare selected candidate with baseline") }
                        }
                    }
                    if (history.candidates.isEmpty()) Text("No retained patch attempts yet.")
                    Text("Restore reruns validation and review. Published history remains unchanged.")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { selected?.let { model.restoreCandidate(binding, it) } },
                    enabled = !state.busy && selected != null && !history.published && history.state == "NEEDS_INPUT" && history.revision == binding.job?.revision
                ) { Text("Restore selected candidate") }
            },
            dismissButton = { TextButton(onClick = model::closeCheckpoints) { Text("Close") } }
        )
    }
    state.evidencePreview?.let { receipt ->
        AlertDialog(
            onDismissRequest = model::closeEvidence,
            title = { Text("Gateway evidence receipt") },
            text = {
                Column {
                    state.candidateCursor?.let { cursor ->
                        Row {
                            TextButton(enabled = !state.busy && cursor.offset > 0, onClick = { model.inspectCandidate(cursor.binding, cursor.checkId, (cursor.offset - 16000).coerceAtLeast(0), cursor.left) }) { Text("Previous page") }
                            TextButton(enabled = !state.busy && cursor.next != null, onClick = { cursor.next?.let { model.inspectCandidate(cursor.binding, cursor.checkId, it, cursor.left) } }) { Text("Next page") }
                        }
                    }
                    androidx.compose.runtime.key(state.candidateCursor?.offset) {
                        Text(receipt, Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = model::closeEvidence) { Text("Close") } }
        )
    }
}

/** The same allowance stays visible before admission and with the retained server receipt. */
@Composable
internal fun GatewayEngineeringBudgetStatus(binding: GatewayEngineeringBinding) {
    binding.budgetDescription()?.let { description ->
        Text(description, Modifier.testTag("gateway_engineering_budget"), style = MaterialTheme.typography.bodySmall)
    }
}

/** Multiple mounted surfaces share one observer, and backgrounding stops foreground polling. */
@Composable
internal fun GatewayEngineeringObservation(model: GatewayEngineeringViewModel, chatId: Int?) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val owner = remember { java.util.UUID.randomUUID().toString() }
    DisposableEffect(model, chatId, lifecycle, owner) {
        fun update() {
            if (chatId != null) model.setVisible(owner, chatId, lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        }
        val observer = LifecycleEventObserver { _, _ -> update() }
        lifecycle.addObserver(observer)
        update()
        onDispose {
            lifecycle.removeObserver(observer)
            if (chatId != null) model.setVisible(owner, chatId, false)
        }
    }
}

@Composable
internal fun EngineeringJobProgress(job: GatewayEngineeringJob, textSizeIncrease: Int = 0) {
    GitHubLoadingHeader(job.progressMessage, job.progressActive, (job.createdAt * 1000).toLong(), job.progressFinishedAt?.times(1000)?.toLong(), textSizeIncrease + 3, job.progress)
    Text("${job.branch} · Milestone ${job.milestonesCompleted}/${job.milestonesTotal} · ${job.repairAttempts} repair attempts", style = MaterialTheme.typography.labelSmall)
}

/** Restored from the durable job; authority remains bound to its current PR/head/revision. */
@Composable
internal fun GatewayMergeInteractions(chatId: Int, model: GatewayEngineeringViewModel = hiltViewModel()) {
    GatewayEngineeringObservation(model, chatId)
    val state by model.state.collectAsStateWithLifecycle()
    state.bindings.filter { it.chatId == chatId && it.job?.mergeReady == true && it.job?.controls?.status == dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringControlPolicy.Status.AVAILABLE }.forEach { binding ->
        val job = requireNotNull(binding.job)
        androidx.compose.runtime.key(job.id, job.revision, job.headSha) {
            GitHubPendingPrompt {
                ChatInteractionSurface(
                    inline = true,
                    onDismissRequest = {},
                    title = { Text("Merge PR #${job.pr}?") },
                    text = {
                        Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(job.repository)
                            Text(job.headSha.orEmpty(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                            Text("This approval applies only to this PR and commit, expires after 30 minutes, and is rejected if the head, base or merge policy changes.")
                            Text("Changed files\n" + job.changedFiles.joinToString("\n"))
                            Text("Test evidence\n" + job.tests.joinToString("\n") { "${it["name"]}: ${it["status"]}" })
                            Text("Completion scope: ${job.completionVerification?.get("scope") ?: "Review the requested requirements."}")
                            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    },
                    confirmButton = { Button(onClick = { model.control(binding, job, "approve") }, enabled = !state.busy) { Text("Approve & Merge") } },
                    dismissButton = { OutlinedButton(onClick = { model.control(binding, job, "request_changes") }, enabled = !state.busy) { Text("Request changes") } }
                )
            }
        }
    }
}
