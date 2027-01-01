package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
internal data class GatewayAdmissionSetting(
    val enabled: Boolean,
    val revision: Long,
    @SerialName("gateway_id") val gatewayId: String,
    @SerialName("principal_id") val principalId: String,
    @SerialName("connected_settings") val connectedSettings: Boolean = false
) {
    init {
        require(revision >= 0)
        requireGatewayIdentity(gatewayId, principalId)
    }
}

@Serializable
data class GatewayEngineeringCapabilities(
    val service: String,
    @SerialName("protocol_version") val protocolVersion: Int,
    val enabled: Boolean = false,
    @SerialName("sampling_policy_protocol") val samplingPolicyProtocol: Int = 0,
    @SerialName("principal_id") val principalId: String? = null,
    @SerialName("gateway_version") val gatewayVersion: String? = null,
    @SerialName("server_build") val serverBuild: String? = null,
    @SerialName("code_graph") val codeGraph: GatewayGraphCapability? = null,
    val readiness: GatewayEngineeringReadiness? = null,
    @SerialName("admission_preflight_protocol") val admissionPreflightProtocol: Int = 0,
    @SerialName("gateway_id") val gatewayId: String? = null,
    @SerialName("task_scope_protocol") val taskScopeProtocol: Int = 0,
    @SerialName("task_scopes") val taskScopes: List<String> = emptyList(),
    @SerialName("conversation_sync_v1") val conversationSync: Boolean = false,
    @SerialName("durable_detach_v1") val durableDetach: Boolean = false,
    @SerialName("repository_operations") val repositoryOperations: GatewayRepositoryCapability? = null,
    @SerialName("duration_hours") val durationHours: List<Int> = listOf(3, 6, 12, 0),
    @SerialName("execution_budget_limits") val executionBudgetLimits: GatewayEngineeringBudget? = null,
    @SerialName("execution_batch") val executionBatch: GatewayIntegrationBatchCapability? = null,
    @SerialName("next_action_policy_protocol") val nextActionPolicyProtocol: Int = 0,
    @SerialName("typed_acceptance_protocol") val typedAcceptanceProtocol: Int = 0,
    @SerialName("acceptance_dependencies_protocol") val acceptanceDependenciesProtocol: Int = 0,
    @SerialName("local_only_execution_v1") val localOnlyExecution: Boolean = false,
    @SerialName("engineering_team_protocol") val engineeringTeamProtocol: Int = 0
) {
    val supportsFullBatch: Boolean get() = executionBatch?.let {
        it.protocolVersion == 1 && it.fullEnabled && "full" in it.modes
    } == true
    val supportsDurableChat: Boolean get() = taskScopeProtocol == 1 && taskScopes.containsAll(listOf("read", "plan", "implement")) && conversationSync && durableDetach

    internal fun requireGitHubHost(selected: String?): String? = GatewayGitHubHostPolicy.requireMatch(
        selected,
        readiness?.githubHost,
        readiness?.githubHostProtocol ?: 0
    )

    internal fun requireAcceptanceProtocol(acceptance: List<GatewayEngineeringAcceptance>) {
        check(acceptance.none { it.dependsOn.isNotEmpty() } || acceptanceDependenciesProtocol == 1) {
            "Update the selected Gateway to preserve accepted requirement prerequisites before starting this job."
        }
    }

    /** A valid capability HTTP response is not evidence that a dependent job was admitted. */
    fun requireJobReadiness(savedResultsOnly: Boolean = false) {
        val reason = if (savedResultsOnly) {
            GatewayAdmissionReason.ENGINEERING_STORAGE_UNAVAILABLE.takeIf { readiness?.savedResults == false }
        } else {
            jobReadinessFailure()
        }
        if (reason != null) throw GatewayAdmissionException(reason, 200, null, GatewayAdmissionSurface.CAPABILITIES)
    }

    internal fun jobReadinessFailure(): GatewayAdmissionReason? {
        if (enabled && readiness?.ready != false) return null
        val checks = readiness?.checks
        return when {
            checks?.journal == "disabled" -> GatewayAdmissionReason.ENGINEERING_STORAGE_DISABLED
            checks?.journal in setOf("unavailable", "write_failed") -> GatewayAdmissionReason.ENGINEERING_STORAGE_UNAVAILABLE
            checks?.hostGithubConnection == "missing" -> GatewayAdmissionReason.ENGINEERING_GITHUB_REQUIRED
            checks?.draining == true -> GatewayAdmissionReason.ENGINEERING_DRAINING
            checks?.worker == "unavailable" -> GatewayAdmissionReason.ENGINEERING_WORKER_UNAVAILABLE
            else -> GatewayAdmissionReason.ENGINEERING_UNAVAILABLE
        }
    }

    fun unavailableReason(graph: Boolean = false): String? {
        val ready = if (graph) codeGraph?.enabled == true && readiness?.graphReady != false else enabled && readiness?.ready != false
        if (ready) return null
        val checks = readiness?.checks
        return when {
            checks?.journal == "disabled" -> "Enable durable storage in the selected desktop gateway before using engineering jobs or repository graphs."
            checks?.journal in setOf("unavailable", "write_failed") -> "The engineering journal is unavailable. Check the desktop gateway storage and retained jobs before retrying."
            (if (graph) checks?.graphHostGithubConnection ?: checks?.hostGithubConnection else checks?.hostGithubConnection) == "missing" -> "Configure the GitHub connection on the selected gateway host. Chat inference availability does not establish engineering or repository graph readiness."
            checks?.draining == true -> "The selected engineering gateway is stopping or updating. Reconnect to its retained jobs when it is ready."
            !graph && checks?.worker == "unavailable" -> "The engineering worker is not running. Check the selected desktop gateway; retained jobs remain available."
            graph && codeGraph?.enabled != true -> "The selected gateway has not advertised an available repository graph service. Check its engineering status and update it if needed."
            else -> "The gateway engineering service is disabled or unavailable. Chat inference readiness does not establish job readiness."
        }
    }
}

