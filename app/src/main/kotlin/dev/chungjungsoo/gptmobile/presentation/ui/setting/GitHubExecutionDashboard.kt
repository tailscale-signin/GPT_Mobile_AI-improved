package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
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
import dev.chungjungsoo.gptmobile.data.diagnostics.redactLogMessage
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressLinks
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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
    refreshPulls: () -> Unit,
    repositoryDetails: @Composable () -> Unit,
    recoveryDetails: @Composable () -> Unit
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
    val live by statusModel.state.collectAsStateWithLifecycle()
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
    val animationsEnabled = motion && android.animation.ValueAnimator.areAnimatorsEnabled()
    val now by produceState(System.currentTimeMillis(), projection.status, lifecycle) {
        if (projection.status == ExecutionState.RUNNING) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    value = System.currentTimeMillis()
                    delay(1000)
                }
            }
        }
    }
    val critical = projection.status in setOf(ExecutionState.FAILED, ExecutionState.BLOCKED, ExecutionState.WAITING, ExecutionState.CANCELLED)
    val objective = projection.runs.firstOrNull()?.let { run -> state.messages.firstOrNull { it.id == run.userMessageId }?.content }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("GitHub Chat", style = MaterialTheme.typography.titleLarge)
                Text("Execution monitor", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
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
                    boundJob?.state ?: projection.status.label(),
                    style = MaterialTheme.typography.headlineSmall,
                    color = if (critical) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
                if (projection.status == ExecutionState.RUNNING && animationsEnabled) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (projection.verifiedRequirements != null && projection.totalRequirements != null && projection.totalRequirements > 0) {
                    Text("${projection.verifiedRequirements}/${projection.totalRequirements} requirements verified")
                    LinearProgressIndicator(progress = { projection.verifiedRequirements.toFloat() / projection.totalRequirements }, modifier = Modifier.fillMaxWidth())
                } else {
                    Text("Requirement progress unverified", style = MaterialTheme.typography.bodySmall)
                }
                Text("Intelligence · ${state.profileSettings.intelligenceLevel.name.lowercase().replace('_', ' ')}")
                Text("Profile · ${profileName ?: "Not selected"}")
                Text("Execution · ${if (boundJob != null) "Gateway" else "Local or hybrid"}")
                Text("Current operation · ${projection.operations.lastOrNull { it.state == ExecutionState.RUNNING }?.title ?: "None recorded"}")
                val start = projection.runs.minOfOrNull { it.startedAt ?: it.createdAt }
                val end = projection.runs.mapNotNull { it.completedAt }.maxOrNull()
                if (start != null) Text("Elapsed · ${((end ?: now / 1000) - start).coerceAtLeast(0)} s")
                if (projection.stale) Text("Earlier evidence belongs to ${state.context?.commitSha?.take(8)}", color = MaterialTheme.colorScheme.error)
            }
        }
        if (layout == DashboardLayout.COMPACT) {
            Text("${selection.fullName} · ${selection.ref} · ${projection.completedCalls} completed calls")
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val wide = maxWidth >= 840.dp && layout != DashboardLayout.TIMELINE
                val sections = DashboardSection.entries.filter { it != DashboardSection.OVERVIEW && it in visible }
                val content: @Composable (DashboardSection) -> Unit = { section ->
                    when (section) {
                        DashboardSection.MISSION -> DashboardCard(section.label) {
                            Text(objective?.take(2000) ?: "No task selected")
                            Text("${selection.fullName} · ${selection.ref}")
                            Text("Head · ${headSha.take(12).ifBlank { "Not observed" }}")
                            Text("Phase · ${projection.status.label()}")
                        }
                        DashboardSection.TIMELINE -> DashboardCard(section.label) {
                            if (projection.operations.isEmpty()) Text("No recorded operations")
                            var pageSize by rememberSaveable(state.chatId) { mutableStateOf(50) }
                            projection.operations.takeLast(pageSize).forEach { operation ->
                                androidx.compose.runtime.key(operation.id) {
                                    var expanded by rememberSaveable(operation.id) { mutableStateOf(false) }
                                    TextButton(onClick = { expanded = !expanded }) { Text("${operation.state.label()} · ${operation.title}") }
                                    if (animationsEnabled) {
                                        AnimatedVisibility(visible = expanded) {
                                            Text("Run ${operation.runId.take(12)} · receipt ${operation.evidenceId}", style = MaterialTheme.typography.bodySmall)
                                        }
                                    } else if (expanded) {
                                        Text("Run ${operation.runId.take(12)} · receipt ${operation.evidenceId}", style = MaterialTheme.typography.bodySmall)
                                    }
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
                            val current = live.rows.filter { it.parentId == null && it.headSha.equals(headSha, true) }
                            Text("Failed runs · ${current.count { it.status in setOf("failure", "timed_out", "action_required", "startup_failure") }}")
                            if (live.checkedAt == null) Text("Checks not yet observed")
                            current.take(8).forEach { row ->
                                var expanded by rememberSaveable(row.id) { mutableStateOf(false) }
                                TextButton(onClick = { expanded = !expanded }) { Text("${row.title} · ${row.status}") }
                                if (expanded) {
                                    Text("Run ${row.runId ?: row.id} · attempt ${row.attempt}")
                                    TextButton(onClick = { open(row.url) }) { Text("Open logs") }
                                }
                            }
                            live.error?.let { Text("Check refresh failed", color = MaterialTheme.colorScheme.error) }
                            TextButton(onClick = { details = !details }) {
                                Text(if (details) "Hide live checks and repair controls" else "Inspect live checks and repair controls")
                            }
                        }
                        DashboardSection.FLOW -> if (boundJob != null && boundJob.acceptance.any { it.dependsOn.isNotEmpty() }) {
                            DashboardCard(section.label) {
                                RequirementDependencyGraph(boundJob)
                            }
                        }
                        DashboardSection.FINDINGS -> DashboardCard(section.label) {
                            Text("Observed failed operations · ${projection.failedCalls}")
                            projection.operations.filter { it.error }.takeLast(10).forEach { Text("${it.title} · failed") }
                            Text("Suspected causes require supporting evidence.", style = MaterialTheme.typography.bodySmall)
                        }
                        DashboardSection.IMPLEMENTATION -> if (boundJob != null) {
                            DashboardCard(section.label) {
                                Text("Changed files · ${boundJob.changedFiles.size}")
                                boundJob.acceptance.forEach { criterion ->
                                    Text("${criterion.id} · ${criterion.checks.joinToString("; ")}", style = MaterialTheme.typography.bodySmall)
                                }
                                Text("Verification · ${projection.verifiedRequirements?.toString() ?: "Unverified"}/${projection.totalRequirements ?: "Unknown"}")
                                Text("Tests reported · ${boundJob.tests.size}")
                            }
                        }
                        DashboardSection.INTELLIGENCE -> DashboardCard(section.label) {
                            Text("Model · ${projection.runs.map { it.modelSnapshot }.distinct().joinToString().ifBlank { "Not observed" }}")
                            Text("Provider · ${projection.runs.map { it.providerSnapshot }.distinct().joinToString().ifBlank { "Not observed" }}")
                            Text("Recorded runs · ${projection.runs.size}")
                            Text("Input tokens · ${projection.inputTokens ?: "Not reported"}")
                            Text("Output tokens · ${projection.outputTokens ?: "Not reported"}")
                            Text("Tool calls · ${projection.completedCalls} completed · ${projection.failedCalls} failed")
                        }
                        DashboardSection.GATEWAY -> if (boundJob != null) {
                            DashboardCard(section.label) {
                                Text("Job · ${boundJob.id}")
                                Text("State · ${boundJob.state}")
                                Text("Revision · ${boundJob.revision}")
                                Text("Recovery attempts · ${boundJob.repairAttempts}")
                            }
                        }
                        DashboardSection.FILES -> if (boundJob?.changedFiles?.isNotEmpty() == true) {
                            DashboardCard(section.label) {
                                val before = boundJob.sourceSha
                                val after = boundJob.headSha
                                if (before != null && after != null) {
                                    TextButton(onClick = { open(links?.compare(before, after)) }) { Text("View revision diff") }
                                }
                                boundJob.changedFiles.take(100).forEach { path ->
                                    TextButton(onClick = { open(links?.source(path, boundJob.headSha ?: headSha)) }) { Text(path) }
                                }
                            }
                        }
                        DashboardSection.ROOT_CAUSE -> if (projection.failedCalls > 0) {
                            DashboardCard(section.label) {
                                Text("Symptom · ${projection.failedCalls} failed operations")
                                Text("Cause · Unverified")
                                Text("Inspect the technical evidence and CI logs before assigning a cause.")
                            }
                        }
                        DashboardSection.LOGS -> DashboardCard(section.label) {
                            var query by rememberSaveable { mutableStateOf("") }
                            var failuresOnly by rememberSaveable { mutableStateOf(false) }
                            OutlinedTextField(query, { query = it.take(200) }, label = { Text("Search receipts") }, singleLine = true)
                            FilterChip(selected = failuresOnly, onClick = { failuresOnly = !failuresOnly }, label = { Text("Failures only") })
                            val records = projection.operations.filter { (!failuresOnly || it.error) && ("${it.title} ${it.evidenceId} ${it.state}").contains(query, true) }
                            val report = records.takeLast(100).joinToString("\n") { redactLogMessage("${it.evidenceId} · ${it.title} · ${it.state}") }
                            records.takeLast(50).forEach { operation ->
                                var expanded by rememberSaveable(operation.id) { mutableStateOf(false) }
                                TextButton(onClick = { expanded = !expanded }) { Text("${operation.title} · ${operation.state.label()}") }
                                if (expanded) {
                                    val event = state.events.firstOrNull { it.eventId == operation.evidenceId && it.runId == operation.runId }
                                    Text(redactLogMessage("${operation.evidenceId} · sequence ${operation.sequence}"), style = MaterialTheme.typography.bodySmall)
                                    event?.error?.let { Text(redactLogMessage(it.take(4000)), style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                            TextButton(onClick = {
                                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                                context.startActivity(Intent.createChooser(intent, "Share redacted receipts"))
                            }, enabled = report.isNotBlank()) { Text("Export receipts") }
                        }
                        DashboardSection.RECOVERY -> if (critical) {
                            DashboardCard(section.label) {
                                Text("Last completed · ${projection.operations.lastOrNull { it.state == ExecutionState.COMPLETED }?.title ?: "None recorded"}")
                                Text("Interruption · ${projection.status.label()}")
                                recoveryDetails()
                            }
                        }
                        DashboardSection.REPORT -> if (projection.status in setOf(ExecutionState.COMPLETED, ExecutionState.FAILED, ExecutionState.BLOCKED, ExecutionState.CANCELLED)) {
                            DashboardCard(section.label) {
                                Text("Outcome · ${projection.status.label()}")
                                Text("${projection.completedCalls} completed calls · ${projection.failedCalls} failed")
                                Text("Verified requirements · ${projection.verifiedRequirements ?: "Not verified"}")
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
        if (details && DashboardSection.CI in visible) repositoryDetails()
    }
}

@Composable
private fun DashboardCard(title: String, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = false) {},
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .24f))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

/** Displays only dependencies explicitly supplied by the Gateway acceptance contract. */
@Composable
private fun RequirementDependencyGraph(job: GatewayEngineeringJob) {
    val nodes = job.acceptance
    val indices = remember(nodes) { nodes.mapIndexed { index, node -> node.id to index }.toMap() }
    val accent = MaterialTheme.colorScheme.primary
    var zoom by remember(job.id) { mutableStateOf(1f) }
    var pan by remember(job.id) { mutableStateOf(Offset.Zero) }
    var selected by rememberSaveable(job.id) { mutableStateOf<String?>(null) }
    Text("Requirement dependencies · pinch to zoom and pan", style = MaterialTheme.typography.bodySmall)
    Box(
        Modifier.fillMaxWidth().height(320.dp).clipToBounds().pointerInput(job.id) {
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
            Modifier.fillMaxWidth().graphicsLayer {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            }.drawBehind {
                val rowHeight = 56.dp.toPx()
                val nodeX = 32.dp.toPx()
                nodes.forEachIndexed { index, node ->
                    node.dependsOn.forEach { parent ->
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
                    drawCircle(accent, radius = 4.dp.toPx(), center = Offset(nodeX, (index + .5f) * rowHeight))
                }
            }
        ) {
            nodes.forEach { node ->
                TextButton(
                    onClick = { selected = if (selected == node.id) null else node.id },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 36.dp)
                ) {
                    Text(node.id, style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
    nodes.firstOrNull { it.id == selected }?.let { node ->
        Text(node.checks.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
    }
}
