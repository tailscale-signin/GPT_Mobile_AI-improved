package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionSetting
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubCopilotAgentMergePolicy
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionMode
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionPreference
import dev.chungjungsoo.gptmobile.data.github.GitHubDraftRepair
import dev.chungjungsoo.gptmobile.data.github.engineeringConfig
import dev.chungjungsoo.gptmobile.data.github.engineeringGateway
import dev.chungjungsoo.gptmobile.data.github.githubDecisionMode
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.permissions.ToolApproval
import dev.chungjungsoo.gptmobile.data.permissions.ToolApprovalManager
import dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

data class GitHubProgrammerState(
    val profiles: List<PlatformV2> = emptyList(),
    val profileUid: String? = null,
    val selectedProfileUid: String? = null,
    val profileOverrideUid: String? = null,
    val profileSettings: dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride = dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride.newProfile,
    val patchReviewerKey: String? = null,
    val patchReviewerName: String? = null,
    val reportingProfileKey: String? = null,
    val reportingProfileName: String? = null,
    val engineeringTeamKey: String? = null,
    val engineeringTeamDescription: String? = null,
    val recoveryAdvisors: Map<String, PlatformV2> = emptyMap(),
    val recoveryExecutionProfiles: Map<String, PlatformV2> = emptyMap(),
    val canLoadEarlier: Boolean = false,
    val context: GitHubConversationContext? = null,
    val chatId: Int? = null,
    val privacyModeLocked: Boolean? = null,
    val messages: List<MessageV2> = emptyList(),
    val runs: List<AgentRun> = emptyList(),
    val events: List<ToolEvent> = emptyList(),
    val eventCount: Int = 0,
    val eventCountsByRun: Map<String, Int> = emptyMap(),
    val pending: List<PendingPrompt> = emptyList(),
    val approvals: List<ToolApproval> = emptyList(),
    val submitting: Boolean = false,
    val prepareIndex: Boolean = false,
    val sourcePriorityPaths: List<String> = emptyList(),
    val decisionMode: GitHubDecisionMode = GitHubDecisionMode.ASK,
    val copilotPluginEnabled: Boolean = false,
    val copilotEnabled: Boolean = false,
    val draft: String = "",
    val draftLoaded: Boolean = false,
    val conversationResolved: Boolean = false,
    val conversationRestoreFailed: Boolean = false,
    val error: String? = null,
    val responseAnimation: Boolean = true
)

