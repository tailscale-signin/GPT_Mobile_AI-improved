package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal enum class ExecutionState {
    PENDING,
    QUEUED,
    RUNNING,
    WAITING,
    COMPLETED,
    VERIFIED,
    FAILED,
    BLOCKED,
    CANCELLED,
    UNKNOWN
}

internal data class ExecutionOperation(
    val id: String,
    val runId: String,
    val title: String,
    val state: ExecutionState,
    val sequence: Int,
    val evidenceId: String,
    val error: Boolean
)

internal data class ExecutionDashboardState(
    val runs: List<AgentRun>,
    val operations: List<ExecutionOperation>,
    val status: ExecutionState,
    val completedCalls: Int,
    val failedCalls: Int,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val verifiedRequirements: Int?,
    val totalRequirements: Int?,
    val stale: Boolean,
    val requirements: List<DashboardRequirement> = emptyList()
)

internal enum class DashboardRequirementStatus(val label: String) {
    VERIFIED("Verified"),
    NOT_VERIFIED("Not verified"),
    CONFLICTING("Conflicting evidence"),
    UNOBSERVED("Not observed"),
    UNBOUND("Revision not verified")
}

internal data class DashboardRequirement(
    val id: String,
    val checks: List<String>,
    val status: DashboardRequirementStatus,
    val failedChecks: List<String> = emptyList(),
    val pendingChecks: List<String> = emptyList()
)

/** Only an exact repository/PR/head inventory can supplement the bounded preview. */
internal fun dashboardInventoryFailures(job: GatewayEngineeringJob, headSha: String): Set<String> =
    dashboardInventoryNames(job, headSha, "failed_requirement_checks")

