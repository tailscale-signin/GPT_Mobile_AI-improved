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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.delegation.DelegationActivity
import dev.chungjungsoo.gptmobile.data.delegation.DelegationEventKind
import dev.chungjungsoo.gptmobile.data.delegation.DelegationRole
import dev.chungjungsoo.gptmobile.data.delegation.DelegationStepStatus
import dev.chungjungsoo.gptmobile.data.diagnostics.redactLogMessage
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import dev.chungjungsoo.gptmobile.data.github.GitHubAgentNotebook
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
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
    val paths: List<String> = emptyList(),
    val detail: String? = null,
    val blockedBy: List<String> = emptyList(),
    val repairCandidate: String? = null,
    val notebook: GitHubAgentNotebook? = null
) {
    val needsAttention: Boolean get() = status == "Needs recovery" || status == "Linked CI failure"
    val affectedChecks: List<String> get() = requirements.flatMap { it.failedChecks }.distinct()
    val pendingChecks: List<String> get() = requirements.flatMap { it.pendingChecks }.distinct()
    val progress: Float? get() = requirements.takeIf { it.isNotEmpty() && it.none { row -> row.status == DashboardRequirementStatus.UNBOUND } }
        ?.let { rows -> rows.count { it.status == DashboardRequirementStatus.VERIFIED }.toFloat() / rows.size }
}

internal fun recordedUltra(state: GitHubProgrammerState, command: Int?): Boolean =
    command != null && state.messages.any { it.chatId == state.chatId && it.id == command && it.effectiveTimeline().any { marker -> marker.ultraPrompt } }

internal fun journeyJobs(bindings: List<GatewayEngineeringBinding>, state: GitHubProgrammerState): Map<Int, GatewayEngineeringJob> {
    val context = state.context ?: return emptyMap()
    return bindings.mapNotNull { binding ->
        val job = binding.job ?: return@mapNotNull null
        val command = binding.localUserMessageId ?: return@mapNotNull null
        if (binding.chatId != state.chatId) return@mapNotNull null
        if (binding.originalContext?.connectionUid?.let { it != context.connectionUid } == true) return@mapNotNull null
        if (!job.repository.equals("${context.owner}/${context.repo}", true) || job.branch != context.ref) return@mapNotNull null
        command to job.copy(updates = (binding.updates + job.updates).distinctBy { it.revision }.sortedBy { it.revision })
    }.groupBy({ it.first }, { it.second }).mapNotNull { (command, jobs) ->
        if (jobs.map { it.id }.distinct().size != 1) return@mapNotNull null
        command to requireNotNull(jobs.maxByOrNull { it.revision })
    }.toMap()
}