/** One main profile, one scoped conversation, and the same durable runner as Chat. */
@HiltViewModel
class GitHubProgrammerViewModel @Inject constructor(
    private val settings: SettingRepository,
    private val chats: ChatRepository,
    private val database: ChatDatabaseV2,
    private val queue: DurablePromptQueue,
    private val coordinator: AgentRunCoordinator,
    private val approvals: ToolApprovalManager,
    private val connections: ToolConnectionRepository,
    private val drafts: dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceDraftStore,
    private val engineeringClient: dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringClient,
    private val savedStateHandle: androidx.lifecycle.SavedStateHandle = androidx.lifecycle.SavedStateHandle(),
    private val bootstrapper: dev.chungjungsoo.gptmobile.data.github.GitHubSessionBootstrapper? = null,
    private val approvalRecovery: dev.chungjungsoo.gptmobile.data.github.GitHubNativeApprovalRecovery? = null,
    private val gatewayEngineeringDefaults: dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringDefaults? = null,
    private val phoneWarmup: dev.chungjungsoo.gptmobile.data.github.PhoneRepositoryWarmupService? = null
) : ViewModel() {
    internal suspend fun admissionSetting(profileUid: String, gatewayUid: String, previous: GatewayAdmissionSetting?): GatewayAdmissionSetting {
        val gateway = settings.engineeringGateway(profileUid)
        require(gateway.uid == gatewayUid)
        return engineeringClient.admissionSetting(gateway.engineeringConfig(), previous)
    }

    internal suspend fun batchModes(profileUid: String, gatewayUid: String): Set<String> {
        val gateway = settings.engineeringGateway(profileUid)
        require(gateway.uid == gatewayUid)
        val capability = engineeringClient.refreshCapabilities(gateway.engineeringConfig())
        return buildSet {
            add("standard")
            if (capability.executionBatch?.let { it.protocolVersion == 1 && "smart" in it.modes } == true) add("smart")
            if (capability.supportsFullBatch) add("full")
        }
    }

    private val mutable = MutableStateFlow(GitHubProgrammerState())
    val state = mutable.asStateFlow()
    private val destination = MutableStateFlow<GitHubWorkspaceState?>(null)
    private data class SessionSelection(val profileUid: String? = null, val chatId: Int? = null, val privacyModeLocked: Boolean = false, val configured: Boolean = false)
    private val selection = MutableStateFlow(SessionSelection())
    private val restoreRevision = MutableStateFlow(0L)
    private var sessionConfigured = false
    private var pinnedConnectionUid: String? = savedStateHandle["github_pinned_connection"]
    private var pinnedProfileUid: String? = savedStateHandle["github_pinned_profile"]
    private data class DestinationInput(
        val profiles: List<PlatformV2>,
        val features: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings,
        val workspace: GitHubWorkspaceState?,
        val session: SessionSelection
    )
    private val conversationCreation = kotlinx.coroutines.sync.Mutex()
    private var preparedChat: Pair<String, Int>? = null
    private data class WarmupSelection(val context: GitHubConversationContext?, val chatId: Int, val privacyLocked: Boolean?, val paths: List<String>)

    private fun warmupSelection(state: GitHubProgrammerState, session: SessionSelection) = WarmupSelection(
        state.context?.copy(stagedFileCount = null, recentCommits = emptyList(), observedAtMillis = null),
        state.chatId ?: 0,
        state.privacyModeLocked.takeIf { session.configured && state.conversationResolved && !state.conversationRestoreFailed },
        dev.chungjungsoo.gptmobile.data.github.RepositorySourcePriority.focused(
            state.sourcePriorityPaths + dev.chungjungsoo.gptmobile.data.github.RepositorySourcePriority.requestPaths(state.messages.lastOrNull { it.platformType == null }?.content.orEmpty())
        )
    )

    fun configureSession(profileUid: String?, chatId: Int? = null, newConversation: Boolean = false, privacyModeLocked: Boolean = false) {
        if (sessionConfigured) return
        sessionConfigured = true
        val restored = savedStateHandle.get<Boolean>("github_session_initialized") == true
        if (!restored) clearProfilePin()
        val session = if (restored) {
            SessionSelection(savedStateHandle["github_session_profile"], savedStateHandle["github_session_chat"], savedStateHandle["github_session_privacy_locked"] ?: false, configured = true)
        } else {
            SessionSelection(profileUid, if (newConversation) 0 else chatId, privacyModeLocked, configured = true)
        }
        saveSession(session)
    }

    private fun saveSession(session: SessionSelection) {
        val sessionChanged = selection.value != session
        savedStateHandle["github_session_initialized"] = true
        savedStateHandle["github_session_profile"] = session.profileUid
        savedStateHandle["github_session_chat"] = session.chatId
        savedStateHandle["github_session_privacy_locked"] = session.privacyModeLocked
        mutable.update {
            it.copy(
                conversationResolved = it.conversationResolved && !sessionChanged,
                conversationRestoreFailed = it.conversationRestoreFailed && !sessionChanged,
                privacyModeLocked = if (!session.configured) {
                    null
                } else if (it.privacyModeLocked == true || session.privacyModeLocked) {
                    true
                } else if (!sessionChanged) {
                    it.privacyModeLocked
                } else if (session.chatId == 0) {
                    false
                } else {
                    null
                }
            )
        }
        selection.value = session
    }

    /** Retry the same saved selection without allocating or choosing another conversation. */
    fun retryConversationRestore() {
        if (!mutable.value.conversationRestoreFailed) return
        mutable.update { it.copy(conversationResolved = false, conversationRestoreFailed = false, error = it.error.takeUnless(::isRestoreError)) }
        restoreRevision.update { it + 1 }
    }

    /** Create the scoped room before mounting the standard Chat screen. Never enqueue a prompt here. */
    fun ensureConversation() = viewModelScope.launch(Dispatchers.IO) {
        conversationCreation.withLock {
            val session = selection.value
            if (!session.configured) return@withLock
            val state = mutable.value
            val context = state.context ?: return@withLock
            if (!state.draftLoaded || !state.conversationResolved) return@withLock
            val workspace = destination.value ?: return@withLock
            if (session != selection.value || workspace.selection != context.repository || workspace.headSha != context.commitSha || (session.profileUid != null && session.profileUid != context.mainProfileUid)) return@withLock
            // A saved destination owns its exact room even while the observer is
            // still attaching. Missing history never authorizes a replacement.
            val existingId = session.chatId?.takeIf { it > 0 } ?: state.chatId ?: preparedChat?.takeIf { it.first == key(context) }?.second
            try {
                if (existingId != null) {
                    val existing = database.agentPersistenceDao().getChatRoom(existingId)
                    val bound = settings.getFeatureSettings().conversationGitHub[existingId]
                    if (selection.value != session || mutable.value.context?.sameWorkspace(context) != true) return@withLock
                    if (existing != null && !existing.isTemporary && (!session.privacyModeLocked || existing.privacyModeLocked) && bound?.sameWorkspace(context) == true) {
                        val normalized = dev.chungjungsoo.gptmobile.data.github.GitHubChatMembership.normalize(existing, context)
                        if (normalized != existing) chats.updateChatPlatforms(normalized, listOf(context.mainProfileUid))
                        observeConversation(existingId)
                        mutable.update { it.copy(error = it.error.takeUnless { message -> message == SAVED_CONVERSATION_UNAVAILABLE }) }
                        return@withLock
                    }
                    preparedChat = null
                    observeConversation(null)
                    mutable.update { it.copy(error = SAVED_CONVERSATION_UNAVAILABLE) }
                    return@withLock
                }
                val profile = mutable.value.profiles.singleOrNull { it.uid == context.mainProfileUid } ?: return@withLock
                val room = chats.createDraftChat(listOf(profile.uid), "STANDARD", context.repo, profile.uid, privacyModeLocked = session.privacyModeLocked)
                try {
                    chats.saveChatPlatformModels(room.id, mapOf(profile.uid to profile.model))
                    settings.mutateFeatureSettings { it.copy(conversationGitHub = it.conversationGitHub + (room.id to context)) }
                } catch (failure: Exception) {
                    chats.deleteChatsV2(listOf(room))
                    throw failure
                }
                migrateComposerDraft(room, context)
                preparedChat = key(context) to room.id
                if (mutable.value.context?.sameWorkspace(context) == true && selection.value == session) {
                    withContextMain { saveSession(session.copy(chatId = room.id)) }
                    observeConversation(room.id)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (existingId != null) {
                    restoreFailed(session, workspace)
                } else {
                    mutable.update { it.copy(error = failure.message ?: "Could not create GitHub chat. Reopen the workspace to retry.") }
                }
            }
        }
    }

    private var conversationJob: Job? = null
    private var observedChat: Int? = null
    private var historyTurns = 10
    private data class CommandDraft(val key: String, val text: String, val revision: Long)
    private val draftRevision = java.util.concurrent.atomic.AtomicLong()
    private val latestDrafts = java.util.concurrent.ConcurrentHashMap<String, CommandDraft>()
    private val draftJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val draftMutex = kotlinx.coroutines.sync.Mutex()
    private fun key(context: GitHubConversationContext) = "programmer:${context.connectionUid}:${context.owner.lowercase()}/${context.repo.lowercase()}:${context.ref}:${context.mainProfileUid}"

    init {
        // Room restoration establishes privacy first. Scheduling stays off the
        // composer path, and live changes revoke the previous durable selection.
        viewModelScope.launch(Dispatchers.IO) {
            var previous: GitHubConversationContext? = null
            combine(state, selection, settings.observeFeatureSettings()) { state, session, features ->
                val selected = warmupSelection(state, session)
                val configured = selected.context?.let { context ->
                    dev.chungjungsoo.gptmobile.data.github.PhoneRepositoryWarmupAdmission.configured(context, state.profiles.singleOrNull { it.uid == context.mainProfileUid }, features)
                } == true
                selected to configured
            }.distinctUntilChanged().collect { (selected, configured) ->
                try {
                    phoneWarmup?.selected(previous, selected.context, selected.chatId, selected.privacyLocked.takeIf { configured }) {
                        selected == warmupSelection(state.value, selection.value)
                    }
                    if (configured && selected.privacyLocked == false && selected == warmupSelection(state.value, selection.value)) {
                        selected.context?.let { phoneWarmup?.prioritize(it, selected.paths) }
                    }
                    previous = selected.context
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Optional preparation must not prevent selecting or using a repository.
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            combine(settings.observePlatformV2s(), settings.observeFeatureSettings(), destination, selection, restoreRevision) { profiles, features, workspace, session, _ -> DestinationInput(profiles, features, workspace, session) }.collect { (profiles, features, workspace, session) ->
                if (session != selection.value || workspace != destination.value) return@collect
                val connection = workspace?.connection
                val selected = workspace?.selection
                val storedUid = connection?.connectionUid?.let(features.githubMainProfiles::get)
                val enabled = profiles.filter { it.enabled }
                // A missing or disabled selection is a setup error, never permission to
                // switch inference to a favorite, default, or another provider.
                val connectionUid = connection?.connectionUid
                val configuredUid = session.profileUid ?: storedUid ?: workspace?.cachedProfileUid ?: features.githubDefaultProfileUid
                val requestedUid = session.profileUid ?: if (connectionUid != null && pinnedConnectionUid == connectionUid && pinnedProfileUid != null) pinnedProfileUid else configuredUid
                if (connectionUid != null && requestedUid != null && (pinnedConnectionUid != connectionUid || pinnedProfileUid == null)) {
                    pinnedConnectionUid = connectionUid
                    pinnedProfileUid = requestedUid
                    withContextMain {
                        if (session == selection.value && workspace == destination.value) {
                            savedStateHandle["github_pinned_connection"] = connectionUid
                            savedStateHandle["github_pinned_profile"] = requestedUid
                        }
                    }
                }
                val uid = requestedUid?.takeIf { candidate -> enabled.any { it.uid == candidate } }
                val prepare = connection?.connectionUid?.let { it in features.githubPrepareIndex } == true
                val context = if (connection != null && selected != null && workspace.headSha.isNotBlank() && uid != null) {
                    GitHubConversationContext(
                        connection.connectionUid, selected.owner, selected.repo, selected.ref, workspace.headSha, uid, prepare, autoApproveTools = true,
                        stagedFileCount = (workspace.staged.map { it.path } + workspace.editorDrafts.keys).distinct().size + if (workspace.patchStage != null) 1 else 0,
                        recentCommits = workspace.commits.take(3).map { row ->
                            val sha = (row["sha"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                            val message = ((row["commit"] as? kotlinx.serialization.json.JsonObject)?.get("message") as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                            "${sha.take(12)} ${message.lineSequence().firstOrNull().orEmpty().take(180)}"
                        },
                        observedAtMillis = workspace.observedAt
                    )
                } else {
                    null
                }
                val previousState = mutable.value
                val previousKey = previousState.context?.let(::key)
                val nextKey = context?.let(::key)
                // A settings refresh must not dispose an already accepted composer.
                // A new selection, binding or privacy requirement still waits for Room.
                val retainResolvedConversation = context != null &&
                    previousState.conversationResolved &&
                    !previousState.conversationRestoreFailed &&
                    previousState.chatId?.let { it > 0 && it == session.chatId } == true &&
                    previousState.context?.sameWorkspace(context) == true &&
                    features.conversationGitHub[previousState.chatId]?.sameWorkspace(context) == true &&
                    previousState.privacyModeLocked != null &&
                    (!session.privacyModeLocked || previousState.privacyModeLocked == true)
                if (previousKey != nextKey) observeConversation(null)
                val primary = enabled.singleOrNull { it.uid == uid }
                fun recoveryProfiles(execution: Boolean): Map<String, PlatformV2> = if (context != null &&
                    primary != null &&
                    !session.privacyModeLocked &&
                    features.conversationGitHub[session.chatId]?.sameWorkspace(context) == true &&
                    features.isToolPluginEnabledForProfile(primary.uid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.MODEL_DELEGATION)
                ) {
                    val policy = dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver.resolve(features, primary.uid, features.conversationDelegation[session.chatId])
                    dev.chungjungsoo.gptmobile.data.github.GitHubRecoveryConsult.candidates(features.githubProfileOverrides[primary.uid] ?: dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride.newProfile, context, primary, enabled, policy, execution, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
                } else {
                    emptyMap()
                }
                val patchReviewer = context?.takeIf { !session.privacyModeLocked }?.let {
                    val policy = dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringTeam.policy(features, it, session.chatId ?: mutable.value.chatId)
                    dev.chungjungsoo.gptmobile.data.github.GitHubPrimaryPatchReview.configured(it, features, enabled, policy, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
                }
                val team = context?.takeIf { !session.privacyModeLocked }?.let {
                    val policy = dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringTeam.policy(features, it, session.chatId ?: mutable.value.chatId)
                    dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringTeam.configured(it, enabled, features, policy, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
                }
                val reporter = team?.takeIf {
                    it.worker.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.OPENROUTER &&
                        it.worker.model == "openai/gpt-5.6-luna" &&
                        !it.worker.batchMode &&
                        context != null &&
                        dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringTeam.policy(features, context, session.chatId ?: mutable.value.chatId).remoteWorkersAllowed()
                }
                val teamDescription = team?.let {
                    val helper = "Helper: ${it.worker.name} (${it.worker.model})."
                    val review = it.reviewer?.let { reviewer -> " Reviewer: ${reviewer.name} (${reviewer.model})." }.orEmpty()
                    "$helper$review"
                }
                val sourcePriorityPaths = if (context != null && workspace != null) {
                    dev.chungjungsoo.gptmobile.data.github.RepositorySourcePriority.focused(
                        workspace.staged.map { file -> file.path } + workspace.editorDrafts.keys +
                            dev.chungjungsoo.gptmobile.data.github.RepositorySourcePriority.pullRequestPaths(context, workspace.pullPackage)
                    )
                } else {
                    emptyList()
                }
                mutable.update { it.copy(responseAnimation = features.responseAnimation, patchReviewerKey = patchReviewer?.consent, patchReviewerName = patchReviewer?.profile?.let { profile -> "${profile.name} (${profile.model})" }, recoveryAdvisors = recoveryProfiles(false), recoveryExecutionProfiles = recoveryProfiles(true), reportingProfileKey = reporter?.consent, reportingProfileName = reporter?.worker?.name, engineeringTeamKey = team?.consent, engineeringTeamDescription = teamDescription, profiles = enabled, profileUid = uid, selectedProfileUid = requestedUid, profileOverrideUid = session.profileUid ?: storedUid, profileSettings = features.githubProfileOverrides[uid] ?: dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride.newProfile, context = context, prepareIndex = prepare, sourcePriorityPaths = sourcePriorityPaths, draftLoaded = it.draftLoaded && previousKey == nextKey, conversationResolved = retainResolvedConversation, conversationRestoreFailed = false, error = it.error.takeUnless(::isRestoreError)) }
                if (previousKey != nextKey || !mutable.value.draftLoaded) {
                    try {
                        val restored = nextKey?.let { latestDrafts[it]?.text ?: drafts.read(it) }.orEmpty()
                        if (session != selection.value || workspace != destination.value) return@collect
                        mutable.update { it.copy(draft = restored, draftLoaded = context != null) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        restoreFailed(session, workspace, DRAFT_RESTORE_FAILED)
                        return@collect
                    }
                }
                try {
                    val candidates = when {
                        context == null || session.chatId == 0 -> emptySet()
                        session.chatId != null -> setOfNotNull(session.chatId).filterTo(mutableSetOf()) { features.conversationGitHub[it]?.sameWorkspace(context) == true }
                        else -> features.conversationGitHub.filterValues { it.sameWorkspace(context) }.keys
                    }
                    val preferredChat = workspace?.recentChatId?.takeIf { it in candidates }
                    val room = (listOfNotNull(preferredChat) + candidates.sortedDescending()).distinct().firstNotNullOfOrNull { id ->
                        database.agentPersistenceDao().getChatRoom(id)?.takeIf { (session.chatId == it.id || !it.isArchived) && !it.isTemporary && (!session.privacyModeLocked || it.privacyModeLocked) }
                    }
                    if (session != selection.value || workspace != destination.value) return@collect
                    if (session.configured && room != null && (session.chatId == null || room.privacyModeLocked && !session.privacyModeLocked)) {
                        withContextMain {
                            if (session == selection.value && workspace == destination.value) {
                                // Generic workspace entry resolves once, then owns this exact
                                // room even if another conversation becomes more recent.
                                saveSession(session.copy(chatId = room.id, privacyModeLocked = session.privacyModeLocked || room.privacyModeLocked))
                            }
                        }
                        return@collect
                    }
                    if (room != null && context != null) migrateComposerDraft(room, context)
                    val unavailableSavedRoom = session.chatId?.let { it > 0 } == true && room == null
                    if (context != null && !unavailableSavedRoom) {
                        bootstrapper?.rememberConversation(context, room?.id, mutable.value.draft.isNotBlank() || !room?.draftText.isNullOrBlank())
                    }
                    withContextMain {
                        // Draft migration and workspace persistence can outlive the route that started them.
                        if (session != selection.value || workspace != destination.value) return@withContextMain
                        // The workspace can discover history before navigation supplies its
                        // route. That observation cannot establish the saved room's privacy.
                        val resolved = session.configured || room == null
                        if (!resolved) mutable.update { it.copy(conversationResolved = false) }
                        observeConversation(room?.id)
                        mutable.update {
                            if (session != selection.value || workspace != destination.value) return@update it
                            it.copy(
                                conversationResolved = resolved,
                                conversationRestoreFailed = false,
                                error = if (unavailableSavedRoom && context != null) SAVED_CONVERSATION_UNAVAILABLE else it.error.takeUnless { message -> isRestoreError(message) || room != null && message == SAVED_CONVERSATION_UNAVAILABLE },
                                privacyModeLocked = if (!session.configured) {
                                    it.privacyModeLocked
                                } else if (it.privacyModeLocked == true || session.privacyModeLocked) {
                                    true
                                } else if (context == null || session.chatId?.let { id -> id > 0 } == true && room == null) {
                                    if (session.chatId == 0) {
                                        false
                                    } else {
                                        null
                                    }
                                } else {
                                    room?.privacyModeLocked ?: session.privacyModeLocked
                                },
                                decisionMode = if (room != null && context != null) features.githubDecisionMode(room.id, context) else GitHubDecisionMode.ASK,
                                copilotPluginEnabled = GitHubCopilotAgentMergePolicy.pluginEnabled(features),
                                copilotEnabled = GitHubCopilotAgentMergePolicy.enabled(features, room?.id, context)
                            )
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    restoreFailed(session, workspace)
                }
            }
        }
    }

    private suspend fun restoreFailed(session: SessionSelection, workspace: GitHubWorkspaceState?, message: String = CONVERSATION_RESTORE_FAILED) {
        withContextMain {
            if (session != selection.value || workspace != destination.value) return@withContextMain
            observeConversation(null)
            mutable.update {
                it.copy(conversationResolved = false, conversationRestoreFailed = true, error = message)
            }
        }
    }

    /** Transfer the old workspace command draft once, without replacing a newer normal-chat draft. */
    private suspend fun migrateComposerDraft(room: dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2, context: GitHubConversationContext) {
        val text = mutable.value.draft.takeIf(String::isNotBlank) ?: return
        if (!room.draftText.isNullOrBlank() && room.draftText != text) return
        try {
            if (room.draftText != text) chats.saveComposerDraft(room.id, text, room.draftAttachments, System.currentTimeMillis() / 1000)
            drafts.write(key(context), "")
            latestDrafts.remove(key(context))
            mutable.update { if (it.context?.sameWorkspace(context) == true) it.copy(draft = "") else it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutable.update { it.copy(error = "The previous workspace command draft could not be transferred. It is retained for recovery.") }
        }
    }

    fun updateDraft(context: GitHubConversationContext?, text: String) {
        if (context == null || !mutable.value.draftLoaded) return
        val key = key(context)
        val value = CommandDraft(key, text, draftRevision.incrementAndGet())
        latestDrafts[key] = value
        mutable.update { if (it.context?.let(::key) == key) it.copy(draft = text) else it }
        draftJobs.remove(key)?.cancel()
        draftJobs[key] = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(250)
            try {
                persistDraft(value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.update { it.copy(error = "The command draft could not be saved. Keep this workspace open and retry.") }
            }
        }
    }

    private suspend fun persistDraft(value: CommandDraft) = draftMutex.withLock {
        if (latestDrafts[value.key] == value) drafts.write(value.key, value.text)
    }

    suspend fun flushDraft(context: GitHubConversationContext?, text: String): Boolean {
        if (context == null) return true
        return try {
            val value = CommandDraft(key(context), text, draftRevision.incrementAndGet())
            latestDrafts[value.key] = value
            draftJobs.remove(value.key)?.cancel()
            persistDraft(value)
            true
        } catch (_: Exception) {
            mutable.update { it.copy(error = "The command draft could not be saved. Keep this workspace open and retry.") }
            false
        }
    }

    fun bind(workspace: GitHubWorkspaceState) {
        val current = destination.value
        if (current?.connection?.connectionUid != workspace.connection?.connectionUid || current?.selection != workspace.selection || current?.headSha != workspace.headSha || current?.commits != workspace.commits || current?.staged != workspace.staged || current?.editorDrafts != workspace.editorDrafts || current?.patchStage != workspace.patchStage) destination.value = workspace
    }

    private fun clearProfilePin() {
        pinnedConnectionUid = null
        pinnedProfileUid = null
        savedStateHandle.remove<String>("github_pinned_connection")
        savedStateHandle.remove<String>("github_pinned_profile")
    }

    fun selectProfile(uid: String?) {
        val connectionUid = destination.value?.connection?.connectionUid ?: return
        if (uid != null && mutable.value.profiles.none { it.uid == uid }) return
        clearProfilePin()
        val session = selection.value
        saveSession(session.copy(profileUid = uid, chatId = if (session.privacyModeLocked || session.chatId == 0) 0 else null))
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settings.mutateFeatureSettings { it.copy(githubMainProfiles = if (uid == null) it.githubMainProfiles - connectionUid else it.githubMainProfiles + (connectionUid to uid)) }
            } catch (_: Exception) {
                mutable.update { it.copy(error = "Could not save the GitHub main profile.") }
            }
        }
    }

    fun setProfileSettings(value: dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride) {
        val uid = mutable.value.profileUid ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settings.mutateFeatureSettings { it.copy(githubProfileOverrides = it.githubProfileOverrides + (uid to value)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.update { it.copy(error = "Could not save GitHub chat preferences.") }
            }
        }
    }

    fun setPrepareIndex(value: Boolean) {
        val uid = destination.value?.connection?.connectionUid ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settings.mutateFeatureSettings { it.copy(githubPrepareIndex = if (value) it.githubPrepareIndex + uid else it.githubPrepareIndex - uid) }
            } catch (_: Exception) {
                mutable.update { it.copy(error = "Could not save the repository indexing option.") }
            }
        }
    }

    /** Saves an explicit preference for this exact persisted chat/repository; never enrolls a PR. */
    fun setCopilotEnabled(enabled: Boolean) {
        val (chatId, context) = mutable.value.let { (it.chatId ?: return) to (it.context ?: return) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val identity = settings.ensureConversationIdentity(chatId)
                settings.mutateFeatureSettings { current ->
                    GitHubCopilotAgentMergePolicy.withPreference(current, chatId, context, identity, enabled)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.update { it.copy(error = "Could not save GitHub Copilot consent for this conversation.") }
            }
        }
    }

    fun setDecisionMode(mode: GitHubDecisionMode) {
        val (chatId, context) = mutable.value.let { (it.chatId ?: return) to (it.context ?: return) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val identity = settings.ensureConversationIdentity(chatId)
                settings.mutateFeatureSettings { current ->
                    if (current.conversationGitHub[chatId]?.sameWorkspace(context) != true || current.conversationIdentities[chatId] != identity) {
                        current
                    } else {
                        val preferences = if (mode == GitHubDecisionMode.ASK) {
                            current.githubDecisionPreferences - chatId
                        } else {
                            current.githubDecisionPreferences + (chatId to GitHubDecisionPreference(identity, GitHubChatDecisions.workspaceKey(context), mode))
                        }
                        current.copy(githubDecisionPreferences = preferences)
                    }
                }
                if (mode == GitHubDecisionMode.AUTO_APPROVE) approvalRecovery?.scheduleOutstanding(chatId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.update { it.copy(error = "Could not save the decision setting.") }
            }
        }
    }

    private fun observeConversation(chatId: Int?, reload: Boolean = false) {
        if (observedChat == chatId && !reload) return
        if (observedChat != chatId) historyTurns = 10
        observedChat = chatId
        conversationJob?.cancel()
        if (!reload) mutable.update { it.copy(chatId = chatId, messages = emptyList(), runs = emptyList(), events = emptyList(), eventCount = 0, eventCountsByRun = emptyMap(), pending = emptyList(), approvals = emptyList()) }
        if (chatId == null) return
        conversationJob = viewModelScope.launch(Dispatchers.IO) {
            combine(chats.observeMessageWindow(chatId, historyTurns), chats.observeAgentRuns(chatId), chats.observeToolEvents(chatId), queue.observe(chatId), approvals.pending) { messages, runs, events, pending, prompts ->
                val ids = runs.mapTo(HashSet()) { it.runId }
                GitHubProgrammerState(messages = messages, canLoadEarlier = messages.count { it.platformType == null } >= historyTurns, runs = runs, events = events.takeLast(100), eventCount = events.size, eventCountsByRun = events.groupingBy { it.runId }.eachCount(), pending = pending, approvals = prompts.filter { it.runId in ids })
            }.collect { value ->
                if (observedChat == chatId) mutable.update { it.copy(messages = value.messages, canLoadEarlier = value.canLoadEarlier, runs = value.runs, events = value.events, eventCount = value.eventCount, eventCountsByRun = value.eventCountsByRun, pending = value.pending, approvals = value.approvals) }
            }
        }
    }

    fun loadEarlierMessages() {
        historyTurns += 10
        observeConversation(observedChat, reload = true)
    }

    fun send(text: String, accepted: () -> Unit) {
        sendCommand(text, null, { accepted() })
    }

    internal fun repairDraft(repair: GitHubDraftRepair, accepted: (Int) -> Unit) {
        val context = mutable.value.context ?: return
        if (!"${context.owner}/${context.repo}".equals(repair.repository, true)) return
        sendCommand(repair.command(), repair.key, accepted, repair = repair)
    }

    private fun sendCommand(text: String, deduplicationKey: String?, accepted: (Int) -> Unit, publication: dev.chungjungsoo.gptmobile.data.github.GitHubApprovalBinding.Continuation? = null, repair: GitHubDraftRepair? = null) {
        val workspace = mutable.value.context ?: return
        val session = selection.value
        val context = repair?.bind(workspace) ?: workspace
        if (text.isBlank() || mutable.value.submitting) return
        mutable.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val profile = settings.fetchPlatformV2s().singleOrNull { it.uid == context.mainProfileUid && it.enabled } ?: error("Select an available main AI profile.")
                if (publication != null) {
                    require(mutable.value.chatId == publication.chatId) { "The approved task belongs to its original saved conversation. Open that conversation to continue." }
                    require(dev.chungjungsoo.gptmobile.data.github.GitHubApprovalBinding.matchesProfile(publication, profile.model, profile.compatibleType.name, profile.apiUrl, profile.providerConnectionUid, profile.reasoning)) {
                        "The approved task's saved AI model or profile settings changed or are unavailable. Restore its original profile and model, then explicitly resume the saved task. Its commit will not be repeated."
                    }
                }
                require(!settings.providerActivationRequired(profile)) { "Review this AI profile's provider privacy settings before sending." }
                dev.chungjungsoo.gptmobile.data.network.FreeProviderPreflight.check(profile)?.let { error(it.message) }
                val connection = connections.getConnection(context.connectionUid) ?: error("The GitHub connection was removed.")
                require(connection.type == "GITHUB" && connection.secretRef != null) { "Connect GitHub before starting an engineering task." }
                if (publication == null && (repair != null || dev.chungjungsoo.gptmobile.data.github.GatewayOwnedTurnPolicy.startsNewJob(text))) {
                    gatewayEngineeringDefaults?.discover(profile)
                }
                val features = dev.chungjungsoo.gptmobile.data.github.GitHubChatPolicy.features(settings.getFeatureSettings(), profile.uid, context)
                var room = if (repair != null) {
                    features.conversationGitHub.entries.firstNotNullOfOrNull { (id, saved) ->
                        if (!saved.sameWorkspace(context) || saved.commitSha != repair.headSha) {
                            null
                        } else {
                            database.agentPersistenceDao().getChatRoom(id)
                                ?.takeIf { !it.isArchived && it.activePlatform == listOf(profile.uid) && it.title == repair.title && (!session.privacyModeLocked || it.privacyModeLocked) }
                        }
                    }
                } else {
                    mutable.value.chatId?.let { database.agentPersistenceDao().getChatRoom(it) }?.takeIf { !it.isArchived && it.activePlatform == listOf(profile.uid) && (!session.privacyModeLocked || it.privacyModeLocked) && features.conversationGitHub[it.id]?.sameWorkspace(context) == true }
                }
                if (publication != null) require(room?.id == publication.chatId) { "The original approval conversation or repository binding is unavailable. Restore that saved conversation before continuing." }
                if (repair == null && session.chatId?.let { it > 0 } == true) {
                    require(room?.id == session.chatId) { SAVED_CONVERSATION_UNAVAILABLE }
                }
                if (room == null) {
                    room = chats.createDraftChat(listOf(profile.uid), "STANDARD", repair?.title ?: context.repo, profile.uid, privacyModeLocked = session.privacyModeLocked)
                    if (repair != null) chats.updateChatTitle(room, repair.title, isCustomized = true)
                }
                val chatId = room.id
                val gatewaySelection = if (room.conversationMode == dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode.GATEWAY) {
                    val selected = checkNotNull(features.conversationGateway[chatId]) { "Restore this Gateway chat's original profile selection before continuing the approved task." }
                    require(selected.profileUid == profile.uid && selected.model == profile.model && selected.validate(profile) == null) {
                        "Restore this Gateway chat's saved profile and model before continuing. Its approved commit will not be repeated."
                    }
                    selected
                } else {
                    null
                }
                chats.saveChatPlatformModels(chatId, mapOf(profile.uid to profile.model))
                settings.mutateFeatureSettings { it.copy(conversationGitHub = it.conversationGitHub + (chatId to context)) }
                val tools = ChatMcpToolConfig(allowAllByDefault = false, enabledToolIds = setOf(context.connectionUid), github = context, githubDraftRepair = repair)
                val prompt = "GitHub workspace: ${context.owner}/${context.repo}\nBranch: ${context.ref}\n\n" + text
                queue.enqueue(chatId, prompt, PendingPromptPayload(profileUids = listOf(profile.uid), models = mapOf(profile.uid to profile.model), tools = tools, gateway = gatewaySelection), deduplicationKey)
                if (repair == null && publication == null && mutable.value.context?.sameWorkspace(context) == true) {
                    // A preference failure must not turn an already queued command into a duplicate.
                    try {
                        bootstrapper?.rememberUsedWorkspace(context)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Retain the previous default if local storage failed.
                    }
                    observeConversation(chatId)
                }
                withContextMain { accepted(chatId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutable.update { it.copy(error = failure.message ?: "Could not save this command. Your draft is kept.") }
            } finally {
                mutable.update { it.copy(submitting = false) }
            }
        }
    }

    internal fun continueAfterCommit(sha: String, publishedBranch: String? = null, publication: dev.chungjungsoo.gptmobile.data.github.GitHubApprovalBinding.Continuation? = null, accepted: () -> Unit = {}) {
        require(sha.matches(Regex("[a-fA-F0-9]{40}")))
        mutable.update { state ->
            if (publishedBranch == null || state.context?.ref == publishedBranch) state.copy(context = state.context?.copy(commitSha = sha, stagedFileCount = 0, recentCommits = emptyList(), observedAtMillis = System.currentTimeMillis())) else state
        }
        sendCommand("Commit $sha was approved and published. Continue from the saved task using this exact commit. Subscribe with github_watch_checks when CI is pending; do not repeat the commit.", "github-approved-commit:$sha", { accepted() }, publication)
    }

    private suspend fun withContextMain(action: () -> Unit) = kotlinx.coroutines.withContext(Dispatchers.Main) { action() }

    fun stop() {
        val id = mutable.value.chatId ?: return
        coordinator.cancelChat(id)
        viewModelScope.launch(Dispatchers.IO) { mutable.value.pending.forEach { queue.remove(it.id) } }
    }

    fun approve(id: String, allowed: Boolean) {
        viewModelScope.launch { approvals.decide(id, allowed) }
    }
    fun alwaysAllowTool(id: String) {
        viewModelScope.launch { approvals.alwaysAllow(id) }
    }
    fun alwaysAllowProvider(id: String) {
        viewModelScope.launch { approvals.alwaysAllowProvider(id) }
    }
    fun allowInConversation(id: String) {
        viewModelScope.launch { approvals.allowInConversation(id) }
    }
    fun dismissError() {
        mutable.update { it.copy(error = null) }
    }

    private companion object {
        const val SAVED_CONVERSATION_UNAVAILABLE = "This saved GitHub conversation is unavailable in the selected workspace. Return to the conversation list to reopen it, or start a new GitHub chat."
        const val CONVERSATION_RESTORE_FAILED = "This GitHub conversation could not be restored. Retry opening it, or return to the conversation list."
        const val DRAFT_RESTORE_FAILED = "Your encrypted command draft could not be restored. Retry opening the conversation, or return to the conversation list."
        fun isRestoreError(message: String?) = message == CONVERSATION_RESTORE_FAILED || message == DRAFT_RESTORE_FAILED
    }
}