private fun dashboardInventoryNames(job: GatewayEngineeringJob, headSha: String, field: String): Set<String> {
    val observation = job.ciObservation ?: return emptySet()
    val inventory = observation["inventory"] as? JsonObject ?: return emptySet()
    val pr = job.pr ?: return emptySet()
    if (headSha.isBlank() || !job.headSha.equals(headSha, true) || pr <= 0) return emptySet()
    if (observation["revision"] != JsonPrimitive(headSha) || observation["pr"] != JsonPrimitive(pr)) return emptySet()
    if (inventory["repository"] != JsonPrimitive(job.repository) || inventory["head_sha"] != JsonPrimitive(headSha)) return emptySet()
    if (inventory["pr"] != JsonPrimitive(pr) || inventory["status"] != JsonPrimitive("COMPLETE")) return emptySet()
    val digest = (inventory["contexts_sha256"] as? JsonPrimitive)?.contentOrNull
    if (digest?.matches(Regex("[a-f0-9]{64}")) != true) return emptySet()
    val expected = (inventory["expected_count"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
    val observed = (inventory["observed_count"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
    if (expected == null || expected <= 0 || expected != observed) return emptySet()
    val names = (observation[field] as? JsonArray).orEmpty()
    if (names.size > 2048) return emptySet()
    val accepted = job.acceptance.flatMap { it.checks }.toSet()
    return names.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull }
        .filter { it in accepted }.toSet()
}

internal fun dashboardRequirements(job: GatewayEngineeringJob?, headSha: String): List<DashboardRequirement> {
    if (job == null) return emptyList()
    val verification = job.completionVerification
    val rows = verification?.get("requirements") as? JsonArray
    val bound = headSha.isNotBlank() &&
        job.headSha.equals(headSha, true) &&
        (verification?.get("head_sha") as? JsonPrimitive)?.contentOrNull.equals(headSha, true) &&
        rows != null
    val observations = rows.orEmpty().filterIsInstance<JsonObject>()
        .groupBy { (it["id"] as? JsonPrimitive)?.contentOrNull }
    val failedChecks = if (headSha.isNotBlank() && job.headSha.equals(headSha, true)) {
        job.tests.filter { row ->
            (row["status"] as? JsonPrimitive)?.contentOrNull?.uppercase() in setOf("FAILURE", "ERROR", "CANCELLED", "TIMED_OUT", "STALE", "STARTUP_FAILURE", "ACTION_REQUIRED")
        }.mapNotNull { (it["name"] as? JsonPrimitive)?.contentOrNull }.toSet() + dashboardInventoryFailures(job, headSha)
    } else {
        emptySet()
    }
    val pendingChecks = if (headSha.isNotBlank() && job.headSha.equals(headSha, true)) {
        job.tests.filter { row ->
            // A skipped, neutral or unfamiliar result cannot verify a named requirement.
            (row["status"] as? JsonPrimitive)?.contentOrNull?.uppercase() != "SUCCESS"
        }.mapNotNull { (it["name"] as? JsonPrimitive)?.contentOrNull }.toSet().plus(dashboardInventoryNames(job, headSha, "pending_requirement_checks")) - failedChecks
    } else {
        emptySet()
    }
    return job.acceptance.filter { it.id.isNotBlank() }.groupBy { it.id }.map { (_, criteria) ->
        val criterion = criteria.first()
        val statuses = observations[criterion.id].orEmpty().map { (it["status"] as? JsonPrimitive)?.contentOrNull }.toSet()
        val status = when {
            !bound -> DashboardRequirementStatus.UNBOUND
            criteria.distinct().size > 1 -> DashboardRequirementStatus.CONFLICTING
            criterion.checks.any { it in failedChecks || it in pendingChecks } -> DashboardRequirementStatus.NOT_VERIFIED
            statuses.isEmpty() || statuses == setOf(null) -> DashboardRequirementStatus.UNOBSERVED
            statuses.size > 1 -> DashboardRequirementStatus.CONFLICTING
            statuses.single() == "BEHAVIOR_VERIFIED" -> DashboardRequirementStatus.VERIFIED
            else -> DashboardRequirementStatus.NOT_VERIFIED
        }
        DashboardRequirement(
            criterion.id,
            criterion.checks,
            status,
            criterion.checks.filter { it in failedChecks }.distinct(),
            criterion.checks.filter { it in pendingChecks }.distinct()
        )
    }
}

/** Unknown future server states are deliberately not described as running or successful. */
internal fun gatewayDashboardStatus(state: String, paused: Boolean = false): ExecutionState = when {
    state == "COMPLETED" -> ExecutionState.COMPLETED
    state == "FAILED" -> ExecutionState.FAILED
    state == "CANCELLED" -> ExecutionState.CANCELLED
    paused || state in setOf("NEEDS_INPUT", "MERGE_READY", "CANCELLING") -> ExecutionState.WAITING
    state == "QUEUED" -> ExecutionState.QUEUED
    state in setOf("PLAN", "READ", "IMPLEMENT", "REVIEW", "COMMIT", "OPEN_PR", "CI", "PROMOTE", "MERGE", "VERIFY") -> ExecutionState.RUNNING
    else -> ExecutionState.UNKNOWN
}

/** Projects durable records for one conversation and task. No execution or network access. */
internal fun projectExecutionDashboard(
    state: GitHubProgrammerState,
    job: GatewayEngineeringJob?,
    headSha: String
): ExecutionDashboardState {
    val scoped = state.runs.filter { it.chatId == state.chatId }
    val latest = scoped.maxWithOrNull(compareBy<AgentRun>({ it.createdAt }, { it.userMessageId }))
    val runs = scoped.filter { it.userMessageId == latest?.userMessageId }.sortedBy { it.runId }
    val ids = runs.mapTo(hashSetOf()) { it.runId }
    val operations = state.events.filter { it.runId in ids }
        .groupBy { it.runId to it.callId }
        .values.map { observations -> observations.maxBy { it.sequence } }
        .sortedWith(compareBy<ToolEvent>({ it.startedAt ?: Long.MAX_VALUE }, { it.runId }, { it.sequence }))
        .map { event ->
            val status = when {
                event.isError || event.status == ToolEventStatus.FAILED -> ExecutionState.FAILED
                event.status == ToolEventStatus.RUNNING -> ExecutionState.RUNNING
                event.status == ToolEventStatus.WAITING_FOR_USER -> ExecutionState.WAITING
                event.status == ToolEventStatus.COMPLETED -> ExecutionState.COMPLETED
                event.status == ToolEventStatus.CANCELED -> ExecutionState.CANCELLED
                event.status == ToolEventStatus.PENDING -> ExecutionState.PENDING
                else -> ExecutionState.UNKNOWN
            }
            ExecutionOperation("${event.runId}:${event.callId}", event.runId, event.toolName, status, event.sequence, event.eventId, status == ExecutionState.FAILED)
        }
    val status = when {
        state.submitting -> ExecutionState.RUNNING
        runs.any { it.status == AgentRunStatus.WAITING_FOR_APPROVAL || it.status.startsWith("WAITING_") } -> ExecutionState.WAITING
        runs.any { it.status == AgentRunStatus.RUNNING } -> ExecutionState.RUNNING
        runs.any { it.status == AgentRunStatus.QUEUED } -> ExecutionState.QUEUED
        runs.any { it.status !in AgentRunStatus.terminal } -> ExecutionState.UNKNOWN
        runs.any { it.status == AgentRunStatus.BLOCKED || it.status == AgentRunStatus.EVIDENCE_MISSING || it.status == AgentRunStatus.PARTIAL } -> ExecutionState.BLOCKED
        runs.any { it.status == AgentRunStatus.FAILED || it.status == AgentRunStatus.INTERRUPTED } -> ExecutionState.FAILED
        runs.any { it.status == AgentRunStatus.CANCELED } -> ExecutionState.CANCELLED
        runs.isNotEmpty() && runs.all { it.status == AgentRunStatus.COMPLETED } -> ExecutionState.COMPLETED
        else -> ExecutionState.PENDING
    }
    fun tokens(value: (AgentRun) -> Int?): Long? = runs.map(value).takeIf { it.isNotEmpty() && it.all { n -> n != null } }?.sumOf { it!!.toLong() }
    val boundJob = job?.takeIf {
        it.chatId == state.chatId &&
            it.repository.equals("${state.context?.owner}/${state.context?.repo}", true) &&
            it.branch == state.context?.ref
    }
    val requirements = dashboardRequirements(boundJob, headSha)
    val verified = requirements.takeIf { it.isNotEmpty() && it.none { row -> row.status == DashboardRequirementStatus.UNBOUND } }
        ?.count { it.status == DashboardRequirementStatus.VERIFIED }
    return ExecutionDashboardState(
        runs, operations, status, operations.count { it.state == ExecutionState.COMPLETED },
        operations.count { it.error }, tokens { it.inputTokens }, tokens { it.outputTokens }, verified, requirements.size.takeIf { it > 0 },
        state.context?.commitSha?.let { headSha.isNotBlank() && !it.equals(headSha, true) } == true,
        requirements
    )
}