internal fun journeyWorkers(job: GatewayEngineeringJob?, head: String, requirements: List<DashboardRequirement>, live: Boolean = false): List<JourneyWorker> {
    if (job == null) return emptyList()
    fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    fun JsonObject.strings(key: String) = (get(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull }
    fun identity(row: JsonObject): String? {
        val explicit = row.string("worker_id")
        val legacy = row.string("id")
        if (explicit != null && legacy != null && explicit != legacy) return null
        return (explicit ?: legacy)?.takeIf { it.isNotBlank() }
    }
    val packages = journeyPackages(job, head, requirements)
    return job.workspaceWorkers.mapNotNull { row -> identity(row)?.let { it to row } }.groupBy({ it.first }, { it.second }).mapNotNull { (id, records) ->
        val row = records.distinct().singleOrNull() ?: return@mapNotNull null
        val workerHead = row.string("head_sha")
        val jobCurrent = head.isNotBlank() && job.headSha.equals(head, true)
        val schedule = row["scheduling"] as? JsonObject
        val scheduleState = schedule?.string("state")
        val assignment = row["task_assignment"] as? JsonObject
        val assignmentState = row.string("assignment_state")
        val packageId = assignment?.string("package_id")
        val linkedPackage = packages.singleOrNull { it.id == packageId }
        val sameRevision = assignment?.get("head_sha") == JsonPrimitive(head) && assignment?.get("plan_revision") == job.workspaceTaskPlan?.get("plan_revision")
        val assignedIds = row.strings("requirement_ids").toSet()
        val sameCriteria = linkedPackage?.requirements?.map { it.id }?.toSet() == assignedIds && assignment?.strings("requirement_ids")?.toSet() == assignedIds
        val sameScope = linkedPackage != null && linkedPackage.role == row.string("role") && linkedPackage.paths == row.strings("paths").toSet()
        val explicit = assignmentState == "CURRENT" && sameRevision && sameCriteria && sameScope
        val stale = scheduleState in setOf("STALE", "STALE_ASSIGNMENT") || assignmentState == "STALE" || assignmentState == "CURRENT" && !explicit
        val current = !stale && jobCurrent && workerHead.equals(head, true)
        val ids = if (explicit) row.strings("requirement_ids").toSet() else emptySet()
        val assigned = requirements.filter { it.id in ids }.distinctBy { it.id }.takeIf { it.size == ids.size }.orEmpty()
        val scoped = if (current) {
            assigned
        } else {
            assigned.map { it.copy(status = DashboardRequirementStatus.UNBOUND, failedChecks = emptyList(), pendingChecks = emptyList()) }
        }
        val blockedBy = if (current) schedule?.strings("blocked_by").orEmpty().distinct() else emptyList()
        val repair = (row["repair_candidate"] as? JsonObject)?.takeIf {
            current && explicit && it.string("worker_id") == id && it.string("head_sha") == head
        }?.takeIf {
            it["authorizes_mutation"] == JsonPrimitive(false) && it["completion_authority"] == JsonPrimitive(false)
        }?.string("path")?.takeIf { it in row.strings("paths") }
        val status = when {
            !jobCurrent || workerHead != null && !current || stale -> "Revision not verified"
            row.string("state") in setOf("ACTION_FAILED", "BUDGET_REACHED", "DEPENDENCY_FAILED", "CANCELLED") -> "Needs recovery"
            scoped.any { it.failedChecks.isNotEmpty() } -> "Linked CI failure"
            scoped.any { it.pendingChecks.isNotEmpty() } -> "Awaiting linked CI"
            scheduleState == "WAITING_FOR_WORKERS" -> "Waiting for dependencies"
            scheduleState == "WAITING_FOR_RESOURCES" -> "Waiting for write lease"
            row.string("state") == "COMPLETED" && scoped.isNotEmpty() && scoped.all { it.status == DashboardRequirementStatus.VERIFIED } -> "Linked requirements verified"
            row.string("state") == "COMPLETED" -> "Work reported complete"
            job.terminal || !live -> "Last observed"
            row.string("state") == "CALL_PENDING" -> "Active"
            row.string("state") == "ACTIVE" -> "Queued"
            else -> "Last observed"
        }
        val detail = when {
            stale -> "Previous assignment is stale"
            explicit && row.string("assignment_origin") == "AUTOMATIC_EXACT_SCOPE" -> "Automatically assigned · $packageId · parent verification only"
            explicit -> "Assigned package · $packageId · parent verification, not independent worker proof"
            workerHead == null -> "Worker revision not supplied; no verification credit"
            else -> "Worker revision · ${workerHead.take(12)} · no verified assignment"
        }
        JourneyWorker(
            "worker:${job.id}:$id",
            "$id · ${row.string("role") ?: "Worker"}",
            status,
            scoped,
            row.strings("paths").distinct(),
            detail,
            blockedBy,
            repair,
            (row["agent_record"] as? JsonObject)?.takeIf { current }?.let {
                GitHubAgentNotebook.worker(it, row.string("role"), row.strings("depends_on"))
            }
        )
    }
}

/** Only actual assigned steps, scoped to the selected chat and parent run. */
internal fun journeyDelegations(
    state: GitHubProgrammerState,
    projection: ExecutionDashboardState,
    activity: Map<String, DelegationActivity> = emptyMap(),
    activeRunIds: Set<String> = emptySet()
): List<JourneyWorker> {
    val owners = projection.runs.groupBy { it.assistantMessageId }
    val linked = mutableSetOf<Pair<String, String>>()
    val observed = projection.runs.flatMap { run ->
        val journal = activity[run.runId]?.takeIf { it.runId == run.runId && it.chatId == run.chatId && it.chatId == state.chatId }
            ?: return@flatMap emptyList()
        journal.events.filter { it.role != DelegationRole.PRIMARY && it.stepId?.isNotBlank() == true }
            .groupBy { requireNotNull(it.stepId) }.map { (step, events) ->
                events.mapNotNull { it.invocationId }.forEach { linked += run.runId to it }
                linked += run.runId to step
                val last = events.last()
                val live = journal.finishedAt == null && journal.status == DelegationStepStatus.RUNNING && run.runId in activeRunIds
                val status = when {
                    last.kind == DelegationEventKind.STEP_FINISHED && last.status == DelegationStepStatus.RETURNED_OUTPUT -> "Work reported complete"
                    last.kind == DelegationEventKind.STEP_FINISHED -> "Needs recovery"
                    !live -> "Last observed"
                    last.kind == DelegationEventKind.STEP_QUEUED -> "Queued"
                    last.kind in setOf(DelegationEventKind.REQUEST_STARTED, DelegationEventKind.TOOL_STARTED, DelegationEventKind.OUTPUT_OBSERVED) -> "Active"
                    else -> "Recorded assignment"
                }
                JourneyWorker(
                    "step:${run.runId}:$step",
                    step.replace('_', ' ').replace('-', ' ').take(64),
                    status,
                    detail = "Observed ${last.kind.name.lowercase().replace('_', ' ')} · advisory work, not task verification"
                )
            }
    }
    val retained = state.messages.filter { it.chatId == state.chatId }.flatMap { message ->
        val owner = owners[message.id]?.singleOrNull() ?: return@flatMap emptyList()
        message.effectiveTimeline().filter { !it.delegationInvocationId.isNullOrBlank() }
            .groupBy { it.delegationInvocationId.orEmpty() }.filterKeys { (owner.runId to it) !in linked }.map { (id, markers) ->
                JourneyWorker("delegation:${owner.runId}:$id", markers.last().delegationProfile ?: "Delegated agent", "Recorded assignment")
            }
    }
    return (observed + retained).distinctBy { it.id }
}

internal fun journeyPublication(job: GatewayEngineeringJob?): List<String> {
    val sha = job?.mergeSha?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
        ?: return listOf("Merge not confirmed", "Release publication not verified")
    val post = job?.postMerge
    if (post == null || post["merge_sha"] != JsonPrimitive(sha) || post["merged"] != JsonPrimitive(true)) {
        return listOf("Merge reported · ${sha.take(12)}", "Remote merge confirmation unavailable", "Release publication not verified")
    }
    val qualified = post["status"] == JsonPrimitive("PASSED") && post["qualified_revision"] == JsonPrimitive(sha)
    val release = post["release_checks"] as? JsonObject
    val artifacts = (release?.get("artifacts") as? JsonArray).orEmpty()
    val artifactStatus = release?.get("status") == JsonPrimitive("PASSED") && release?.get("artifact_verification") == JsonPrimitive("PASSED")
    val exactArtifacts = artifacts.isNotEmpty() &&
        artifacts.all { item ->
            val row = item as? JsonObject ?: return@all false
            val digest = (row["digest"] as? JsonPrimitive)?.contentOrNull
            row["source_sha"] == JsonPrimitive(sha) && digest?.matches(Regex("sha256:[a-f0-9]{64}")) == true
        }
    val verified = qualified && artifactStatus && exactArtifacts
    val publication = post["publication_readback"] as? JsonObject
    val published = publication?.takeIf { qualified }?.takeIf {
        it["state"] == JsonPrimitive("READBACK_MATCHED") && it["source_sha"] == JsonPrimitive(sha)
    }?.takeIf {
        it["repository"] == JsonPrimitive(job?.repository) && it["completion_authority"] == JsonPrimitive(false)
    }?.takeIf {
        (it["receipt_digest"] as? JsonPrimitive)?.contentOrNull?.matches(Regex("sha256:[a-f0-9]{64}")) == true
    }?.takeIf {
        listOf("release_id", "workflow_run", "workflow_attempt", "receipt_artifact_id", "asset_count").all { key ->
            ((it[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0) > 0
        }
    }
    return listOf(
        "Remote merge confirmed · ${sha.take(12)}",
        if (qualified) "Merged revision qualified" else "Merged revision qualification pending or failed",
        if (verified) "Build artifacts verified · ${artifacts.size}" else "Build artifacts not verified",
        if (published != null) "Release publication readback matched · ${published["asset_count"]} assets" else "Release publication requires a separate release readback"
    )
}

internal data class JourneyPackage(val id: String, val role: String, val requirements: List<DashboardRequirement>, val dependencies: List<String>, val paths: Set<String>)

internal fun journeyPackages(job: GatewayEngineeringJob?, head: String, requirements: List<DashboardRequirement>): List<JourneyPackage> {
    val plan = job?.workspaceTaskPlan ?: return emptyList()
    if (head.isBlank() || !job.headSha.equals(head, true)) return emptyList()
    if (plan["head_sha"] != JsonPrimitive(head) || plan["state"] != JsonPrimitive("CURRENT")) return emptyList()
    if (plan["completion_authority"] != JsonPrimitive(false)) return emptyList()
    fun JsonObject.string(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    fun JsonObject.strings(name: String) = (get(name) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { v -> v.isString }?.contentOrNull }
    val items = (plan["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    if (items.size > 80) return emptyList()
    val ids = items.map { it.string("id") }
    if (ids.any { it.isNullOrBlank() } || ids.distinct().size != ids.size) return emptyList()
    val accepted = requirements.associateBy { it.id }
    val packages = items.mapNotNull { row ->
        val linked = row.strings("requirement_ids")
        val dependencies = row.strings("depends_on")
        if (linked.isEmpty() || linked.distinct().size != linked.size) return@mapNotNull null
        if (linked.any { it !in accepted }) return@mapNotNull null
        if (dependencies.any { it !in ids || it == row.string("id") }) return@mapNotNull null
        JourneyPackage(requireNotNull(row.string("id")), row.string("role") ?: "Work package", linked.map { requireNotNull(accepted[it]) }, dependencies, row.strings("paths").toSet())
    }.takeIf { it.size == items.size && it.flatMap { item -> item.requirements.map { it.id } }.toSet() == accepted.keys }.orEmpty()
    val remaining = packages.toMutableList()
    val seen = mutableSetOf<String>()
    val ordered = mutableListOf<JourneyPackage>()
    while (remaining.isNotEmpty()) {
        val ready = remaining.firstOrNull { seen.containsAll(it.dependencies) } ?: return emptyList()
        remaining.remove(ready)
        seen.add(ready.id)
        ordered.add(ready)
    }
    return ordered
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
    failedChecks: Int?,
    motion: Boolean,
    savedJobs: Map<Int, GatewayEngineeringJob> = emptyMap(),
    activity: Map<String, DelegationActivity> = emptyMap(),
    activeRunIds: Set<String> = emptySet()
) {
    val latestId = latest.runs.firstOrNull()?.userMessageId
    val commands = remember(state.runs, state.chatId) {
        state.runs.filter { it.chatId == state.chatId }.sortedByDescending { it.createdAt }.map { it.userMessageId }.distinct()
    }
    var history by rememberSaveable(state.chatId) { mutableStateOf<Int?>(null) }
    val command = history?.takeIf { it in commands } ?: latestId
    val historical = command != latestId
    val selectedJob = if (!historical) job else command?.let(savedJobs::get)
    val evidenceHead = if (historical) selectedJob?.headSha.orEmpty() else head
    val allowMotion = motion && LocalReadingMotionEnabled.current && !LocalReadingComfort.current.reduceDecorativeEffects && !historical
    val projection = if (historical) {
        remember(state, selectedJob, evidenceHead, command) {
            projectExecutionDashboard(state.copy(runs = state.runs.filter { it.userMessageId == command }, submitting = false), selectedJob, evidenceHead)
        }
    } else {
        latest
    }
    val ultra = recordedUltra(state, command) ||
        !selectedJob?.engineeringAgents.isNullOrEmpty() ||
        selectedJob?.workspaceWorkers?.any { it["agent_record"] is JsonObject } == true
    val packages = remember(selectedJob, evidenceHead, projection.requirements) { journeyPackages(selectedJob, evidenceHead, projection.requirements) }
    val total = projection.totalRequirements
    val verified = projection.verifiedRequirements
    val fraction = if (total != null && total > 0 && verified != null) verified.toFloat() / total else null
    var historyOpen by rememberSaveable(state.chatId) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    JourneySurface("Command Journey") {
        Text(if (historical) "Historical command · saved revision, not current qualification" else "Current command")
        state.messages.firstOrNull { it.chatId == state.chatId && it.id == command }?.let { Text(redactLogMessage(it.content.take(250))) }
        Text(fraction?.let { "${(it * 100).toInt()}%" } ?: "Not verified", style = MaterialTheme.typography.headlineLarge)
        if (fraction != null) JourneyProgress(fraction, scheme.primary, allowMotion)
        Text("${verified?.toString() ?: "Unknown"} / ${total?.toString() ?: "unknown"} requirements verified")
        if (!historical && failedChecks != null && failedChecks > 0) Text("$failedChecks failed CI runs · recovery required", color = scheme.error)
        if (projection.stale || projection.requirements.any { it.status == DashboardRequirementStatus.UNBOUND }) {
            Text("Revision changed or evidence unbound. Revalidate before counting completion.", color = scheme.error)
        }
        TextButton(onClick = { historyOpen = !historyOpen }) { Text(if (historyOpen) "Hide history" else "Command history") }
        if (historyOpen) {
            TextButton(onClick = {
                history = null
                historyOpen = false
            }) { Text("Latest command") }
            commands.take(50).forEach { id ->
                val title = state.messages.firstOrNull { it.chatId == state.chatId && it.id == id }?.content?.take(90)
                TextButton(onClick = {
                    history = id
                    historyOpen = false
                }) { Text(redactLogMessage(title ?: "Command $id")) }
            }
            if (commands.size > 50) Text("Showing latest 50 commands")
        }
    }
    if (ultra) {
        var freshnessTick by remember(selectedJob, historical) { mutableStateOf(0) }
        androidx.compose.runtime.LaunchedEffect(selectedJob, historical) {
            if (!historical && selectedJob != null) {
                selectedJob.controlRefreshAfterMillis?.let {
                    kotlinx.coroutines.delay(it.coerceAtLeast(1L))
                    freshnessTick++
                }
            }
        }
        val currentObservation = remember(selectedJob, historical, freshnessTick) {
            !historical && selectedJob?.controls?.let { it.isCurrent && it.progressActive } == true
        }
        val agents = remember(state, projection, selectedJob, evidenceHead, activity, activeRunIds, currentObservation) {
            GitHubAgentNotebook.records(
                selectedJob?.engineeringAgents.orEmpty(),
                evidenceHead,
                selectedJob?.headSha == evidenceHead,
                currentObservation,
                selectedJob?.acceptance.orEmpty().map { it.id }.toSet()
            ).map {
                JourneyWorker("team:" + selectedJob?.id + ":" + it.id, it.title, it.status, notebook = it.notebook)
            } + journeyWorkers(selectedJob, evidenceHead, projection.requirements, currentObservation) +
                journeyDelegations(state, projection, activity, if (historical) emptySet() else activeRunIds)
        }
        if (agents.isNotEmpty()) {
            key(state.chatId, command, selectedJob?.id, evidenceHead) {
                JourneyTeam(agents, selectedJob?.executionMode, allowMotion)
            }
        }
    }
    JourneySurface("Command timeline") {
        val active = journeyPhase(selectedJob?.state)
        listOf("Planning", "Implementation", "Testing", "Publishing").forEach { phase ->
            key(phase) {
                var expanded by rememberSaveable(state.chatId, command, phase) { mutableStateOf(false) }
                val observations = selectedJob?.updates.orEmpty().filter { journeyPhase(it.state) == phase }.sortedBy { it.revision }
                val phaseStatus = when {
                    phase == active -> "Last reported phase"
                    observations.isNotEmpty() -> "Recorded activity · ${observations.size}"
                    else -> "Not observed"
                }
                val accent = if (phase == active) scheme.primary else scheme.outline
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Canvas(Modifier.size(18.dp)) {
                            drawCircle(accent, radius = size.minDimension * .38f, style = Stroke(2.dp.toPx()))
                            if (phase == active) drawCircle(accent, radius = size.minDimension * .18f)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(phase, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                            Text(phaseStatus, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        }
                        Text(if (expanded) "−" else "+")
                    }
                }
                if (expanded) {
                    observations.takeLast(8).forEach { update ->
                        Text("Revision ${update.revision} · ${redactLogMessage(update.message.take(240))}", style = MaterialTheme.typography.bodySmall)
                    }
                    when (phase) {
                        "Planning" -> Text("Recorded requirements · ${total ?: "Unknown"}")
                        "Implementation" -> {
                            Text("Completed calls · ${projection.completedCalls} (not verification)")
                            Text("Reported changed files · ${selectedJob?.changedFiles?.size ?: "Unknown"}")
                        }
                        "Testing" -> {
                            Text("Verified requirements · ${verified ?: "Unknown"}")
                            Text("Failed CI runs · ${if (historical) "Unknown" else failedChecks ?: "Unknown"}")
                        }
                        "Publishing" -> {
                            journeyPublication(selectedJob).forEach { Text(it) }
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
        if (packages.isNotEmpty()) {
            var showPackages by rememberSaveable(state.chatId, command) { mutableStateOf(false) }
            TextButton(onClick = { showPackages = !showPackages }) {
                Text(if (showPackages) "Hide work packages" else "Work packages · ${packages.size}")
            }
            if (showPackages) {
                Text("Planned work packages share accepted requirements; they do not add completion credit.", style = MaterialTheme.typography.bodySmall)
                packages.forEach { item ->
                    Text(redactLogMessage("${item.id} · ${item.role}"), style = MaterialTheme.typography.titleSmall)
                    Text("${item.requirements.count { it.status == DashboardRequirementStatus.VERIFIED }} / ${item.requirements.size} linked requirements verified")
                    Text(redactLogMessage(item.requirements.joinToString { it.id }), style = MaterialTheme.typography.bodySmall)
                    if (item.dependencies.isNotEmpty()) Text(redactLogMessage("Depends on · ${item.dependencies.joinToString()}"), style = MaterialTheme.typography.bodySmall)
                }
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
private fun JourneyTeam(agents: List<JourneyWorker>, mode: String?, motion: Boolean) {
    val attention = agents.filter { it.needsAttention }
    val active = agents.count { it.status == "Active" }
    val notebooks = agents.count { it.notebook != null }
    var focused by rememberSaveable(attention.isNotEmpty()) { mutableStateOf(false) }
    JourneySurface("Ultra agents") {
        Text("Active $active · Flagged ${attention.size} · Notebooks $notebooks", style = MaterialTheme.typography.bodyMedium)
        if (notebooks > 0) {
            val hint = when (mode) {
                "full" -> "Full Integration Batch · Specialist calls depend on the changes and available budget."
                "standard" -> "Standard · The main reviewer handles relevant specialist checks."
                "smart" -> "Smart Batch · The main reviewer handles relevant specialist checks."
                else -> null
            }
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (attention.isNotEmpty() && attention.size < agents.size) {
            FilterChip(
                selected = focused,
                onClick = { focused = !focused },
                label = { Text(if (focused) "Show all agents" else "Show only agents needing attention") }
            )
        }
    }
    val visibleAgents = if (focused && attention.isNotEmpty()) attention else agents
    visibleAgents.forEach { agent -> key(agent.id) { JourneyAgentCard(agent, motion) } }
}

@Composable
private fun JourneyAgentCard(agent: JourneyWorker, motion: Boolean) {
    var visible by remember(agent.id) { mutableStateOf(false) }
    val active = motion && visible && agent.status == "Active"
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val light = surface.luminance() > .45f
    val purple = if (light) Color(0xFF6224A5) else Color(0xFFCA9AFF)
    val warning = if (light) Color(0xFF864400) else Color(0xFFFFC66D)
    val accent = when (agent.status) {
        "Needs recovery", "Linked CI failure" -> warning
        "Linked requirements verified" -> if (light) Color(0xFF106342) else Color(0xFF69D9A5)
        "Active", "Work reported complete", "Awaiting linked CI" -> purple
        else -> MaterialTheme.colorScheme.onSurfaceVariant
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
    val tint = if (agent.status in setOf("Active", "Linked requirements verified", "Work reported complete")) purple else surface
    Surface(
        modifier = Modifier.fillMaxWidth().onGloballyPositioned { coordinates ->
            visible = coordinates.isAttached && !coordinates.boundsInWindow().isEmpty
        },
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
                Text(agent.status, color = accent, style = MaterialTheme.typography.labelLarge)
                if (agent.affectedChecks.isNotEmpty()) {
                    Text("${agent.affectedChecks.size} linked checks failed · repair owner not confirmed", color = accent, style = MaterialTheme.typography.bodySmall)
                }
                if (agent.pendingChecks.isNotEmpty()) {
                    Text("${agent.pendingChecks.size} linked checks awaiting results", style = MaterialTheme.typography.bodySmall)
                }
                if (agent.blockedBy.isNotEmpty()) {
                    Text("Waiting for ${agent.blockedBy.size} workers", style = MaterialTheme.typography.bodySmall)
                }
                if (agent.repairCandidate != null) {
                    Text("Suggested repair candidate · verified source location", color = warning, style = MaterialTheme.typography.bodySmall)
                }
                if (!expanded) {
                    agent.notebook?.let { book ->
                        Text(book.goal, style = MaterialTheme.typography.bodyMedium)
                        book.next?.let { Text("${book.stepLabel} · $it", style = MaterialTheme.typography.bodySmall) }
                    }
                }
                val progress = agent.progress
                if (progress != null) {
                    Text("${(progress * 100).toInt()}% linked requirements verified")
                    JourneyProgress(progress, purple, motion)
                } else if (agent.notebook == null) {
                    Text("Assigned-task verification not recorded", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { expanded = !expanded }) {
                    val label = when {
                        expanded -> "Hide details"
                        agent.notebook != null -> "Tasks and memory"
                        else -> "Inspect evidence"
                    }
                    Text(label)
                }
                if (expanded) {
                    agent.notebook?.let { book ->
                        Text("Goal · " + book.goal, style = MaterialTheme.typography.titleSmall)
                        if (book.focus.isNotEmpty()) Text("Focus · " + redactLogMessage(book.focus.joinToString()), style = MaterialTheme.typography.bodySmall)
                        Text("Task list", style = MaterialTheme.typography.labelMedium)
                        book.tasks.forEachIndexed { index, task ->
                            if (index == book.index) {
                                Surface(shape = RoundedCornerShape(8.dp), color = accent.copy(alpha = .10f), modifier = Modifier.fillMaxWidth()) {
                                    Text("${book.stepLabel} · $task", Modifier.padding(8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
                                }
                            } else {
                                Text("${index + 1}. $task", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Text("Personal memory", style = MaterialTheme.typography.labelMedium)
                        Text(book.memory, style = MaterialTheme.typography.bodySmall)
                        if (book.recent.isNotEmpty()) {
                            Text("Recent · " + book.recent.joinToString(" → "), style = MaterialTheme.typography.bodySmall)
                        }
                        Text("Handoffs", style = MaterialTheme.typography.labelMedium)
                        Text(redactLogMessage(book.handoffs.joinToString().ifEmpty { "None recorded" }), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(redactLogMessage(agent.id), style = MaterialTheme.typography.labelSmall)
                    agent.detail?.let { Text(redactLogMessage(it), style = MaterialTheme.typography.bodySmall) }
                    agent.blockedBy.forEach { Text("Waiting for · ${redactLogMessage(it)}", style = MaterialTheme.typography.bodySmall) }
                    agent.repairCandidate?.let { Text("Repair candidate · ${redactLogMessage(it)}", style = MaterialTheme.typography.bodySmall) }
                    agent.requirements.forEach { DashboardRequirementRow(it) }
                    agent.paths.take(20).forEach { Text(redactLogMessage(it), style = MaterialTheme.typography.bodySmall) }
                    if (agent.paths.size > 20) Text("Additional scoped paths retained")
                }
            }
        }
    }
}
