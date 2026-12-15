package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringFilePatch
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringApi
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringAuthorization
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringController
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.FreeProviderPreflight
import dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue
import dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** WorkManager owns recovery. Durable task and conversation receipts supply all authority. */
@Singleton
class GitHubNativeApprovalRecovery @Inject constructor(
    private val engineering: GitHubEngineeringController,
    private val store: GitHubRepositoryStateStore,
    private val database: ChatDatabaseV2,
    private val settings: SettingRepository,
    private val queue: DurablePromptQueue,
    private val decisions: GitHubChatDecisions,
    private val connections: ToolConnectionRepository,
    private val auth: GitHubPublicAuthCoordinator,
    private val trust: dev.chungjungsoo.gptmobile.data.permissions.ToolTrustStore
) {
    internal suspend fun scheduleOutstanding(chatId: Int? = null) {
        engineering.recoveryTasks().forEach { task ->
            val original = GitHubApprovalBinding.originalChat(store, task.taskId)
            if (original != null && (chatId == null || original == chatId)) engineering.scheduleApprovalRecovery(task.taskId)
        }
    }

    internal suspend fun resume(taskId: String, allowApproval: Boolean = true): Boolean = try {
        reconcile(taskId, allowApproval)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("GitHub", "NATIVE_APPROVAL_RECOVERY_DEFERRED · reason=${failure.javaClass.simpleName}", "W")
        false
    }

    private suspend fun reconcile(taskId: String, allowApproval: Boolean): Boolean {
        val task = engineering.task(taskId) ?: return true
        val frozen = engineering.run(taskId) ?: return true
        val chatId = GitHubApprovalBinding.originalChat(store, taskId) ?: return true
        val originalScope = GitHubApprovalBinding.boundWorkspace(store, taskId, chatId, frozen.connectionUid, task.repositoryOwner, task.repositoryName, task.workingBranch, task.baseSha, frozen.patchDigest) ?: return true
        val configuredScope = settings.getFeatureSettings().conversationGitHub[chatId]
        val scope = configuredScope ?: originalScope
        if (!scope.sameWorkspace(originalScope)) return true
        if (scope.connectionUid != frozen.connectionUid || !scope.owner.equals(task.repositoryOwner, true) || !scope.repo.equals(task.repositoryName, true)) return true
        val source = GitHubApprovalBinding.source(store, taskId, scope, task.workingBranch)?.takeIf { it.chatId == chatId } ?: return true
        val expiresAt = frozen.approvalExpiresAtEpochMs
        if (task.state in setOf("AWAITING_APPROVAL", "COMMITTING") &&
            expiresAt != null &&
            expiresAt <= System.currentTimeMillis() &&
            GitHubApprovalBinding.events(store, taskId).none { (it["event"] as? JsonPrimitive)?.contentOrNull == "approval_card_expired" }
        ) {
            GitHubApprovalBinding.recordEvent(
                store,
                taskId,
                "approval_card_expired",
                buildJsonObject {
                    put("branch", task.workingBranch)
                    put("approval_expires_at_epoch_ms", expiresAt)
                }
            )
        }
        val room = database.agentPersistenceDao().getChatRoom(chatId) ?: return true
        if (room.isArchived || room.activePlatform != listOf(scope.mainProfileUid)) return true
        val original = database.agentPersistenceDao().rawRecoveryMessage(source.messageId)?.takeIf { it.chatId == chatId && it.platformType == null } ?: return true
        val profile = settings.fetchPlatformV2s().singleOrNull { it.uid == scope.mainProfileUid && it.enabled } ?: return true
        if (source.model != profile.model || source.profileContract != GitHubApprovalBinding.profileContract(profile.compatibleType.name, profile.apiUrl, profile.providerConnectionUid, profile.reasoning)) return true
        if (settings.providerActivationRequired(profile) || FreeProviderPreflight.check(profile) != null) return true

        suspend fun workspaceStillCurrent(): Boolean {
            val features = settings.getFeatureSettings()
            val current = features.conversationGitHub[chatId]
            if (current != null) return current.sameWorkspace(scope)
            val selected = settings.fetchPlatformV2s().singleOrNull { it.uid == scope.mainProfileUid } ?: return false
            return configuredScope == null &&
                selected.enabled &&
                !selected.disableAllTools &&
                !selected.disableRemoteTools &&
                selected.model == source.model &&
                GitHubApprovalBinding.profileContract(selected.compatibleType.name, selected.apiUrl, selected.providerConnectionUid, selected.reasoning) == source.profileContract &&
                features.remoteMcpConnections &&
                features.isToolPluginEnabledForProfile(selected.uid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB) &&
                features.isToolPluginEnabledForProfile(selected.uid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(scope.connectionUid)) &&
                GitHubApprovalBinding.boundWorkspace(store, taskId, chatId, frozen.connectionUid, task.repositoryOwner, task.repositoryName, task.workingBranch, task.baseSha, frozen.patchDigest) == originalScope
        }

        suspend fun continuationPayload(bound: GitHubConversationContext) = PendingPromptPayload(
            profileUids = listOf(profile.uid),
            models = mapOf(profile.uid to profile.model),
            // Ordinary-chat recovery keeps ordinary profile policy. Injecting a
            // GitHub context here would also activate workspace tool/budget overrides.
            tools = ChatMcpToolConfig(allowAllByDefault = false, enabledToolIds = setOf(scope.connectionUid), github = bound.takeIf { configuredScope != null }),
            recovery = GitHubNativeContinuation.recovery(taskId, source, profile.uid, database.agentPersistenceDao().getMessages(chatId))
        )

        suspend fun queuePublication(): Boolean {
            val publication = engineering.verifiedPublication(taskId) ?: return false
            val continuation = GitHubApprovalBinding.continuation(store, taskId, scope, task.workingBranch, publication) ?: return true
            val commit = continuation.sha
            val bound = if (scope.ref == continuation.branch) scope.copy(commitSha = commit, stagedFileCount = 0, recentCommits = emptyList(), observedAtMillis = null) else scope
            if (!workspaceStillCurrent()) return false
            val retainedFixture = GitHubApprovalBinding.fixtureKept(store, taskId)
            val text = "GitHub workspace: ${scope.owner}/${scope.repo}\nBranch: ${bound.ref}\n\n" + GitHubNativeContinuation.publication(commit, retainedFixture)
            queue.enqueue(
                chatId,
                text,
                continuationPayload(bound),
                "github-approved-commit:$commit"
            )
            GitHubApprovalBinding.continuationQueued(store, taskId, commit)
            return true
        }

        if (queuePublication()) return true
        val nativeState = engineering.approvalStatus(taskId, scope.connectionUid, GitHubEngineeringApi.root(scope.owner, scope.repo))
        val nativeCancellationConfirmed = task.state == "CANCELLED" &&
            nativeState?.let {
                it["cancelled_before_publication"] == JsonPrimitive(true) && it["publication_may_have_started"] == JsonPrimitive(false)
            } == true
        val rejectionWasClicked = GitHubApprovalBinding.events(store, taskId).any { event ->
            event["event"] == JsonPrimitive("approval_card_clicked") &&
                (event["details"] as? JsonObject)?.get("choice") == JsonPrimitive("REJECT")
        }
        if (nativeCancellationConfirmed && rejectionWasClicked && !GitHubApprovalBinding.cancellationConfirmed(store, taskId)) {
            GitHubApprovalBinding.markDecision(store, taskId, scope, task.workingBranch, automatic = false, cancellationConfirmed = true)
        }
        val cancelledBeforePublication = nativeCancellationConfirmed && GitHubApprovalBinding.cancellationConfirmed(store, taskId)
        if (cancelledBeforePublication) {
            val changes = GitHubEngineeringAuthorization.files(frozen.patchJson)
            val isIntegrationFixture = GitHubTestChecklist.integration(original.content) &&
                eligibleAutomaticEngineeringPatch(task.workingBranch, frozen.policyBranch, changes)
            if (isIntegrationFixture && !GitHubApprovalBinding.cancellationContinuationQueued(store, taskId)) {
                if (!workspaceStillCurrent()) return false
                val retainFixture = GitHubApprovalBinding.fixtureKept(store, taskId)
                val text = "GitHub workspace: ${scope.owner}/${scope.repo}\nBranch: ${scope.ref}\n\n" + GitHubNativeContinuation.cancellation(taskId, retainFixture)
                queue.enqueue(
                    chatId,
                    text,
                    continuationPayload(scope),
                    "github-cancelled-approval-cleanup:$taskId"
                )
                GitHubApprovalBinding.markCancellationContinuationQueued(store, taskId)
            }
            return true
        }
        // A possibly dispatched publication remains a reconciliation obligation,
        // even when the accepted test mode forbids granting a new approval.
        if (task.state == "COMMITTING" && nativeState?.get("publication_may_have_started") != JsonPrimitive(false)) {
            engineering.recover()
            return queuePublication()
        }
        if (!allowApproval || task.state !in setOf("AWAITING_APPROVAL", "COMMITTING")) return true
        val request = GitHubTaskContinuity.request(original.content)
        val acceptedTask = GitHubApprovalBinding.effectiveIntegrationTask(store, taskId, original.content)
        val fixtureGrant = GitHubApprovalBinding.fixturePatchConsent(store, taskId) ?: return true
        if (GitHubTaskContinuity.control(request) || task.requiresHardwareVerification || frozen.approvalRevoked) return true
        if (!eligibleAutomaticEngineeringPatch(task.workingBranch, frozen.policyBranch, GitHubEngineeringAuthorization.files(frozen.patchJson))) return true

        val permissionConnection = connections.getConnection(scope.connectionUid) ?: return false
        val permissionAuthority = trust.captureApproval(permissionConnection, "github") ?: return false
        suspend fun authority(): Boolean {
            val features = settings.getFeatureSettings()
            val current = settings.fetchPlatformV2s().singleOrNull { it.uid == profile.uid } ?: return false
            val selected = features.conversationGitHub[chatId] ?: return false
            val available = selected.toolsAutomaticallyAllowed &&
                selected.sameWorkspace(scope) &&
                GitHubChatPolicy.settings(features, profile.uid, scope)?.githubTools == true &&
                current.enabled &&
                !current.disableAllTools &&
                !current.disableRemoteTools &&
                current.model == source.model &&
                GitHubApprovalBinding.profileContract(current.compatibleType.name, current.apiUrl, current.providerConnectionUid, current.reasoning) == source.profileContract
            if (!available) return false
            // The exact displayed plan is an independent consent lane. It never changes the
            // workspace's general decision mode. Missing/legacy cards stay manual, and a
            // revoked/mismatched grant cannot fall through to a broader automatic policy.
            if (GitHubIntegrationTestMode.selected(acceptedTask) == GitHubIntegrationTestMode.READ_ONLY ||
                !features.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.GITHUB) ||
                !features.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.connection(scope.connectionUid))
            ) {
                return false
            }
            val connection = connections.getConnection(scope.connectionUid) ?: return false
            if (connection.type != "GITHUB" || !trust.isApprovalCurrent(permissionAuthority, connection) || trust.explicitlyRevoked(connection, "github")) return false
            if (dev.chungjungsoo.gptmobile.data.permissions.GitHubModeToolPolicy.admission(selected, connection, "github", buildJsonObject { put("action", "commit_files") }) != dev.chungjungsoo.gptmobile.data.permissions.GitHubModeToolPolicy.Admission.AUTOMATIC) return false
            auth.accessToken(connection)
            val liveRun = engineering.run(taskId) ?: return false
            if (liveRun.approvalRevoked || liveRun.patchDigest != frozen.patchDigest || liveRun.patchJson != frozen.patchJson) return false
            return GitHubFixturePatchConsent.current(
                fixtureGrant,
                store,
                decisions,
                GitHubFixturePatchConsent.Authority(
                    selected,
                    chatId,
                    source.messageId,
                    features.conversationIdentities[chatId].orEmpty(),
                    auth.durableIdentity(scope.connectionUid),
                    GitHubAuthorizationIdentity.permission(connection.authType, connection.toolPolicy, connection.approvedReadTools, connection.endpointUrl),
                    GitHubRepositoryStateStore.digest(original.content)
                ),
                GitHubFixturePatchConsent.Patch(
                    taskId,
                    task.workingBranch,
                    task.baseSha,
                    frozen.patchDigest,
                    frozen.policyBranch,
                    frozen.commitMessage,
                    GitHubEngineeringAuthorization.files(frozen.patchJson)
                ),
                acceptedTask,
                features.githubDecisionMode(chatId, scope) == GitHubDecisionMode.AUTO_APPROVE && GitHubIntegrationTestMode.automaticFixturePolicyAllowed(acceptedTask)
            )
        }

        if (!authority()) return true
        val sourceRun = database.agentRunDao().getByChatId(chatId).lastOrNull { it.userMessageId == source.messageId && it.profileUid == scope.mainProfileUid } ?: return false
        if (sourceRun.status in setOf(AgentRunStatus.QUEUED, AgentRunStatus.RUNNING)) return false
        if (sourceRun.status !in setOf(AgentRunStatus.BLOCKED, AgentRunStatus.WAITING_FOR_APPROVAL) || !GitHubApprovalBinding.isApprovalPause(sourceRun.terminalError)) return true

        if (task.state == "AWAITING_APPROVAL") {
            engineering.approve(taskId, frozen.patchDigest, ::authority)
            GitHubApprovalBinding.markDecision(store, taskId, scope, task.workingBranch, automatic = true, approvalSource = (fixtureGrant?.get("approval_source") as? JsonPrimitive)?.contentOrNull)
        } else {
            val state = engineering.approvalStatus(taskId, scope.connectionUid, GitHubEngineeringApi.root(scope.owner, scope.repo))
            if (state?.get("publication_may_have_started") != JsonPrimitive(false)) {
                engineering.recover()
                return queuePublication()
            }
            if (!GitHubApprovalBinding.automaticallyApproved(store, taskId) || frozen.approvalRevoked || (frozen.approvalExpiresAtEpochMs ?: 0L) <= System.currentTimeMillis()) return true
        }
        if (!authority()) return true
        engineering.execute(taskId, ::authority)
        return queuePublication()
    }
}

internal fun automaticEngineeringApprovalAllowed(task: String, branch: String, defaultBranch: String, changes: List<EngineeringFilePatch>): Boolean =
    GitHubIntegrationTestMode.automaticFixturePolicyAllowed(task) && eligibleAutomaticEngineeringPatch(branch, defaultBranch, changes)

internal fun eligibleAutomaticEngineeringPatch(branch: String, defaultBranch: String, changes: List<EngineeringFilePatch>): Boolean =
    branch.isNotBlank() &&
        branch.matches(Regex("codex-self-test/[a-f0-9]{20}")) &&
        defaultBranch.isNotBlank() &&
        branch != defaultBranch &&
        changes.isNotEmpty() &&
        changes.all { it.path.startsWith("docs/codex-self-test/${branch.substringAfterLast('/')}/") } &&
        changes.none {
            val path = it.path.lowercase(java.util.Locale.ROOT)
            it.delete || path.startsWith(".github/") || path in setOf(".gitmodules", "codeowners", "docs/codeowners")
        }