@Serializable
data class GatewayIntegrationBatchCapability(
    @SerialName("protocol_version") val protocolVersion: Int = 0,
    val modes: List<String> = emptyList(),
    @SerialName("default_mode") val defaultMode: String = "standard",
    @SerialName("full_enabled") val fullEnabled: Boolean = false,
    @SerialName("github_api_max_inflight") val githubApiMaxInflight: Int = 1,
    @SerialName("local_validation_workers") val localValidationWorkers: Int = 1
)

@Serializable
data class GatewayIntegrationBatchProgress(
    @SerialName("schema_version") val schemaVersion: Int = 0,
    val mode: String = "",
    val revision: Int = 0,
    val completed: Int = 0,
    val total: Int = 0,
    @SerialName("current_phase") val currentPhase: String? = null,
    @SerialName("current_state") val currentState: String? = null,
    @SerialName("local_validation_workers") val localValidationWorkers: Int = 1,
    val status: String? = null
) {
    val readableLabel: String get() = "Full Batch · $completed of $total stages complete · ${currentPhase ?: "planning"} · $localValidationWorkers local validation workers"
}

@Serializable
data class GatewayRepositoryCapability(
    val schema: String = "",
    val enabled: Boolean = false,
    val operations: List<String> = emptyList(),
    @SerialName("copy_modes") val copyModes: List<String> = emptyList()
) {
    fun supports(operation: String): Boolean = schema == "github.repository-lifecycle.v1" &&
        enabled &&
        operation in setOf("clone_repository", "import_repository") &&
        operation in operations &&
        (operation != "import_repository" || "history" in copyModes)
}

@Serializable
data class GatewayGraphCapability(
    @SerialName("schema_version") val schemaVersion: Int = 0,
    val enabled: Boolean = false,
    @SerialName("durable_index_jobs") val durableIndexJobs: Boolean = false,
    @SerialName("sync_index_receipts") val syncIndexReceipts: Boolean = false,
    @SerialName("repository_sync") val repositorySync: Int = 0,
    @SerialName("automatic_branch_maintenance") val automaticBranchMaintenance: Boolean = false
)

@Serializable
data class GatewayEngineeringReadiness(
    @SerialName("schema_version") val schemaVersion: Int = 0,
    val ready: Boolean = false,
    @SerialName("graph_ready") val graphReady: Boolean = false,
    @SerialName("saved_results") val savedResults: Boolean = false,
    val checks: GatewayEngineeringChecks = GatewayEngineeringChecks(),
    @SerialName("github_host") val githubHost: String? = null,
    @SerialName("github_host_protocol") val githubHostProtocol: Int = 0
)

