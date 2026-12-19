package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GatewayAgentDecisionObservation(
    val schema: String = "",
    @SerialName("job_id") val jobId: String = "",
    @SerialName("checkpoint_revision") val checkpointRevision: Int = -1,
    @SerialName("head_sha") val headSha: String? = null,
    val coverage: String = "UNAVAILABLE",
    val source: String = "",
    @SerialName("total_runs") val totalRuns: Int = 0,
    @SerialName("inspected_runs") val inspectedRuns: Int = 0,
    @SerialName("unavailable_runs") val unavailableRuns: Int = 0,
    val decisions: List<GatewayAgentDecision> = emptyList()
)

@Serializable
data class GatewayAgentDecision(
    @SerialName("run_id") val runId: String = "",
    val kind: String = "",
    val state: String = "",
    @SerialName("source_sha") val sourceSha: String? = null
)

/** One view of decisions, never an instruction to replay a request or approve a merge. */
object GatewayEngineeringDecisions {
    enum class Kind(val label: String) {
        PAUSE_PENDING("Pause pending"),
        RESUME("Paused task"),
        CONTROL_OBSERVATION("Control state needs observation"),
        WORKSPACE_OUTCOME("Workspace request needs observation"),
        TASK_INPUT("Task needs your input"),
        MERGE_REVIEW("Exact merge approval needs review"),
        MERGE_READINESS("Merge readiness needs observation"),
        AGENT_INPUT("Delegated agent needs input or plan review"),
        AGENT_OUTCOME("Delegated agent outcome needs observation"),
        AGENT_SOURCE("Delegated agent source needs review"),
        AGENT_COVERAGE("Delegated decisions need a fresh observation")
    }

    data class AgentView(val decisions: List<GatewayAgentDecision> = emptyList(), val incomplete: Boolean = false, val omittedRuns: Int = 0)

    fun agents(observation: GatewayAgentDecisionObservation?, jobId: String, revision: Int, headSha: String?): AgentView {
        if (observation == null) return AgentView()
        if (observation.schema != "gateway.engineering-agent-decisions.v1" ||
            observation.source != "RETAINED_OBSERVATION" ||
            observation.jobId != jobId ||
            observation.checkpointRevision != revision ||
            observation.headSha != headSha ||
            observation.coverage !in setOf("COMPLETE", "PARTIAL") ||
            observation.totalRuns < 0 ||
            observation.inspectedRuns !in 0..32 ||
            observation.inspectedRuns > observation.totalRuns ||
            observation.unavailableRuns !in 0..observation.inspectedRuns ||
            observation.decisions.size > observation.inspectedRuns
        ) {
            return AgentView(incomplete = true)
        }
        val rows = observation.decisions.filter {
            it.runId.matches(Regex("ar_[a-f0-9]{40}")) &&
                it.kind in setOf("INPUT", "PLAN_REVIEW", "OUTCOME_OBSERVATION", "SOURCE_REVIEW") &&
                (it.kind == "SOURCE_REVIEW" || it.sourceSha == headSha && headSha?.matches(Regex("[a-f0-9]{40}")) == true) &&
                (it.kind !in setOf("INPUT", "PLAN_REVIEW") || it.state == "WAITING_FOR_INPUT")
        }.distinctBy { it.runId }
        val omitted = observation.totalRuns - observation.inspectedRuns + observation.unavailableRuns + observation.decisions.size - rows.size
        return AgentView(rows, incomplete = observation.coverage != "COMPLETE" || omitted > 0, omittedRuns = omitted)
    }

    fun pending(
        state: String,
        controls: GatewayEngineeringControlPolicy.Presentation,
        mergeReady: Boolean,
        unresolvedWorkspaceCommand: Boolean,
        agents: AgentView = AgentView()
    ): List<Kind> = buildList {
        if (unresolvedWorkspaceCommand) add(Kind.WORKSPACE_OUTCOME)
        if (agents.decisions.any { it.kind in setOf("INPUT", "PLAN_REVIEW") }) add(Kind.AGENT_INPUT)
        if (agents.decisions.any { it.kind == "OUTCOME_OBSERVATION" }) add(Kind.AGENT_OUTCOME)
        if (agents.decisions.any { it.kind == "SOURCE_REVIEW" }) add(Kind.AGENT_SOURCE)
        if (agents.incomplete) add(Kind.AGENT_COVERAGE)
        if (state in setOf("COMPLETED", "CANCELLED", "FAILED", "CANCELLING")) return@buildList
        when (controls.status) {
            GatewayEngineeringControlPolicy.Status.PAUSE_PENDING -> add(Kind.PAUSE_PENDING)
            GatewayEngineeringControlPolicy.Status.PAUSED -> add(Kind.RESUME)
            GatewayEngineeringControlPolicy.Status.UNCONFIRMED -> add(Kind.CONTROL_OBSERVATION)
            else -> Unit
        }
        if (state == "NEEDS_INPUT") add(Kind.TASK_INPUT)
        if (state == "MERGE_READY" && mergeReady && controls.status == GatewayEngineeringControlPolicy.Status.AVAILABLE) add(Kind.MERGE_REVIEW)
        if (state == "MERGE_READY" && !mergeReady && controls.status == GatewayEngineeringControlPolicy.Status.AVAILABLE) add(Kind.MERGE_READINESS)
    }
}
