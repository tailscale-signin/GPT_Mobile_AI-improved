package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventResultType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.diagnostics.redactLogMessage
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringControlPolicy
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressLinks
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareGovernor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal enum class DashboardLayout { ADAPTIVE, MISSION_CONTROL, TIMELINE, COMPACT }

internal enum class DashboardSection(val label: String) {
    OVERVIEW("Execution overview"),
    MISSION("Mission Control"),
    TIMELINE("Execution timeline"),
    REPOSITORY("Repository overview"),
    CI("CI and workflow results"),
    FLOW("Neural execution flow"),
    FINDINGS("Key findings"),
    IMPLEMENTATION("Implementation tracker"),
    INTELLIGENCE("Intelligence monitor"),
    GATEWAY("Gateway monitor"),
    FILES("Files and changes"),
    ROOT_CAUSE("Root cause analysis"),
    LOGS("Technical evidence and logs"),
    RECOVERY("Recovery and continuation"),
    REPORT("Final execution report")
}

internal fun dashboardSectionOrder(layout: DashboardLayout, visible: Set<DashboardSection>, hasFailures: Boolean, hasOperations: Boolean, hasJob: Boolean): List<DashboardSection> {
    val preferred = when (layout) {
        DashboardLayout.MISSION_CONTROL -> listOf(DashboardSection.MISSION, DashboardSection.IMPLEMENTATION, DashboardSection.CI, DashboardSection.REPOSITORY)
        DashboardLayout.TIMELINE -> listOf(DashboardSection.TIMELINE, DashboardSection.FLOW, DashboardSection.FINDINGS)
        DashboardLayout.ADAPTIVE -> when {
            hasFailures -> listOf(DashboardSection.CI, DashboardSection.ROOT_CAUSE, DashboardSection.FINDINGS, DashboardSection.TIMELINE)
            hasJob -> listOf(DashboardSection.GATEWAY, DashboardSection.IMPLEMENTATION, DashboardSection.TIMELINE)
            hasOperations -> listOf(DashboardSection.TIMELINE, DashboardSection.FINDINGS, DashboardSection.MISSION)
            else -> listOf(DashboardSection.MISSION, DashboardSection.REPOSITORY, DashboardSection.CI)
        }
        DashboardLayout.COMPACT -> return emptyList()
    }
    return (preferred + DashboardSection.entries).distinct().filter { it != DashboardSection.OVERVIEW && it in visible }
}

private fun ExecutionState.label() = name.lowercase().replaceFirstChar { it.uppercase() }

