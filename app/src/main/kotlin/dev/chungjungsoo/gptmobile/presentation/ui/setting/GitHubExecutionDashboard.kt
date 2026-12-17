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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class DashboardLayout { ADAPTIVE, MISSION_CONTROL, TIMELINE, COMPACT }

internal enum class DashboardSection(val label: String) {
    OVERVIEW("Execution overview"), MISSION("Mission Control"), TIMELINE("Execution timeline"),
    REPOSITORY("Repository overview"), CI("CI and workflow results"), FLOW("Neural execution flow"),
    FINDINGS("Key findings"), IMPLEMENTATION("Implementation tracker"), INTELLIGENCE("Intelligence monitor"),
    GATEWAY("Gateway monitor"), FILES("Files and changes"), ROOT_CAUSE("Root cause analysis"),
    LOGS("Technical evidence and logs"), RECOVERY("Recovery and continuation"), REPORT("Final execution report")
}

private fun ExecutionState.label() = name.lowercase().replaceFirstChar { it.uppercase() }

@Composable
internal fun GitHubExecutionDashboard(
    state: GitHubProgrammerState,
    selection: GitHubRepositoryContext,
    headSha: String,
    job: GatewayEngineeringJob?,
    endpoint: String,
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
        if (settings) DashboardCard("Status display settings") {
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
        if (critical || DashboardSection.OVERVIEW in visible) DashboardCard("Execution overview") {
            Text(boundJob?.state ?: projection.status.label(), style = MaterialTheme.typography.headlineSmall,
                color = if (critical) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            if (projection.status == ExecutionState.RUNNING && animationsEnabled) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (projection.verifiedRequirements != null && projection.totalRequirements != null && projection.totalRequirements > 0) {
                Text("${projection.verifiedRequirements}/${projection.totalRequirements} requirements verified")
                LinearProgressIndicator(progress = { projection.verifiedRequirements.toFloat() / projection.totalRequirements }, modifier = Modifier.fillMaxWidth())
            } else Text("Requirement progress unverified", style = MaterialTheme.typography.bodySmall)
            Text("Intelligence · ${state.profileSettings.intelligenceLevel.name.lowercase().replace('_', ' ')}")
            Text("Profile · ${profileName ?: "Not selected"}")
            Text("Execution · ${if (boundJob != null) "Gateway" else "Local or hybrid"}")
            Text("Current operation · ${projection.operations.lastOrNull { it.state == ExecutionState.RUNNING }?.title ?: "None recorded"}")
            val start = projection.runs.minOfOrNull { it.startedAt ?: it.createdAt }
            val end = projection.runs.mapNotNull { it.completedAt }.maxOrNull()
            if (start != null) Text("Elapsed · ${((end ?: now / 1000) - start).coerceAtLeast(0)} s")
            if (projection.stale) Text("Earlier evidence belongs to ${state.context?.commitSha?.take(8)}", color = MaterialTheme.colorScheme.error)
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
                        DashboardSection.IMPLEMENTATION -> if (boundJob != null) DashboardCard(section.label) {
                            Text("Changed files · ${boundJob.changedFiles.size}")
                            boundJob.acceptance.forEach { criterion ->
                                Text("${criterion.id} · ${criterion.checks.joinToString("; ")}", style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Verification · ${projection.verifiedRequirements?.toString() ?: "Unverified"}/${projection.totalRequirements ?: "Unknown"}")
                            Text("Tests reported · ${boundJob.tests.size}")
                        }
                        DashboardSection.INTELLIGENCE -> DashboardCard(section.label) {
                            Text("