@Serializable
data class GatewayEngineeringChecks(
    val journal: String? = null,
    @SerialName("host_github_connection") val hostGithubConnection: String? = null,
    val worker: String? = null,
    @SerialName("validation_policy") val validationPolicy: String? = null,
    val acceptance: String? = null,
    val draining: Boolean = false,
    @SerialName("graph_host_github_connection") val graphHostGithubConnection: String? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GatewayEngineeringSettings(@EncodeDefault val durationHours: Int = 24, val repairAttempts: Int = 5, val acceptance: List<GatewayEngineeringAcceptance> = emptyList(), val executionBudget: GatewayEngineeringBudget? = null) {
    init {
        require(durationHours in setOf(0, 3, 6, 12, 24) && repairAttempts in 1..5)
        require(acceptance.size <= 32)
        requireGatewayAcceptanceDependencies(acceptance)
    }
}

@Serializable
data class GatewayEngineeringAcceptance(
    val id: String,
    val paths: List<String>,
    val checks: List<String>,
    val evidence: List<GatewayRequirementEvidence> = emptyList(),
    val type: String = "SOURCE_CHANGE",
    val phase: String = "PRE_MERGE",
    @SerialName("depends_on") val dependsOn: List<String> = emptyList()
) {
    init {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,80}")))
        require(dependsOn.size <= 32 && dependsOn.distinct().size == dependsOn.size)
        require(dependsOn.all { it != id && it.matches(Regex("[A-Za-z0-9_-]{1,80}")) })
        require(type in setOf("SOURCE_CHANGE", "BEHAVIOR_VERIFICATION", "REMOTE_ACTION", "DEVICE_QUALIFICATION", "RELEASE_PUBLICATION"))
        require(phase in setOf("PRE_MERGE", "POST_MERGE") && (phase != "POST_MERGE" || type !in setOf("SOURCE_CHANGE", "BEHAVIOR_VERIFICATION")))
        require(paths.size in (if (type == "SOURCE_CHANGE") 1 else 0)..32 && checks.size in 1..32)
        require((paths + checks).all { it.isNotBlank() && it.length <= 400 })
        require(paths.all { !it.startsWith('/') && '\\' !in it && it.split('/').none { part -> part in setOf("", ".", "..", ".git") } })
        require(evidence.size <= 32)
        if (type !in setOf("SOURCE_CHANGE", "BEHAVIOR_VERIFICATION")) {
            val kind = when (type) {
                "REMOTE_ACTION" -> "api_receipt"
                "DEVICE_QUALIFICATION" -> "device_trace"
                else -> "artifact"
            }
            require(evidence.isNotEmpty() && evidence.all { it.kind == kind })
        }
    }
}

internal fun requireGatewayAcceptanceDependencies(requirements: List<GatewayEngineeringAcceptance>) {
    require(requirements.size <= 256)
    val byId = requirements.associateBy { it.id }
    require(byId.size == requirements.size)
    for (requirement in requirements) {
        require(requirement.dependsOn.all { it in byId })
        require(requirement.phase != "PRE_MERGE" || requirement.dependsOn.none { byId.getValue(it).phase == "POST_MERGE" })
    }
    val pending = byId.toMutableMap()
    val observed = mutableSetOf<String>()
    while (pending.isNotEmpty()) {
        val ready = pending.filterValues { observed.containsAll(it.dependsOn) }.keys
        require(ready.isNotEmpty()) { "Acceptance dependencies must be acyclic" }
        observed.addAll(ready)
        ready.forEach { pending.remove(it) }
    }
}