@Composable
internal fun GitHubExecutionDashboard(
    state: GitHubProgrammerState,
    selection: GitHubRepositoryContext,
    headSha: String,
    job: GatewayEngineeringJob?,
    endpoint: String?,
    profileName: String?,
    connection: ToolConnection,
    statusModel: GitHubLiveStatusViewModel,
    pulls: List<JsonObject>,
    staged: List<GitHubStagedFile>,
    patchStage: JsonObject?,
    refreshPulls: () -> Unit,
    repositoryDetails: @Composable () -> Unit,
    recoveryDetails: @Composable () -> Unit,
    savedJourneyJobs: Map<Int, GatewayEngineeringJob> = emptyMap(),
    journeyActivity: Map<String, dev.chungjungsoo.gptmobile.data.delegation.DelegationActivity> = emptyMap(),
    journeyActiveRunIds: Set<String> = emptySet(),
    verifications: Map<String, JsonObject> = emptyMap()
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("github_status_display_v2", Context.MODE_PRIVATE) }
    var layout by remember { mutableStateOf(DashboardLayout.entries.firstOrNull { it.name == prefs.getString("layout", null) } ?: DashboardLayout.ADAPTIVE) }
    var motion by remember { mutableStateOf(prefs.getBoolean("motion", true)) }
    var visible by remember { mutableStateOf(DashboardSection.entries.filter { prefs.getBoolean(it.name, true) }.toSet()) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable(state.chatId) { mutableStateOf(false) }
    val boundJob = job?.takeIf { it.chatId == state.chatId && it.repository.equals(selection.fullName, true) && it.branch == selection.ref }
    val projection = remember(state, boundJob, headSha) { projectExecutionDashboard(state, boundJob, headSha) }
    val links = remember(endpoint, selection) { runCatching { GitHubProgressLinks(endpoint, selection.fullName) }.getOrNull() }
    val uri = LocalUriHandler.current
    fun open(url: String?) {
        if (url != null && links?.accepts(url) == true) runCatching { uri.openUri(url) }
    }
    val observedLive by statusModel.state.collectAsStateWithLifecycle()
    val live = statusModel.statusFor(connection, selection, observedLive)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestPulls by androidx.compose.runtime.rememberUpdatedState(pulls)
    val latestRefresh by androidx.compose.runtime.rememberUpdatedState(refreshPulls)
    LaunchedEffect(statusModel, connection, selection, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            statusModel.observe(connection, selection, { latestRefresh() }) {
                latestPulls.mapNotNull { pr ->
                    ((pr["head"] as? JsonObject)?.get("sha") as? JsonPrimitive)?.content
                }.filter { it.matches(Regex("[a-fA-F0-9]{40}")) }.toSet()
            }
        }
    }
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val displayStatus = boundJob?.let {
        gatewayDashboardStatus(it.state, it.controls.status == GatewayEngineeringControlPolicy.Status.PAUSED)
    } ?: projection.status
    val animationsEnabled = motion && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && android.animation.ValueAnimator.areAnimatorsEnabled()
    val currentChecks = remember(live.rows, headSha) {
        latestWorkflowAttempts(live.rows.filter { headSha.isNotBlank() && it.headSha.equals(headSha, true) })
    }
    val failedChecks = remember(currentChecks) {
        currentChecks.count { githubCheckState(it.status) == "Failed" }
    }
    val activeCalls = remember(projection.operations) { projection.operations.count { it.state == ExecutionState.RUNNING } }
    val critical = displayStatus in setOf(ExecutionState.FAILED, ExecutionState.BLOCKED, ExecutionState.WAITING, ExecutionState.CANCELLED)
    val objective = projection.runs.firstOrNull()?.let { run -> state.messages.firstOrNull { it.id == run.userMessageId }?.content }
    val hasFailures = projection.failedCalls > 0 || failedChecks > 0
    val sections = remember(layout, visible, hasFailures, projection.operations.isNotEmpty(), boundJob != null) {
        dashboardSectionOrder(layout, visible, hasFailures, projection.operations.isNotEmpty(), boundJob != null)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("GitHub Chat", style = MaterialTheme.typography.titleLarge)
                Text("Command Journey", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            }
            TextButton(onClick = { settings = !settings }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Display") }
        }
        if (settings) {
            DashboardCard("Status display settings") {
                DashboardLayout.entries.forEach { option ->
                    FilterChip(selected = layout == option, onClick = {
                        layout = option
                        prefs.edit().putString("layout", option.name).apply()
                    }, label = { Text(option.name.lowercase().replace('_', ' ')) })
                }
                FilterChip(selected = motion, onClick = {
                    motion = !motion
                    prefs.edit().putBoolean("motion", motion).apply()
                }, label = { Text("Animations") })
                Text("${visible.size}/15 components", style = MaterialTheme.typography.labelMedium)
                DashboardSection.entries.forEach { section ->
                    FilterChip(selected = section in visible, onClick = {
                        visible = if (section in visible) visible - section else visible + section
                        prefs.edit().putBoolean(section.name, section in visible).apply()
                    }, label = { Text(section.label) })
                }
            }
        }
        if (critical || DashboardSection.OVERVIEW in visible) {
            DashboardCard("Execution overview") {
                Text(
                    displayStatus.label(),
                    style = MaterialTheme.typography.headlineSmall,
                    color = if (critical) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
                val done = projection.verifiedRequirements
                val total = projection.totalRequirements
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    when {
                        done != null && total != null && total > 0 -> {
                            CircularProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.size(42.dp))
                            Text("$done/$total requirements verified")
                        }
                        displayStatus == ExecutionState.RUNNING && animationsEnabled -> {
                            CircularProgressIndicator(modifier = Modifier.size(42.dp))
                            Text("Measuring progress")
                        }
                        else -> Text("Requirement progress unverified", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DashboardMetric("Completed calls", projection.completedCalls.toString(), MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                    DashboardMetric("Failed calls", projection.failedCalls.toString(), MaterialTheme.colorScheme.error, Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DashboardMetric("Active calls", activeCalls.toString(), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                    DashboardMetric(
                        "Observed failed runs",
                        if (live.checkedAt == null || currentChecks.isEmpty()) "Unknown" else failedChecks.toString(),
                        MaterialTheme.colorScheme.error,
                        Modifier.weight(1f)
                    )
                }
                Text("Intelligence · ${state.profileSettings.intelligenceLevel.name.lowercase().replace('_', ' ')}")
                Text("Profile · ${profileName ?: "Not selected"}")
                Text("Execution · ${if (boundJob != null) "Gateway job observed" else "Route not confirmed here"}")
                boundJob?.let {
                    Text("Reported Gateway phase · ${it.state}")
                    it.controls.progressLabel?.let { label -> Text(label, style = MaterialTheme.typography.bodySmall) }
                }
                Text("Current operation · ${projection.operations.lastOrNull { it.state == ExecutionState.RUNNING }?.title ?: "None recorded"}")
                val start = projection.runs.minOfOrNull { it.startedAt ?: it.createdAt }
                val end = projection.runs.mapNotNull { it.completedAt }.maxOrNull()
                if (boundJob != null) {
                    val jobEnd = boundJob.finishedAt ?: boundJob.serverNow
                    if (jobEnd != null && jobEnd.isFinite() && boundJob.createdAt.isFinite() && jobEnd >= boundJob.createdAt) {
                        Text("Reported job elapsed · ${(jobEnd - boundJob.createdAt).toLong()} s")
                    }
                } else if (start != null) {
                    DashboardElapsedTime(start, end, displayStatus == ExecutionState.RUNNING || displayStatus == ExecutionState.WAITING)
                }
                if (projection.stale) Text("Earlier evidence belongs to ${state.context?.commitSha?.take(8)}", color = MaterialTheme.colorScheme.error)
            }
        }
        CommandJourney(
            state, projection, boundJob, headSha,
            failedChecks.takeIf { live.checkedAt != null && currentChecks.isNotEmpty() && live.error == null },
            animationsEnabled, savedJourneyJobs, journeyActivity, journeyActiveRunIds
        )
        if (layout == DashboardLayout.COMPACT || DashboardSection.OVERVIEW !in visible || (critical && DashboardSection.RECOVERY !in visible)) {
            if (hasFailures || projection.stale || critical) {
                DashboardCard("Attention required") {
                    if (projection.failedCalls > 0) Text("Observed failed operations · ${projection.failedCalls}", color = MaterialTheme.colorScheme.error)
                    if (failedChecks > 0) Text("Observed failed CI runs · $failedChecks", color = MaterialTheme.colorScheme.error)
                    if (projection.stale) Text("Evidence belongs to an earlier revision.", color = MaterialTheme.colorScheme.error)
                    if (critical) {
                        Text("Execution · ${displayStatus.label()}")
                        if (layout == DashboardLayout.COMPACT || DashboardSection.RECOVERY !in visible) recoveryDetails()
                    }
                }
            }
        }
        if (layout == DashboardLayout.COMPACT) {
            Text("${selection.fullName} · ${selection.ref} · ${projection.completedCalls} completed calls")
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val wide = maxWidth >= 840.dp && layout != DashboardLayout.TIMELINE
                val content: @Composable (DashboardSection) -> Unit = { section ->
                    when (section) {
                        DashboardSection.MISSION -> DashboardCard(section.label) {
                            Text(objective?.take(2000) ?: "No task selected")
                            Text("${selection.fullName} · ${selection.ref}")
                            Text("Head · ${headSha.take(12).ifBlank { "Not observed" }}")
                            Text("Phase · ${displayStatus.label()}")
                        }
                        DashboardSection.TIMELINE -> DashboardCard(section.label) {
                            if (projection.operations.isEmpty()) Text("No recorded operations")
                            var pageSize by rememberSaveable(state.chatId) { mutableStateOf(50) }
                            projection.operations.takeLast(pageSize).forEach { operation ->
                                androidx.compose.runtime.key(operation.id) {
                                    ExecutionTimelineEntry(operation, animationsEnabled)
                                }
                            }
                            if (projection.operations.size > pageSize) {
                                TextButton(onClick = { pageSize += 50 }) { Text("Load earlier operations") }
                            }
                        }
                        DashboardSection.REPOSITORY -> DashboardCard(section.label) {
                            Text(selection.fullName)
                            Text("${selection.ref} · ${headSha.take(12).ifBlank { "Unknown head" }}")
                            Text("Open pull requests loaded · ${pulls.size}")
                            pulls.take(10).forEach { pr ->
                                val url = (pr["html_url"] as? JsonPrimitive)?.content
                                val number = (pr["number"] as? JsonPrimitive)?.content.orEmpty()
                                TextButton(onClick = { open(url) }) { Text("PR #$number") }
                            }
                        }
                        DashboardSection.CI -> DashboardCard(section.label) {
                            val current = currentChecks
                            Text("${selection.ref} · ${headSha.take(12).ifBlank { "Unknown revision" }}", style = MaterialTheme.typography.titleSmall)
                            val running = current.count { githubCheckState(it.status) == "Running" }
                            val passed = current.count { githubCheckState(it.status) == "Passed" }
                            val other = current.size - passed - running - failedChecks
                            if (current.isNotEmpty()) {
                                Text("$passed passed · $running waiting · $failedChecks failed · $other other")
                                if (live.hasMore) Text("More runs are available", style = MaterialTheme.typography.bodySmall)
                            }
                            if (current.isEmpty()) Text("No runs observed for this revision")
                            val observedAt = live.checkedAt
                            if (observedAt == null) {
                                Text("Checks not yet observed")
                            } else {
                                Text("Last observation · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(observedAt))}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (live.error != null) Text("Retained results may be stale.", color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { statusModel.refresh() }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Refresh checks")
                            }
                            var runLimit by rememberSaveable(selection.fullName, headSha) { mutableStateOf(8) }
                            val ordered = current.sortedByDescending { it.status in setOf("failure", "timed_out", "action_required", "startup_failure") }
                            ordered.take(runLimit).forEach { row ->
                                androidx.compose.runtime.key(row.id, row.attempt) {
                                    val expanded = row.id in live.expanded
                                    TextButton(onClick = { statusModel.expand(row.id) }) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            GitHubStatusLight(row.status)
                                            Text("${row.title} · ${githubCheckState(row.status)} · attempt ${row.attempt}")
                                        }
                                    }
                                    if (expanded) {
                                        Text("Run ${row.runId ?: row.id} · attempt ${row.attempt}")
                                        TextButton(onClick = { open(row.url) }) { Text("Open logs") }
                                        val jobs = live.rows.filter {
                                            it.parentId == row.id &&
                                                it.attempt == row.attempt &&
                                                it.headSha.equals(row.headSha, true)
                                        }
                                        var jobLimit by rememberSaveable(row.id, row.attempt) { mutableStateOf(8) }
                                        if (jobs.isEmpty()) Text("No jobs observed for this attempt yet")
                                        jobs.take(jobLimit).forEach { child ->
                                            Surface(
                                                modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                                                shape = RoundedCornerShape(10.dp),
                                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                            ) {
                                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        GitHubStatusLight(child.status)
                                                        Text(redactLogMessage(child.title), style = MaterialTheme.typography.titleSmall)
                                                    }
                                                    Text(child.status, style = MaterialTheme.typography.labelMedium)
                                                    child.stepDetails.take(12).forEach { step ->
                                                        Text(redactLogMessage(step.take(400)), style = MaterialTheme.typography.bodySmall)
                                                    }
                                                    if (child.stepDetails.size > 12) Text("Additional steps available in job logs")
                                                    TextButton(onClick = { open(child.url) }) { Text("Open job logs") }
                                                }
                                            }
                                        }
                                        if (jobs.size > jobLimit) {
                                            TextButton(onClick = { jobLimit += 8 }) { Text("Show more observed jobs") }
                                        }
                                        if (row.id in live.moreJobs) {
                                            TextButton(onClick = { statusModel.moreJobs(row.id) }) { Text("Load more jobs · results incomplete") }
                                        }
                                    }
                                }
                            }
                            if (ordered.size > runLimit) {
                                TextButton(onClick = { runLimit += 8 }) { Text("Show more observed runs") }
                            }
                            live.error?.let { Text("Check refresh failed", color = MaterialTheme.colorScheme.error) }
                            TextButton(onClick = { details = !details }) {
                                Text(if (details) "Hide live checks and repair controls" else "Inspect live checks and repair controls")
                            }
                        }
                        DashboardSection.FLOW -> if (projection.runs.isNotEmpty() || boundJob?.acceptance?.any { it.dependsOn.isNotEmpty() } == true) {
                            DashboardCard(section.label) {
                                if (projection.runs.isNotEmpty()) {
                                    val nodes = remember(projection, state.messages, state.chatId) { executionNodes(projection, state) }
                                    ExecutionDependencyGraph("Recorded run ownership and delegation", nodes)
                                }
                                if (boundJob != null && boundJob.acceptance.any { it.dependsOn.isNotEmpty() }) {
                                    ExecutionDependencyGraph(
                                        "Gateway requirement dependencies",
                                        boundJob.acceptance.map {
                                            it.run {
                                                ExecutionNode(id, id, checks.joinToString("\n"), dependsOn)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                        DashboardSection.FINDINGS -> DashboardCard(section.label) {
                            val runIds = projection.runs.map { it.runId }.toSet()
                            val repository = selection.fullName
                            val scope = state.context
                            if (scope != null && repository.equals("${scope.owner}/${scope.repo}", true) && scope.ref == selection.ref && scope.connectionUid == connection.connectionUid) {
                                androidx.compose.runtime.key(state.chatId, scope, runIds) {
                                    val issues by produceState(emptyList<GitHubIssuePreview>(), state.events, verifications) {
                                        value = withContext(Dispatchers.Default) {
                                            val repairByRun = mutableMapOf<String, Map<Int, GitHubIssuePreview.Repair>>()
                                            val observations = state.events.asSequence().filter {
                                                it.runId in runIds &&
                                                    it.connectionUidSnapshot == scope.connectionUid &&
                                                    it.toolName.substringBefore("__") == "github_issue" &&
                                                    it.status == ToolEventStatus.COMPLETED &&
                                                    !it.isError &&
                                                    it.resultType == ToolEventResultType.CHECKPOINT
                                            }.toList().takeLast(32).flatMap {
                                                val repairs = repairByRun.getOrPut(it.runId) { GitHubIssuePreview.repairs(verifications[it.runId], repository) }
                                                GitHubIssuePreview.read(it.result.orEmpty(), repository, it.eventId, repairs)
                                            }
                                            GitHubIssuePreview.latest(observations)
                                        }
                                    }
                                    if (issues.isNotEmpty()) {
                                        var offset by rememberSaveable { mutableStateOf(0) }
                                        val first = offset.coerceIn(0, issues.lastIndex / 5 * 5)
                                        val end = minOf(first + 5, issues.size)
                                        val inspected = issues.count { it.inspected }
                                        Text("Issues in recent receipts · ${issues.size}", style = MaterialTheme.typography.titleSmall)
                                        Text("$inspected inspected · ${issues.size - inspected} listed only", style = MaterialTheme.typography.bodySmall)
                                        for (issue in issues.subList(first, end)) {
                                            Surface(
                                                modifier = Modifier.fillMaxWidth(),
                                                shape = RoundedCornerShape(10.dp),
                                                color = MaterialTheme.colorScheme.surfaceContainerLow
                                            ) {
                                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Text("#${issue.number} · ${redactLogMessage(issue.title)}", style = MaterialTheme.typography.titleSmall)
                                                    val stateLabel = if (issue.closed) "Closed" else "Open"
                                                    val observed = if (issue.inspected) "Details read" else "Listed"
                                                    Text("${issue.priorityLabel} · $stateLabel · $observed", style = MaterialTheme.typography.labelMedium)
                                                    val status = issue.repair?.summary(headSha) ?: "No verified change in this run"
                                                    Text(status, style = MaterialTheme.typography.bodySmall)
                                                    Text("Receipt ${redactLogMessage(issue.receipt.take(12))}", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                        }
                                        if (issues.size > 5) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                TextButton(onClick = { offset = first - 5 }, enabled = first > 0) { Text("Previous") }
                                                Text("${first + 1}–$end of ${issues.size}", style = MaterialTheme.typography.labelMedium)
                                                TextButton(onClick = { offset = end }, enabled = end < issues.size) { Text("Next") }
                                            }
                                        }
                                    }
                                }
                            }
                            val outcomes = projection.operations.groupBy { it.state }
                            listOf(
                                "Observed failures" to outcomes[ExecutionState.FAILED].orEmpty(),
                                "Completed operations" to outcomes[ExecutionState.COMPLETED].orEmpty(),
                                "Outstanding operations" to projection.operations.filter { it.state in setOf(ExecutionState.WAITING, ExecutionState.RUNNING, ExecutionState.PENDING) }
                            ).forEach { (label, operations) ->
                                if (operations.isNotEmpty()) {
                                    Text("$label · ${operations.size}", style = MaterialTheme.typography.labelLarge)
                                    operations.takeLast(4).forEach { Text("${it.title} · ${it.evidenceId}", style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                            if (outcomes.isEmpty()) Text("No operation outcomes recorded")
                        }
                        DashboardSection.IMPLEMENTATION -> if (boundJob != null || staged.isNotEmpty() || patchStage != null || projection.operations.isNotEmpty()) {
                            DashboardCard(section.label) {
                                Text("Staged files · ${staged.size}")
                                Text("Completed operations · ${projection.completedCalls}")
                                boundJob?.let { Text("Gateway reported changes · ${it.changedFiles.size} files") }
                                if (projection.requirements.isNotEmpty()) {
                                    var expanded by rememberSaveable(boundJob?.id) { mutableStateOf(false) }
                                    val shown = if (expanded) projection.requirements else projection.requirements.take(8)
                                    shown.forEach { requirement ->
                                        androidx.compose.runtime.key(requirement.id) {
                                            DashboardRequirementRow(requirement)
                                        }
                                    }
                                    if (projection.requirements.size > 8) {
                                        TextButton(onClick = { expanded = !expanded }) {
                                            Text(if (expanded) "Show fewer requirements" else "Show all ${projection.requirements.size} requirements")
                                        }
                                    }
                                }
                                Text("Verification · ${projection.verifiedRequirements?.toString() ?: "Unverified"}/${projection.totalRequirements ?: "Unknown"}")
                                boundJob?.let { Text("Test records · ${it.tests.size}") }
                            }
                        }
                        DashboardSection.INTELLIGENCE -> DashboardCard(section.label) {
                            IntelligenceStatusPanel(projection.runs.map { it.runId }.toSet())
                            Text("Model · ${projection.runs.map { it.modelSnapshot }.distinct().joinToString().ifBlank { "Not observed" }}")
                            Text("Provider · ${projection.runs.map { it.providerSnapshot }.distinct().joinToString().ifBlank { "Not observed" }}")
                            Text("Recorded runs · ${projection.runs.size}")
                            val markers = state.messages.filter { message ->
                                projection.runs.any { it.assistantMessageId == message.id && it.chatId == message.chatId }
                            }.flatMap { it.effectiveTimeline() }
                            Text("Generation receipts · ${markers.count { it.generation != null }}")
                            Text("Delegation records · ${markers.mapNotNull { it.delegationInvocationId }.distinct().size}")
                            val routes = markers.mapNotNull { it.responseSource?.transport?.name }.distinct()
                            if (routes.isNotEmpty()) Text("Observed transports · ${routes.joinToString()}")
                            Text("Retained tool calls · ${projection.operations.size}")
                            Text("Input tokens · ${projection.inputTokens ?: "Not reported"}")
                            Text("Output tokens · ${projection.outputTokens ?: "Not reported"}")
                            Text("Tool calls · ${projection.completedCalls} completed · ${projection.failedCalls} failed")
                            val webCalls = projection.operations.filter {
                                it.title in setOf("web_search", "web_read", "web_crawl", "web_extract", "web_research", "web_verify", "web_evidence", "web_job_status", "crawler", "read_url")
                            }
                            if (webCalls.isNotEmpty()) {
                                Text("Web Search", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    DashboardMetric("Web calls", webCalls.size.toString(), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                                    DashboardMetric("Completed", webCalls.count { it.state == ExecutionState.COMPLETED || it.state == ExecutionState.VERIFIED }.toString(), MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                                    DashboardMetric("Failed", webCalls.count { it.error }.toString(), MaterialTheme.colorScheme.error, Modifier.weight(1f))
                                }
                                Text("Retained tool activity · source verification is reported in the tool receipts.", style = MaterialTheme.typography.bodySmall)
                            }
                            DashboardDeviceResources()
                        }
                        DashboardSection.GATEWAY -> if (boundJob != null) {
                            DashboardCard(section.label) {
                                Text("Job · ${boundJob.id}")
                                Text("State · ${boundJob.state}")
                                Text("Revision · ${boundJob.revision}")
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    DashboardMetric("Repair attempts", boundJob.repairAttempts.toString(), MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                                    DashboardMetric("Worker records", boundJob.workspaceWorkers.size.toString(), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                                }
                                Text("Durable detach · ${if (boundJob.detachSafe && boundJob.acceptedAt != null) "Reported accepted" else "Not confirmed"}")
                                if (boundJob.milestonesTotal > 0 && boundJob.milestonesCompleted in 0..boundJob.milestonesTotal) {
                                    Text("Reported milestones · ${boundJob.milestonesCompleted}/${boundJob.milestonesTotal}", style = MaterialTheme.typography.labelLarge)
                                    androidx.compose.material3.LinearProgressIndicator(
                                        progress = { boundJob.milestonesCompleted.toFloat() / boundJob.milestonesTotal },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Text("Milestones are not verified requirements.", style = MaterialTheme.typography.bodySmall)
                                }
                                boundJob.executionMode?.let { Text("Reported execution mode · ${redactLogMessage(it)}") }
                                boundJob.workspaceNextAction?.let {
                                    Text("Reported next action · ${redactLogMessage(it.take(400))}")
                                }
                                boundJob.batchProgress?.let { batch ->
                                    Text(redactLogMessage(batch.readableLabel))
                                }
                                if (boundJob.workspaceWorkers.isNotEmpty()) {
                                    var expanded by rememberSaveable(boundJob.id) { mutableStateOf(false) }
                                    TextButton(onClick = { expanded = !expanded }) {
                                        Text(if (expanded) "Hide worker details" else "Inspect worker records")
                                    }
                                    if (expanded) {
                                        boundJob.workspaceWorkers.take(24).forEach { worker ->
                                            val role = worker.dashboardField("role") ?: "Worker"
                                            val status = worker.dashboardField("state") ?: "Not reported"
                                            Text("$role · $status", style = MaterialTheme.typography.labelLarge)
                                            worker.dashboardField("id")?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                            val calls = worker.dashboardField("calls")
                                            val budget = worker.dashboardField("budget")
                                            if (calls != null || budget != null) {
                                                Text("Reported calls · ${calls ?: "Unknown"}/${budget ?: "Unknown"}", style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                        if (boundJob.workspaceWorkers.size > 24) Text("Showing 24 of ${boundJob.workspaceWorkers.size} worker records")
                                    }
                                }
                                Text("Worker records are reported job data, not a live host utilization measurement.", style = MaterialTheme.typography.bodySmall)
                                Text("Installation resource measurements are separate from job observations.", style = MaterialTheme.typography.bodySmall)
                                if (profileName != null) {
                                    TextButton(onClick = { details = !details }) {
                                        Text(if (details) "Hide live Gateway resources and checks" else "Inspect live Gateway resources and checks")
                                    }
                                }
                            }
                        }
                        DashboardSection.FILES -> if (boundJob?.changedFiles?.isNotEmpty() == true || staged.isNotEmpty() || patchStage != null) {
                            DashboardCard(section.label) {
                                staged.take(20).forEach { file ->
                                    var expanded by rememberSaveable(file.path) { mutableStateOf(false) }
                                    TextButton(onClick = { expanded = !expanded }) { Text("Staged · ${file.path}") }
                                    if (expanded) {
                                        Text("Before", style = MaterialTheme.typography.labelLarge)
                                        Text(redactLogMessage(file.original.take(4000)), style = MaterialTheme.typography.bodySmall)
                                        if (file.original.length > 4000) Text("Before preview truncated")
                                        Text("After", style = MaterialTheme.typography.labelLarge)
                                        Text(redactLogMessage(file.content.take(4000)), style = MaterialTheme.typography.bodySmall)
                                        if (file.content.length > 4000) Text("After preview truncated")
                                    }
                                }
                                patchStage?.let { GitHubPatchPreview(it) }
                                val before = boundJob?.sourceSha
                                val after = boundJob?.headSha
                                if (before != null && after != null) {
                                    TextButton(onClick = { open(links?.compare(before, after)) }) { Text("View revision diff") }
                                }
                                boundJob?.changedFiles.orEmpty().take(100).forEach { path ->
                                    TextButton(onClick = { open(links?.source(path, after ?: headSha)) }) { Text(path) }
                                }
                            }
                        }
                        DashboardSection.ROOT_CAUSE -> if (hasFailures) {
                            DashboardCard(section.label) {
                                Text("Symptom · ${projection.failedCalls} failed operations")
                                projection.operations.filter { it.error }.takeLast(5).forEach { operation ->
                                    Text("Evidence · ${operation.title} · ${operation.evidenceId}")
                                }
                                currentChecks.filter { it.status in setOf("failure", "timed_out", "action_required", "startup_failure") }.take(5).forEach { row ->
                                    TextButton(onClick = { open(row.url) }) { Text("${row.title} · attempt ${row.attempt}") }
                                }
                                Text("Verified cause · Unavailable", color = MaterialTheme.colorScheme.tertiary)
                                boundJob?.workspaceNextAction?.let {
                                    Text("Reported next action · ${redactLogMessage(it.take(400))}")
                                }
                                Text("Post-repair verification · ${projection.verifiedRequirements?.let { "$it requirements verified" } ?: "Unavailable"}")
                                Text("A completed operation or passing check does not by itself establish the cause.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        DashboardSection.LOGS -> DashboardCard(section.label) {
                            val taskId = projection.runs.firstOrNull()?.userMessageId
                            var query by rememberSaveable(state.chatId, taskId) { mutableStateOf("") }
                            var failuresOnly by rememberSaveable(state.chatId, taskId) { mutableStateOf(false) }
                            var receiptLimit by rememberSaveable(state.chatId, taskId, query, failuresOnly) { mutableStateOf(50) }
                            OutlinedTextField(query, { query = it.take(200) }, label = { Text("Search receipts") }, singleLine = true)
                            FilterChip(selected = failuresOnly, onClick = { failuresOnly = !failuresOnly }, label = { Text("Failures only") })
                            val records = remember(projection.operations, query, failuresOnly) {
                                projection.operations.filter { (!failuresOnly || it.error) && ("${it.title} ${it.evidenceId} ${it.state}").contains(query, true) }
                            }
                            val eventsByReceipt = remember(state.events, projection.runs) {
                                val runIds = projection.runs.mapTo(hashSetOf()) { it.runId }
                                state.events.filter { it.runId in runIds }.associateBy { it.runId to it.eventId }
                            }
                            Text("Showing ${minOf(receiptLimit, records.size)} of ${records.size} matching receipts", style = MaterialTheme.typography.labelMedium)
                            records.takeLast(receiptLimit).forEach { operation ->
                                androidx.compose.runtime.key(operation.id) {
                                    var expanded by rememberSaveable(operation.id) { mutableStateOf(false) }
                                    TextButton(onClick = { expanded = !expanded }) { Text("${redactLogMessage(operation.title)} · ${operation.state.label()}") }
                                    if (expanded) {
                                        val event = eventsByReceipt[operation.runId to operation.evidenceId]
                                        Text(redactLogMessage("${operation.evidenceId} · sequence ${operation.sequence}"), style = MaterialTheme.typography.bodySmall)
                                        event?.error?.let { Text(redactLogMessage(it.take(4000)), style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                            }
                            if (records.size > receiptLimit) {
                                TextButton(onClick = { receiptLimit += 50 }) { Text("Show more matching receipts") }
                            }
                            val exportCount = minOf(100, records.size)
                            TextButton(onClick = {
                                val report = records.takeLast(exportCount).joinToString("\n") {
                                    redactLogMessage("${it.evidenceId} · ${it.title} · ${it.state}")
                                }
                                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                                context.startActivity(Intent.createChooser(intent, "Share redacted receipts"))
                            }, enabled = exportCount > 0) { Text("Export $exportCount latest matching receipts") }
                        }
                        DashboardSection.RECOVERY -> if (critical) {
                            DashboardCard(section.label) {
                                Text("Last completed · ${projection.operations.lastOrNull { it.state == ExecutionState.COMPLETED }?.title ?: "None recorded"}")
                                Text("Interruption · ${displayStatus.label()}")
                                boundJob?.blockedReason?.let { reason ->
                                    reason.dashboardField("code")?.let { Text("Reported blocker · $it", color = MaterialTheme.colorScheme.error) }
                                    reason.dashboardField("message")?.let { Text(it) }
                                }
                                boundJob?.workspaceNextAction?.let { Text("Reported next action · ${redactLogMessage(it.take(400))}") }
                                recoveryDetails()
                            }
                        }
                        DashboardSection.REPORT -> if (displayStatus in setOf(ExecutionState.COMPLETED, ExecutionState.FAILED, ExecutionState.BLOCKED, ExecutionState.CANCELLED)) {
                            DashboardCard(section.label) {
                                Text("Outcome · ${displayStatus.label()}")
                                Text("${projection.completedCalls} completed calls · ${projection.failedCalls} failed")
                                Text("Verified requirements · ${projection.verifiedRequirements ?: "Not verified"}")
                                Text("Input tokens · ${projection.inputTokens ?: "Not reported"}")
                                Text("Output tokens · ${projection.outputTokens ?: "Not reported"}")
                                boundJob?.let { job ->
                                    job.headSha?.let { Text("Reported revision · $it") }
                                    Text("Reported changed files · ${job.changedFiles.size}")
                                    Text("Reported tests · ${job.tests.size}")
                                    job.pr?.let { number ->
                                        TextButton(onClick = { open(job.prUrl) }, enabled = job.prUrl?.let { links?.accepts(it) } == true) { Text("PR #$number") }
                                    }
                                    job.mergeSha?.let { Text("Reported merge revision · $it") }
                                    Text("Merge readiness · ${if (job.mergeReady) "Reported ready" else "Not confirmed"}")
                                }
                                projection.operations.filter { it.error }.takeLast(10).forEach {
                                    Text("Failed · ${it.title} · ${it.evidenceId}")
                                }
                                projection.runs.mapNotNull { it.terminalError }.distinct().take(6).forEach {
                                    Text(redactLogMessage(it.take(600)), color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        DashboardSection.OVERVIEW -> Unit
                    }
                    Unit
                }
                if (wide) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            sections.filterIndexed { index, _ -> index % 2 == 0 }.forEach { androidx.compose.runtime.key(it) { content(it) } }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            sections.filterIndexed { index, _ -> index % 2 == 1 }.forEach { androidx.compose.runtime.key(it) { content(it) } }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        sections.forEach { androidx.compose.runtime.key(it) { content(it) } }
                    }
                }
            }
        }
        if (details && (DashboardSection.CI in visible || DashboardSection.GATEWAY in visible)) repositoryDetails()
    }
}

/** Keep clock invalidations inside this small composable, not the entire dashboard. */
@Composable
internal fun DashboardElapsedTime(start: Long, end: Long?, running: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(System.currentTimeMillis() / 1000, start, running, lifecycle) {
        if (running) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    value = System.currentTimeMillis() / 1000
                    delay(1000)
                }
            }
        }
    }
    val observedEnd = if (running) now else end
    if (observedEnd != null) Text("Elapsed · ${(observedEnd - start).coerceAtLeast(0)} s")
}

internal fun dashboardProcessCpuPercent(previousCpuMs: Long, cpuMs: Long, previousElapsedMs: Long, elapsedMs: Long): Double? {
    if (previousCpuMs < 0 || previousElapsedMs < 0 || cpuMs < previousCpuMs || elapsedMs <= previousElapsedMs) return null
    return (cpuMs - previousCpuMs).toDouble() / (elapsedMs - previousElapsedMs) * 100.0
}

internal fun dashboardMemoryUsedFraction(totalBytes: Long, availableBytes: Long): Float? =
    if (totalBytes > 0 && availableBytes in 0..totalBytes) (totalBytes - availableBytes).toDouble().div(totalBytes).toFloat() else null

private data class DashboardDeviceResourceSample(
    val cpuPercent: Double?,
    val availableRamBytes: Long?,
    val totalRamBytes: Long?,
    val hardwareSummary: String?,
    val observedAt: Long
)

/** Only samples the Android client, on demand, while its resource panel is visible and resumed. */
@Composable
private fun DashboardDeviceResources() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(if (expanded) "Hide phone resource monitor" else "Inspect phone resources")
    }
    if (expanded) {
        val context = LocalContext.current.applicationContext
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val sample by produceState<DashboardDeviceResourceSample?>(null, context, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var previousCpu: Long? = null
                var previousElapsed: Long? = null
                try {
                    while (true) {
                        val cpu = android.os.Process.getElapsedCpuTime()
                        val elapsed = SystemClock.elapsedRealtime()
                        val cpuPercent = previousCpu?.let { before ->
                            previousElapsed?.let { clock -> dashboardProcessCpuPercent(before, cpu, clock, elapsed) }
                        }
                        previousCpu = cpu
                        previousElapsed = elapsed
                        value = withContext(Dispatchers.IO) {
                            val memory = runCatching {
                                val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                                manager?.let { ActivityManager.MemoryInfo().also(it::getMemoryInfo) }
                            }.getOrNull()
                            val total = memory?.totalMem?.takeIf { it > 0 }
                            val available = memory?.availMem?.takeIf { total != null && it in 0..total }
                            DashboardDeviceResourceSample(
                                cpuPercent = cpuPercent,
                                availableRamBytes = available,
                                totalRamBytes = total,
                                hardwareSummary = runCatching { DeviceHardwareGovernor.inspectHardwareState(context).summary() }.getOrNull(),
                                observedAt = System.currentTimeMillis()
                            )
                        }
                        delay(5000)
                    }
                } finally {
                    value = null
                }
            }
        }
        Text("Android client only · not Gateway hardware", style = MaterialTheme.typography.labelLarge)
        val observed = sample
        if (observed == null) {
            Text("Waiting for a visible-session measurement", style = MaterialTheme.typography.bodySmall)
        } else {
            val cpu = observed.cpuPercent?.let { String.format(java.util.Locale.getDefault(), "%.1f%%", it) } ?: "Not measured yet"
            Text("App CPU · $cpu of one logical core")
            Text("Multithreaded CPU usage can exceed 100%. This is not total device utilization.", style = MaterialTheme.typography.bodySmall)
            val total = observed.totalRamBytes
            val available = observed.availableRamBytes
            if (total != null && available != null) {
                Text("System RAM available · ${available / 1048576} / ${total / 1048576} MiB")
                dashboardMemoryUsedFraction(total, available)?.let { fraction ->
                    androidx.compose.material3.LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
                Text("Bar shows unavailable RAM, not app-specific memory.", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("System RAM · Not measured")
            }
            observed.hardwareSummary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text("Observed · ${java.text.DateFormat.getTimeInstance().format(java.util.Date(observed.observedAt))}", style = MaterialTheme.typography.bodySmall)
        }
        Text("GPU utilization · Not measured", style = MaterialTheme.typography.bodySmall)
    }
}

private fun JsonObject.dashboardField(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { redactLogMessage(it.take(400)) }

@Composable
internal fun DashboardRequirementRow(requirement: DashboardRequirement) {
    val scheme = MaterialTheme.colorScheme
    val accent = when (requirement.status) {
        DashboardRequirementStatus.VERIFIED -> lerp(scheme.tertiary, Color(0xFF36B98A), .48f)
        DashboardRequirementStatus.CONFLICTING -> scheme.error
        else -> scheme.onSurfaceVariant
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = .35f)),
        color = lerp(scheme.surfaceContainerLow, accent, .04f)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(requirement.id, style = MaterialTheme.typography.titleSmall)
            Text(requirement.status.label, color = accent, style = MaterialTheme.typography.labelLarge)
            requirement.checks.forEach { check ->
                val failed = check in requirement.failedChecks
                val label = when {
                    failed -> "Failed check · $check"
                    check in requirement.pendingChecks -> "Awaiting a passing result · $check"
                    else -> check
                }
                Text(
                    redactLogMessage(label),
                    color = if (failed) scheme.error else scheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
internal fun DashboardMetric(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = lerp(MaterialTheme.colorScheme.surfaceContainerLow, accent, .06f),
        border = BorderStroke(1.dp, accent.copy(alpha = .30f))
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(value, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DashboardCard(title: String, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = false) {},
        shape = RoundedCornerShape(16.dp),
        color = lerp(scheme.surfaceContainerLow, scheme.primary, .06f),
        border = BorderStroke(1.dp, scheme.primary.copy(alpha = .34f))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

private data class ExecutionNode(
    val id: String,
    val label: String,
    val details: String,
    val parents: List<String>,
    val state: ExecutionState? = null
)

private fun executionNodes(projection: ExecutionDashboardState, state: GitHubProgrammerState): List<ExecutionNode> {
    val runs = projection.runs.map { ExecutionNode("run:${it.runId}", it.modelSnapshot, it.status, emptyList()) }
    val operations = projection.operations.takeLast(50).map {
        ExecutionNode("operation:${it.id}", it.title, "${it.state.label()} · ${it.evidenceId}", listOf("run:${it.runId}"), it.state)
    }
    // A shared assistant message can belong to multiple attempts. Do not guess which
    // attempt owns a delegation marker in that case.
    val uniqueOwners = projection.runs.groupBy { it.assistantMessageId }.mapNotNull { (id, owners) ->
        owners.singleOrNull()?.let { id to it.runId }
    }.toMap()
    val delegations = state.messages.filter { it.chatId == state.chatId && it.id in uniqueOwners }.flatMap { message ->
        val owner = uniqueOwners.getValue(message.id)
        message.effectiveTimeline().filter { !it.delegationInvocationId.isNullOrBlank() }
            .groupBy { it.delegationInvocationId.orEmpty() }.map { (invocation, markers) ->
                val marker = markers.last()
                ExecutionNode(
                    "delegation:$owner:$invocation",
                    redactLogMessage(marker.delegationProfile ?: "Delegated agent"),
                    "Recorded delegation · ${if (markers.any { it.delegationRemote }) "Remote reported" else "Transport not confirmed"}",
                    listOf("run:$owner")
                )
            }
    }.takeLast(30)
    return runs + delegations + operations
}

@Composable
private fun ExecutionDependencyGraph(title: String, nodes: List<ExecutionNode>) {
    val indices = remember(nodes) { nodes.mapIndexed { index, node -> node.id to index }.toMap() }
    val scheme = MaterialTheme.colorScheme
    val accent = scheme.primary
    val error = scheme.error
    val completed = lerp(scheme.tertiary, Color(0xFF36B98A), .48f)
    val waiting = lerp(scheme.tertiary, Color(0xFFE5AA48), .48f)
    var zoom by remember(title) { mutableStateOf(1f) }
    var pan by remember(title) { mutableStateOf(Offset.Zero) }
    var selected by rememberSaveable(title) { mutableStateOf<String?>(null) }
    Text("$title · pinch to zoom and pan", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { zoom = (zoom / 1.25f).coerceAtLeast(.5f) }, enabled = zoom > .5f) { Text("Zoom out") }
        TextButton(onClick = { zoom = (zoom * 1.25f).coerceAtMost(2f) }, enabled = zoom < 2f) { Text("Zoom in") }
        TextButton(onClick = {
            zoom = 1f
            pan = Offset.Zero
        }) { Text("Reset") }
    }
    var showNodeList by rememberSaveable(title) { mutableStateOf(false) }
    TextButton(onClick = { showNodeList = !showNodeList }) { Text(if (showNodeList) "Hide node list" else "Show accessible node list") }
    if (showNodeList) {
        nodes.forEach { node ->
            androidx.compose.runtime.key(node.id) {
                TextButton(onClick = { selected = node.id }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(node.label + (node.state?.let { " · ${it.label()}" } ?: ""))
                }
            }
        }
    }
    Box(
        Modifier.fillMaxWidth().height(320.dp).clipToBounds().pointerInput(nodes.size) {
            detectTransformGestures { _, delta, scale, _ ->
                zoom = (zoom * scale).coerceIn(.5f, 2f)
                pan = Offset(
                    (pan.x + delta.x).coerceIn(-size.width.toFloat(), size.width.toFloat()),
                    (pan.y + delta.y).coerceIn(-nodes.size * 56.dp.toPx() * zoom, size.height.toFloat())
                )
            }
        }
    ) {
        Column(
            Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).graphicsLayer {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            }.drawBehind {
                val rowHeight = 56.dp.toPx()
                val nodeX = 32.dp.toPx()
                nodes.forEachIndexed { index, node ->
                    node.parents.forEach { parent ->
                        val parentIndex = indices[parent] ?: return@forEach
                        val lane = 6.dp.toPx() + (parentIndex % 4) * 5.dp.toPx()
                        val path = Path().apply {
                            moveTo(nodeX, (parentIndex + .5f) * rowHeight)
                            lineTo(lane, (parentIndex + .5f) * rowHeight)
                            lineTo(lane, (index + .5f) * rowHeight)
                            lineTo(nodeX, (index + .5f) * rowHeight)
                        }
                        drawPath(path, accent.copy(alpha = .55f), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx()))
                    }
                    val color = when (node.state) {
                        ExecutionState.FAILED -> error
                        ExecutionState.COMPLETED, ExecutionState.VERIFIED -> completed
                        ExecutionState.BLOCKED, ExecutionState.WAITING -> waiting
                        else -> accent
                    }
                    drawCircle(color, radius = 4.dp.toPx(), center = Offset(nodeX, (index + .5f) * rowHeight))
                }
            }
        ) {
            nodes.forEach { node ->
                TextButton(
                    onClick = { selected = if (selected == node.id) null else node.id },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 36.dp)
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(node.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        node.state?.let { Text(it.label(), style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
        }
    }
    nodes.firstOrNull { it.id == selected }?.let { node ->
        Text(node.details, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ExecutionTimelineEntry(operation: ExecutionOperation, motion: Boolean) {
    var expanded by rememberSaveable(operation.id) { mutableStateOf(false) }
    Column {
        ExecutionTimelineRow(operation, motion, expanded) { expanded = !expanded }
        val receipt: @Composable () -> Unit = {
            Text("Run ${operation.runId.take(12)} · receipt ${operation.evidenceId}", style = MaterialTheme.typography.bodySmall)
        }
        if (motion) {
            AnimatedVisibility(visible = expanded) { receipt() }
        } else if (expanded) {
            receipt()
        }
    }
}

@Composable
private fun ExecutionTimelineRow(operation: ExecutionOperation, motion: Boolean, expanded: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val color = when (operation.state) {
        ExecutionState.RUNNING -> scheme.primary
        ExecutionState.COMPLETED, ExecutionState.VERIFIED -> lerp(scheme.tertiary, Color(0xFF36B98A), .48f)
        ExecutionState.FAILED -> scheme.error
        ExecutionState.WAITING, ExecutionState.BLOCKED -> lerp(scheme.tertiary, Color(0xFFE5AA48), .48f)
        else -> scheme.onSurfaceVariant
    }
    val pulse = if (motion && operation.state == ExecutionState.RUNNING) {
        rememberInfiniteTransition(label = "Active operation").animateFloat(
            initialValue = .24f,
            targetValue = .85f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "Timeline pulse"
        )
    } else {
        null
    }
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).drawBehind {
            val center = Offset(12.dp.toPx(), size.height / 2)
            val glow = pulse?.value ?: .24f
            drawLine(color.copy(alpha = glow), Offset(center.x, 0f), Offset(center.x, size.height), 1.dp.toPx())
            drawCircle(color.copy(alpha = glow), 7.dp.toPx(), center)
            drawCircle(color, 3.dp.toPx(), center)
        }.padding(start = 18.dp)
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(operation.title, color = scheme.onSurface)
            Text("${operation.state.label()} · ${if (expanded) "Hide receipt" else "Show receipt"}", style = MaterialTheme.typography.labelSmall, color = color)
        }
    }
}
