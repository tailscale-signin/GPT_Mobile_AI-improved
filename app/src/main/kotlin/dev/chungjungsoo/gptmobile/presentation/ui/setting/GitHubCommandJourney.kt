package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.diagnostics.redactLogMessage
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal data class JourneyWorker(
    val id: String,
    val title: String,
    val status: String,
    val requirements: List<DashboardRequirement> = emptyList(),
    val paths: List<String> = emptyList()
) {
    val progress: Float? get() = requirements.takeIf { it.isNotEmpty() && it.none { row -> row.status == DashboardRequirementStatus.UNBOUND } }
        ?.let { rows -> rows.count { it.status == DashboardRequirementStatus.VERIFIED }.toFloat() / rows.size }
}

internal fun recordedUltra(state: GitHubProgrammerState, command: Int?): Boolean =
    command != null && state.messages.any { it.chatId == state.chatId && it.id == command && it.effectiveTimeline().any { marker -> marker.ultraPrompt } }

internal fun journeyWorkers(job: GatewayEngineeringJob?, head: String, requirements: List<DashboardRequirement>): List<JourneyWorker> {
    if (job == null) return emptyList()
    fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    fun JsonObject.strings(key: String) = (get(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull }
    return job.workspaceWorkers.filter { !it.string("worker_id").isNullOrBlank() }.groupBy { it.string("worker_id").orEmpty() }.mapNotNull { (id, records) ->
        val row = records.distinct().singleOrNull() ?: return@mapNotNull null
        val current = head.isNotBlank() && job.headSha.equals(head, true) && row.string("head_sha").equals(head, true)
        val ids = row.strings("requirement_ids").toSet()
        val assigned = requirements.filter { it.id in ids }.distinctBy { it.id }.takeIf { it.size == ids.size }.orEmpty()
        val scoped = if (current) assigned else assigned.map { it.copy(status = DashboardRequirementStatus.UNBOUND) }
        val status = when {
            !current -> "Revision not verified"
            row.string("state") in setOf("ACTION_FAILED", "BUDGET_REACHED", "DEPENDENCY_FAILED", "CANCELLED") -> "Needs recovery"
            row.string("state") == "COMPLETED" && scoped.isNotEmpty() && scoped.all { it.status == DashboardRequirementStatus.VERIFIED } -> "Verified"
            row.string("state") == "COMPLETED" -> "Work reported complete"
            job.terminal -> "Last observed"
            row.string("state") == "CALL_PENDING" -> "Active"
            row.string("state") == "ACTIVE" -> "Queued"
            else -> "Last observed"
        }
        JourneyWorker("worker:$id", row.string("role") ?: id, status, scoped, row.strings("paths").distinct())
    }
}

internal fun journeyDelegations(state: GitHubProgrammerState, projection: ExecutionDashboardState): List<JourneyWorker> {
    val owners = projection.runs.groupBy { it.assistantMessageId }
    return state.messages.filter { it.chatId == state.chatId }.flatMap { message ->
        val owner = owners[message.id]?.singleOrNull() ?: return@flatMap emptyList()
        message.effectiveTimeline().filter { !it.delegationInvocationId.isNullOrBlank() }
            .groupBy { it.delegationInvocationId.orEmpty() }.map { (id, markers) ->
                JourneyWorker("delegation:${owner.runId}:$id", markers.last().delegationProfile ?: "Delegated agent", "Recorded assignment")
            }
    }.distinctBy { it.id }
}

internal fun journeyPhase(state: String?): String? = when (state) {
    "PLAN", "READ" -> "Planning"
    "IMPLEMENT", "REVIEW", "COMMIT", "OPEN_PR" -> "Implementation"
    "CI", "VERIFY", "MERGE_READY" -> "Testing"
    "PROMOTE", "MERGE" -> "Publishing"
    else -> null
}

@Composable
internal fun CommandJourney(
    state: GitHubProgrammerState,
    latest: ExecutionDashboardState,
    job: GatewayEngineeringJob?,
    head: String,
    failedChecks: Int,
    motion: Boolean
) {
    val latestId = latest.runs.firstOrNull()?.userMessageId
    val commands = remember(state.runs, state.chatId) {
        state.runs.filter { it.chatId == state.chatId }.sortedByDescending { it.createdAt }.map { it.userMessageId }.distinct()
    }
    var history by rememberSaveable(state.chatId) { mutableStateOf<Int?>(null) }
    val command = history?.takeIf { it in commands } ?: latestId
    val historical = command != latestId
    val selectedJob = if (!historical) job else job?.takeIf { observed ->
        state.runs.any { it.chatId == state.chatId && it.userMessageId == command && it.gatewayJobId == observed.id }
    }
    val projection = if (historical) {
        remember(state, selectedJob, head, command) {
            projectExecutionDashboard(state.copy(runs = state.runs.filter { it.userMessageId == command }, submitting = false), selectedJob, head)
        }
    } else latest
    val ultra = recordedUltra(state, command)
    val total = projection.totalRequirements
    val verified = projection.verifiedRequirements
    val fraction = if (total != null && total > 0 && verified != null) verified.toFloat() / total else null
    var historyOpen by rememberSaveable(state.chatId) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    JourneySurface("Command Journey") {
        Text(if (historical) "Historical command · current qualification may be unavailable" else "Current command")
        state.messages.firstOrNull { it.chatId == state.chatId && it.id == command }?.let { Text(redactLogMessage(it.content.take(250))) }
        Text(fraction?.let { "${(it * 100).toInt()}%" } ?: "Not verified", style = MaterialTheme.typography.headlineLarge)
        if (fraction != null) JourneyProgress(fraction, scheme.primary, motion && !historical)
        Text("${verified?.toString() ?: "Unknown"} / ${total?.toString() ?: "unknown"} requirements verified")
        if (!historical && failedChecks > 0) Text("$failedChecks failed CI runs · recovery required", color = scheme.error)
        if (projection.stale || projection.requirements.any { it.status == DashboardRequirementStatus.UNBOUND }) {
            Text("Revision changed or evidence unbound. Revalidate before counting completion.", color = scheme.error)
        }
        TextButton(onClick = { historyOpen = !historyOpen }) { Text(if (historyOpen) "Hide history" else "Command history") }
        if (historyOpen) {
            TextButton(onClick = { history = null; historyOpen = false }) { Text("Latest command") }
            commands.take(50).forEach { id ->
                val title = state.messages.firstOrNull { it.chatId == state.chatId && it.id == id }?.content?.take(90)
                TextButton(onClick = { history = id; historyOpen = false }) { Text(redactLogMessage(title ?: "Command $id")) }
            }
            if (commands.size > 50) Text("Showing latest 50 commands")
        }
    }
    if (ultra) {
        val agents = remember(state, projection, selectedJob, head) {
            journeyWorkers(selectedJob, head, projection.requirements) + journeyDelegations(state, projection)
        }
        if (agents.isNotEmpty()) {
            Text("Ultra agents", style = MaterialTheme.typography.titleMedium)
            agents.forEach { agent -> key(agent.id) { JourneyAgentCard(agent, motion && !historical) } }
        }
    }
    JourneySurface("Command timeline") {
        val active = journeyPhase(selectedJob?.state)
        listOf("Planning", "Implementation", "Testing", "Publishing").forEach { phase ->
            key(phase) {
                var expanded by rememberSaveable(state.chatId, command, phase) { mutableStateOf(false) }
                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(phase)
                        Text(if (expanded) "−" else "+")
                    }
                }
                Text(if (phase == active) "Reported phase" else "Not independently verified", style = MaterialTheme.typography.bodySmall)
                if (expanded) {
                    when (phase) {
                        "Planning" -> Text("Recorded requirements · ${total ?: "Unknown"}")
                        "Implementation" -> {
                            Text("Completed calls · ${projection.completedCalls} (not verification)")
                            Text("Reported changed files · ${selectedJob?.changedFiles?.size ?: "Unknown"}")
                        }
                        "Testing" -> {
                            Text("Verified requirements · ${verified ?: "Unknown"}")
                            Text("Failed CI runs · ${if (historical) "Unknown" else failedChecks}")
                        }
                        "Publishing" -> {
                            Text("Reported merge SHA · ${selectedJob?.mergeSha?.take(12) ?: "Not observed"}")
                            Text("Release artifact verification not established by this timeline.")
                        }
                    }
                }
            }
        }
    }
    JourneySurface("Tasks & features") {
        var filter by rememberSaveable(state.chatId, command) { mutableStateOf("All") }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All", "Verified", "Open").forEach { option ->
                FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option) })
            }
        }
        val rows = projection.requirements.filter { filter == "All" || (it.status == DashboardRequirementStatus.VERIFIED) == (filter == "Verified") }
        if (rows.isEmpty()) Text("No matching recorded requirements")
        var limit by rememberSaveable(state.chatId, command, filter) { mutableStateOf(20) }
        rows.take(limit).forEach { row -> key(row.id) { DashboardRequirementRow(row) } }
        if (rows.size > limit) TextButton(onClick = { limit += 20 }) { Text("Show more tasks") }
    }
    if (historical) Text("Repository and CI details below describe the current command.", style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun JourneySurface(title: String, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun JourneyProgress(value: Float, color: Color, motion: Boolean) {
    val progress by animateFloatAsState(value.coerceIn(0f, 1f), animationSpec = if (motion) tween(600) else snap(), label = "Verified progress")
    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(5.dp), color = color)
}

@Composable
private fun JourneyAgentCard(agent: JourneyWorker, motion: Boolean) {
    val active = motion && agent.status == "Active"
    val purple = Color(0xFFB778FF)
    val accent = when (agent.status) {
        "Needs recovery" -> Color(0xFFFFC66D)
        "Verified" -> Color(0xFF69D9A5)
        "Active", "Work reported complete" -> purple
        else -> MaterialTheme.colorScheme.outline
    }
    var expanded by rememberSaveable(agent.id) { mutableStateOf(false) }
    val pulse: Float
    val nebula: Float
    val orbit: Float
    if (active) {
        val transition = rememberInfiniteTransition(label = "Active Ultra agent")
        val border by transition.animateFloat(.4f, 1f, infiniteRepeatable(tween(1800), RepeatMode.Reverse), label = "Border")
        val shift by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(4000), RepeatMode.Reverse), label = "Nebula")
        val rotation by transition.animateFloat(0f, 6.2831855f, infiniteRepeatable(tween(1800, easing = androidx.compose.animation.core.LinearEasing)), label = "Orbit")
        pulse = border
        nebula = shift
        orbit = rotation
    } else {
        pulse = .65f
        nebula = 0f
        orbit = 0f
    }
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val tint = if (agent.status in setOf("Active", "Verified", "Work reported complete")) purple else surface
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = surface,
        border = BorderStroke(1.dp, accent.copy(alpha = pulse))
    ) {
        Box(Modifier.background(Brush.linearGradient(listOf(lerp(surface, tint, .10f + nebula * .10f), surface)))) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(redactLogMessage(agent.title), style = MaterialTheme.typography.titleSmall)
                    if (active) {
                        Canvas(Modifier.size(30.dp)) {
                            val radius = size.minDimension * .31f
                            drawCircle(purple, radius, style = Stroke(1.dp.toPx()))
                            repeat(3) { i ->
                                val angle = orbit + i * 2.094395f
                                val p = center + Offset(cos(angle) * radius, sin(angle) * radius)
                                val side = 3.dp.toPx()
                                drawRect(purple, p - Offset(side / 2, side / 2), Size(side, side))
                            }
                            drawCircle(Color.White.copy(alpha = pulse * .6f), 1.dp.toPx(), Offset(size.width * .13f, size.height * .2f))
                            drawCircle(purple.copy(alpha = pulse), 1.dp.toPx(), Offset(size.width * .88f, size.height * .78f))
                        }
                    }
                }
                Text(if (agent.status == "Verified") "✓ Verified" else agent.status, color = accent)
                val progress = agent.progress
                if (progress != null) {
                    Text("${(progress * 100).toInt()}% verified")
                    JourneyProgress(progress, purple, active)
                } else {
                    Text("Assigned-task verification not recorded", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide evidence" else "Inspect tasks") }
                if (expanded) {
                    Text(redactLogMessage(agent.id), style = MaterialTheme.typography.labelSmall)
                    agent.requirements.forEach { DashboardRequirementRow(it) }
                    agent.paths.take(20).forEach { Text(redactLogMessage(it), style = MaterialTheme.typography.bodySmall) }
                    if (agent.paths.size > 20) Text("Additional scoped paths retained")
                }
            }
        }
    }
}
