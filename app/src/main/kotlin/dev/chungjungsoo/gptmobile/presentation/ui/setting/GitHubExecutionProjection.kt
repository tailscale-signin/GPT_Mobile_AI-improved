package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob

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
    val stale: Boolean
)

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
    val criteria = boundJob?.acceptance?.takeIf { it.isNotEmpty() }
    // Evidence is retained per criterion. Count only evidence bound to the current head.
    val verification = boundJob?.completionVerification
    val rows = verification?.get("requirements") as? kotlinx.serialization.json.JsonArray
    val verified = if (criteria != null &&
        headSha.isNotBlank() &&
        boundJob?.headSha.equals(headSha, true) &&
        (verification?.get("head_sha") as? kotlinx.serialization.json.JsonPrimitive)?.content.equals(headSha, true) &&
        rows != null
    ) {
        rows.filterIsInstance<kotlinx.serialization.json.JsonObject>()
            .groupBy { (it["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content }
            .count { (id, observations) ->
                id != null && criteria.any { it.id == id } && observations.all {
                    (it["status"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "BEHAVIOR_VERIFIED"
                }
            }
    } else {
        null
    }
    return ExecutionDashboardState(
        runs, operations, status, operations.count { it.state == ExecutionState.COMPLETED },
        operations.count { it.error }, tokens { it.inputTokens }, tokens { it.outputTokens }, verified, criteria?.size,
        state.context?.commitSha?.let { headSha.isNotBlank() && !it.equals(headSha, true) } == true
    )
}