@Serializable
data class GatewayRequirementEvidence(val kind: String, val name: String) {
    init {
        require(kind in setOf("behavior_test", "api_receipt", "device_trace", "model_runtime", "artifact") && name.length in 1..200)
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GatewayEngineeringRequest(
    val repository: String,
    val branch: String,
    val base: String,
    val objective: String,
    val model: String,
    // Legacy retained requests omitted their three-hour default. New admissions supply settings explicitly.
    @EncodeDefault @SerialName("duration_hours") val durationHours: Int = 3,
    @SerialName("repair_attempts") val repairAttempts: Int = 5,
    @SerialName("chat_id") val chatId: Int,
    @SerialName("request_id") val requestId: String,
    val acceptance: List<GatewayEngineeringAcceptance> = emptyList(),
    @SerialName("profile_id") val profileId: String? = null,
    @SerialName("memory_mode") val memoryMode: GitHubEngineeringMemoryMode = GitHubEngineeringMemoryMode.HYBRID,
    @SerialName("execution_binding_id") val executionBindingId: String? = null,
    // Base-branch admission requires explicit implementation authority on the wire.
    @EncodeDefault @SerialName("task_scope") val taskScope: String = "implement",
    @SerialName("client_conversation_id") val clientConversationId: String? = null,
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("expected_revision") val expectedRevision: Long? = null,
    @SerialName("source_branch") val sourceBranch: String? = null,
    @SerialName("source_sha") val sourceSha: String? = null,
    @SerialName("execution_budget") val executionBudget: GatewayEngineeringBudget? = null,
    @SerialName("draft_repair") val draftRepair: GitHubDraftRepair? = null,
    @SerialName("sampling_policy") val samplingPolicy: GitHubSamplingSettings? = null,
    @SerialName("execution_mode") val executionMode: String? = null,
    @SerialName("batch_policy_version") val batchPolicyVersion: Int? = null,
    // Retained pre-feature requests keep their exact omitted wire field on replay.
    @SerialName("context_variant") val contextVariant: GitHubContextVariant? = null,
    @SerialName("next_action_policy") val nextActionPolicy: GitHubNextActionMode? = null,
    @SerialName("adopt_pr") val adoptPr: GatewayPullRequestAdoption? = null,
    @SerialName("github_host") val githubHost: String? = null,
    @SerialName("engineering_team_protocol") val engineeringTeamProtocol: Int? = null
) {
    init {
        require(githubHost == null || GatewayGitHubHostPolicy.identity(githubHost) == githubHost) { "Retain one canonical GitHub host." }
        requireGatewayAcceptanceDependencies(acceptance)
    }
}

/** Exact observed PR identity; it never authorizes a merge or a branch change. */
@Serializable
data class GatewayPullRequestAdoption(
    val number: Long,
    @SerialName("head_sha") val headSha: String,
    @SerialName("base_sha") val baseSha: String
) {
    init {
        require(number > 0 && listOf(headSha, baseSha).all { it.matches(Regex("[a-f0-9]{40}")) && it.any { char -> char != '0' } })
    }

    internal fun requireSource(request: GatewayEngineeringRequest) {
        require(request.taskScope == "implement" && request.draftRepair == null && request.branch == request.sourceBranch && request.branch != request.base && headSha == request.sourceSha) { "The selected pull request does not match the exact source branch and revision." }
        require(request.adoptPr == null || request.adoptPr == this) { "The selected pull request changed during preflight." }
    }
}

internal fun GatewayEngineeringRequest.withPreflight(result: GatewayEngineeringPreflight): GatewayEngineeringRequest {
    require(GatewayGitHubHostPolicy.identity(result.githubHost) == GatewayGitHubHostPolicy.identity(githubHost)) { "The Gateway preflight belongs to a different GitHub host." }
    require(result.ready && result.sourceSha == sourceSha && result.objectiveSha256 == GitHubRepositoryStateStore.digest(objective))
    require(result.intentContract == null || result.intentContract == GitHubTaskIntent.compile(objective)) { "The Gateway intent contract differs from this exact request." }
    val adopted = result.adoptPr ?: adoptPr
    adopted?.requireSource(this)
    val existingRevision = result.acceptance.isNotEmpty() && result.acceptance.none { it.type == "SOURCE_CHANGE" }
    require(adopted == null || adoptPr != null || existingRevision) { "Only explicit verification criteria may select an existing pull request during preflight." }
    require(!existingRevision || adopted != null) { "Verification requires an exact selected pull request." }
    return copy(acceptance = result.acceptance, adoptPr = adopted)
}

@Serializable
data class GatewayEngineeringUpdate(val revision: Int, val state: String, val message: String, @SerialName("created_at") val createdAt: Double)

@Serializable
data class GatewayEngineeringJob(
    val id: String,
    val repository: String,
    val branch: String,
    @SerialName("chat_id") val chatId: Int = 0,
    val state: String,
    val revision: Int,
    @SerialName("created_at") val createdAt: Double,
    val deadline: Double,
    val message: String,
    @SerialName("milestones_completed") val milestonesCompleted: Int = 0,
    @SerialName("milestones_total") val milestonesTotal: Int = 1,
    @SerialName("repair_attempts") val repairAttempts: Int = 0,
    val pr: Int? = null,
    @SerialName("pr_url") val prUrl: String? = null,
    @SerialName("head_sha") val headSha: String? = null,
    @SerialName("changed_files") val changedFiles: List<String> = emptyList(),
    @SerialName("changed_file_coverage") val changedFileCoverage: JsonObject? = null,
    val tests: List<JsonObject> = emptyList(),
    @SerialName("ci_observation") val ciObservation: JsonObject? = null,
    @SerialName("checks_passed") val checksPassed: Boolean = false,
    @SerialName("merge_ready") val mergeReady: Boolean = false,
    @SerialName("approval_expires_at") val approvalExpiresAt: Double? = null,
    @SerialName("merge_sha") val mergeSha: String? = null,
    val updates: List<GatewayEngineeringUpdate> = emptyList(),
    @SerialName("next_revision") val nextRevision: Int? = null,
    @SerialName("has_more_updates") val hasMoreUpdates: Boolean = false,
    @SerialName("finished_at") val finishedAt: Double? = null,
    @SerialName("completion_verification") val completionVerification: JsonObject? = null,
    @SerialName("intent_contract") val intentContract: JsonObject? = null,
    @SerialName("latest_evidence") val latestEvidence: JsonObject? = null,
    @SerialName("execution_binding_id") val executionBindingId: String? = null,
    @SerialName("execution_binding") val executionBinding: JsonObject? = null,
    @SerialName("latest_execution_receipt") val latestExecutionReceipt: JsonObject? = null,
    @SerialName("execution_budget_receipt") val executionBudgetReceipt: GatewayExecutionBudgetReceipt? = null,
    @SerialName("blocked_reason") val blockedReason: JsonObject? = null,
    @SerialName("final_report") val finalReport: JsonObject? = null,
    @SerialName("gateway_id") val gatewayId: String? = null,
    @SerialName("principal_id") val principalId: String? = null,
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("command_id") val commandId: String? = null,
    @SerialName("accepted_at") val acceptedAt: Double? = null,
    @SerialName("server_now") val serverNow: Double? = null,
    @SerialName("detach_safe") val detachSafe: Boolean = false,
    @SerialName("source_branch") val sourceBranch: String? = null,
    @SerialName("source_sha") val sourceSha: String? = null,
    @SerialName("working_branch") val workingBranch: String? = null,
    val base: String? = null,
    @SerialName("duration_hours") val durationHours: Int? = null,
    @SerialName("execution_budget") val executionBudget: GatewayEngineeringBudget? = null,
    val acceptance: List<GatewayEngineeringAcceptance> = emptyList(),
    val admission: JsonObject? = null,
    @SerialName("provider_retry_at") val providerRetryAt: Double? = null,
    val retry: GatewayJobRetry? = null,
    @SerialName("continuous_progress") val continuousProgress: GatewayContinuousProgress? = null,
    @SerialName("execution_mode") val executionMode: String? = null,
    @SerialName("batch_progress") val batchProgress: GatewayIntegrationBatchProgress? = null,
    @SerialName("post_merge") val postMerge: JsonObject? = null,
    @SerialName("recovery_of") val recoveryOf: String? = null,
    @SerialName("recovery_job_id") val recoveryJobId: String? = null,
    @SerialName("qualified_revision") val qualifiedRevision: String? = null,
    @SerialName("provider_retry_source") val providerRetrySource: String? = null,
    @SerialName("provider_retry_attempts") val providerRetryAttempts: Int? = null,
    @SerialName("workspace_plan") val workspacePlan: String = "",
    @SerialName("active_instruction_files") val activeInstructionFiles: List<String> = emptyList(),
    @SerialName("workspace_next_action") val workspaceNextAction: String? = null,
    @SerialName("workspace_workers") val workspaceWorkers: List<JsonObject> = emptyList(),
    @SerialName("workspace_task_plan") val workspaceTaskPlan: JsonObject? = null,
    @SerialName("workspace_outputs") val workspaceOutputs: List<JsonObject> = emptyList(),
    @SerialName("workspace_tests") val workspaceTests: List<JsonObject> = emptyList(),
    @SerialName("workspace_steps") val workspaceSteps: List<JsonObject> = emptyList(),
    @SerialName("task_scope") val taskScope: String? = null,
    @SerialName("pause_supported") val pauseSupported: Boolean = false,
    val pause: GatewayEngineeringPause? = null,
    @SerialName("pending_agent_decisions") val pendingAgentDecisions: GatewayAgentDecisionObservation? = null,
    @kotlinx.serialization.Transient val controlObservation: GatewayEngineeringControlObservation? = null,
    @SerialName("github_host") val githubHost: String? = null,
    @SerialName("engineering_agents") val engineeringAgents: List<JsonObject> = emptyList()
) {
    val agentDecisions: GatewayEngineeringDecisions.AgentView
        get() = GatewayEngineeringDecisions.agents(pendingAgentDecisions, id, revision, headSha)
    val controls: GatewayEngineeringControlPolicy.Presentation
        get() = GatewayEngineeringControlPolicy.present(controlSnapshot(controlObservationAge))

    internal fun controlSnapshot(age: Long? = null) =
        GatewayEngineeringControlPolicy.Snapshot(
            id, commandId, repository, branch, taskScope, state, revision, headSha,
            detachSafe && acceptedAt != null && id.isNotBlank(), pauseSupported, deadline, serverNow, pause, age
        )

    private val controlObservationAge: Long?
        get() = controlObservation?.ageMillis(System.nanoTime() / 1_000_000, dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch)

    val controlRefreshAfterMillis: Long?
        get() = GatewayEngineeringControlPolicy.refreshAfterMillis(controlSnapshot(controlObservationAge))
    val progressMessage: String get() = controls.progressLabel ?: message
    val progressActive: Boolean get() = !terminal && controls.progressActive
    val progressFinishedAt: Double? get() = if (controls.status == GatewayEngineeringControlPolicy.Status.PAUSED) pause?.confirmedAt else finishedAt
    val ownershipLabel: String get() = if (detachSafe && acceptedAt != null && id.isNotBlank()) {
        when {
            terminal -> "Saved on Gateway"
            controls.status == GatewayEngineeringControlPolicy.Status.PAUSED -> if (controls.isCurrent) "Saved on Gateway · paused" else "Saved on Gateway · last observed paused"
            controls.status == GatewayEngineeringControlPolicy.Status.PAUSE_PENDING -> if (controls.isCurrent) "Saved on Gateway · pause pending" else "Saved on Gateway · last observed pause pending"
            controls.status == GatewayEngineeringControlPolicy.Status.UNCONFIRMED -> "Saved on Gateway · control status unconfirmed"
            providerRetryAt != null -> "Saved on Gateway · waiting to retry"
            state in setOf("MERGE_READY", "NEEDS_INPUT") -> "Saved on Gateway · waiting for your input"
            else -> "Saved and running on Gateway"
        }
    } else {
        "Gateway ownership not confirmed"
    }
    val terminal: Boolean get() = state in setOf("COMPLETED", "CANCELLED", "FAILED")
    val progress: Float get() = (milestonesCompleted.toFloat() / milestonesTotal.coerceAtLeast(1)).coerceIn(0f, 1f)
}

/** No credentials or merge approval are persisted on Android. Pending creates retain their idempotency key. */
@Serializable
data class GatewayEngineeringBinding(
    val profileUid: String,
    val endpoint: String,
    val request: GatewayEngineeringRequest,
    val job: GatewayEngineeringJob? = null,
    val updates: List<GatewayEngineeringUpdate> = emptyList(),
    val syncedRevision: Int = -1,
    val seenRevision: Int = -1,
    val notifiedRevision: Int = -1,
    val principalId: String? = null,
    val localChatId: Int? = null,
    val executionSelection: GatewayExecutionSelection? = null,
    val executionAdmission: GatewayExecutionAdmission? = null,
    val localUserMessageId: Int? = null,
    val localAssistantMessageId: Int? = null,
    val localRunId: String? = null,
    val gatewayId: String? = null,
    val originalContext: GitHubConversationContext? = null,
    val budgetSelection: GatewayEngineeringBudgetSelection? = null,
    val workspaceCommand: GatewayWorkspacePendingCommand? = null,
    val workspaceUnresolvedCommands: List<GatewayWorkspacePendingCommand> = emptyList(),
    val readRouteHandoffs: List<dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteHandoff> = emptyList(),
    @kotlinx.serialization.Transient val retainedUpdateCount: Int? = null,
    @kotlinx.serialization.Transient val unreadUpdateCount: Int? = null
) {
    /** Remote request identity stays immutable when a backup maps local conversation IDs. */
    val chatId: Int get() = localChatId ?: request.chatId
}

/** The implement workflow commits changes; an explicit prohibition cannot be silently discarded. */
internal fun requireGatewayCommitPermission(objective: String, taskScope: String, acceptance: List<GatewayEngineeringAcceptance> = emptyList()) {
    val verificationOnly = acceptance.isNotEmpty() && acceptance.all { it.type == "BEHAVIOR_VERIFICATION" }
    val contract = GitHubTaskIntent.compile(objective)
    check(taskScope != "implement" || (contract["contradictions"] as? kotlinx.serialization.json.JsonArray).orEmpty().isEmpty()) { "The request contains contradictory operations on the same target. Its original wording must be resolved before admission." }
    check(taskScope != "implement" || verificationOnly || listOf("COMMIT", "PUSH", "CREATE_PR").none { GitHubTaskIntent.rejection(contract, it) != null }) { "Gateway implementation jobs publish a working branch and draft PR. The original request restricts that operation; use a compatible task scope." }
}

/** A server-owned branch is authorized only from this exact pinned implement request. */
internal fun gatewayDerivedWorkingBranch(request: GatewayEngineeringRequest): String? {
    if (request.taskScope != "implement" || request.branch != request.base || request.sourceBranch != request.branch || request.sourceSha?.matches(Regex("(?:[a-fA-F0-9]{40}|[a-fA-F0-9]{64})")) != true) return null
    val payload = Json.encodeToString(listOf(request.requestId, request.repository, requireNotNull(request.sourceSha)))
    val suffix = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(20)
    return "codex/gateway-$suffix"
}

internal fun gatewayWorkingBranchMatches(request: GatewayEngineeringRequest, actualBranch: String?, sourceBranch: String?, sourceSha: String?, workingBranch: String?): Boolean {
    val derived = gatewayDerivedWorkingBranch(request)
    if (derived != null) return actualBranch == derived && workingBranch == derived && sourceBranch == request.sourceBranch && sourceSha == request.sourceSha
    return actualBranch == request.branch && (sourceBranch == null || request.sourceBranch == null || sourceBranch == request.sourceBranch) && (sourceSha == null || request.sourceSha == null || sourceSha == request.sourceSha)
}

@Serializable
data class GatewayEngineeringPreflight(
    val schema: String = "",
    val ready: Boolean = false,
    val acceptance: List<GatewayEngineeringAcceptance> = emptyList(),
    val blockers: List<GatewayEngineeringBlocker> = emptyList(),
    @SerialName("objective_sha256") val objectiveSha256: String = "",
    @SerialName("source_sha") val sourceSha: String? = null,
    @SerialName("validation_policy_state") val validationPolicyState: String? = null,
    @SerialName("acceptance_preparation") val acceptancePreparation: JsonObject? = null,
    @SerialName("intent_contract") val intentContract: JsonObject? = null,
    @SerialName("resolved_intent_contract") val resolvedIntentContract: JsonObject? = null,
    @SerialName("adopt_pr") val adoptPr: GatewayPullRequestAdoption? = null,
    @SerialName("github_host") val githubHost: String? = null
)

@Serializable
data class GatewayEngineeringBlocker(
    val dependency: String,
    @SerialName("reason_code") val reasonCode: String,
    @SerialName("failed_stage") val failedStage: String,
    val message: String,
    @SerialName("recovery_action") val recoveryAction: String
)
