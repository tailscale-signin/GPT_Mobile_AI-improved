package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringApi
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringApiFactory
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.github.GatewayConversationRepository
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRepository
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRequestRejected
import dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy
import dev.chungjungsoo.gptmobile.data.github.GatewayOwnedTurnPolicy
import dev.chungjungsoo.gptmobile.data.github.GatewayRouteDecision
import dev.chungjungsoo.gptmobile.data.github.GatewayRouteRequiredException
import dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins
import dev.chungjungsoo.gptmobile.data.github.GitHubAutonomousEngineeringPolicy
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubDraftRepair
import dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator
import dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity
import dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Ordinary GitHub Send and the Jobs UI share the same durable command identity. */
@Singleton
class GatewayChatSubmission @Inject constructor(
    private val engineering: GatewayEngineeringRepository,
    private val conversations: GatewayConversationRepository,
    private val settings: SettingRepository,
    private val chats: ChatRepository,
    private val workspace: GatewayWorkspacePreflight
) {
    /** Null leaves the turn on its selected client inference route, before any engineering submission. */
    suspend fun submitIfSupported(request: AgentRunRequest, onDecision: suspend (GatewayRouteDecision) -> Unit = {}): GatewayChatHandoff? {
        val tools = request.chatToolConfig
        val context = tools?.github
        val features = settings.getFeatureSettings()
        val preferences = features.githubProfileOverrides[request.platform.uid] ?: GitHubChatProfileOverride.newProfile
        val policy = preferences.gatewayExecutionPolicy
        val scope = GatewayChatScope.from(request.userMessages.lastOrNull()?.content.orEmpty())
        suspend fun decision(owner: String, reason: String, verified: Boolean = false, jobId: String? = null, dispatched: Boolean? = false) {
            onDecision(GatewayRouteDecision(request.runId, request.platform.uid, request.platform.model, policy, scope, owner, reason, preferences.engineeringGatewayProfileUid, verified, jobId, dispatched))
        }
        suspend fun unavailable(reason: String): GatewayChatHandoff? {
            val required = context != null && policy == GatewayExecutionPolicy.GATEWAY_REQUIRED
            decision(if (required) "BLOCKED" else "CLIENT", reason)
            if (required) throw GatewayRouteRequiredException(reason)
            return null
        }
        suspend fun retained(failure: Exception): GatewayChatHandoff = retainedHandoff(request, failure) { binding ->
            decision("EXISTING", if (binding.job != null) "BOUND_CONVERSATION" else "SUBMISSION_UNCONFIRMED", jobId = binding.job?.id, dispatched = true.takeIf { binding.job != null })
        }
        decision("CHECKING", "ROUTE_PRECHECK")
        if (dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePresentation.resolve(request.userMessages, tools?.voiceResponsePolicy)?.translationOnly == true) {
            decision("CLIENT", "VOICE_TRANSLATION")
            return null
        }
        if (!chats.researchPersistenceAllowed(request.chatId)) return unavailable("PRIVATE_PERSISTENCE_DISABLED")
        if (GitHubTaskContinuity.localAuditTopic(request.userMessages, tools, request.platform.uid, staged = request.stage != null) != null) {
            // A resumed run may already belong to the Gateway even if its text now qualifies for a local report.
            val bound = retainedCommand(request, engineering.bindingHeaders(request.chatId))
            decision(if (bound != null) "EXISTING" else "APPLICATION", if (bound != null) "BOUND_CONVERSATION" else "LOCAL_AUDIT", jobId = bound?.job?.id, dispatched = if (bound == null) false else bound.job?.let { true })
            return bound?.let { GatewayChatHandoff(it.job != null) }
        }
        val repair = tools?.githubDraftRepair
        // Repair admission must reconcile its retained command before any new work,
        // but ordinary Gateway conversations are not engineering jobs and must not
        // probe the engineering binding store merely because GitHub context exists.
        var existing = if (repair == null || context == null) null else retainedCommand(request, engineering.bindings(request.chatId))
        if (repair != null) {
            if (existing == null) {
                workspace.verifyRepair(requireNotNull(context), repair)
            } else {
                check(existing.request.draftRepair == repair) { "The saved Gateway job belongs to a different repair." }
            }
        }
        if (request.chatId !in features.conversationGateway && request.platform.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA && tools?.combined == null && request.stage == null) {
            conversations.pendingClientHandoff(request.chatId, request.platform.uid, request.platform.apiUrl, request.platform.model)?.let { handoff ->
                val descriptor = request.assistantMessage.timeline.mapNotNull { it.recovery }.lastOrNull { it.generationId == request.runId }
                val recovery = if (descriptor == null) resolveTaskRecovery(request.userMessages) else resolveTaskRecovery(request.userMessages, descriptor)
                check(handoff.canReturnResults && recovery?.sourceMessageId == handoff.sourceMessageId) {
                    "GATEWAY_CLIENT_HANDOFF_PENDING: The original Gateway job must receive its saved results before this new instruction can start. Its task and results remain saved."
                }
                // This is an ordinary generation handoff even if the source prompt
                // requested implementation. Never convert it into a new host job.
                decision("EXISTING", "BOUND_CONVERSATION")
                return null
            }
        }
        // Explicit Gateway chats use their own frozen inference destination. A GitHub
        // engineering override cannot turn their queued ordinary turn into another job.
        if (request.chatId in features.conversationGateway) {
            conversations.conversationWriteBlocker(request.chatId)?.let { error(it) }
            decision("EXISTING", "BOUND_CONVERSATION")
            return null
        }
        if (existing == null && repair == null && (context != null || request.providerGitHubTransportCheckpoint != null)) {
            existing = retainedCommand(request, engineering.bindings(request.chatId))
        }
        if (request.stage == null && tools?.combined == null) {
            engineering.conversationWriteBlocker(request.chatId)?.let { error(it) }
        }
        existing?.let { binding ->
            // A saved command retains ownership even when current settings disable new work.
            decision("EXISTING", if (binding.job != null) "BOUND_CONVERSATION" else "SUBMISSION_UNCONFIRMED", jobId = binding.job?.id, dispatched = binding.job?.let { true })
            return GatewayChatHandoff(binding.job != null)
        }
        if (request.providerGitHubTransportCheckpoint != null) {
            check(!request.providerWaitClaimId.isNullOrBlank()) { "GITHUB_TRANSPORT_CLAIM_REQUIRED: Restore the saved read's claimed owner before continuing." }
            // Runtime capabilities may change during a saved read wait. The
            // claimed continuation must restore its journal, deadline and spent
            // allowance; it cannot become a newly admitted engineering task.
            decision("EXISTING", "BOUND_GITHUB_TRANSPORT")
            return null
        }
        // An accepted gallery never starts a new engineering job. Keep existing bindings above.
        if (tools?.galleryOnly == true && repair == null && request.stage == null) {
            if (context != null && policy == GatewayExecutionPolicy.GATEWAY_REQUIRED) return unavailable("GATEWAY_REQUIRED")
            decision("APPLICATION", "FREE_PHOTO_SEARCH")
            return null
        }
        if (tools?.combined != null ||
            request.stage != null ||
            request.platform.disableAllTools ||
            request.platform.disableRemoteTools ||
            !GitHubAutonomousEngineeringPolicy.supportsSavedJobs(request.platform)
        ) {
            return unavailable(if (request.platform.disableAllTools || request.platform.disableRemoteTools) "TOOLS_DISABLED" else "PROFILE_UNSUPPORTED")
        }
        if (!preferences.githubTools || tools?.allToolsDisabled == true) return unavailable("TOOLS_DISABLED")
        val user = request.userMessages.lastOrNull() ?: return unavailable("EMPTY_REQUEST")
        if (existing == null && repair == null && GatewayOwnedTurnPolicy.intent(user.content) == GatewayOwnedTurnPolicy.Intent.INTEGRATION_TEST) {
            return unavailable("INTEGRATION_HARNESS")
        }
        val newJob = GatewayOwnedTurnPolicy.configured(request.platform, context, features) && (repair != null || GatewayOwnedTurnPolicy.startsNewJob(user.content, policy))
        if (repair == null && user.attachments.isEmpty() && (context == null || newJob || existing != null)) {
            decision("CHECKING", "ORIGINAL_BINDING_CHECK", dispatched = null)
            try {
                engineering.submitBoundTurn(
                    request.chatId, request.platform.uid, request.platform.model, user.content, request.runId,
                    user.id, request.assistantMessage.id, request.runId, GatewayChatScope.from(user.content),
                    ultraTeam = tools?.intelligenceEffort == IntelligenceEffort.ULTRA,
                    admissionAllowed = { request.gatewayAdmissionAllowed?.invoke() != false }
                )?.let {
                    decision(if (it.job != null) "GATEWAY" else "EXISTING", if (it.job != null) "BOUND_JOB_ACCEPTED" else "SUBMISSION_UNCONFIRMED", jobId = it.job?.id, dispatched = true.takeIf { _ -> it.job != null })
                    return GatewayChatHandoff(it.job != null)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                return retained(failure)
            }
        }
        if (context == null) {
            decision("CLIENT", "SELECTED_PROFILE_POLICY")
            return null
        }
        if (!newJob) {
            if (policy != GatewayExecutionPolicy.SELECTED_PROFILE && preferences.engineeringGatewayProfileUid.isNullOrBlank()) return unavailable("GATEWAY_UNSELECTED")
            if (policy != GatewayExecutionPolicy.SELECTED_PROFILE && context.mainProfileUid != request.platform.uid) return unavailable("WORKSPACE_PROFILE_MISMATCH")
            if (policy == GatewayExecutionPolicy.GATEWAY_REQUIRED) return unavailable("REQUEST_SCOPE_UNRESOLVED")
            decision("CLIENT", if (policy == GatewayExecutionPolicy.SELECTED_PROFILE) "READ_OR_PLAN_CLIENT" else "NOT_REPOSITORY_TASK")
            return null
        }
        decision("CHECKING", "ROUTE_ADMISSION")
        if (!engineering.supportsDurableChat(request.platform.uid)) return unavailable("DURABLE_CHAT_UNSUPPORTED")
        check(user.attachments.isEmpty()) { "Saved gateway GitHub jobs accept text requests. Remove attachments before starting this server job." }
        val base = repair?.baseBranch ?: workspace.defaultBranch(context)
        val taskScope = if (repair != null) "implement" else GatewayChatScope.from(user.content)
        check(taskScope != "implement" || !GatewayChatScope.forbidsCommit(user.content)) {
            "Gateway implementation jobs include commits. This request explicitly forbids them; revise the task or use a read/planning request."
        }
        decision("CHECKING", "COMMAND_SUBMITTING", verified = true, dispatched = null)
        return try {
            val accepted = engineering.submitTurn(
                chatId = request.chatId,
                context = context,
                base = base,
                branch = repair?.branch ?: context.ref,
                objective = user.content,
                commandId = request.runId,
                userMessageId = user.id,
                assistantMessageId = request.assistantMessage.id,
                runId = request.runId,
                taskScope = taskScope,
                selectedModel = request.platform.model,
                draftRepair = repair,
                ultraTeam = tools?.intelligenceEffort == IntelligenceEffort.ULTRA,
                admissionAllowed = { request.gatewayAdmissionAllowed?.invoke() != false }
            )
            decision(if (accepted.job != null) "GATEWAY" else "EXISTING", if (accepted.job != null) "JOB_ACCEPTED" else "SUBMISSION_UNCONFIRMED", verified = true, jobId = accepted.job?.id, dispatched = true.takeIf { accepted.job != null })
            GatewayChatHandoff(accepted.job != null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // A saved command may have reached the host even when its reply was lost.
            // Its original identity is reconciled by the read-only observer, never a phone run.
            retained(failure)
        }
    }

    /** A local handoff must enforce the same ownership boundary as server admission. */
    private fun retainedCommand(request: AgentRunRequest, bindings: List<GatewayEngineeringBinding>): GatewayEngineeringBinding? {
        val matches = bindings.filter { it.request.requestId == request.runId || it.localRunId == request.runId }
        check(matches.size <= 1) { "GATEWAY_COMMAND_OWNERSHIP_AMBIGUOUS: Reconcile the saved command before submitting another turn." }
        val binding = matches.singleOrNull() ?: return null
        val retainedProfile = binding.request.profileId ?: binding.executionSelection?.profileUid
        check(retainedProfile == request.platform.uid && (binding.executionSelection == null || binding.executionSelection.profileUid == request.platform.uid)) {
            "GATEWAY_COMMAND_PROFILE_MISMATCH: Reconnect to the original saved execution profile."
        }
        val user = request.userMessages.lastOrNull()
        check(
            binding.chatId == request.chatId &&
                binding.localRunId == request.runId &&
                binding.localUserMessageId == user?.id &&
                binding.localAssistantMessageId == request.assistantMessage.id &&
                binding.request.objective == user?.content &&
                binding.request.model == request.platform.model
        ) { "GATEWAY_COMMAND_TURN_MISMATCH: Reconcile the original saved turn before continuing." }
        request.chatToolConfig?.github?.let { selected ->
            // A server-owned working branch may differ from its selected source branch.
            // Refreshing the selected SHA alone must not invalidate an existing command.
            val sourceBranch = binding.request.sourceBranch ?: binding.originalContext?.ref ?: binding.request.branch
            check(
                binding.request.repository.equals("${selected.owner}/${selected.repo}", ignoreCase = true) &&
                    sourceBranch == selected.ref &&
                    (binding.originalContext?.sameWorkspace(selected) != false)
            ) { "GATEWAY_COMMAND_WORKSPACE_MISMATCH: Restore the original repository, branch and connection before continuing." }
        }
        return binding
    }

    private suspend fun retainedHandoff(request: AgentRunRequest, failure: Exception, onRetained: suspend (GatewayEngineeringBinding) -> Unit): GatewayChatHandoff {
        val retained = retainedCommand(request, engineering.bindings(request.chatId))
        if (retained?.job != null) {
            onRetained(retained)
            return GatewayChatHandoff(true)
        }
        if (failure is GatewayEngineeringRequestRejected && !failure.commandOutcomeUnknown) throw failure
        if (retained == null) throw failure
        onRetained(retained)
        return GatewayChatHandoff(false)
    }

    suspend fun refresh(chatId: Int) {
        engineering.refreshChat(chatId, automatic = true)
    }

    suspend fun ownsRequest(runId: String): Boolean = engineering.bindings().any { it.localRunId == runId || it.request.requestId == runId }

    suspend fun hasUnconfirmedAdmission(chatId: Int, profileUid: String): Boolean = engineering.hasUnconfirmedAdmission(chatId, profileUid)

    suspend fun ownsConversation(chatId: Int): Boolean = engineering.ownsConversation(chatId)

    suspend fun conversationWriteBlocker(chatId: Int): String? = engineering.conversationWriteBlocker(chatId)

    suspend fun pendingClientHandoff(chatId: Int, profileUid: String, endpoint: String, model: String) = conversations.pendingClientHandoff(chatId, profileUid, endpoint, model)

    suspend fun ordinaryCancellationConfig(run: AgentRun): ProviderRequestConfig? = conversations.ordinaryCancellationConfig(run)

    /** Only explicit Stop reaches this path; activity/service teardown never invokes it. */
    suspend fun cancel(runIds: Set<String>): List<AgentRunNotice> = engineering.bindings().filter { it.localRunId in runIds }.map { retained ->
        val message = try {
            val current = engineering.observe(retained.request.requestId)
            val job = current.job
            if (job == null) {
                "Stop is not confirmed. Reconnect to the gateway to check the saved command."
            } else if (job.terminal) {
                "The gateway job has already finished. Its saved result is available in Gateway."
            } else {
                engineering.control(retained.request.requestId, job, "cancel")
                "Stop was requested on the gateway. Check Jobs for its final state."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            "Stop is not confirmed. The gateway job may still be running; reconnect to check it."
        }
        AgentRunNotice(retained.chatId, requireNotNull(retained.localRunId), message, persistent = true)
    } + conversations.unconfirmedOrdinaryStops(runIds).map { (runId, chatId) ->
        AgentRunNotice(
            chatId,
            runId,
            "Stop is not confirmed because the submission reply was lost. Open Jobs to check and stop the saved gateway job when it becomes available.",
            persistent = true
        )
    }
}

data class GatewayChatHandoff(val accepted: Boolean) {
    val message: String get() = if (accepted) {
        "This job is saved on the gateway and can continue when the app closes. Open Jobs or Gateway to reconnect."
    } else {
        "The submission reply was not received. Its command is saved; reconnect to check whether the gateway accepted it."
    }
}

/** Reads the actual repository default; the selected working branch is never substituted. */
@Singleton
class GatewayWorkspacePreflight @Inject constructor(
    private val connections: ToolConnectionRepository,
    private val authentication: GitHubPublicAuthCoordinator,
    private val factory: GitHubEngineeringApiFactory
) {
    internal suspend fun verifyRepair(context: GitHubConversationContext, repair: GitHubDraftRepair) {
        repair.requireSource(context)
        val connection = requireNotNull(connections.getConnection(context.connectionUid)) { "Restore the original GitHub connection before repairing this draft." }
        check(connection.type == "GITHUB" && connection.secretRef != null)
        val api = factory.createForEndpoint(connection.endpointUrl) { authentication.accessToken(connection) }
        val root = GitHubEngineeringApi.root(context.owner, context.repo)
        fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull.orEmpty()
        val pull = Json.parseToJsonElement(api.request("$root/pulls/${repair.pullNumber}")).jsonObject
        val head = requireNotNull(pull["head"] as? JsonObject) { "The draft source could not be verified." }
        val base = requireNotNull(pull["base"] as? JsonObject) { "The draft base could not be verified." }
        check(
            pull.text("number").toLongOrNull() == repair.pullNumber &&
                pull.text("state") == "open" &&
                pull.text("draft") == "true" &&
                head.text("ref") == repair.sourceBranch &&
                head.text("sha").equals(repair.headSha, true) &&
                base.text("ref") == repair.baseBranch &&
                head["repo"]?.jsonObject?.text("full_name").equals(repair.repository, true) &&
                base["repo"]?.jsonObject?.text("full_name").equals(repair.repository, true)
        ) {
            "The original draft, source revision, or base changed. Refresh its Status tile before starting another repair."
        }
        if (repair.runId != null) {
            val run = Json.parseToJsonElement(api.request("$root/actions/runs/${repair.runId}")).jsonObject
            check(
                run.text("id").toLongOrNull() == repair.runId &&
                    run.text("run_attempt").toIntOrNull() == repair.attempt &&
                    run.text("head_sha").equals(repair.headSha, true) &&
                    run.text("head_branch") == repair.sourceBranch &&
                    run.text("status") == "completed" &&
                    run.text("conclusion") in setOf("failure", "timed_out", "action_required", "startup_failure")
            ) {
                "The failed workflow attempt changed. Refresh the Status tile before starting another repair."
            }
        } else {
            val client = GitHubWorkspaceClient(authentication.accessToken(connection), freshnessSeconds = 0, conditionalReads = false, apiOrigins = GitHubApiOrigins.fromEndpoint(connection.endpointUrl))
            val status = client.execute(
                "get_commit_status_summary",
                buildJsonObject {
                    put("owner", context.owner)
                    put("repo", context.repo)
                    put("ref", repair.headSha)
                }
            ).jsonObject
            check(status.text("state") == "FAILED") { "The saved revision no longer has the failed status. Refresh the Status tile." }
        }
    }

    suspend fun defaultBranch(context: GitHubConversationContext): String {
        val connection = requireNotNull(connections.getConnection(context.connectionUid)) { "The saved GitHub connection is unavailable." }
        check(connection.type == "GITHUB") { "The saved connection is not a GitHub connection." }
        val token = if (connection.secretRef != null) authentication.accessToken(connection) else ""
        val metadata = GitHubWorkspaceClient(
            token,
            conditionalReads = false,
            connectionUid = context.connectionUid,
            apiOrigins = GitHubApiOrigins.fromEndpoint(connection.endpointUrl)
        ).execute(
            "get_repository",
            buildJsonObject {
                put("owner", context.owner)
                put("repo", context.repo)
            }
        ).jsonObject
        return requireNotNull(metadata["default_branch"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)) {
            "The repository's default branch could not be verified. Refresh the GitHub workspace before starting this job."
        }
    }
}

/** Ambiguous discussion remains read-only; planning and quoted examples do not grant writes. */
internal object GatewayChatScope {
    private val noCommits = Regex("\\b(?:(?:do not|don't|never)\\s+(?:commit|push)|without\\s+(?:commits|pushes|committing|pushing))\\b", RegexOption.IGNORE_CASE)

    fun forbidsCommit(request: String): Boolean = noCommits.containsMatchIn(request)

    fun from(request: String): String = GatewayOwnedTurnPolicy.scope(request)
}
