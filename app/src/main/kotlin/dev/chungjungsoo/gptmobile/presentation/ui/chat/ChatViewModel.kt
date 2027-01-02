package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.Context
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.agent.AgentRunRequest
import dev.chungjungsoo.gptmobile.data.agent.CombinedCollectionPolicy
import dev.chungjungsoo.gptmobile.data.agent.CurrentRequestContract
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.PhotoIntelligence
import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline
import dev.chungjungsoo.gptmobile.data.agent.bindAcceptedStage
import dev.chungjungsoo.gptmobile.data.agent.temperatureFor
import dev.chungjungsoo.gptmobile.data.agent.tool.DelegationRecoveryInteractions
import dev.chungjungsoo.gptmobile.data.catalog.CatalogEntry
import dev.chungjungsoo.gptmobile.data.context.checkForSelectedSend
import dev.chungjungsoo.gptmobile.data.context.isSelectedModelBlocker
import dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.LEGACY_ORDER_NOTICE
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnRequest
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedSources
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveThoughts
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected
import dev.chungjungsoo.gptmobile.data.database.entity.rebuildAssistantTimelineForEdit
import dev.chungjungsoo.gptmobile.data.database.entity.resetActiveRevision
import dev.chungjungsoo.gptmobile.data.database.entity.selectRevision
import dev.chungjungsoo.gptmobile.data.database.entity.snapshotLatestAssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.withPromptPresentation
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticContentMode
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportScope
import dev.chungjungsoo.gptmobile.data.diagnostics.ForensicExportConsent
import dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace
import dev.chungjungsoo.gptmobile.data.github.GatewayOwnedTurnPolicy
import dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubCredentialScope
import dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthConfiguration
import dev.chungjungsoo.gptmobile.data.github.automaticChatAvailable
import dev.chungjungsoo.gptmobile.data.github.automaticChatCandidate
import dev.chungjungsoo.gptmobile.data.github.engineeringConfig
import dev.chungjungsoo.gptmobile.data.github.verifiedAutomaticGateway
import dev.chungjungsoo.gptmobile.data.localmodel.LocalModelStatus
import dev.chungjungsoo.gptmobile.data.model.AvailableChatTool
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.availableNewChatTypes
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.model.excludesMemory
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import dev.chungjungsoo.gptmobile.data.permissions.FreeGitHubAccess
import dev.chungjungsoo.gptmobile.data.permissions.FreeToolDataPolicy
import dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy
import dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence
import dev.chungjungsoo.gptmobile.data.queue.ConversationSteering
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedState
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import dev.chungjungsoo.gptmobile.data.repository.AttachmentUploadCoordinator
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.LocalModelRepository
import dev.chungjungsoo.gptmobile.data.repository.ModelCatalogRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.data.research.restoredResearchEffort
import dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage
import dev.chungjungsoo.gptmobile.data.voice.VoiceTurnAdmission
import dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate
import dev.chungjungsoo.gptmobile.presentation.ui.setting.BATCH_CHAT_PREFIX
import dev.chungjungsoo.gptmobile.presentation.ui.setting.batchReplyIndex
import dev.chungjungsoo.gptmobile.presentation.ui.setup.DownloadedLocalModelOption
import dev.chungjungsoo.gptmobile.presentation.ui.thinking.ThinkingParser
import dev.chungjungsoo.gptmobile.presentation.ui.workspace.inspectionAction
import dev.chungjungsoo.gptmobile.util.AttachmentPayloadCache
import dev.chungjungsoo.gptmobile.util.ChatToolUtils
import dev.chungjungsoo.gptmobile.util.FileUtils
import dev.chungjungsoo.gptmobile.util.LenientJson
import dev.chungjungsoo.gptmobile.util.buildAssistantErrorContent
import dev.chungjungsoo.gptmobile.util.determineLocalNetworkAccessRequirement
import dev.chungjungsoo.gptmobile.util.requiresLocalNetworkAccess
import dev.chungjungsoo.gptmobile.util.runSuspendCatching
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString

/** The native connection toggle enables public reads. Private access has a separate repository grant. */
internal fun requiresFreeToolConsent(id: String, source: String?): Boolean =
    source != ToolConnectionType.GITHUB && FreeToolDataPolicy.requiresPersonalPermission(id)

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    @param:ApplicationContext private val context: Context,
    private val chatRepository: ChatRepository,
    private val settingRepository: SettingRepository,
    private val delegationRecoveryInteractions: DelegationRecoveryInteractions,
    private val attachmentUploadCoordinator: AttachmentUploadCoordinator,
    private val agentRunCoordinator: AgentRunCoordinator,
    private val toolConnectionRepository: ToolConnectionRepository,
    private val localModelRepository: LocalModelRepository,
    private val modelCatalogRepository: ModelCatalogRepository,
    private val freeModelToolConsentStore: dev.chungjungsoo.gptmobile.data.permissions.FreeModelToolConsentStore,
    private val conversationReadStateStore: dev.chungjungsoo.gptmobile.data.chat.ConversationReadStateStore,
    private val generationCompletionStore: dev.chungjungsoo.gptmobile.data.chat.GenerationCompletionStore,
    private val durablePromptQueue: dev.chungjungsoo.gptmobile.data.queue.DurablePromptQueue? = null,
    private val toolApprovals: dev.chungjungsoo.gptmobile.data.permissions.ToolApprovalManager? = null,
    private val mcpInteractions: dev.chungjungsoo.gptmobile.data.agent.tool.McpInteractions? = null,
    private val invocationLedger: dev.chungjungsoo.gptmobile.data.accounting.InvocationLedger? = null,
    private val shareInbox: dev.chungjungsoo.gptmobile.data.sharing.ShareInbox? = null,
    private val factVault: dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository? = null,
    private val researchSessionStore: dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore? = null,
    private val conversationExitWork: dev.chungjungsoo.gptmobile.data.chat.ConversationExitWork,
    @dev.chungjungsoo.gptmobile.di.DefaultDispatcher private val messageGroupingDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    private val memoryPreview: dev.chungjungsoo.gptmobile.data.readiness.MemoryPreviewCoordinator? = null,
    private val researchDatabase: dev.chungjungsoo.gptmobile.data.research.feature.ResearchDatabase? = null,
    private val combinedCollectionDecisions: dev.chungjungsoo.gptmobile.data.agent.CombinedCollectionDecisionStore? = null,
    private val gitHubDecisions: dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions? = null,
    private val gitHubDecisionNotifications: dev.chungjungsoo.gptmobile.data.github.GitHubDecisionNotifications? = null,
    private val diagnosticDatabase: dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticDatabaseSource? = null,
    private val reasoningCapabilities: dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityRepository? = null,
    private val diagnosticWorkspace: dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository? = null,
    private val modelPreparationRepository: dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationRepository? = null,
    private val gatewayEngineeringDefaults: dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringDefaults? = null,
    private val researchRuntimeFactory: dev.chungjungsoo.gptmobile.data.research.ResearchRuntimeFactory? = null,
    private val knownGatewayProfiles: dev.chungjungsoo.gptmobile.data.github.GatewayKnownProfileStore? = null,
    private val database: dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2? = null,
    private val designDraftStore: dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceDraftStore? = null,
    private val gatewayModelLifecycle: dev.chungjungsoo.gptmobile.data.context.GatewayModelLifecycle? = null,
    private val privacyMode: dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore? = null,
    private val automaticGatewayApi: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAPI? = null,
    private val voiceAssistant: VoiceAssistant? = null,
    private val predictionStore: dagger.Lazy<dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionStore>? = null
) : ViewModel() {
    internal val replyPredictions by lazy { predictionStore?.let { ReplyPredictionSession(it.get(), viewModelScope) } }

    private val diagnosticPrivacyOwner = java.util.UUID.randomUUID().toString()
    private var startupGatewaySelection: dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection? = null
    private val transcriptController = ConversationTranscriptController(
        viewModelScope,
        chatId = { _chatRoom.value.id },
        oldestUserId = { oldestTranscriptUserId(_groupedMessages.value.userMessages) },
        olderEnd = chatRepository::olderWindowEnd,
        newerEnd = chatRepository::newerWindowEnd,
        notice = { _attachmentNotice.value = it }
    )
    private val transcriptWindow = transcriptController.window
    val olderHistoryAvailable = MutableStateFlow(false)
    val newerHistoryAvailable = MutableStateFlow(false)
    val latestHistoryJump = MutableStateFlow(0)

    fun loadOlderMessages() = transcriptController.older()
    fun loadNewerMessages() = transcriptController.newer()
    fun returnToLatest() = transcriptController.latest()

    private fun visibleRows(chatId: Int, page: TranscriptWindow) = page.end?.let { chatRepository.observeMessageWindowThrough(chatId, it, page.turns) }
        ?: chatRepository.observeMessageWindow(chatId, page.turns)

    suspend fun resolveCombinedMessage(message: MessageV2): MessageV2 = chatRepository.resolveCombinedMessage(message)

    suspend fun combinedDocumentBlocks(reference: dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference, first: Int, count: Int): List<dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock> =
        chatRepository.combinedDocumentBlocks(reference, first, count)

    suspend fun combinedSourceBlocks(reference: dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference, source: dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse, first: Int, count: Int): List<dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock> =
        chatRepository.combinedSourceBlocks(reference, source, first, count)

    val pendingDelegationRecovery get() = delegationRecoveryInteractions.pending
    private val sessionAnswers = MutableStateFlow<List<RunQuestion>>(emptyList())
    internal val runQuestionAnswers = sessionAnswers.asStateFlow()

    private fun recordAnswer(question: RunQuestion, choice: String) {
        if (_agentRunsById.value[question.runId]?.chatId != _chatRoom.value.id) return
        sessionAnswers.update { (it + question.copy(answer = choice)).takeLast(100) }
    }

    fun respondDelegationRecovery(id: String, profileUid: String?) {
        val request = delegationRecoveryInteractions.pending.value.firstOrNull { it.id == id } ?: return
        if (delegationRecoveryInteractions.respond(id, profileUid)) {
            recordAnswer(request.previewQuestion(), request.options.firstOrNull { it.profileUid == profileUid }?.profileName ?: "Use main profile")
        }
    }

    val pendingMcpInput get() = mcpInteractions?.pending ?: MutableStateFlow(emptyList())
    val githubDecisions get() = gitHubDecisions?.decisions ?: MutableStateFlow(emptyList())
    val githubDecisionHistory get() = gitHubDecisions?.history ?: MutableStateFlow(emptyList())
    suspend fun loadGitHubDecisionHistory(chatId: Int, workspace: String, messageIds: Set<Int>) {
        try {
            gitHubDecisions?.loadHistory(chatId, workspace, featureSettings.value.conversationIdentities[chatId].orEmpty(), messageIds)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _attachmentNotice.value = "Saved choice details could not be loaded. Reopen this conversation to retry."
        }
    }
    val waitingGitHubDecisions get() = gitHubDecisions?.waiting ?: MutableStateFlow(emptySet())
    private val pendingGitHubDecisionResumes = GitHubDecisionResumeQueue()
    private val restoringGitHubDecisionTurns = mutableSetOf<String>()
    suspend fun loadGitHubDecisions() {
        try {
            gitHubDecisions?.load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _attachmentNotice.value = "Saved GitHub decisions could not be loaded. Retry after reopening this conversation."
        }
    }
    fun answerGitHubDecision(id: String, option: Int?, answer: String?) {
        viewModelScope.launch {
            try {
                val workspace = _chatToolConfig.value.github ?: run {
                    _attachmentNotice.value = "Return to this choice's GitHub conversation to answer it."
                    return@launch
                }
                val roomId = _chatRoom.value.id
                val scope = dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions.workspaceKey(workspace)
                val current = gitHubDecisions?.decisions?.value?.singleOrNull { it.id == id }
                if (current == null || !current.requiresAnswer || !current.belongsToConversation(roomId, scope, featureSettings.value.conversationIdentities[roomId])) {
                    _attachmentNotice.value = "This question has already been handled or its conversation changed."
                    return@launch
                }
                val result = gitHubDecisions?.respond(id, roomId, scope, option, answer) ?: run {
                    _attachmentNotice.value = "Choices are temporarily unavailable. Your task is retained. Reopen the conversation to retry."
                    return@launch
                }
                if (result.accepted) {
                    // The durable observer is the sole automatic wake-up owner for
                    // both card and notification answers, including restart recovery.
                    gitHubDecisionNotifications?.dismiss(id)
                } else {
                    _attachmentNotice.value = "This choice has already been handled or its task changed. Refresh the conversation to see its current state."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Your choice could not be saved. Please try again."
            }
        }
    }

    /**
     * A reply to the open question of this conversation. Without this, Continue started another run that
     * stopped at the same question. Returns false when the text is a new message.
     */
    private fun answerPendingGitHubChoice(text: String): Boolean {
        val workspace = _chatToolConfig.value.github?.let { dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions.workspaceKey(it) } ?: return false
        val roomId = _chatRoom.value.id
        val identity = featureSettings.value.conversationIdentities[roomId]
        val choices = gitHubDecisions?.decisions?.value.orEmpty()
        val open = dev.chungjungsoo.gptmobile.data.github.GitHubPendingChoice.unambiguous(choices, roomId, workspace, identity)
        if (open == null) {
            val matches = choices.filter { it.requiresAnswer && it.belongsToConversation(roomId, workspace, identity) }
            if (matches.size > 1 && matches.any { dev.chungjungsoo.gptmobile.data.github.GitHubPendingChoice.reply(it, text) != dev.chungjungsoo.gptmobile.data.github.GitHubPendingChoice.Reply.Unrelated }) {
                _attachmentNotice.value = "Several questions are waiting. Choose the one you want to answer on its card."
                return true
            }
            return false
        }
        return when (val reply = dev.chungjungsoo.gptmobile.data.github.GitHubPendingChoice.reply(open, text)) {
            is dev.chungjungsoo.gptmobile.data.github.GitHubPendingChoice.Reply.Option -> {
                _attachmentNotice.value = "Continuing with “${open.options[reply.index].label}”."
                answerGitHubDecision(open.id, reply.index, null)
                true
            }
            dev.chungjungsoo.gptmobile.data.github.GitHubPendingChoice.Reply.NeedsChoice -> {
                _attachmentNotice.value = "Choose an option first: ${open.question}"
                true
            }
            dev.chungjungsoo.gptmobile.data.github.GitHubPendingChoice.Reply.Unrelated -> false
        }
    }

    fun resumeGitHubDecision(id: String) {
        val decision = gitHubDecisions?.decisions?.value?.firstOrNull { it.id == id && it.chatId == _chatRoom.value.id && it.awaitingDelivery } ?: return
        val workspace = _chatToolConfig.value.github ?: return
        if (decision.workspace != dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions.workspaceKey(workspace)) {
            _attachmentNotice.value = "This choice belongs to its original repository, branch and profile. Return to that task to continue."
            return
        }
        // A very fast tap may beat the runner's durable pause publication. Each
        // saved answer owns a queue entry; another choice cannot replace it.
        pendingGitHubDecisionResumes.request(id)
        advancePendingGeneration()
    }
    private fun continueGitHubDecision(id: String) {
        val decision = gitHubDecisions?.decisions?.value?.firstOrNull { it.id == id && it.chatId == _chatRoom.value.id && it.awaitingDelivery } ?: return
        val turn = _groupedMessages.value.userMessages.indexOfFirst { it.id == decision.sourceMessageId }
        val profile = gitHubDecisionReplyIndex(decision.profileUid, _groupedMessages.value.assistantMessages.getOrNull(turn).orEmpty().map { it.platformType })
        if (turn >= 0 && profile >= 0) {
            val tools = _chatToolConfig.value
            val selected = _platformsInApp.value.firstOrNull { it.uid == decision.profileUid && it.enabled }
            val reply = _groupedMessages.value.assistantMessages[turn][profile]
            if (!gitHubDecisionOwnsReply(decision.runId, reply.currentRunId, decision.expectedHeadSha, tools.github?.commitSha)) {
                _attachmentNotice.value = "Answer saved. The original task or revision changed. Return to that task before continuing."
                return
            }
            val queue = durablePromptQueue
            if (selected?.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA && queue != null && tools.github?.mainProfileUid == decision.profileUid && _chatRoom.value.conversationMode != ConversationMode.GATEWAY) {
                viewModelScope.launch {
                    try {
                        val original = decision.runId?.let { _agentRunsById.value[it] }
                        val model = original?.modelSnapshot ?: resolvePlatformModel(selected).model
                        val handoff = agentRunCoordinator.pendingGatewayClientHandoff(decision.chatId, selected.uid, selected.apiUrl, model)
                        if (_chatRoom.value.id != decision.chatId || _chatToolConfig.value != tools || gitHubDecisions?.decisions?.value?.any { it.id == id && it.awaitingDelivery } != true) return@launch
                        if (handoff != null) {
                            check(handoff.canReturnResults && gitHubDecisionMatchesHandoff(decision.sourceMessageId, decision.runId, handoff.sourceMessageId, handoff.runId, original?.userMessageId) && handoff.profileUid == decision.profileUid && (original?.gatewayJobId == null || original.gatewayJobId == handoff.jobId)) {
                                "Your choice is saved. The Gateway is still finishing another task; continue after its saved handoff is ready."
                            }
                            queue.enqueue(
                                decision.chatId,
                                "Continue",
                                dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload(
                                    profileUids = listOf(selected.uid),
                                    models = mapOf(selected.uid to model),
                                    tools = tools,
                                    gatewayHandoff = handoff
                                )
                            )
                        } else {
                            val currentTurn = _groupedMessages.value.userMessages.indexOfFirst { it.id == decision.sourceMessageId }
                            val currentProfile = gitHubDecisionReplyIndex(decision.profileUid, _groupedMessages.value.assistantMessages.getOrNull(currentTurn).orEmpty().map { it.platformType })
                            if (currentTurn >= 0 &&
                                currentProfile >= 0 &&
                                gitHubDecisionOwnsReply(decision.runId, _groupedMessages.value.assistantMessages[currentTurn][currentProfile].currentRunId, decision.expectedHeadSha, tools.github?.commitSha)
                            ) {
                                retryChat(currentTurn, currentProfile, null, answeredDecision = true)
                            } else {
                                _attachmentNotice.value = "Choice saved. Reopen its original task and select Continue."
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        _attachmentNotice.value = failure.message ?: "Your choice is saved. The original Gateway task could not be checked. Select Continue after reconnecting."
                    }
                }
            } else {
                retryChat(turn, profile, null, answeredDecision = true)
            }
        } else if (turn < 0 && restoringGitHubDecisionTurns.add(id)) {
            viewModelScope.launch {
                try {
                    val end = chatRepository.centeredWindowEnd(decision.chatId, decision.sourceMessageId, PAGE_TURNS)
                    val page = TranscriptWindow(end = end)
                    val rows = visibleRows(decision.chatId, page).first()
                    check(rows.any { it.id == decision.sourceMessageId }) { "The original task is no longer available. Your choice remains saved." }
                    if (decision.chatId != _chatRoom.value.id || gitHubDecisions?.decisions?.value?.any { it.id == id && it.awaitingDelivery } != true) return@launch
                    val grouped = withContext(messageGroupingDispatcher) { groupPersistedMessages(rows, enabledPlatformsInChat, decision.chatId) }
                    if (decision.chatId != _chatRoom.value.id) return@launch
                    transcriptWindow.value = page
                    _groupedMessages.value = grouped
                    pendingGitHubDecisionResumes.request(id)
                    advancePendingGeneration()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    _attachmentNotice.value = failure.message ?: "Your choice is saved. The original task could not be reopened. Try Continue again."
                } finally {
                    restoringGitHubDecisionTurns.remove(id)
                }
            }
        } else {
            _attachmentNotice.value = "Your choice is saved. Restore this task's original AI profile to continue."
        }
    }
    fun stopGitHubDecision(id: String) {
        pendingGitHubDecisionResumes.remove(id)
        viewModelScope.launch {
            try {
                gitHubDecisions?.dismiss(id, _chatRoom.value.id)
                gitHubDecisionNotifications?.dismiss(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "The stop decision could not be saved. Please try again."
            }
        }
    }
    fun respondMcpInput(id: String, value: kotlinx.serialization.json.JsonObject?) {
        val request = mcpInteractions?.pending?.value?.firstOrNull { it.id == id } ?: return
        if (mcpInteractions.respond(id, value)) {
            recordAnswer(request.previewQuestion(), if (value == null) "Decline" else "Submit")
        }
    }
    val pendingToolApprovals = (toolApprovals?.pending ?: flowOf(emptyList()))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private var gitHubApprovalPending = false

    internal fun bindGitHubApprovalPending(pending: Boolean) {
        gitHubApprovalPending = pending
    }
    data class FreeToolConsentRequest(
        val profileUid: String,
        val profileName: String,
        val toolId: String,
        val toolName: String,
        val profileSnapshot: dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2? = null,
        val chatId: Int? = null,
        val dataCategory: dev.chungjungsoo.gptmobile.data.permissions.PersonalDataCategory = dev.chungjungsoo.gptmobile.data.permissions.personalDataCategory(toolId),
        val githubWorkspace: GitHubConversationContext? = null,
        val revokePrivateReads: Boolean = false
    )
    private val _pendingFreeToolConsent = MutableStateFlow<FreeToolConsentRequest?>(null)
    val pendingFreeToolConsent = _pendingFreeToolConsent.asStateFlow()
    fun decideToolApproval(id: String, allow: Boolean) {
        viewModelScope.launch { toolApprovals?.decide(id, allow) }
    }
    fun allowToolInConversation(id: String) {
        viewModelScope.launch {
            try {
                toolApprovals?.allowInConversation(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not save the scoped permission. Allow once is still available."
            }
        }
    }
    fun alwaysAllowTool(id: String) {
        viewModelScope.launch {
            try {
                toolApprovals?.alwaysAllow(id)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not save permission. You can still allow this action once."
            }
        }
    }

    fun alwaysAllowToolProvider(id: String) {
        viewModelScope.launch {
            try {
                toolApprovals?.alwaysAllowProvider(id)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not save provider permission. You can still allow this action once."
            }
        }
    }

    sealed class LoadingState {
        data object Idle : LoadingState()
        data object Loading : LoadingState()
    }

    data class GroupedMessages(
        val userMessages: List<MessageV2> = listOf(),
        val assistantMessages: List<List<MessageV2>> = listOf()
    )

    enum class MessageEditRole {
        USER,
        ASSISTANT
    }

    data class MessageEditSession(
        val message: MessageV2,
        val role: MessageEditRole,
        val turnIndex: Int? = null,
        val platformIndex: Int? = null,
        val attachments: List<ChatAttachmentDraft> = emptyList(),
        val userId: Int? = null
    )

    private val routeChatRoomId: Int = checkNotNull(savedStateHandle["chatRoomId"])
    internal val researchReviewOwnerId: Int get() = routeChatRoomId
    val startupDestination: Boolean = routeChatRoomId == 0 && savedStateHandle.get<Boolean>("startup") == true
    private val chatRoomId: Int = if (startupDestination) savedStateHandle.get<Int>("startupChatRoomId")?.takeIf { it > 0 } ?: 0 else routeChatRoomId

    // The route can still be zero when a recreated destination owns a saved conversation.
    internal val freshStartupDestination = startupDestination && chatRoomId == 0
    private val initialStartupPrivacy = freshStartupDestination &&
        (savedStateHandle.get<Boolean>("startupPrivacySelected") ?: (savedStateHandle.get<Boolean>("startupPrivate") == true))
    private val _startupSelection = MutableStateFlow(StartupChatSelection(privacySelected = initialStartupPrivacy))
    val startupSelection = _startupSelection.asStateFlow()
    private val _startupFirstTurnAccepted = MutableStateFlow(startupDestination && chatRoomId > 0 && savedStateHandle.get<Boolean>("startupFirstTurnAccepted") == true)
    val startupFirstTurnAccepted = _startupFirstTurnAccepted.asStateFlow()
    private var startupAdmissionRequestId: String? = null
    private var startupDraftSaveFailure: Pair<String, List<ChatAttachmentDraft>>? = null
    private val enabledPlatformString: String = checkNotNull(savedStateHandle["enabledPlatforms"])
    private val requestedConversationMode = ConversationMode.normalize(savedStateHandle["conversationMode"])
    private val initialPlatformUids = enabledPlatformString.split(',').filter(String::isNotBlank)
    private val platformSlotUids = MutableStateFlow(initialPlatformUids)
    val enabledPlatformsInChat: List<String>
        get() = platformSlotUids.value
    private val _activePlatformUids = MutableStateFlow(initialPlatformUids)
    val activePlatformUids = _activePlatformUids.asStateFlow()
    val targetMessageId: Int = savedStateHandle.get<Int>("targetMessageId") ?: -1
    val searchTarget = dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchTarget(targetMessageId, savedStateHandle["searchRevision"] ?: "", savedStateHandle["searchDocument"] ?: "", savedStateHandle["searchBlock"] ?: 0, savedStateHandle["searchSource"] ?: "")
    private var searchRevisionApplied = savedStateHandle.get<Boolean>("searchRevisionApplied") ?: false
    val searchTargetNotice = savedStateHandle.getStateFlow<String?>("searchTargetNotice", null)
    fun clearSearchTargetNotice() {
        savedStateHandle["searchTargetNotice"] = null
    }

    private val currentTimeStamp: Long
        get() = System.currentTimeMillis() / 1000

    private val _chatRoom = MutableStateFlow(
        ChatRoomV2(
            id = -1,
            title = "",
            enabledPlatform = enabledPlatformsInChat,
            privacyModeLocked = initialStartupPrivacy,
            conversationMode = requestedConversationMode
        )
    )
    val chatRoom = _chatRoom.asStateFlow()
    val researchSessions = researchSessionStore?.sessions ?: MutableStateFlow<Map<String, dev.chungjungsoo.gptmobile.data.research.ResearchSession>>(emptyMap()).asStateFlow()
    val researchExecutionState = researchSessionStore?.executionState ?: MutableStateFlow<Map<String, dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord>>(emptyMap()).asStateFlow()
    val researchRootControls = researchSessionStore?.rootControls ?: MutableStateFlow<Map<String, dev.chungjungsoo.gptmobile.data.research.ResearchRootControl>>(emptyMap()).asStateFlow()
    private val pendingResearchControls = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val pendingResearchDraws = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val acknowledgedResearchDraws = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    internal val researchStorageRecovery = researchSessionStore?.storageRecoveryState ?: MutableStateFlow<Map<String, dev.chungjungsoo.gptmobile.data.research.ResearchStorageProblem>>(emptyMap()).asStateFlow()
    private val _interruptedResearchReview = MutableStateFlow<ResearchInterruptedReview?>(null)
    internal val interruptedResearchReview = _interruptedResearchReview.asStateFlow()
    private val _researchPlanReview = MutableStateFlow<dev.chungjungsoo.gptmobile.data.research.ResearchPlanReview?>(null)
    internal val researchPlanReview = _researchPlanReview.asStateFlow()
    private val _researchPlanSaving = MutableStateFlow(false)
    internal val researchPlanSaving = _researchPlanSaving.asStateFlow()
    private var researchPlanReviewRequest = 0L
    fun stopResearch(runId: String) {
        researchSessionStore?.stop(runId)
    }
    fun loadResearchHistory(chatId: Int) {
        viewModelScope.launch { researchSessionStore?.loadChat(chatId) }
    }

    // Fact text remains in the encrypted vault; persisted timelines contain IDs only.
    val debugMemorySources by lazy {
        combine(
            factVault?.state ?: flowOf(dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot()),
            debugMode,
            chatRoom
        ) { _, debug, room ->
            if (!debug || room.id <= 0) {
                emptyMap()
            } else {
                withContext(Dispatchers.IO) {
                    factVault?.visibleFacts(room.id, isLocal = true).orEmpty()
                        .filter { it.supersededBy == null }
                        .associate {
                            it.id to DebugMemorySource(
                                "${it.fact.entity.name} ${it.fact.relation.relationType.lowercase().replace('_', ' ')} ${it.fact.target.name}",
                                it.fact.target.name
                            )
                        }
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    }

    private val _isChatTitleDialogOpen = MutableStateFlow(false)
    val isChatTitleDialogOpen = _isChatTitleDialogOpen.asStateFlow()

    private val _messageEditSession = MutableStateFlow<MessageEditSession?>(null)
    val messageEditSession = _messageEditSession.asStateFlow()

    private val _isSelectTextSheetOpen = MutableStateFlow(false)
    val isSelectTextSheetOpen = _isSelectTextSheetOpen.asStateFlow()

    private val _isChatModelDialogOpen = MutableStateFlow(false)
    val isChatModelDialogOpen = _isChatModelDialogOpen.asStateFlow()
    private val _combinedConversationIdentity = MutableStateFlow(
        savedStateHandle.get<String>("combinedConversationIdentity") ?: UUID.randomUUID().toString().also {
            savedStateHandle["combinedConversationIdentity"] = it
        }
    )
    val combinedConversationIdentity = _combinedConversationIdentity.asStateFlow()
    private val _combinedSettingsSaveState = MutableStateFlow(dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSaveUiState())
    val combinedSettingsSaveState = _combinedSettingsSaveState.asStateFlow()
    private val combinedSettingsJournal by lazy { dev.chungjungsoo.gptmobile.data.repository.CombinedSettingsSaveJournal(settingRepository) }

    private val _isChatToolSheetOpen = MutableStateFlow(false)
    val isChatToolSheetOpen = _isChatToolSheetOpen.asStateFlow()

    private val _composerWebSearch = MutableStateFlow<dev.chungjungsoo.gptmobile.data.model.WebSearchOptions?>(null)
    val composerWebSearch = _composerWebSearch.asStateFlow()

    fun setComposerWebSearch(options: dev.chungjungsoo.gptmobile.data.model.WebSearchOptions?) {
        _composerWebSearch.value = options?.normalized()
    }

    private val _chatToolConfig = MutableStateFlow(ChatMcpToolConfig())
    val chatToolConfig = _chatToolConfig.asStateFlow()
    enum class SendPreparation { ROOM_LOAD, HISTORY_LOAD, MODEL_CHECK, GATEWAY_ROUTING, GATEWAY_CHECK, QUEUE_SAVE, TURN_SAVE, STARTUP_CHECK }

    private val _sendPreparation = MutableStateFlow<Set<SendPreparation>>(emptySet())
    val sendPreparation = _sendPreparation.asStateFlow()
    private var gatewayAdmissionChecking: Boolean
        get() = SendPreparation.GATEWAY_CHECK in _sendPreparation.value
        set(value) = updateSendPreparation(SendPreparation.GATEWAY_CHECK, value)

    private fun updateSendPreparation(stage: SendPreparation, active: Boolean) {
        _sendPreparation.update { if (active) it + stage else it - stage }
    }
    private val _gatewayWriteBlocker = MutableStateFlow<String?>(null)
    val gatewayWriteBlocker = _gatewayWriteBlocker.asStateFlow()
    private val _gatewayQueueState = MutableStateFlow<dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedChatState?>(null)
    val gatewayQueueState = _gatewayQueueState.asStateFlow()

    private val _availableChatTools = MutableStateFlow<List<AvailableChatTool>>(emptyList())
    val availableChatTools = _availableChatTools.asStateFlow()

    // Initialized before the init block launches immediate coroutines. The tool loader writes this state.
    private val _academicGateways = MutableStateFlow<Map<String, String>>(emptyMap())
    val academicGateways = _academicGateways.asStateFlow()

    private val _chatPlatformModels = MutableStateFlow<Map<String, String>>(emptyMap())
    val chatPlatformModels = _chatPlatformModels.asStateFlow()

    // Only the model picker needs the bundled catalog. Share its first read across reopenings.
    val catalogEntries: StateFlow<List<CatalogEntry>> = flow {
        emit(modelCatalogRepository.getCachedVisibleEntries())
    }.catch { failure ->
        if (failure is CancellationException || failure !is Exception) throw failure
        // Downloaded models still have stable IDs when their display names cannot be read.
        android.util.Log.w("ChatViewModel", "Local model names unavailable")
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val downloadedLocalModels: StateFlow<List<DownloadedLocalModelOption>> = combine(
        localModelRepository.observeAll(),
        catalogEntries
    ) { models, catalog ->
        val names = catalog.associate { it.id to it.displayName }
        models.filter { it.status == LocalModelStatus.READY }.map { model ->
            DownloadedLocalModelOption(
                catalogEntryId = model.catalogEntryId,
                displayName = names[model.catalogEntryId]?.takeIf { it.isNotBlank() } ?: model.catalogEntryId,
                compatibilityIssue = dev.chungjungsoo.gptmobile.data.localmodel.LocalModelCompatibility.unsupportedReason("", model.fileName)
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun conversationMessageCounts(chatId: Int) = combine(chatRepository.observeTurnCount(chatId), chatRepository.observeReplyCount(chatId)) { prompts, replies -> prompts to replies }

    @OptIn(ExperimentalCoroutinesApi::class)
    val conversationUsage = _chatRoom.map { it.id }.distinctUntilChanged()
        .flatMapLatest { id -> if (id > 0) invocationLedger?.usageForChat(id) ?: flowOf(emptyList()) else flowOf(emptyList()) }.sample(250)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val researchProfileStatistics = observeChatResearchStatistics(
        researchSessions,
        researchExecutionState,
        conversationUsage,
        researchDatabase,
        _chatRoom.map { it.id }.distinctUntilChanged(),
        invocationLedger,
        researchSessionStore
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    @OptIn(ExperimentalCoroutinesApi::class)
    val invocationDiagnostics = _chatRoom.map { it.id }.distinctUntilChanged()
        .flatMapLatest { id -> if (id > 0) invocationLedger?.diagnosticsForChat(id) ?: flowOf(emptyList()) else flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val debugMode: StateFlow<Boolean> = settingRepository.observeDebugMode()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    // All platforms configured in app (including disabled)
    private val _platformsInApp = MutableStateFlow(listOf<PlatformV2>())
    val platformsInApp = _platformsInApp.asStateFlow()

    // Enabled platforms list in app
    private val _enabledPlatformsInApp = MutableStateFlow(listOf<PlatformV2>())
    val enabledPlatformsInApp = _enabledPlatformsInApp.asStateFlow()

    // User input used for the chat composer
    val question = TextFieldState()

    // Selected attachment drafts for current message
    private val photoImportRequests = mutableMapOf<String, android.net.Uri>()
    private val privatePhotoPaths = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val _selectedAttachments = MutableStateFlow(listOf<ChatAttachmentDraft>())
    val selectedAttachments = _selectedAttachments.asStateFlow()

    private val _attachmentNotice = MutableStateFlow<String?>(null)
    val attachmentNotice = _attachmentNotice.asStateFlow()
    private val _removedCombinedProfile = MutableStateFlow<Pair<String, String>?>(null)
    val removedCombinedProfile = _removedCombinedProfile.asStateFlow()
    private val _freeProviderNotice = MutableStateFlow<String?>(null)
    val freeProviderNotice = _freeProviderNotice.asStateFlow()
    fun dismissFreeProviderNotice() {
        _freeProviderNotice.value = null
    }

    private val _runNoticesById = MutableStateFlow<Map<String, List<ChatRunNotice>>>(emptyMap())
    val runNoticesById = _runNoticesById.asStateFlow()

    // Limit display updates only. Service, cancellation and recovery still use the coordinator directly.
    val activeAgentRuns = combine(_chatRoom.map { it.id }.distinctUntilChanged(), agentRunCoordinator.activeRuns) { room, runs ->
        runs.filterValues { it.chatId == room }
    }.distinctUntilChanged().renderRunProgress { previous, next ->
        previous.chatId == next.chatId &&
            previous.profileUid == next.profileUid &&
            previous.assistantMessageId == next.assistantMessageId &&
            previous.phase == next.phase &&
            previous.combinedStage == next.combinedStage &&
            previous.gatewayStage == next.gatewayStage &&
            previous.gatewayWorkState == next.gatewayWorkState &&
            previous.gatewayRecoveryAttempt == next.gatewayRecoveryAttempt &&
            previous.nativeProgress?.operationId == next.nativeProgress?.operationId &&
            previous.nativeProgress?.stage == next.nativeProgress?.stage &&
            previous.nativeProgress?.nativeCode == next.nativeProgress?.nativeCode
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000, replayExpirationMillis = 0), emptyMap())

    private val _needsLocalNetworkAccess = MutableStateFlow(false)
    val needsLocalNetworkAccess = _needsLocalNetworkAccess.asStateFlow()

    // Chat messages currently in the chat room
    private val _groupedMessages = MutableStateFlow(GroupedMessages())
    val groupedMessages = _groupedMessages.asStateFlow()
    private val structureProjection = ConversationStructureProjection()
    val conversationStructure = combine(groupedMessages, activeAgentRuns.map { it.keys }.distinctUntilChanged()) { rows, ids -> structureProjection.project(rows, ids) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), GroupedMessages())

    private val turnIndex = ConversationTurnIndex()
    fun observeTurnMessages(userId: Int) = groupedMessages.map { rows -> turnIndex.replies(rows, userId) }.distinctUntilChanged()

    private val _toolEventsByRun = MutableStateFlow<Map<String, List<ToolEvent>>>(emptyMap())
    val toolEventsByRun = _toolEventsByRun.asStateFlow()

    private val _agentRunsById = MutableStateFlow<Map<String, AgentRun>>(emptyMap())
    val agentRunsById = _agentRunsById.asStateFlow()

    suspend fun terminalVoiceReply(messageId: Int, runId: String, expectedFence: Long): dev.chungjungsoo.gptmobile.data.voice.VoiceTerminalReply? {
        val chatId = _chatRoom.value.id
        val snapshot = chatRepository.terminalVoiceReply(chatId, messageId, runId, expectedFence) ?: return null
        return snapshot.takeIf { _chatRoom.value.id == chatId }
    }
    private val providerWaitDeadlinesByRun = MutableStateFlow<Map<String, ProviderWaitDeadline>>(emptyMap())
    val providerWaitDeadlines = providerWaitDeadlinesByRun.asStateFlow()

    // Each chat states for assistant chat messages
    // Index of the currently shown message's platform - default is 0 (first platform)
    private val selectionMemory = ConversationSelectionMemory()
    private val _indexStates = MutableStateFlow(listOf<Int>())
    val indexStates = _indexStates.asStateFlow()

    // Loading states for each platform
    private val _loadingStates = MutableStateFlow(List<LoadingState>(enabledPlatformsInChat.size) { LoadingState.Idle })
    val loadingStates = _loadingStates.asStateFlow()

    // Used for text data to show in SelectText Bottom Sheet
    private val _selectedText = MutableStateFlow("")
    val selectedText = _selectedText.asStateFlow()

    // State for the message loading state (From the database)
    private val _isLoaded = MutableStateFlow(false)
    val isLoaded = _isLoaded.asStateFlow()
    private val _roomLoadError = MutableStateFlow<String?>(null)
    val roomLoadError = _roomLoadError.asStateFlow()
    private val _voiceRoomReady = MutableStateFlow(false)
    val voiceRoomReady = _voiceRoomReady.asStateFlow()
    private val _voiceAdmission = MutableStateFlow(
        runCatching {
            savedStateHandle.get<String>("voiceAdmission")?.let { kotlinx.serialization.json.Json.decodeFromString<VoiceTurnAdmission>(it) }
        }.getOrNull()?.let { if (it.stage == VoiceAdmissionStage.CHECKING) it.copy(stage = VoiceAdmissionStage.FAILED, reason = "ADMISSION_INTERRUPTED") else it }
    )
    val voiceAdmission = _voiceAdmission.asStateFlow()

    private var assistantJob: kotlinx.coroutines.Job? = null
    private val _voiceAssistantReply = MutableStateFlow<VoiceAssistantReply?>(null)
    internal val voiceAssistantReply = _voiceAssistantReply.asStateFlow()
    internal val voiceAssistantEnabled: StateFlow<Boolean> by lazy {
        val assistant = voiceAssistant ?: return@lazy MutableStateFlow(false)
        combine(assistant.options, assistant.protection) { options, privacy ->
            options.enabled && !privacy.enabled
        }.stateIn(viewModelScope, SharingStarted.Eagerly, assistant.options.value.enabled && !assistant.protection.value.enabled)
    }

    internal fun assistantAllowed(roomId: Int, uid: String): Boolean {
        val assistant = voiceAssistant ?: return false
        val room = _chatRoom.value
        return assistant.options.value.enabled &&
            !assistant.protection.value.enabled &&
            !voiceReplyPolicy.translationOnly &&
            roomId > 0 &&
            roomId == room.id &&
            !room.isTemporary &&
            !room.privacyModeEnabled &&
            !room.privacyModeLocked &&
            _isLoaded.value &&
            _voiceRoomReady.value &&
            _activePlatformUids.value.singleOrNull() == uid &&
            _platformsInApp.value.any { it.uid == uid && it.enabled } &&
            featureSettings.value.isToolPluginEnabledForProfile(uid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.VOICE_CHAT)
    }

    internal suspend fun voiceAssistantGreeting(): String? {
        val chatId = _chatRoom.value.id
        val uid = _activePlatformUids.value.singleOrNull() ?: return null
        if (!assistantAllowed(chatId, uid)) return null
        return voiceAssistant?.greeting()?.takeIf { assistantAllowed(chatId, uid) }
    }

    internal fun discardVoiceProposal() {
        voiceAssistant?.discardProposal()
    }

    internal fun consumeVoiceAssistantReply(requestId: String) {
        _voiceAssistantReply.update { it?.takeUnless { reply -> reply.requestId == requestId } }
    }

    private fun updateVoiceAdmission(value: VoiceTurnAdmission) {
        _voiceAdmission.value = value
        savedStateHandle["voiceAdmission"] = kotlinx.serialization.json.Json.encodeToString(VoiceTurnAdmission.serializer(), value)
    }

    internal var voiceReplyPolicy = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.RESPONSIVE
    internal var voicePortuguesePlayback: dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback? = null
    private var voiceAttempt: dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace? = null
    private var voicePreflightJob: kotlinx.coroutines.Job? = null
    private val _stoppedVoiceRuns = MutableStateFlow<Set<String>>(emptySet())
    internal val stoppedVoiceRuns = _stoppedVoiceRuns.asStateFlow()

    private fun cancelVoiceRuns(ids: Set<String>) {
        if (ids.isEmpty()) return
        _stoppedVoiceRuns.update { it + ids }
        agentRunCoordinator.cancelRuns(ids)
    }

    private fun stopQueuedVoice(request: VoiceTurnAdmission) {
        viewModelScope.launch {
            try {
                durablePromptQueue?.stopVoiceRequest(request.chatId, request.requestId)?.let(::cancelVoiceRuns)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not confirm the queued turn stopped. Open text chat to check its status."
            }
        }
    }

    internal fun stopVoiceTurn(playingRunId: String?) {
        discardVoiceProposal()
        val request = _voiceAdmission.value?.takeIf { it.chatId == _chatRoom.value.id }
        val playingRun = playingRunId?.let { _agentRunsById.value[it] }
        val ownsPlayback = request != null &&
            (
                playingRunId in request.runIds ||
                    playingRun != null &&
                    playingRun.chatId == request.chatId &&
                    playingRun.userMessageId == request.userMessageId &&
                    playingRun.profileUid == request.profileUid
                )
        if (playingRunId != null && !ownsPlayback) {
            cancelVoiceRuns(setOf(playingRunId))
            return
        }
        if (request == null || request.stage == VoiceAdmissionStage.FAILED) return
        updateVoiceAdmission(request.copy(stage = VoiceAdmissionStage.FAILED, reason = "VOICE_TURN_STOPPED"))
        if (assistantJob != null) {
            assistantJob?.cancel()
            assistantJob = null
            consumeVoiceAssistantReply(request.requestId)
            return
        }
        voiceAttempt?.takeIf { it.requestId == request.requestId }?.let {
            it.stop()
            voicePreflightJob?.cancel()
            voicePreflightJob = null
        }
        queuedPrompts.removeAll { it.attempt.requestId == request.requestId }
        _queuedPromptCount.value = queuedPrompts.size
        cancelVoiceRuns(request.runIds.toSet() + listOfNotNull(playingRunId))
        if (request.runIds.isEmpty()) stopQueuedVoice(request)
    }

    private fun voiceLearningReceipt(request: VoiceTurnAdmission): ReplyPredictionSession.Receipt? {
        val room = _chatRoom.value
        if (request.chatId != room.id || room.ephemeralQuestions() || voiceReplyPolicy.translationOnly || isGenerationBusy()) return null
        val history = _groupedMessages.value
        val answer = history.assistantMessages.lastOrNull()?.singleOrNull { it.platformType == request.profileUid } ?: return null
        val source = clarificationSource(history.userMessages.lastOrNull(), listOf(answer), 0, false, _agentRunsById.value, forPrediction = true) ?: return null
        return replyPredictions?.transcript(source)
    }

    private fun voiceTrace(request: VoiceTurnAdmission, text: String, learning: ReplyPredictionSession.Receipt?) = dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace(
        requestId = request.requestId,
        voiceResponsePolicy = voiceReplyPolicy,
        voicePortuguesePlayback = voicePortuguesePlayback?.validated(voiceReplyPolicy),
        onOutcome = { reason ->
            if (_voiceAdmission.value?.requestId == request.requestId && _voiceAdmission.value?.reason != "VOICE_TURN_STOPPED") {
                if (reason == "DURABLY_QUEUED" && durablePromptQueue != null) learning?.queued(durablePromptQueue, request.requestId)
                updateVoiceAdmission(
                    request.copy(
                        stage = if (reason in setOf("DURABLY_QUEUED", "SESSION_QUEUED")) VoiceAdmissionStage.QUEUED else VoiceAdmissionStage.FAILED,
                        reason = reason
                    )
                )
            }
        },
        onAccepted = { ids, chatId, messageId ->
            if (_voiceAdmission.value?.requestId == request.requestId && chatId == request.chatId && _voiceAdmission.value?.reason != "VOICE_TURN_STOPPED") {
                if (question.text.toString() == text) question.clearText()
                learning?.saved(chatId, messageId)
                updateVoiceAdmission(request.copy(stage = VoiceAdmissionStage.ACCEPTED, userMessageId = messageId, runIds = ids))
            }
        }
    )

    private fun observeVoiceAdmission() {
        viewModelScope.launch {
            _voiceAdmission.collectLatest { request ->
                if (request?.stage != VoiceAdmissionStage.QUEUED) return@collectLatest
                durablePromptQueue?.observeRequest(request.chatId, request.requestId)?.collect { prompt ->
                    if (_voiceAdmission.value != request) return@collect
                    if (prompt == null) {
                        updateVoiceAdmission(request.copy(stage = VoiceAdmissionStage.FAILED, reason = "QUEUED_TURN_REMOVED"))
                    } else if (prompt.userMessageId != null) {
                        updateVoiceAdmission(request.copy(stage = VoiceAdmissionStage.ACCEPTED, userMessageId = prompt.userMessageId))
                    }
                }
            }
        }
        viewModelScope.launch {
            combine(_voiceAdmission, _agentRunsById) { admission, runs -> admission to runs }.collect { (request, runs) ->
                if (request?.stage == VoiceAdmissionStage.ACCEPTED && request.runIds.isEmpty()) {
                    val match = runs.values.singleOrNull { it.chatId == request.chatId && it.userMessageId == request.userMessageId && it.profileUid == request.profileUid }
                    if (match != null) updateVoiceAdmission(request.copy(runIds = listOf(match.runId)))
                }
            }
        }
    }

    val featureSettings: StateFlow<dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings> =
        settingRepository.observeFeatureSettings()
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings()
            )

    fun setGatewayLocalOnly(uid: String, enabled: Boolean) {
        val profile = _platformsInApp.value.singleOrNull { it.uid == uid } ?: return
        viewModelScope.launch {
            try {
                val key = dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey(uid, profile.apiUrl)
                settingRepository.mutateFeatureSettings { current ->
                    current.copy(localOnlyGatewayProfiles = if (enabled) current.localOnlyGatewayProfiles + (uid to key) else current.localOnlyGatewayProfiles - uid)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not save local-only inference. Check the profile before sending."
            }
        }
    }

    val nextMessageProfileUid = savedStateHandle.getStateFlow<String?>("nextMessageProfileUid", null)

    fun selectNextMessageProfile(uid: String?) {
        if (uid != null && (_chatRoom.value.conversationMode == ConversationMode.COMBINED || uid !in _activePlatformUids.value || uid in _disabledPlatformUids.value || _platformsInApp.value.none { it.uid == uid && it.enabled })) return
        savedStateHandle["nextMessageProfileUid"] = uid
    }

    private data class QueuedPrompt(
        val text: String,
        val attachments: List<ChatAttachmentDraft>,
        val profileUid: String? = null,
        val tools: ChatMcpToolConfig,
        val githubModel: String?,
        val attempt: dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace
    )
    private val queuedPrompts = ArrayDeque<QueuedPrompt>()
    private val _pendingPrompts = MutableStateFlow<List<dev.chungjungsoo.gptmobile.data.queue.PendingPrompt>>(emptyList())
    val followUpProgress = dev.chungjungsoo.gptmobile.data.queue.FollowUpProgressStore.state
    val pendingPrompts = kotlinx.coroutines.flow.combine(_pendingPrompts, followUpProgress) { prompts, progress ->
        val merging = progress.values.filter { it.prompt.chatId == _chatRoom.value.id && it.phase == dev.chungjungsoo.gptmobile.data.queue.FollowUpPhase.MERGING }.map { it.prompt }
        (prompts + merging).distinctBy { it.id }.sortedBy { it.position }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private var queueSubmissionPending: Boolean
        get() = SendPreparation.QUEUE_SAVE in _sendPreparation.value
        set(value) = updateSendPreparation(SendPreparation.QUEUE_SAVE, value)
    private val _queuedPromptCount = MutableStateFlow(0)
    val queuedPromptCount = _queuedPromptCount.asStateFlow()
    private val _disabledPlatformUids = MutableStateFlow<Set<String>>(emptySet())
    val disabledPlatformUids = _disabledPlatformUids.asStateFlow()
    private var lastAutoTitleUserTurnCount = 0
    private var autoTitleGenerationInFlight = false
    private val combinedSynthesisMessages = mutableSetOf<Int>()
    private val combinedSynthesisAttempts = CombinedSynthesisGate()
    private var pendingRunDispatches = 0
    private var pendingMessageGrouping = 0
    private val platformMembershipMutex = Mutex()

    // Keep instance state above startup: Main.immediate can run collectors and
    // restoration inline, before the constructor returns. Later initializers can
    // otherwise expose null backing fields or reset flags already set by recovery.
    private var unlockingAllTools = false

    val pendingReplies = generationCompletionStore.items

    private val conversationDelegationMutex = Mutex()

    private val _reasoningAdmissionNotice = MutableStateFlow<dev.chungjungsoo.gptmobile.presentation.ui.setting.ReasoningAdmissionNotice?>(null)
    val reasoningAdmissionNotice = _reasoningAdmissionNotice.asStateFlow()
    private val selectedGatewayModels = dev.chungjungsoo.gptmobile.data.context.GatewayModelSelectionController(modelPreparationRepository, viewModelScope)
    val gatewayModelPreparation = selectedGatewayModels.states
    fun recheckGatewayModel(profileUid: String) = selectedGatewayModels.recheck(profileUid)
    private var reasoningSendChecking: Boolean
        get() = SendPreparation.MODEL_CHECK in _sendPreparation.value
        set(value) = updateSendPreparation(SendPreparation.MODEL_CHECK, value)
    private var reasoningSendCheckJob: kotlinx.coroutines.Job? = null
    private var reasoningSendGeneration = 0L

    private val reasoningRecoveryGate = ReasoningRecoveryGate()
    private val _reasoningRecoveries = MutableStateFlow<Map<String, ReasoningRecoveryUiState>>(emptyMap())
    val reasoningRecoveries = _reasoningRecoveries.asStateFlow()
    private val reasoningRecoveryJobs = mutableMapOf<String, kotlinx.coroutines.Job>()
    private val reasoningRecoveryGenerations = mutableMapOf<String, String>()
    private val acceptedReasoningRecoverySettings = mutableMapOf<String, dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceSettings>()

    private val _combinedFailures = MutableStateFlow<List<CombinedProfileFailure>>(emptyList())
    private val combinedFailureCache = CombinedProfileFailureCache()
    val combinedFailures = _combinedFailures.asStateFlow()
    private val pendingCombinedRetries = mutableSetOf<String>()
    private val pendingResearchRecoveries = mutableSetOf<String>()
    private var reviewingCombinedPrimaryTurn: Int? = null
    private var reviewingCombinedFailureTurn: Int? = null

    private val _queuedJobInspection = MutableStateFlow<String?>(null)
    private val pendingJobChecks = mutableSetOf<String>()
    private var inspectionVersion = 0L
    val queuedJobInspection = _queuedJobInspection.asStateFlow()

    private val _branchNavigation = MutableStateFlow<Int?>(null)
    val branchNavigation = _branchNavigation.asStateFlow()
    private var branching = false
    val regenerateBranch = savedStateHandle.get<Boolean>("regenerate") ?: false
    private var branchResumed = false

    private var leavingConversation = false
    private var exitOwnsDiagnosticPrivacy = false

    private val initialChatLoad: kotlinx.coroutines.Job
    private var composerRestored = false
    private var modelsRestored = false
    private val draftMutex = Mutex()
    private val startupConfigurationMutex = Mutex()
    private val transcriptEditMutex = Mutex()

    init {
        observeVoiceAdmission()
        observeSelectedGatewayModels()
        viewModelScope.launch {
            combine(_platformsInApp, _chatPlatformModels, featureSettings, _chatToolConfig) { _, _, _, _ -> Unit }.collect {
                if (_reasoningRecoveries.value.isNotEmpty()) refreshCombinedFailures()
            }
        }
        viewModelScope.launch {
            combinedCollectionDecisions?.load()
            combinedCollectionDecisions?.decisions?.collect { refreshCombinedFailures() }
        }
        val roomLoad = fetchChatRoom()
        viewModelScope.launch {
            combine(
                _chatRoom.distinctUntilChangedBy { listOf(it.id, it.isTemporary, it.parentChatId, it.branchMessageId, it.activePlatform, it.conversationMode) },
                _enabledPlatformsInApp,
                nextMessageProfileUid
            ) { _, _, _ -> Unit }.collectLatest {
                memoryPreview?.clear()
            }
        }
        durablePromptQueue?.let { queue ->
            viewModelScope.launch {
                kotlinx.coroutines.flow.combine(_chatRoom, queue.gatewayStates) { room, states -> states[room.id] }
                    .collect { _gatewayQueueState.value = it }
            }
            viewModelScope.launch {
                _chatRoom.collectLatest { room ->
                    if (room.id > 0) {
                        _disabledPlatformUids.value = queue.pausedProfiles(room.id)
                        queue.observe(room.id).collect { entries ->
                            _pendingPrompts.value = entries
                            _queuedPromptCount.value = entries.size
                            if (entries.isNotEmpty()) markStartupTurnAccepted(room.id)
                        }
                    }
                }
            }
            queue.start()
        }
        initialChatLoad = viewModelScope.launch {
            roomLoad.join()
            if (_roomLoadError.value == null) {
                fetchEnabledPlatformsInApp().join()
                if (chatRoomId == 0) {
                    _isLoaded.value = true
                } else {
                    // The Room observer owns the initial transcript and subsequent live updates.
                    combine(_isLoaded, _roomLoadError) { loaded, error -> loaded || error != null }.first { it }
                }
                if (startupDestination && _roomLoadError.value == null) restoreStartupSelection()
            }
        }
        observePersistedMessages()
        observeAgentRuns()
        observeProviderWaitDeadlines()
        observeToolEvents()
        observeAgentNotices()
        observeGitHubDecisionAnswers()
        viewModelScope.launch {
            toolApprovals?.answers?.collect { recordAnswer(it.approval.previewQuestion(), it.choice) }
        }
        // Startup restores its profile and privacy lock before loading tools in restoreStartupSelection.
        if (!startupDestination) loadAvailableChatTools()
    }

    private fun observeSelectedGatewayModels() {
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.openConversation(diagnosticPrivacyOwner)
        viewModelScope.launch {
            combine(_chatRoom, featureSettings) { room, features ->
                room.id to features.conversationGateway[room.id].takeIf { room.conversationMode == ConversationMode.GATEWAY }
            }.distinctUntilChanged().collect { (chatId, selection) ->
                if (!leavingConversation && selection != null) gatewayModelLifecycle?.warm(chatId, selection)
            }
        }
        viewModelScope.launch {
            combine(_platformsInApp, _chatPlatformModels, _activePlatformUids, _disabledPlatformUids, nextMessageProfileUid) { profiles, models, active, paused, next ->
                profiles.filter { it.enabled && it.uid in active && it.uid !in paused && (next == null || it.uid == next) }
                    .mapNotNull { profile -> models[profile.uid]?.takeIf(String::isNotBlank)?.let { profile.copy(model = it) } }
            }.combine(_voiceRoomReady) { profiles, restored -> if (restored) profiles else emptyList() }
                .combine(_chatToolConfig) { profiles, tools -> profiles to tools }
                .combine(featureSettings) { (profiles, tools), settings ->
                    val ordinary = profiles.filterNot { dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.explicitlyExclusive(it, settings.gatewayExclusiveConnections) }
                    val modes = ordinary.associate { profile ->
                        val preference = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.capture(
                            profile.reasoning,
                            settings.profileReasoningPreferences[profile.uid],
                            settings.llamaReasoningModes[profile.uid]
                        )
                        val selected = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.forSlider(preference, tools.intelligenceEffort)
                        profile.uid to dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.forRequest(profile.reasoning, selected, conversationOverride = tools.reasoning)
                    }
                    Triple(ordinary, modes, settings.gatewayExclusiveChats.keys)
                }.combine(_chatRoom) { (profiles, modes, exclusiveChats), room ->
                    val eligible = room.id > 0 &&
                        !room.isTemporary &&
                        !room.privacyModeLocked &&
                        !room.privacyModeEnabled &&
                        room.conversationMode != ConversationMode.GATEWAY &&
                        room.id !in exclusiveChats
                    profiles.filter { eligible && it.uid in room.activePlatform } to modes
                }.distinctUntilChanged().collect { (profiles, modes) ->
                    if (!leavingConversation) {
                        dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.updateConversation(diagnosticPrivacyOwner, profiles.associate { it.uid to it.model })
                        selectedGatewayModels.update(profiles, modes)
                    }
                }
        }
        viewModelScope.launch {
            selectedGatewayModels.states.collect { states ->
                val notice = _reasoningAdmissionNotice.value ?: return@collect
                val current = _platformsInApp.value.singleOrNull { it.uid == notice.profileUid && it.enabled }?.let(::resolvePlatformModel)
                val state = states[notice.profileUid]?.takeIf { it.model == notice.model && current?.model == notice.model && it.observation?.requested == notice.requested } ?: return@collect
                if (notice.modelReadiness) {
                    _reasoningAdmissionNotice.value = notice.copy(
                        state = dev.chungjungsoo.gptmobile.presentation.ui.setting.ReasoningCapabilityUiState(
                            checking = state.busy,
                            observation = state.observation,
                            preparation = state
                        )
                    )
                }
            }
        }
    }

    /** The visible screen owns this observer; leaving it never cancels gateway execution. */
    suspend fun observeGatewayConversation(chatId: Int) {
        while (chatId > 0 && _chatRoom.value.id == chatId && !_chatRoom.value.isTemporary && !_chatRoom.value.privacyModeLocked && !_chatRoom.value.privacyModeEnabled && !leavingConversation) {
            // A stale transcript cursor or an offline conversation endpoint must
            // not starve independently saved job results.
            observeGatewayStep { withTimeoutOrNull(15_000L) { chatRepository.refreshGatewayConversation(chatId) } }
            observeGatewayStep { agentRunCoordinator.recoverInterruptedGatewayRuns() }
            if (!observeGatewayStep { refreshGatewayWriteBlocker(chatId) }) {
                if (_chatRoom.value.id == chatId) {
                    _gatewayWriteBlocker.value = "The original gateway binding could not be verified. Reconnect before sending; the saved conversation remains readable."
                }
            }
            delay(5_000)
        }
    }

    private suspend fun observeGatewayStep(read: suspend () -> Unit): Boolean = try {
        currentCoroutineContext().ensureActive()
        read()
        true
    } catch (_: Exception) {
        // A child request may time out independently. Leaving the screen always
        // cancels the entire observer, including subsequent reads.
        currentCoroutineContext().ensureActive()
        false
    }

    private suspend fun refreshGatewayWriteBlocker(chatId: Int): String? {
        val blocker = if (_chatRoom.value.id == chatId && _chatRoom.value.conversationMode == ConversationMode.GATEWAY) {
            val selected = featureSettings.value.conversationGateway[chatId]
            val profile = selected?.let { saved -> _platformsInApp.value.singleOrNull { it.uid == saved.profileUid } }
            when {
                selected == null || profile == null -> "The original Gateway profile binding is unavailable. The saved transcript remains readable; restore its original supported profile to queue new messages."
                _chatRoom.value.isTemporary || _activePlatformUids.value != listOf(selected.profileUid) || _chatPlatformModels.value[selected.profileUid] != selected.model -> "Restore this saved Gateway chat's original participant and model before queueing new messages."
                else -> selected.exclusiveRouteBlocker(featureSettings.value.gatewayExclusiveChats[chatId]) ?: selected.validate(profile)
            }
        } else if (chatId > 0 && !_chatRoom.value.isTemporary) {
            agentRunCoordinator.gatewayConversationWriteBlocker(chatId)
        } else {
            null
        }
        if (_chatRoom.value.id == chatId) _gatewayWriteBlocker.value = blocker
        return blocker
    }

    fun checkGatewayQueue() {
        val chatId = _chatRoom.value.id
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _attachmentNotice.value = durablePromptQueue?.checkGateway(chatId) ?: "Checking the saved Gateway job and queue."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "The original Gateway job could not be checked. Its saved input and outcome fence are retained."
            }
        }
    }

    fun cancelUnsubmittedGateway() {
        val chatId = _chatRoom.value.id
        viewModelScope.launch(Dispatchers.IO) {
            _attachmentNotice.value = if (durablePromptQueue?.cancelUnsubmittedGateway(chatId) == true) "The unsubmitted Gateway message was stopped." else "This message may already belong to a remote job. Use its existing Stop control and wait for the confirmed outcome."
        }
    }

    fun retryGatewayModelPreparation(runId: String) {
        val chatId = _chatRoom.value.id
        viewModelScope.launch(Dispatchers.IO) {
            _attachmentNotice.value = if (durablePromptQueue?.retryGatewayModelPreparation(chatId, runId) == true) {
                "Retrying preparation of this saved message's original Gateway model."
            } else {
                "This saved message changed or may already have a remote job. Check its existing job before retrying."
            }
        }
    }

    fun addMessage(userMessage: MessageV2) {
        _groupedMessages.update {
            it.copy(
                userMessages = it.userMessages + listOf(userMessage),
                assistantMessages = it.assistantMessages + listOf(
                    enabledPlatformsInChat.map { p -> MessageV2(chatId = _chatRoom.value.id, content = "", platformType = p) }
                )
            )
        }
        val initialIndex = batchReplyIndex(_groupedMessages.value.assistantMessages.lastOrNull().orEmpty(), 0, _activePlatformUids.value)
        _indexStates.update { it + initialIndex }
    }

    private suspend fun restoreStartupSelection() {
        val features = settingRepository.getFeatureSettings()
        val room = _chatRoom.value
        val persistedMode = when {
            room.id <= 0 -> null
            _chatToolConfig.value.github != null -> NewChatType.GITHUB
            _chatToolConfig.value.research != null -> NewChatType.RESEARCH
            room.conversationMode == ConversationMode.COMBINED -> NewChatType.COMBINED
            room.activePlatform.size > 1 -> NewChatType.MULTI_CHAT
            else -> NewChatType.SINGLE
        }
        val restored = StartupChatSelectionPolicy.restore(
            _platformsInApp.value.filter { it.enabled }.map { it.uid },
            features.lastChatProfileUids,
            savedStateHandle.get<String>("startupChatMode") ?: persistedMode?.name,
            savedStateHandle.get<List<String>>("startupProfileUids") ?: room.activePlatform.takeIf { room.id > 0 }
                ?: initialPlatformUids.takeIf { requestedConversationMode == ConversationMode.GATEWAY },
            privateShortcut = savedStateHandle.get<Boolean>("startupPrivate") == true,
            restoredPrivate = savedStateHandle.get<Boolean>("startupPrivacySelected"),
            persistedPrivate = (room.privacyModeLocked || room.privacyModeEnabled).takeIf { room.id > 0 }
        )
        _startupSelection.value = restored
        if (!_startupFirstTurnAccepted.value) applyStartupSelection(restored)
        rememberStartupSelection(restored)
        refreshStartupNotice(features)
        loadAvailableChatTools()
        refreshStartupNetworkRequirement()
        viewModelScope.launch {
            combine(settingRepository.observePlatformV2s(), settingRepository.observeFeatureSettings()) { profiles, current -> profiles.filter { it.compatibleType != ClientType.LITERT_LM || dev.chungjungsoo.gptmobile.RuntimePlugin.LOCAL.available } to current }
                .collect { (profiles, current) ->
                    if (_startupFirstTurnAccepted.value) return@collect
                    _platformsInApp.value = profiles
                    _enabledPlatformsInApp.value = profiles.filter { it.enabled }
                    refreshStartupNotice(current)
                }
        }
    }

    private fun startupCanEdit(): Boolean = startupDestination &&
        !leavingConversation &&
        _isLoaded.value &&
        StartupChatSelectionPolicy.canEdit(
            _startupSelection.value.ready,
            _startupFirstTurnAccepted.value,
            _sendPreparation.value.isNotEmpty(),
            isGenerationBusy(),
            _startupSelection.value.updating
        )

    /** Opening an existing empty draft from history bypasses the startup selection route. */
    fun setComposerPrivacy(enabled: Boolean) {
        if (startupDestination) {
            setStartupPrivacy(enabled)
            return
        }
        val room = _chatRoom.value
        val tools = _chatToolConfig.value
        if (leavingConversation ||
            !_isLoaded.value ||
            _sendPreparation.value.isNotEmpty() ||
            isGenerationBusy() ||
            room.id < 0 ||
            room.conversationMode !in setOf(ConversationMode.STANDARD, ConversationMode.COMBINED) ||
            !dev.chungjungsoo.gptmobile.data.privacy.PrivateWorkflowPolicy.supports(tools) ||
            _groupedMessages.value.userMessages.isNotEmpty() ||
            _pendingPrompts.value.isNotEmpty()
        ) {
            return
        }
        if (room.id == 0) {
            savedStateHandle["emptyDraftPrivate"] = enabled
            val updated = room.copy(privacyModeLocked = enabled)
            updateDiagnosticPrivacy(updated)
            _chatRoom.value = updated
            memoryPreview?.clear()
            loadAvailableChatTools()
            return
        }
        if (!enabled || room.privacyModeLocked || room.privacyModeEnabled) return
        updateSendPreparation(SendPreparation.STARTUP_CHECK, true)
        savedStateHandle["privacyLockPending"] = room.id
        memoryPreview?.clear()
        viewModelScope.launch {
            try {
                startupConfigurationMutex.withLock {
                    draftMutex.withLock {
                        val current = _chatRoom.value
                        check(current.id == room.id && !leavingConversation)
                        // The DAO checks for accepted turns inside the same transaction as the lock.
                        val saved = chatRepository.configureEmptyChat(current.copy(privacyModeLocked = true), _chatPlatformModels.value)
                        check(saved.id == room.id && saved.privacyModeLocked)
                        updateDiagnosticPrivacy(saved)
                        _chatRoom.value = saved
                        savedStateHandle.remove<Int>("privacyLockPending")
                        loadAvailableChatTools()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not save Privacy Mode. Retry the switch before sending. Your draft is kept."
            } finally {
                updateSendPreparation(SendPreparation.STARTUP_CHECK, false)
            }
        }
    }

    /** Protect immediately. A draft already allocated by autosave can only acquire a lock. */
    fun setStartupPrivacy(enabled: Boolean) {
        if (!startupCanEdit()) return
        val room = _chatRoom.value
        val previous = _startupSelection.value
        val next = StartupChatSelectionPolicy.choosePrivacy(previous, enabled, room.id > 0 && (room.privacyModeLocked || room.privacyModeEnabled))
        if (next.privacySelected == previous.privacySelected) return
        val protected = room.copy(privacyModeLocked = next.privacySelected)
        updateDiagnosticPrivacy(protected)
        _chatRoom.value = protected
        _startupSelection.value = next.copy(updating = room.id > 0)
        rememberStartupSelection(next)
        startupAdmissionRequestId = null
        startupGatewaySelection = null
        memoryPreview?.clear()
        refreshStartupNotice()
        loadAvailableChatTools()
        if (room.id <= 0) return
        viewModelScope.launch {
            try {
                startupConfigurationMutex.withLock {
                    // A queued exit waits for the same configuration mutex.
                    withContext(kotlinx.coroutines.NonCancellable) {
                        val saved = chatRepository.configureEmptyChat(protected, _chatPlatformModels.value)
                        require(saved.id == room.id && saved.privacyModeLocked)
                        updateDiagnosticPrivacy(saved)
                        _chatRoom.value = saved
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the private intent. The next Send must retry and confirm the durable lock.
                _startupSelection.update { it.copy(notice = "Privacy lock could not be saved. Send will retry before sharing any text.") }
            } finally {
                _startupSelection.update { it.copy(updating = false) }
            }
        }
    }

    fun chooseStartupMode(mode: NewChatType) {
        if (!startupCanEdit()) return
        if (mode !in availableNewChatTypes(featureSettings.value)) {
            _startupSelection.update { it.copy(notice = "This chat mode is unavailable. Enable its plugin first.") }
            return
        }
        updateStartupSelection(StartupChatSelectionPolicy.chooseMode(_startupSelection.value, mode))
    }

    fun selectStartupProfile(uid: String) {
        if (!startupCanEdit() || _platformsInApp.value.none { it.uid == uid && it.enabled }) return
        val next = StartupChatSelectionPolicy.chooseProfile(_startupSelection.value, uid)
        updateStartupSelection(next, uid.takeIf { it in next.profileUids })
    }

    fun removeUnavailableStartupProfiles() {
        if (!startupCanEdit()) return
        val current = _startupSelection.value
        val enabled = _platformsInApp.value.filter { it.enabled }.mapTo(mutableSetOf()) { it.uid }
        val next = StartupChatSelectionPolicy.removeUnavailable(current, enabled)
        if (next.profileUids != current.profileUids) updateStartupSelection(next)
    }

    private fun rememberStartupSelection(selection: StartupChatSelection) {
        savedStateHandle["startupPrivacySelected"] = selection.privacySelected
        savedStateHandle["startupChatMode"] = selection.mode.name
        savedStateHandle["startupProfileUids"] = selection.profileUids
    }

    private fun applyStartupSelection(selection: StartupChatSelection) {
        val selected = selection.profileUids
        val research = if (selection.mode == NewChatType.RESEARCH) {
            startupResearchSelection()
        } else {
            null
        }
        _chatToolConfig.update { config ->
            config.copy(
                research = research,
                intelligenceEffort = research?.effortPreset ?: config.intelligenceEffort,
                github = config.github.takeIf { selection.mode == NewChatType.GITHUB && selected.singleOrNull() == it?.mainProfileUid },
                combined = null
            )
        }
        val prior = _chatRoom.value
        val protected = prior.copy(privacyModeLocked = selection.privacySelected || prior.privacyModeLocked || prior.privacyModeEnabled)
        updateDiagnosticPrivacy(protected)
        _chatRoom.value = protected.copy(
            enabledPlatform = selected,
            activePlatform = selected,
            conversationMode = selection.mode.executionMode(selected.size),
            combinedPrimaryUid = selected.firstOrNull().takeIf { selection.mode.executionMode(selected.size) == ConversationMode.COMBINED }
        )
        applyChatPlatformState(_chatRoom.value)
        _chatPlatformModels.update { existing ->
            selected.associateWith { uid -> existing[uid] ?: _platformsInApp.value.firstOrNull { it.uid == uid }?.model.orEmpty() }
        }
        savedStateHandle["nextMessageProfileUid"] = null
        startupAdmissionRequestId = null
        startupDraftSaveFailure = null
    }

    private fun startupResearchSelection(): dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection {
        val intent = _chatToolConfig.value.research ?: savedStateHandle.get<String>("startupResearchSelection")?.let { saved ->
            runCatching { kotlinx.serialization.json.Json.decodeFromString<dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection>(saved) }.getOrNull()
        } ?: return dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection(
            scope = dev.chungjungsoo.gptmobile.data.model.ResearchContentScope.WEB_ONLY
        ).withEffortPreset(IntelligenceEffort.BALANCED)
        // Choosing Research starts it. Restoring a draft or changing participants
        // preserves the toggle, including the legacy zero-depth off state.
        val enteringResearch = _startupSelection.value.mode != NewChatType.RESEARCH
        return intent.forResearchEditor(IntelligenceEffort.BALANCED.takeIf { intent.depth <= 0 })
            .copy(researchToggle = enteringResearch || intent.researchToggle && intent.depth > 0)
    }

    private fun updateStartupSelection(next: StartupChatSelection, lastSelectedUid: String? = null) {
        val previous = _startupSelection.value
        val previousRoom = _chatRoom.value
        val previousModels = _chatPlatformModels.value
        var configuredRoom: ChatRoomV2? = null
        var draftConfigured = false
        var selectionApplied = false
        _startupSelection.value = previous.copy(updating = true, notice = null)
        viewModelScope.launch {
            try {
                startupConfigurationMutex.withLock {
                    if (leavingConversation) return@withLock
                    val nextRoom = previousRoom.copy(
                        enabledPlatform = next.profileUids,
                        activePlatform = next.profileUids,
                        conversationMode = next.mode.executionMode(next.profileUids.size),
                        combinedPrimaryUid = next.profileUids.firstOrNull().takeIf { next.mode.executionMode(next.profileUids.size) == ConversationMode.COMBINED }
                    )
                    if (previousRoom.id > 0) {
                        configuredRoom = chatRepository.configureEmptyChat(nextRoom, previousModels)
                        draftConfigured = true
                    }
                    val nextResearch = if (next.mode == NewChatType.RESEARCH) {
                        startupResearchSelection()
                    } else {
                        null
                    }
                    val keepGitHub = next.mode == NewChatType.GITHUB && next.profileUids.singleOrNull() == _chatToolConfig.value.github?.mainProfileUid
                    val updatedFeatures = settingRepository.mutateFeatureSettings { current ->
                        val selected = (listOfNotNull(lastSelectedUid) + next.profileUids).distinct()
                        current.copy(
                            lastChatProfileUids = selected.ifEmpty { current.lastChatProfileUids },
                            conversationGateway = if (previousRoom.id > 0) current.conversationGateway - previousRoom.id else current.conversationGateway,
                            conversationGitHub = if (previousRoom.id > 0 && !keepGitHub) current.conversationGitHub - previousRoom.id else current.conversationGitHub,
                            conversationResearch = if (previousRoom.id > 0) {
                                nextResearch?.let { current.conversationResearch + (previousRoom.id to it) } ?: (current.conversationResearch - previousRoom.id)
                            } else {
                                current.conversationResearch
                            },
                            researchChatIds = if (previousRoom.id > 0) {
                                if (nextResearch != null) current.researchChatIds + previousRoom.id else current.researchChatIds - previousRoom.id
                            } else {
                                current.researchChatIds
                            }
                        )
                    }
                    // Only unaccepted optimistic rows can exist while these controls are editable.
                    _groupedMessages.value = GroupedMessages()
                    _indexStates.value = emptyList()
                    configuredRoom?.let {
                        require(!next.privacySelected || it.privacyModeLocked)
                        updateDiagnosticPrivacy(it)
                        _chatRoom.value = it
                    }
                    val effective = next.copy(privacySelected = next.privacySelected || _chatRoom.value.privacyModeLocked || _chatRoom.value.privacyModeEnabled)
                    applyStartupSelection(effective)
                    startupGatewaySelection = null
                    _startupSelection.value = effective.copy(updating = false)
                    rememberStartupSelection(effective)
                    refreshStartupNotice(updatedFeatures)
                    loadAvailableChatTools()
                    selectionApplied = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (draftConfigured) {
                    try {
                        chatRepository.configureEmptyChat(previousRoom, previousModels)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A concurrent accepted turn must never be rolled back or erased.
                    }
                }
                _startupSelection.value = previous.copy(notice = "Could not save this selection. Your message and attachments are kept. Try again.")
            } finally {
                _startupSelection.update { it.copy(updating = false) }
            }
            if (selectionApplied) refreshStartupNetworkRequirement()
        }
    }

    private suspend fun refreshStartupNetworkRequirement() {
        try {
            updateLocalNetworkRequirement(_platformsInApp.value)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _startupSelection.update { it.copy(notice = "Could not check this profile's local network access. Review the connection before sending.") }
        }
    }

    private fun refreshStartupNotice(features: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings = featureSettings.value) {
        val selection = _startupSelection.value
        val profiles = _platformsInApp.value.filter { it.enabled }.associateBy { it.uid }
        val blocker = startupSelectionBlocker(selection, profiles, features, _chatToolConfig.value)
        _startupSelection.update { it.copy(notice = blocker) }
    }

    /** Preview and send share local checks. Provider retention checks never disable masked text. */
    internal fun startupSelectionBlocker(
        selection: StartupChatSelection,
        profiles: Map<String, PlatformV2>,
        features: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings,
        tools: ChatMcpToolConfig
    ): String? {
        if (selection.privacySelected) {
            if (privacyMode == null) return "Local masking is unavailable. Your draft stays on this device."
            val requiresQueue = selection.profileUids.any { uid ->
                profiles[uid]?.let { dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.requiresGatewayOwnership(it, features.gatewayExclusiveConnections) } == true
            }
            if (requestedConversationMode == ConversationMode.GATEWAY || requiresQueue) {
                return "Private chats require a direct text profile. Gateway job queues are unavailable."
            }
        }
        val workspaceReady = tools.github?.let { github ->
            github.mainProfileUid == selection.profileUids.singleOrNull() &&
                features.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(github.connectionUid))
        } == true
        return StartupChatSelectionPolicy.blocker(selection, profiles.keys, availableNewChatTypes(features).toSet(), workspaceReady) { uid ->
            val profile = profiles.getValue(uid)
            val research = tools.research ?: return@blocker "Choose your Research options before sending."
            dev.chungjungsoo.gptmobile.data.model.researchReadinessReason(research, features, uid, !profile.disableAllTools && !profile.disableRemoteTools)
                ?.let { reason -> "${profile.name}: $reason" }
        }
    }

    /** The picker supplies an observed workspace; live profile, connection and plugin checks still own admission. */
    fun bindStartupGitHub(context: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext) {
        if (!startupCanEdit()) return
        val selection = _startupSelection.value
        if (selection.privacySelected || selection.mode != NewChatType.GITHUB || selection.profileUids.singleOrNull() != context.mainProfileUid) return
        _startupSelection.update { it.copy(updating = true) }
        viewModelScope.launch {
            try {
                startupConfigurationMutex.withLock {
                    if (leavingConversation) return@withLock
                    val features = settingRepository.getFeatureSettings()
                    val profile = settingRepository.fetchPlatformV2s().singleOrNull { it.uid == context.mainProfileUid && it.enabled }
                    require(profile != null) { "The selected AI profile is unavailable." }
                    require(!settingRepository.providerActivationRequired(profile)) { "Review this AI profile's data policy before continuing." }
                    validateStartupGitHub(context, features)
                    var room = _chatRoom.value
                    if (room.id == 0) {
                        room = ensureStartupDraft()
                    }
                    val roomId = room.id
                    settingRepository.mutateFeatureSettings { current ->
                        require(current.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB) && current.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(context.connectionUid))) { "The selected GitHub connection is unavailable." }
                        current.copy(conversationGitHub = current.conversationGitHub + (roomId to context))
                    }
                    _chatToolConfig.update { it.copy(github = context, research = null) }
                    checkpointComposer()
                    refreshStartupNotice(features)
                    updateLocalNetworkRequirement(_platformsInApp.value)
                    loadAvailableChatTools()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _startupSelection.update { it.copy(notice = failure.message ?: "Could not open this repository. Your draft is kept.") }
            } finally {
                _startupSelection.update { it.copy(updating = false) }
            }
        }
    }

    private suspend fun validateStartupGitHub(context: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext, features: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings) {
        require(features.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB)) { "Enable GitHub in Plugins & Tools." }
        require(features.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(context.connectionUid))) { "The selected GitHub connection is disabled." }
        require(toolConnectionRepository.getConnection(context.connectionUid)?.type == ToolConnectionType.GITHUB) { "The selected GitHub account is unavailable. Choose a connection again." }
        require(context.mainProfileUid == _startupSelection.value.profileUids.singleOrNull()) { "The selected AI profile changed. Choose the repository again." }
    }

    /** Images are separate local turns. Never inject their bytes or prompts into later text requests. */
    internal suspend fun prepareStudioRoom(): ChatRoomV2 = startupConfigurationMutex.withLock {
        check(_isLoaded.value && !leavingConversation && _roomLoadError.value == null && _sendPreparation.value.isEmpty()) { "Wait for this chat to finish loading." }
        if (startupDestination && !_startupFirstTurnAccepted.value) {
            check(startupCanEdit() && _startupSelection.value.profileUids.isNotEmpty()) { "Choose a chat profile first." }
        }
        draftMutex.withLock {
            if (_chatRoom.value.id > 0) _chatRoom.value else ensureStartupDraft()
        }
    }

    internal fun studioAccepted(roomId: Int, title: String) {
        val room = _chatRoom.value
        if (room.id != roomId || leavingConversation) return
        markStartupTurnAccepted(roomId)
        if (!room.privacyModeEnabled &&
            !room.privacyModeLocked &&
            !room.isTemporary &&
            !room.isTitleCustomized &&
            _groupedMessages.value.userMessages.isEmpty() &&
            (room.title.isBlank() || room.title == "Untitled Chat")
        ) {
            val name = title.lineSequence().firstOrNull()?.trim()?.take(64).orEmpty().ifEmpty { "Image Studio" }
            _chatRoom.update { it.copy(title = name) }
            viewModelScope.launch { chatRepository.updateChatTitle(room, name, isCustomized = false) }
        }
    }

    private fun markStartupTurnAccepted(roomId: Int) {
        if (!startupDestination || roomId <= 0) return
        savedStateHandle["startupChatRoomId"] = roomId
        savedStateHandle["startupFirstTurnAccepted"] = true
        _startupFirstTurnAccepted.value = true
    }

    private fun encodeDraftAttachments(room: ChatRoomV2, attachments: List<ChatAttachment>): String {
        if (room.privacyModeLocked || room.privacyModeEnabled || localExtractionOnly()) return "[]"
        val saved = if (room.isTemporary) {
            attachments.map { it.copy(extractedText = null, extractionNote = null, providerRefs = emptyList()) }
        } else {
            attachments
        }
        return kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ChatAttachment.serializer()), saved.filterNot { it.localFilePath in privatePhotoPaths })
    }

    /** Keep arbitrarily sized text and extracted attachment content in encrypted Room, not a saved-state Bundle. */
    private suspend fun ensureStartupDraft(text: String = question.text.toString(), attachments: List<ChatAttachment> = _selectedAttachments.value.mapNotNull { it.attachment }): ChatRoomV2 {
        val current = _chatRoom.value
        if (current.id > 0) return current
        val encoded = encodeDraftAttachments(current, attachments)
        // Commit and ownership handoff are indivisible even when navigation cancels this ViewModel.
        // The independent exit worker can then save or remove the exact allocated draft.
        val room = withContext(kotlinx.coroutines.NonCancellable) {
            chatRepository.configureEmptyChat(
                current.copy(draftText = text.takeUnless { current.isTemporary }, draftAttachments = encoded, draftUpdatedAt = currentTimeStamp.takeUnless { current.isTemporary }),
                _chatPlatformModels.value
            ).also { created ->
                require(created.id > 0) { "Could not save the new conversation draft." }
                withContext(Dispatchers.Main.immediate) {
                    if (leavingConversation) conversationExitWork.bindAllocatedDraft(current.id, created.id)
                    check(!current.privacyModeLocked || created.privacyModeLocked) { "The privacy lock could not be saved. Your draft is kept." }
                    savedStateHandle["startupChatRoomId"] = created.id
                    updateDiagnosticPrivacy(created)
                    _chatRoom.value = created
                    // Promote only the destination. The report still belongs to its original chat.
                    pendingResearchContinuation = pendingResearchContinuation?.takeUnless { restrictedRecheck() }
                        ?.allocated(current.id, created.id)
                }
            }
        }
        _combinedConversationIdentity.value = settingRepository.ensureConversationIdentity(room.id, _combinedConversationIdentity.value)
        withContext(Dispatchers.Main.immediate) { savedStateHandle["combinedConversationIdentity"] = _combinedConversationIdentity.value }
        persistStartupDraftPreferences(room)
        return room
    }

    private suspend fun persistStartupDraftPreferences(room: ChatRoomV2) {
        val config = _chatToolConfig.value
        settingRepository.mutateFeatureSettings { currentFeatures ->
            var next = currentFeatures.copy(
                conversationResearch = config.research?.let { currentFeatures.conversationResearch + (room.id to it) } ?: currentFeatures.conversationResearch,
                researchChatIds = if (_startupSelection.value.mode == NewChatType.RESEARCH) currentFeatures.researchChatIds + room.id else currentFeatures.researchChatIds,
                conversationReasoning = config.reasoning?.let { currentFeatures.conversationReasoning + (room.id to it) } ?: currentFeatures.conversationReasoning,
                conversationDelegation = config.delegation?.let { currentFeatures.conversationDelegation + (room.id to it) } ?: currentFeatures.conversationDelegation
            )
            if (!room.isTemporary) {
                next = dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycle.saveComposerSettings(
                    next,
                    room.id,
                    _combinedConversationIdentity.value,
                    config.intelligenceEffort,
                    config.answerDetail
                )
            }
            next
        }
    }

    private val _promptDelivery = MutableStateFlow<PromptDelivery?>(null)
    internal val promptDelivery = _promptDelivery.asStateFlow()

    private val _draftQuestion = MutableStateFlow<DraftQuestion?>(null)
    internal val draftQuestion = _draftQuestion.asStateFlow()

    internal fun dismissDraftQuestion(offer: DraftQuestion) {
        _draftQuestion.compareAndSet(offer, null)
    }

    private fun questionBlocked(): Boolean {
        val chatId = _chatRoom.value.id
        return gitHubApprovalPending ||
            _pendingFreeToolConsent.value != null ||
            pendingDelegationRecovery.value.any { it.chatId == chatId } ||
            pendingToolApprovals.value.any { _agentRunsById.value[it.runId]?.chatId == chatId } ||
            mcpInteractions?.pending?.value?.any { request -> request.runId?.let { _agentRunsById.value[it]?.chatId } == chatId } == true ||
            gitHubDecisions?.decisions?.value?.any { it.chatId == chatId && (it.requiresAnswer || it.awaitingDelivery) } == true ||
            agentRunCoordinator.activeRuns.value.values.any { it.chatId == chatId } ||
            pendingPrompts.value.isNotEmpty()
    }

    /** Research must resolve the original brief before the plan is reviewed and approved. */
    internal fun offerDraftQuestion(voice: Boolean, beforeResearchReview: Boolean = false): Boolean {
        val config = _chatToolConfig.value
        val research = researchPanelsVisible(true, config)
        if (research != beforeResearchReview ||
            _sendPreparation.value.isNotEmpty() ||
            _selectedAttachments.value.isNotEmpty() ||
            _promptDelivery.value != null ||
            _queuedPromptCount.value != 0 ||
            _gatewayQueueState.value != null ||
            newerHistoryAvailable.value ||
            isGenerationBusy() ||
            questionBlocked() ||
            (voice && voiceReplyPolicy.translationOnly) ||
            config.voiceResponsePolicy?.translationOnly == true ||
            config.photoTextOnly ||
            config.githubDraftRepair != null ||
            savedStateHandle.get<Boolean>("photoTextOnly") == true
        ) {
            return false
        }
        val text = question.text.toString()
        if (continuationFor(text) != null) return false
        val frequency = featureSettings.value.questionFrequency
        val preference = draftClarification(
            text,
            frequency,
            firstTurn = _groupedMessages.value.userMessages.isEmpty(),
            workspace = config.github != null,
            research = research
        ) ?: return false
        if (!preference.prompt.hasVisibleChoices()) return false
        if (_draftQuestion.value?.let { it.voice == voice && it.draft == text && it.stillCurrent() } == true) return true
        val selection = captureSendSelection()
        val previous = _groupedMessages.value.userMessages.lastOrNull()
        val spokenPolicy = voiceReplyPolicy
        _draftQuestion.value = DraftQuestion(_chatRoom.value.id, text, preference, voice, beforeResearchReview) {
            selection() &&
                (!voice || voiceReplyPolicy == spokenPolicy) &&
                continuationFor(text) == null &&
                featureSettings.value.questionFrequency == frequency &&
                _groupedMessages.value.userMessages.lastOrNull() == previous &&
                !newerHistoryAvailable.value
        }
        return true
    }

    internal fun chooseDraftQuestion(offer: DraftQuestion, indices: List<Int>?, custom: String = "", onReview: (() -> Unit)? = null) {
        if (offer.beforeResearchReview != (onReview != null)) return
        val choice = indices?.let { offer.preference.prompt.choiceText(it, custom) ?: return }
        if (!_draftQuestion.compareAndSet(offer, null)) return
        if (!offer.stillCurrent() ||
            isGenerationBusy() ||
            _gatewayQueueState.value != null ||
            _queuedPromptCount.value != 0 ||
            _sendPreparation.value.isNotEmpty() ||
            questionBlocked()
        ) {
            _attachmentNotice.value = "Your draft or chat settings changed. Review and send again."
            return
        }
        if (choice != null) {
            question.edit { append("\n\n${offer.preference.field}: $choice") }
        }
        if (onReview != null) {
            onReview()
            return
        }
        // A preference can refine the prompt, never stand in for a native GitHub design command.
        submitComposer(if (offer.voice) voiceReplyPolicy else null, fromSuggestion = choice != null)
    }

    /** A text-only override belongs to one unchanged draft, workspace, account and profile. */
    internal fun missingGitHubAttachment(voice: Boolean): GitHubAttachmentReminder? {
        if (_chatToolConfig.value.github == null || _selectedAttachments.value.isNotEmpty()) return null
        val draft = question.text.toString()
        if (!mentionsMissingGitHubAttachment(draft)) return null
        val current = captureSendSelection()
        fun stillCurrent(): Boolean {
            if (current()) return true
            _attachmentNotice.value = "Your draft or chat settings changed. Review and try again."
            return false
        }
        return GitHubAttachmentReminder(
            draft = draft,
            attach = { uri -> if (stillCurrent()) importChatFile(uri) },
            sendWithoutFile = { if (stillCurrent()) requestComposerSend(voice) }
        )
    }

    /** Typed sends (including the IME and accessibility actions) all enter here after permissions. */
    internal fun requestComposerSend(voice: Boolean) {
        if (_sendPreparation.value.isNotEmpty()) return
        val text = question.text.toString()
        val attachments = _selectedAttachments.value
        if (text.isBlank() && attachments.isEmpty()) return
        val control = attachments.isEmpty() && ConversationSteering.from(text) in setOf(ConversationSteering.STATUS, ConversationSteering.CANCEL)
        if (control || !isGenerationBusy() && _gatewayQueueState.value?.state != GatewayQueuedState.RUNNING) {
            _promptDelivery.value = null
            if (!control && offerDraftQuestion(voice)) return
            _draftQuestion.value = null
            if (voice) askVoiceQuestion() else askQuestion()
            return
        }
        val room = _chatRoom.value
        // Native design implementation needs its own tracked user message and approval scope.
        val implementation = attachments.isEmpty() &&
            savedStateHandle.get<Boolean>("photoTextOnly") != true &&
            _chatToolConfig.value.github != null &&
            dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.implementationCommand(text) != null
        val designs = if (implementation) currentGitHubDesigns() else emptyMap()
        val target = currentFollowUpTarget(voice)
        val restriction = when {
            room.privacyModeLocked || room.privacyModeEnabled -> PromptDelivery.Restriction.PRIVATE
            attachments.isNotEmpty() -> PromptDelivery.Restriction.ATTACHMENTS
            !featureSettings.value.queuedFollowUps -> PromptDelivery.Restriction.DISABLED
            target == null ||
                designs.isNotEmpty() ||
                text.length > 3000 ||
                CurrentRequestContract.from(text).conversational -> PromptDelivery.Restriction.SEPARATE_TURN
            else -> null
        }
        _draftQuestion.value = null
        val selection = captureSendSelection()
        val spokenPolicy = voiceReplyPolicy
        val playback = voicePortuguesePlayback
        _promptDelivery.value = PromptDelivery(room.id, voice, target, restriction, text) {
            selection() &&
                (!implementation || designs == currentGitHubDesigns()) &&
                (!voice || (voiceReplyPolicy == spokenPolicy && voicePortuguesePlayback == playback))
        }
    }

    internal fun dismissPromptDelivery(choice: PromptDelivery) {
        _promptDelivery.compareAndSet(choice, null)
    }

    internal fun choosePromptDelivery(choice: PromptDelivery, followUp: Boolean) {
        // Exit animations, repeated taps and a retired dialog must never dispatch twice.
        if (!_promptDelivery.compareAndSet(choice, null)) return
        if (!choice.canQueue || !choice.stillCurrent()) {
            _attachmentNotice.value = "Your draft or chat settings changed. Review and send again."
            return
        }
        val target = choice.followUpRunId.takeIf { followUp }
        if (followUp && (!choice.canFollowUp || target == null || currentFollowUpTarget(choice.voice) != target)) {
            _attachmentNotice.value = "That answer has finished. Your draft is ready to send."
            return
        }
        submitComposer(
            if (choice.voice) voiceReplyPolicy else null,
            SendChecks(followUpRunId = target, queueRequested = !followUp && durablePromptQueue != null)
        )
    }

    private fun currentFollowUpTarget(voice: Boolean): String? {
        if (!featureSettings.value.queuedFollowUps || durablePromptQueue == null) return null
        val selected = nextMessageProfileUid.value ?: _activePlatformUids.value.singleOrNull() ?: return null
        if (selected !in _activePlatformUids.value || selected in _disabledPlatformUids.value) return null
        val profile = _platformsInApp.value.singleOrNull { it.uid == selected } ?: return null
        return liveFollowUpTarget(
            _chatRoom.value,
            voice,
            resolvePlatformModel(profile),
            _chatToolConfig.value.intelligenceEffort,
            agentRunCoordinator.activeRuns.value.values,
            _agentRunsById.value
        )
    }

    fun askQuestion() = submitComposer(null)

    /** Typed input in a voice conversation uses the same durable admission as the normal composer. */
    fun askVoiceQuestion() = submitComposer(voiceReplyPolicy)

    private fun submitComposer(
        voiceResponsePolicy: dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy?,
        checks: SendChecks = SendChecks(),
        fromSuggestion: Boolean = false
    ) {
        // The first tap owns its frozen draft and resumes after admission.
        // Keyboard/accessibility taps can arrive before Compose disables Send.
        if (_sendPreparation.value.isNotEmpty()) return
        if (savedStateHandle.get<Int>("privacyLockPending") == _chatRoom.value.id && !_chatRoom.value.privacyModeLocked) {
            _attachmentNotice.value = "Retry the Privacy Mode switch before sending. Your draft is kept."
            return
        }
        val room = _chatRoom.value
        val learning = if (!fromSuggestion &&
            !room.ephemeralQuestions() &&
            voiceResponsePolicy?.translationOnly != true &&
            !checks.queueRequested &&
            checks.followUpRunId == null &&
            _selectedAttachments.value.isEmpty() &&
            savedStateHandle.get<Boolean>("photoTextOnly") != true &&
            !isGenerationBusy()
        ) {
            replyPredictions?.capture(room.id)
        } else {
            null
        }
        val requestId = java.util.UUID.randomUUID().toString()
        val attempt = dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace(
            requestId = requestId,
            voiceResponsePolicy = voiceResponsePolicy,
            voicePortuguesePlayback = voicePortuguesePlayback?.validated(voiceResponsePolicy),
            onAccepted = { _, chat, message -> learning?.saved(chat, message) },
            onOutcome = { reason ->
                if (reason == "DURABLY_QUEUED" && room.conversationMode == ConversationMode.GATEWAY && durablePromptQueue != null) {
                    learning?.queued(durablePromptQueue, requestId)
                }
            }
        )
        val questionText = question.text.toString()
        val hasReadyAttachments = _selectedAttachments.value.any { it.status == ChatAttachmentDraft.Status.Ready }
        val hasPreparingAttachments = _selectedAttachments.value.any { it.status == ChatAttachmentDraft.Status.Preparing }
        if (questionText.isBlank() && !hasReadyAttachments && !hasPreparingAttachments) {
            attempt.finish("EMPTY_INPUT")
            return
        }
        if (_selectedAttachments.value.any { it.status == ChatAttachmentDraft.Status.Failed }) {
            _attachmentNotice.update { "Remove failed attachments before sending." }
            attempt.finish("ATTACHMENT_FAILED")
            return
        }

        if (hasPreparingAttachments) {
            // Do not accept a half-prepared submission or clear a newer composer draft.
            _attachmentNotice.value = "Preparing attachments. Your draft is kept until they are ready."
            attempt.finish("ATTACHMENT_PREPARING")
            return
        }

        val attachments = _selectedAttachments.value
        if (!initialChatLoad.isCompleted) {
            updateSendPreparation(SendPreparation.ROOM_LOAD, true)
            viewModelScope.launch {
                try {
                    initialChatLoad.join()
                    if (leavingConversation || question.text.toString() != questionText || attachments != _selectedAttachments.value) {
                        attempt.finish("DRAFT_CHANGED_DURING_ROOM_LOAD")
                    } else if (_roomLoadError.value != null || !_voiceRoomReady.value) {
                        _attachmentNotice.value = _roomLoadError.value ?: "The conversation could not open. Your draft is kept."
                        attempt.finish("ROOM_LOAD_FAILED")
                    } else {
                        submitOrQueueQuestion(questionText, attachments, attempt, checks)
                    }
                } finally {
                    updateSendPreparation(SendPreparation.ROOM_LOAD, false)
                }
            }
            return
        }
        if (!_voiceRoomReady.value || _roomLoadError.value != null) {
            _attachmentNotice.value = _roomLoadError.value ?: "The conversation could not open. Your draft is kept."
            attempt.finish("ROOM_LOAD_FAILED")
            return
        }
        if (!fromSuggestion && savedStateHandle.get<Boolean>("photoTextOnly") != true && attachments.isEmpty() && handleGitHubDesignCommand(questionText, checks.queueRequested)) {
            if (question.text.toString() == questionText) question.clearText()
            attempt.finish("DESIGN_SELECTION")
            return
        }
        if (!fromSuggestion && !checks.queueRequested && attachments.isEmpty() && answerPendingGitHubChoice(questionText)) {
            if (question.text.toString() == questionText) question.clearText()
            attempt.finish("PENDING_CHOICE_ANSWERED")
            return
        }
        submitOrQueueQuestion(questionText, attachments, attempt, checks)
    }

    private fun rejectUnavailableFreeProfile(profile: PlatformV2): Boolean {
        val outcome = dev.chungjungsoo.gptmobile.data.network.FreeProviderPreflight.check(profile) ?: return false
        val room = _chatRoom.value
        val chatId = room.id
        val persistent = !room.isTemporary
        val capturedProfile = profile.copy()
        val startedAt = System.currentTimeMillis()
        viewModelScope.launch(Dispatchers.IO) {
            dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.recordPreflight(capturedProfile, outcome, chatId, persistent, startedAt)
        }
        _freeProviderNotice.value = "${profile.name}: ${outcome.message} Your draft and conversation are kept."
        return true
    }

    private fun handleActiveTaskControl(text: String): Boolean {
        val control = dev.chungjungsoo.gptmobile.data.queue.ConversationSteering.from(text)
        if (control !in setOf(dev.chungjungsoo.gptmobile.data.queue.ConversationSteering.STATUS, dev.chungjungsoo.gptmobile.data.queue.ConversationSteering.CANCEL)) return false
        val status = control == dev.chungjungsoo.gptmobile.data.queue.ConversationSteering.STATUS
        val active = _agentRunsById.value.values.filter {
            it.chatId == _chatRoom.value.id && it.status in setOf(AgentRunStatus.QUEUED, AgentRunStatus.RUNNING, AgentRunStatus.WAITING_REMOTE_JOB, AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_PROVIDER_LIMIT)
        }
        if (status && active.isEmpty()) return false
        _attachmentNotice.value = when {
            status -> active.groupingBy { it.status }.eachCount().entries.joinToString(" · ") { (state, count) -> "$count ${state.lowercase().replace('_', ' ')}" }
            active.isEmpty() -> "There is no active task to cancel in this conversation."
            active.distinctBy { it.userMessageId }.size > 1 -> "Several tasks are active in this conversation. Use the stop control on the task you want to cancel."
            else -> {
                agentRunCoordinator.cancelRuns(active.mapTo(mutableSetOf()) { it.runId })
                "Cancellation requested for the current task."
            }
        }
        if (question.text.toString() == text) question.clearText()
        return true
    }

    // Main.immediate can resume inside a preceding stage's try block. Keep completed
    // work with the attempt, independent of UI flags still waiting for their finally.
    private data class SendChecks(
        val followUpRunId: String? = null,
        val queueRequested: Boolean = false,
        val routingChecked: Boolean = false,
        val reasoningChecked: Boolean = false,
        val gatewayChecked: Boolean = false,
        val combinedPrior: GroupedMessages? = null,
        val handoff: dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding? = null
    )

    private fun captureSendSelection(): () -> Boolean {
        val room = _chatRoom.value
        val composer = question.text.toString()
        val attachments = _selectedAttachments.value
        val profiles = _platformsInApp.value
        val active = _activePlatformUids.value
        val paused = _disabledPlatformUids.value
        val models = _chatPlatformModels.value
        val next = nextMessageProfileUid.value
        val tools = _chatToolConfig.value
        val plan = approvedResearchPlan
        val recheck = pendingResearchContinuation
        val web = _composerWebSearch.value
        val settings = featureSettings.value
        return {
            val current = _chatRoom.value
            val live = featureSettings.value
            !leavingConversation &&
                current.id == room.id &&
                current.conversationMode == room.conversationMode &&
                current.isTemporary == room.isTemporary &&
                current.privacyModeLocked == room.privacyModeLocked &&
                current.privacyModeEnabled == room.privacyModeEnabled &&
                question.text.toString() == composer &&
                _selectedAttachments.value == attachments &&
                _platformsInApp.value == profiles &&
                _activePlatformUids.value == active &&
                _disabledPlatformUids.value == paused &&
                _chatPlatformModels.value == models &&
                nextMessageProfileUid.value == next &&
                _chatToolConfig.value == tools &&
                plan == approvedResearchPlan &&
                recheck == pendingResearchContinuation &&
                web == _composerWebSearch.value &&
                live.llamaReasoningModes == settings.llamaReasoningModes &&
                live.profileReasoningPreferences == settings.profileReasoningPreferences &&
                live.gatewayAutomatic == settings.gatewayAutomatic &&
                live.localOnlyGatewayProfiles == settings.localOnlyGatewayProfiles &&
                live.gatewayVerifiedConnections == settings.gatewayVerifiedConnections &&
                live.gatewayExclusiveConnections == settings.gatewayExclusiveConnections &&
                live.gatewayExclusiveChats[room.id] == settings.gatewayExclusiveChats[room.id]
        }
    }

    internal fun photoRoute(text: String, translation: Boolean = false, hasAttachments: Boolean = _selectedAttachments.value.isNotEmpty()): dev.chungjungsoo.gptmobile.data.photos.FreePhotoRoute? {
        val room = _chatRoom.value
        val features = featureSettings.value
        val config = _chatToolConfig.value
        val research = (config.research ?: features.conversationResearch[room.id])?.takeIf { it.researchToggle }
        val combined = room.conversationMode == ConversationMode.COMBINED
        val active = _activePlatformUids.value.filterNot { it in _disabledPlatformUids.value }.ifEmpty { _activePlatformUids.value }
        val selected = nextMessageProfileUid.value?.let { listOf(it) } ?: active
        val github = dev.chungjungsoo.gptmobile.data.github.GitHubChatPolicy.settings(features, config.github?.mainProfileUid.orEmpty(), config.github)
        return dev.chungjungsoo.gptmobile.data.photos.FreePhotoRoute.resolve(
            prompt = text,
            effort = research?.effortPreset ?: config.intelligenceEffort ?: IntelligenceEffort.BALANCED,
            recipients = selected,
            options = { uid -> _composerWebSearch.value ?: features.profileBehavior[uid]?.webSearch ?: dev.chungjungsoo.gptmobile.data.model.WebSearchOptions() },
            enabled = features.pluginExecution[dev.chungjungsoo.gptmobile.data.model.ToolPluginId.WEB_SEARCH]?.freePhotoSearch != false,
            privateChat = room.privacyModeLocked || room.privacyModeEnabled,
            gatewayOnly = room.conversationMode == ConversationMode.GATEWAY ||
                room.id in features.gatewayExclusiveChats ||
                room.id in features.conversationGateway ||
                github?.gatewayExecutionPolicy == dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy.GATEWAY_REQUIRED ||
                selected.any { it in features.localOnlyGatewayProfiles } ||
                _platformsInApp.value.any { it.uid in selected && dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.requiresGatewayOwnership(it, features.gatewayExclusiveConnections) },
            combined = combined,
            research = research != null,
            owner = nextMessageProfileUid.value ?: room.combinedPrimaryUid ?: config.combined?.requested?.preferredOwnerUid,
            translation = translation || config.voiceResponsePolicy?.translationOnly == true,
            protectedWorkflow = config.githubDraftRepair != null ||
                config.reviewedResearchPlan != null ||
                approvedResearchPlan?.plan?.matches(text) == true ||
                research?.scope == dev.chungjungsoo.gptmobile.data.model.ResearchContentScope.PAPERS_ONLY ||
                research?.gatewayConnectionUid != null &&
                !research.allowNativeFallback,
            textOnly = hasAttachments || savedStateHandle.get<Boolean>("photoTextOnly") == true,
            canSearch = { uid ->
                val profile = _platformsInApp.value.firstOrNull { it.uid == uid }
                profile != null &&
                    profile.enabled &&
                    !profile.disableAllTools &&
                    !profile.disableRemoteTools &&
                    profile.maxToolCalls > 0 &&
                    (config.maxTools ?: 1) > 0 &&
                    (config.maxToolCalls ?: 1) > 0 &&
                    config.isToolEnabled("web_search") &&
                    (config.github == null || github?.webSearch == true) &&
                    features.isToolPluginEnabled(ToolPluginId.WEB_ACCESS) &&
                    features.isToolPluginEnabledForProfile(uid, ToolPluginId.WEB_SEARCH)
            }
        )
    }

    private fun submitOrQueueQuestion(
        questionText: String,
        attachments: List<ChatAttachmentDraft>,
        attempt: dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace = dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace(),
        checks: SendChecks = SendChecks()
    ) {
        val combinedPrior = checks.combinedPrior
        val pendingGatewayHandoff = checks.handoff
        if (attempt.stopped) return
        if (startupDestination && !_startupFirstTurnAccepted.value && startupAdmissionRequestId != attempt.requestId) {
            if (SendPreparation.STARTUP_CHECK in _sendPreparation.value) return
            val selected = _startupSelection.value
            if (!selected.ready || selected.updating) {
                _attachmentNotice.value = "Your chat selection is still loading. Your draft is kept."
                attempt.finish("STARTUP_SELECTION_PENDING")
                return
            }
            updateSendPreparation(SendPreparation.STARTUP_CHECK, true)
            viewModelScope.launch {
                try {
                    startupConfigurationMutex.withLock {
                        val liveFeatures = settingRepository.getFeatureSettings()
                        val liveProfiles = settingRepository.fetchPlatformV2s().filter { it.enabled && (it.compatibleType != ClientType.LITERT_LM || dev.chungjungsoo.gptmobile.RuntimePlugin.LOCAL.available) }.associateBy { it.uid }
                        val github = _chatToolConfig.value.github
                        val blocker = startupSelectionBlocker(selected, liveProfiles, liveFeatures, _chatToolConfig.value)
                        require(blocker == null) { blocker.orEmpty() }
                        val galleryDraft = photoRoute(questionText, attempt.voiceResponsePolicy?.translationOnly == true, attachments.isNotEmpty())
                        selected.profileUids.forEach { uid ->
                            val profile = liveProfiles.getValue(uid)
                            require(!settingRepository.providerActivationRequired(profile)) { "Review ${profile.name}'s data policy in AI profile settings before starting." }
                            if (galleryDraft?.explicit != true) {
                                val unavailable = dev.chungjungsoo.gptmobile.data.network.FreeProviderPreflight.check(profile)
                                require(unavailable == null) { unavailable?.message.orEmpty() }
                            }
                        }
                        if (selected.mode != NewChatType.SINGLE) {
                            val gatewayParticipant = selected.profileUids.any { uid ->
                                val profile = liveProfiles.getValue(uid)
                                dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.requiresGatewayOwnership(profile, liveFeatures.gatewayExclusiveConnections)
                            }
                            require(!gatewayParticipant) {
                                "This workflow requires Gateway-owned execution. Your draft is kept until a compatible Gateway workflow is available."
                            }
                        }
                        if (selected.mode == NewChatType.GITHUB) {
                            validateStartupGitHub(requireNotNull(github), liveFeatures)
                            require(liveFeatures.conversationGitHub[_chatRoom.value.id]?.sameWorkspace(github) == true) { "Choose the repository again to restore this chat's workspace." }
                        } else {
                            require(liveFeatures.conversationGitHub[_chatRoom.value.id] == null) { "The previous GitHub workspace could not be cleared. Choose this mode again before sending." }
                        }
                        if (leavingConversation || _startupSelection.value.privacySelected != selected.privacySelected || _startupSelection.value.mode != selected.mode || _startupSelection.value.profileUids != selected.profileUids || question.text.toString() != questionText || _selectedAttachments.value != attachments) {
                            attempt.finish("STARTUP_DRAFT_CHANGED")
                            return@launch
                        }
                        if (_chatRoom.value.id <= 0) {
                            ensureStartupDraft(questionText, attachments.mapNotNull { it.attachment })
                        } else {
                            val persisted = chatRepository.configureEmptyChat(_chatRoom.value, _chatPlatformModels.value)
                            require(!selected.privacySelected || persisted.privacyModeLocked) { "The private lock could not be saved. Your draft is kept." }
                            updateDiagnosticPrivacy(persisted)
                            _chatRoom.value = persisted
                            persistStartupDraftPreferences(persisted)
                        }
                        require(selected.privacySelected == _chatRoom.value.privacyModeLocked) { "The conversation lock changed. Reopen this draft before sending." }
                        if (selected.privacySelected) {
                            require(chatRepository.conversationPrivacyLocked(_chatRoom.value.id) == true) {
                                "The private lock could not be verified. Your draft is kept."
                            }
                        }
                        if (selected.mode == NewChatType.SINGLE) {
                            val profile = liveProfiles.getValue(selected.profileUids.single())
                            val explicitGatewayChat = requestedConversationMode == ConversationMode.GATEWAY
                            val requiresGateway = dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.requiresGatewayOwnership(
                                profile,
                                liveFeatures.gatewayExclusiveConnections,
                                explicitGatewayChat
                            )
                            if (requiresGateway || explicitGatewayChat) {
                                val gatewayRoute = knownGatewayProfiles?.matchingRoute(profile, liveProfiles.values.toList())
                                    ?: profile.takeIf { dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.explicitlyExclusive(it, liveFeatures.gatewayExclusiveConnections) }
                                require(gatewayRoute != null) { "Check this Gateway profile's connection before starting. Your draft is kept." }
                                val model = resolvePlatformModel(profile).model
                                val scope = knownGatewayProfiles?.verifiedScope(requireNotNull(gatewayRoute))
                                val accepted = dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection.capture(profile, model, scope?.gatewayId, scope?.principalId, knownGatewayProfiles?.rememberedInstance(gatewayRoute))
                                // The common composer keeps its normal draft. Only
                                // accepted Send installs the durable Gateway boundary.
                                _chatRoom.value = chatRepository.configureEmptyChat(
                                    _chatRoom.value.copy(conversationMode = ConversationMode.GATEWAY, combinedPrimaryUid = null),
                                    _chatPlatformModels.value
                                )
                                settingRepository.mutateFeatureSettings { current ->
                                    current.copy(conversationGateway = current.conversationGateway + (_chatRoom.value.id to accepted))
                                }
                                startupGatewaySelection = accepted
                            }
                        }
                        _platformsInApp.value = liveProfiles.values.toList()
                        _enabledPlatformsInApp.value = liveProfiles.values.toList()
                        // A rejected first persistence can leave a display-only optimistic row.
                        // A new send still belongs to the retained composer, never to that row.
                        if (_groupedMessages.value.userMessages.all { it.id <= 0 }) {
                            _groupedMessages.value = GroupedMessages()
                            _indexStates.value = emptyList()
                        }
                        startupAdmissionRequestId = attempt.requestId
                        submitOrQueueQuestion(questionText, attachments, attempt, checks)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val notice = failure.message ?: "Could not check this chat selection. Your draft is kept."
                    _startupSelection.update { it.copy(notice = notice) }
                    _attachmentNotice.value = notice
                    attempt.finish("STARTUP_SELECTION_REJECTED")
                } finally {
                    updateSendPreparation(SendPreparation.STARTUP_CHECK, false)
                }
            }
            return
        }
        if (attachments.isEmpty() && attempt.voiceResponsePolicy?.translationOnly != true && _voiceAdmission.value?.requestId != attempt.requestId && handleActiveTaskControl(questionText)) {
            attempt.finish("TASK_CONTROL_HANDLED")
            return
        }
        if (_combinedSettingsSaveState.value.isCommitting && attempt.voiceResponsePolicy?.translationOnly != true) {
            _attachmentNotice.value = "Saving the Combined setup. Your message draft is kept."
            attempt.finish("VALIDATION_REJECTED")
            return
        }
        val gallery = photoRoute(questionText, attempt.voiceResponsePolicy?.translationOnly == true, attachments.isNotEmpty())
        if (gallery?.blocked != null) {
            _attachmentNotice.value = gallery.blocked
            attempt.finish("PHOTO_SEARCH_MODE_UNSUPPORTED")
            return
        }
        val oneMessageUid = gallery?.recipients?.singleOrNull() ?: nextMessageProfileUid.value
        if (oneMessageUid != null && (oneMessageUid !in _activePlatformUids.value || oneMessageUid in _disabledPlatformUids.value || _platformsInApp.value.none { it.uid == oneMessageUid && it.enabled })) {
            _attachmentNotice.value = "The one-message profile is unavailable. Choose another profile; your draft is kept."
            attempt.finish("VALIDATION_REJECTED")
            return
        }
        val room = _chatRoom.value
        val privateChat = room.privacyModeLocked || room.privacyModeEnabled
        if (privateChat) {
            val tools = _chatToolConfig.value
            val blocker = when {
                room.conversationMode == ConversationMode.GATEWAY || pendingGatewayHandoff != null ->
                    "Private chats cannot use Gateway queues. Select a direct text profile."
                !dev.chungjungsoo.gptmobile.data.privacy.PrivateWorkflowPolicy.supports(tools) ->
                    dev.chungjungsoo.gptmobile.data.privacy.PrivateWorkflowPolicy.UNAVAILABLE
                attachments.isNotEmpty() -> "Remove attachments before sending a private text message."
                else -> null
            }
            if (blocker != null) {
                _attachmentNotice.value = blocker
                attempt.finish("PRIVACY_SERVICE_UNVERIFIED")
                return
            }
        }
        if (room.conversationMode != ConversationMode.GATEWAY && room.id > 0 && room.id in featureSettings.value.gatewayExclusiveChats) {
            _attachmentNotice.value = "This chat belongs to its original Gateway. Reopen it from Gateway or start a new chat. Your draft is kept."
            attempt.finish("GATEWAY_CONVERSATION_READ_ONLY")
            return
        }
        if (!checks.routingChecked && room.conversationMode != ConversationMode.GATEWAY && room.id > 0 && knownGatewayProfiles != null) {
            val profiles = _platformsInApp.value.filter { it.enabled && it.uid in _activePlatformUids.value }
            val candidates = profiles.filter(dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy::configured)
            if (candidates.isNotEmpty()) {
                if (SendPreparation.GATEWAY_ROUTING in _sendPreparation.value) {
                    attempt.finish("GATEWAY_ROUTING_PENDING")
                    return
                }
                val selectionCurrent = captureSendSelection()
                attempt.stage(SendAttemptTrace.Stage.ROUTING)
                updateSendPreparation(SendPreparation.GATEWAY_ROUTING, true)
                viewModelScope.launch {
                    try {
                        var automatic: GatewayQueuedSelection? = null
                        val routes = withTimeoutOrNull(15_000L) {
                            val preferences = settingRepository.getFeatureSettings()
                            val tools = _chatToolConfig.value
                            val profile = profiles.singleOrNull()
                            if (profile != null &&
                                gallery == null &&
                                preferences.automaticChatCandidate(profile) &&
                                !privateChat &&
                                !room.isTemporary &&
                                room.conversationMode == ConversationMode.STANDARD &&
                                attachments.isEmpty() &&
                                attempt.voiceResponsePolicy == null &&
                                tools.voiceResponsePolicy == null &&
                                !tools.allToolsDisabled &&
                                tools.github == null &&
                                tools.combined == null &&
                                tools.research?.researchToggle != true &&
                                pendingGatewayHandoff == null &&
                                !isGenerationBusy() &&
                                _pendingPrompts.value.isEmpty() &&
                                room.id !in preferences.conversationGateway &&
                                room.id !in preferences.researchChatIds &&
                                room.id !in preferences.conversationGitHub &&
                                room.id !in preferences.gatewayExclusiveChats &&
                                durablePromptQueue != null &&
                                database?.agentPersistenceDao()?.hasAcceptedChatMessages(room.id) == false
                            ) {
                                val live = automaticGatewayApi?.getCapabilities(profile.engineeringConfig(), forceRefresh = true)
                                if (preferences.automaticChatAvailable(profile, live)) {
                                    val owner = requireNotNull(live)
                                    automatic = GatewayQueuedSelection.capture(profile, resolvePlatformModel(profile).model, owner.gatewayId, owner.principalId, owner.instanceId)
                                }
                            }
                            candidates.filter { candidate ->
                                candidate.uid == automatic?.profileUid ||
                                    dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.requiresGatewayOwnership(candidate, preferences.gatewayExclusiveConnections)
                            }.associate { candidate ->
                                candidate.uid to (if (automatic != null) candidate else knownGatewayProfiles.matchingRoute(candidate, _platformsInApp.value) ?: candidate)
                            }
                        } ?: run {
                            _attachmentNotice.value = "Gateway routing timed out. Your draft is kept. Try Send again."
                            attempt.finish("GATEWAY_ROUTING_TIMEOUT")
                            return@launch
                        }
                        val gatewayProfiles = candidates.filter { it.uid in routes }
                        if (!selectionCurrent() || attempt.stopped) {
                            _attachmentNotice.value = "The draft or Gateway selection changed. Review your draft before sending again."
                            attempt.finish("DRAFT_CHANGED_DURING_GATEWAY_ROUTING")
                            return@launch
                        }
                        if (gatewayProfiles.isNotEmpty()) {
                            val profile = gatewayProfiles.singleOrNull()
                            val tools = _chatToolConfig.value
                            if (privateChat || profile == null || profiles.size != 1 || tools.github != null || tools.combined != null || tools.research?.researchToggle == true || room.isTemporary || isGenerationBusy() || _pendingPrompts.value.isNotEmpty()) {
                                _attachmentNotice.value = "This selection requires a Gateway-owned workflow. Your draft is kept. Use a saved single-profile Gateway chat."
                                attempt.finish("GATEWAY_WORKFLOW_UNSUPPORTED")
                                return@launch
                            }
                            val model = resolvePlatformModel(profile).model
                            val originalRoute = routes.getValue(profile.uid)
                            val selection = automatic ?: withTimeoutOrNull(15_000L) {
                                val scope = knownGatewayProfiles.verifiedScope(originalRoute)
                                dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection.capture(
                                    profile,
                                    model,
                                    scope?.gatewayId,
                                    scope?.principalId,
                                    knownGatewayProfiles.rememberedInstance(originalRoute)
                                )
                            } ?: run {
                                _attachmentNotice.value = "The Gateway connection check timed out. Your draft is kept. Try Send again."
                                attempt.finish("GATEWAY_BINDING_TIMEOUT")
                                return@launch
                            }
                            if (!selectionCurrent() || attempt.stopped) {
                                _attachmentNotice.value = "The draft or Gateway selection changed. Review your draft before sending again."
                                attempt.finish("DRAFT_CHANGED_DURING_GATEWAY_ROUTING")
                                return@launch
                            }
                            val db = requireNotNull(database) { "Gateway storage is unavailable. Your draft is kept." }
                            settingRepository.mutateFeatureSettings { current ->
                                if (automatic != null) {
                                    check(room.id !in current.conversationGateway && current.verifiedAutomaticGateway(profile, selection.gatewayId, selection.principalId)) {
                                        "The Gateway connection changed. Your draft is kept."
                                    }
                                }
                                current.copy(conversationGateway = current.conversationGateway + (room.id to selection))
                            }
                            val gatewayRoom = room.copy(conversationMode = ConversationMode.GATEWAY, combinedPrimaryUid = null)
                            if (automatic == null) {
                                check(db.chatRoomDao().markGatewayChat(room.id) == 1) { "The Gateway conversation could not be saved." }
                                _chatRoom.value = gatewayRoom
                            } else {
                                try {
                                    _chatRoom.value = chatRepository.configureEmptyChat(gatewayRoom, _chatPlatformModels.value)
                                } catch (failure: Exception) {
                                    settingRepository.mutateFeatureSettings { current ->
                                        if (current.conversationGateway[room.id] == selection) current.copy(conversationGateway = current.conversationGateway - room.id) else current
                                    }
                                    throw failure
                                }
                            }
                            startupGatewaySelection = selection
                        }
                        submitOrQueueQuestion(questionText, attachments, attempt, checks.copy(routingChecked = true))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        _attachmentNotice.value = failure.message ?: "Gateway routing could not be checked. Your draft is kept."
                        attempt.finish("GATEWAY_ROUTING_CHECK_FAILED")
                    } finally {
                        updateSendPreparation(SendPreparation.GATEWAY_ROUTING, false)
                    }
                }
                return
            }
        }
        if (room.conversationMode == ConversationMode.COMBINED && room.id > 0 && combinedPrior == null && attempt.voiceResponsePolicy?.translationOnly != true) {
            if (SendPreparation.HISTORY_LOAD in _sendPreparation.value) return
            val selectionCurrent = captureSendSelection()
            updateSendPreparation(SendPreparation.HISTORY_LOAD, true)
            viewModelScope.launch {
                try {
                    val history = acceptedHistory(room.id)
                    if (!selectionCurrent()) {
                        _attachmentNotice.value = "The draft or settings changed while loading history. Your draft is kept."
                        attempt.finish("DRAFT_CHANGED_DURING_HISTORY_LOAD")
                        return@launch
                    }
                    submitOrQueueQuestion(questionText, attachments, attempt, checks.copy(combinedPrior = history))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    _attachmentNotice.value = error.message ?: "Could not load the accepted conversation history. Your draft is kept."
                    attempt.finish("HISTORY_UNAVAILABLE")
                } finally {
                    updateSendPreparation(SendPreparation.HISTORY_LOAD, false)
                }
            }
            return
        }
        val translationOnly = attempt.voiceResponsePolicy?.translationOnly == true
        val webProfile = nextMessageProfileUid.value ?: _activePlatformUids.value.singleOrNull()
        val webSelection = ComposerWebSelection(
            _composerWebSearch,
            translationOnly,
            if (webProfile != null || requestedWebMode(questionText) == dev.chungjungsoo.gptmobile.data.model.WebSearchMode.OFF) questionText else "",
            webProfile?.let { featureSettings.value.profileBehavior[it]?.webSearch }
        )
        val acceptedTools = try {
            val tools = if (translationOnly) {
                _chatToolConfig.value.withVoicePolicy(attempt.voiceResponsePolicy, attempt.voicePortuguesePlayback)
            } else {
                val captured = if (gallery == null) {
                    captureCombinedTools(questionText, combinedPrior?.userMessages.orEmpty())
                } else {
                    val config = _chatToolConfig.value
                    val selection = (config.research ?: featureSettings.value.conversationResearch[room.id])?.takeIf { it.researchToggle }
                    config.copy(
                        combined = null,
                        research = null,
                        galleryOnly = gallery.explicit || gallery.gatewayOnly,
                        autoGallery = !gallery.explicit && !gallery.gatewayOnly,
                        intelligenceEffort = selection?.let { it.effortPreset ?: researchPresetForDepth(it.depth) } ?: config.intelligenceEffort
                    )
                }
                captured.withVoicePolicy(attempt.voiceResponsePolicy, attempt.voicePortuguesePlayback)
            }
            val settings = featureSettings.value
            webSelection.options?.validationError()?.let { throw IllegalArgumentException(it) }
            val linksOnlyProfile = settings.profileBehavior.values.any { it.webSearch.mode == dev.chungjungsoo.gptmobile.data.model.WebSearchMode.LINKS_ONLY }
            val reviewed = approvedResearchPlan?.takeIf {
                tools.research?.researchToggle == true && it.plan.matches(questionText) && tools.voiceResponsePolicy == null
            }
            tools.copy(
                webSearch = webSelection.options,
                webLinks = if (webSelection.includeLinks(linksOnlyProfile)) {
                    dev.chungjungsoo.gptmobile.data.repository.WebTurnBindings.messageLinks(questionText).toList()
                } else {
                    emptyList()
                },
                research = if (reviewed == null) tools.research else tools.research?.withReviewedDefaults(reviewed.defaults),
                reviewedResearchPlan = reviewed?.plan,
                photoTextOnly = attachments.isEmpty() && savedStateHandle.get<Boolean>("photoTextOnly") == true,
                answerDetail = dev.chungjungsoo.gptmobile.data.agent.ResponseDetail.forNewMessage(
                    tools.intelligenceEffort,
                    tools.answerDetail,
                    voiceResponse = tools.voiceResponsePolicy != null
                ),
                profileReasoningPreferences = _platformsInApp.value.associate { profile ->
                    val captured = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.capture(
                        profile.reasoning,
                        settings.profileReasoningPreferences[profile.uid],
                        settings.llamaReasoningModes[profile.uid].takeIf { profile.compatibleType == ClientType.LLAMA }
                    )
                    profile.uid to dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.forSlider(
                        captured,
                        tools.intelligenceEffort.takeUnless { attempt.voiceResponsePolicy?.translationOnly == true }
                    )
                }
            )
        } catch (error: IllegalArgumentException) {
            _attachmentNotice.value = error.message ?: "Could not accept the Combined setup. Your draft is kept."
            attempt.finish("VALIDATION_REJECTED")
            return
        }
        val members = _activePlatformUids.value
        val acceptedProfiles = when {
            acceptedTools.combined != null -> acceptedTools.combined.requested.participantUids
            oneMessageUid != null -> listOf(oneMessageUid)
            room.conversationMode == ConversationMode.STANDARD && acceptedTools.github == null && members.size > 1 -> {
                // Freeze the same broadcast recipients as an immediate send. An entirely paused chat must still wait.
                members.filterNot { it in _disabledPlatformUids.value }.ifEmpty { members }
            }
            else -> members
        }
        if (attachments.any { it.isChatPhoto() }) {
            val destination = currentPhotoDestination()
            if (!destination.allowPhoto ||
                attachments.any { it.id in privatePhotoPaths } ||
                attachments.count { it.isChatPhoto() } > 10 ||
                attachments.any { it.attachment == null || it.status != ChatAttachmentDraft.Status.Ready }
            ) {
                _attachmentNotice.value = when {
                    !destination.allowPhoto -> destination.detail
                    attachments.any { it.id in privatePhotoPaths } -> "This photo was opened for local extraction only."
                    else -> "Choose up to 10 readable photos and retry."
                }
                attempt.finish("PHOTO_INPUT_BLOCKED")
                return
            }
        }
        val githubUid = acceptedTools.github?.mainProfileUid
        val acceptedModels = acceptedTools.combined?.requested?.requestedModels ?: if (githubUid != null) {
            val selected = _platformsInApp.value.singleOrNull { it.uid == githubUid && it.uid in acceptedProfiles }
            val models = selected?.let { dev.chungjungsoo.gptmobile.data.github.GitHubSelectedProfileIdentity.newMessageModels(it, _chatPlatformModels.value) }
            if (models == null) {
                _attachmentNotice.value = "Review the selected GitHub profile and model above the message box. Your draft is kept."
                attempt.finish("VALIDATION_REJECTED")
                return
            }
            models
        } else {
            _chatPlatformModels.value
        }
        val gatewayQueued = _chatRoom.value.conversationMode == ConversationMode.GATEWAY
        val gatewaySelection = if (gatewayQueued) featureSettings.value.conversationGateway[_chatRoom.value.id] ?: startupGatewaySelection else null
        if (gatewayQueued) {
            val profile = gatewaySelection?.let { saved -> _platformsInApp.value.singleOrNull { it.uid == saved.profileUid } }
            val blocker = when {
                durablePromptQueue == null || _chatRoom.value.isTemporary -> "A saved Gateway conversation is required to queue this message."
                gatewaySelection == null || profile == null -> "The original Gateway profile selection is unavailable."
                acceptedProfiles != listOf(gatewaySelection.profileUid) || acceptedModels[gatewaySelection.profileUid] != gatewaySelection.model -> "Restore this Gateway chat's original profile and model before sending."
                else -> gatewaySelection.exclusiveRouteBlocker(featureSettings.value.gatewayExclusiveChats[room.id]) ?: gatewaySelection.validate(profile)
            }
            if (blocker != null) {
                _attachmentNotice.value = "$blocker Your draft is kept."
                attempt.finish("GATEWAY_QUEUE_SELECTION_BLOCKED")
                return
            }
        }
        val localAcknowledgement = acceptedTools.galleryOnly || acceptedTools.github != null && attachments.isEmpty() && CurrentRequestContract.from(questionText).conversational
        if (!gatewayQueued && !localAcknowledgement && acceptedTools.combined == null) {
            val missingModel = _platformsInApp.value.firstOrNull { profile ->
                profile.uid in acceptedProfiles &&
                    profile.uid !in _disabledPlatformUids.value &&
                    dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.supportsConnection(profile) &&
                    resolvePlatformModel(profile, acceptedModels).model.isBlank() &&
                    (
                        reasoningCapabilities?.recognizesGateway(profile) == true ||
                            dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl) in featureSettings.value.gatewayExclusiveConnections
                        )
            }
            if (missingModel != null) {
                _attachmentNotice.value = "Select a model for ${missingModel.name} in AI Profile Settings. Your draft is kept."
                attempt.finish("VALIDATION_REJECTED")
                return
            }
        }
        val unavailable = if (acceptedTools.combined != null || localAcknowledgement) emptyList() else _platformsInApp.value.filter { it.uid in acceptedProfiles && (acceptedTools.combined != null || it.uid !in _disabledPlatformUids.value) }.map { it.copy(model = acceptedModels[it.uid] ?: it.model) }.filter { rejectUnavailableFreeProfile(it) }
        if (unavailable.isNotEmpty()) {
            attempt.finish("PROFILE_UNAVAILABLE")
            return
        }
        val gatewayProfile = acceptedProfiles.filterNot { it in _disabledPlatformUids.value }.singleOrNull()
            ?.let { uid -> _platformsInApp.value.singleOrNull { it.uid == uid } }
        val newEngineeringJob = !_chatRoom.value.isTemporary &&
            acceptedTools.combined == null &&
            !acceptedTools.allToolsDisabled &&
            GatewayOwnedTurnPolicy.configured(gatewayProfile, acceptedTools.github, featureSettings.value) &&
            GatewayOwnedTurnPolicy.startsNewJob(questionText, featureSettings.value.githubProfileOverrides[gatewayProfile?.uid]?.gatewayExecutionPolicy ?: dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy.SELECTED_PROFILE)
        if (!gatewayQueued && !localAcknowledgement && !newEngineeringJob && !checks.reasoningChecked && reasoningCapabilities != null) {
            val selected = _platformsInApp.value.filter { it.enabled && it.uid in acceptedProfiles && (acceptedTools.combined != null || it.uid !in _disabledPlatformUids.value) }
                .map { it.copy(model = acceptedModels[it.uid] ?: it.model) }
                .filter { it.compatibleType == ClientType.LLAMA }
                .map { profile -> ReasoningRecoveryRequest(profile, dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.forRequest(profile.reasoning, acceptedTools.profileReasoningPreferences?.get(profile.uid), featureSettings.value.llamaReasoningModes[profile.uid], acceptedTools.reasoning)) }
                .filter { it.mode != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO || dev.chungjungsoo.gptmobile.data.github.GitHubAutonomousEngineeringPolicy.supportsSavedJobs(it.profile) || reasoningCapabilities.recognizesGateway(it.profile) }
            if (selected.isNotEmpty()) {
                if (reasoningSendChecking) {
                    attempt.finish("REASONING_CAPABILITY_CHECK_PENDING")
                    return
                }
                val generation = ++reasoningSendGeneration
                val selectionCurrent = captureSendSelection()
                reasoningSendCheckJob?.cancel()
                _reasoningAdmissionNotice.value = null
                reasoningSendChecking = true
                attempt.stage(SendAttemptTrace.Stage.MODEL_CHECK)
                reasoningSendCheckJob = viewModelScope.launch {
                    var checkingRequest = selected.first()
                    try {
                        var rejected: Pair<ReasoningRecoveryRequest, dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation?>? = null
                        for (request in selected) {
                            checkingRequest = request
                            val modelCheckMessage = "Checking the selected model for ${request.profile.name}… Your draft is kept."
                            _attachmentNotice.value = modelCheckMessage
                            val observation = reasoningCapabilities.checkForSelectedSend(
                                request.profile,
                                request.mode,
                                modelPreparationRepository,
                                forceRefresh = request.mode != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO,
                                validateSelection = {
                                    check(!attempt.stopped && generation == reasoningSendGeneration && selectionCurrent())
                                }
                            ) { state ->
                                if (generation == reasoningSendGeneration && !leavingConversation) {
                                    if (state?.phase == dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationPhase.LOADING) {
                                        attempt.stage(SendAttemptTrace.Stage.MODEL_LOAD)
                                    }
                                    _attachmentNotice.value = state?.message ?: modelCheckMessage
                                }
                            }
                            check(observation.profileUid == request.profile.uid && observation.model == request.profile.model && observation.requested == request.mode)
                            if (observation.safeReasonCode == "REASONING_CAPABILITY_TIMEOUT") {
                                throw dev.chungjungsoo.gptmobile.data.context.SelectedModelCheckTimeout()
                            }
                            if (!observation.permitsRequest ||
                                request.mode != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO &&
                                !observation.routeVerified ||
                                observation.safeReasonCode?.isSelectedModelBlocker() == true
                            ) {
                                rejected = request to observation
                                break
                            }
                        }
                        if (generation != reasoningSendGeneration || !selectionCurrent()) {
                            if (generation == reasoningSendGeneration) _attachmentNotice.value = "The draft or settings changed during the support check. Your current draft is kept; press Send when ready."
                            attempt.finish("COMPOSER_CHANGED_DURING_REASONING_CHECK")
                            return@launch
                        }
                        if (rejected != null) {
                            val (request, observation) = rejected
                            _reasoningAdmissionNotice.value = dev.chungjungsoo.gptmobile.presentation.ui.setting.ReasoningAdmissionNotice(request.profile.uid, request.profile.name, request.profile.model, request.mode, dev.chungjungsoo.gptmobile.presentation.ui.setting.ReasoningCapabilityUiState(observation = observation))
                            val modelBlocker = observation?.safeReasonCode?.takeIf { it.isSelectedModelBlocker() }
                            _attachmentNotice.value = if (modelBlocker != null) {
                                "${request.profile.name}: ${observation?.detailMessage ?: "The selected model is unavailable."} Your draft is kept."
                            } else {
                                "${request.profile.name}: reasoning support needs attention. Your draft is kept."
                            }
                            attempt.finish(modelBlocker ?: "REASONING_CAPABILITY_REJECTED")
                        } else {
                            _reasoningAdmissionNotice.value = null
                            _attachmentNotice.value = null
                            submitOrQueueQuestion(questionText, attachments, attempt, checks.copy(reasoningChecked = true))
                        }
                    } catch (_: dev.chungjungsoo.gptmobile.data.context.SelectedModelCheckTimeout) {
                        if (generation == reasoningSendGeneration && !leavingConversation) {
                            _attachmentNotice.value = "The model check timed out. Check the connection and press Send again. Your draft is kept."
                        }
                        attempt.finish("REASONING_CAPABILITY_TIMEOUT")
                    } catch (cancelled: CancellationException) {
                        attempt.finish("REASONING_CAPABILITY_CHECK_CANCELLED")
                        throw cancelled
                    } catch (_: Exception) {
                        if (generation == reasoningSendGeneration) {
                            val request = checkingRequest
                            _reasoningAdmissionNotice.value = dev.chungjungsoo.gptmobile.presentation.ui.setting.ReasoningAdmissionNotice(request.profile.uid, request.profile.name, request.profile.model, request.mode, dev.chungjungsoo.gptmobile.presentation.ui.setting.ReasoningCapabilityUiState())
                            _attachmentNotice.value = "Reasoning support could not be verified. Your draft is kept; no generation was started."
                        }
                        attempt.finish("REASONING_CAPABILITY_CHECK_UNAVAILABLE")
                    } finally {
                        if (generation == reasoningSendGeneration) reasoningSendChecking = false
                    }
                }
                if (attempt === voiceAttempt && reasoningSendCheckJob?.isActive == true) voicePreflightJob = reasoningSendCheckJob
                return
            }
        }
        // Imported gateway conversations need the same draft barrier without a
        // fabricated local GitHub workspace or a newly selected gateway binding.
        val gatewayTurn = !_chatRoom.value.isTemporary &&
            acceptedTools.combined == null &&
            dev.chungjungsoo.gptmobile.data.github.GitHubAutonomousEngineeringPolicy.supportsSavedJobs(gatewayProfile)
        if (!gatewayQueued && !_chatRoom.value.isTemporary && _chatRoom.value.id > 0 && !checks.gatewayChecked) {
            if (gatewayAdmissionChecking) {
                attempt.finish("GATEWAY_ADMISSION_CHECK_PENDING")
                return
            }
            val chatId = _chatRoom.value.id
            val selectionCurrent = captureSendSelection()
            gatewayAdmissionChecking = true
            attempt.stage(SendAttemptTrace.Stage.CONVERSATION_CHECK)
            val checkJob = viewModelScope.launch {
                try {
                    val (blocker, handoff, unconfirmed) = withTimeoutOrNull(15_000L) {
                        if (gatewayTurn &&
                            !localAcknowledgement &&
                            acceptedTools.github?.mainProfileUid == gatewayProfile?.uid &&
                            !acceptedTools.allToolsDisabled &&
                            GatewayOwnedTurnPolicy.startsNewJob(questionText, featureSettings.value.githubProfileOverrides[gatewayProfile?.uid]?.gatewayExecutionPolicy ?: dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy.SELECTED_PROFILE) &&
                            gatewayProfile != null
                        ) {
                            gatewayEngineeringDefaults?.discover(gatewayProfile)
                        }
                        val blocker = refreshGatewayWriteBlocker(chatId)
                        val handoff = if (blocker == null && gatewayTurn && acceptedTools.github != null && gatewayProfile != null) {
                            agentRunCoordinator.pendingGatewayClientHandoff(chatId, gatewayProfile.uid, gatewayProfile.apiUrl, acceptedModels[gatewayProfile.uid] ?: gatewayProfile.model)
                        } else {
                            null
                        }
                        val pending = blocker == null && gatewayTurn && agentRunCoordinator.hasUnconfirmedGatewayAdmission(chatId, requireNotNull(gatewayProfile).uid)
                        val changed = if (checks.routingChecked && blocker == null && !pending) {
                            val latest = settingRepository.getFeatureSettings()
                            chatId in latest.gatewayExclusiveChats ||
                                _platformsInApp.value.any {
                                    it.uid in _activePlatformUids.value &&
                                        dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.requiresGatewayOwnership(it, latest.gatewayExclusiveConnections)
                                }
                        } else {
                            false
                        }
                        Triple(if (changed) "Gateway ownership changed. Your draft is kept. Review the connection before sending again." else blocker, handoff, pending)
                    } ?: run {
                        _attachmentNotice.value = "The conversation check timed out. Your draft is kept. Reconnect and press Send again."
                        attempt.finish("GATEWAY_ADMISSION_CHECK_TIMEOUT")
                        return@launch
                    }
                    if (blocker != null) {
                        _attachmentNotice.value = blocker
                        attempt.finish("GATEWAY_CONVERSATION_READ_ONLY")
                    } else if (unconfirmed) {
                        _attachmentNotice.value = "Confirming the previous gateway submission. Your new draft is kept until its saved conversation is known."
                        attempt.finish("GATEWAY_ADMISSION_UNCONFIRMED")
                    } else if (selectionCurrent()) {
                        submitOrQueueQuestion(questionText, attachments, attempt, checks.copy(gatewayChecked = true, handoff = handoff))
                    } else {
                        _attachmentNotice.value = "The draft or connection changed during the check. Your current draft is kept; press Send when ready."
                        attempt.finish("COMPOSER_CHANGED_DURING_GATEWAY_CHECK")
                    }
                } catch (cancelled: CancellationException) {
                    attempt.finish("GATEWAY_ADMISSION_CHECK_CANCELLED")
                    throw cancelled
                } catch (_: Exception) {
                    _attachmentNotice.value = "The previous gateway submission could not be checked. Your draft is kept; reconnect and try again."
                    attempt.finish("GATEWAY_ADMISSION_CHECK_UNAVAILABLE")
                } finally {
                    gatewayAdmissionChecking = false
                }
            }
            if (attempt === voiceAttempt && checkJob.isActive) voicePreflightJob = checkJob
            return
        }
        if (checks.followUpRunId != null && (currentFollowUpTarget(attempt.voiceResponsePolicy != null) != checks.followUpRunId || pendingGatewayHandoff != null)) {
            _attachmentNotice.value = "The active answer changed. Your draft is ready to send."
            attempt.finish("FOLLOW_UP_TARGET_CHANGED")
            return
        }
        attempt.stage(SendAttemptTrace.Stage.READY_TO_SUBMIT)
        val githubModel = githubUid?.takeIf { acceptedTools.combined == null }?.let(acceptedModels::getValue)
        // Keep an explicit Queue choice in FIFO order even if the run ended during admission.
        if (checks.queueRequested || checks.followUpRunId != null || gatewayQueued || pendingGatewayHandoff != null || isGenerationBusy() || !hasUnpausedProfile() || _pendingPrompts.value.isNotEmpty()) {
            if (privateChat) {
                _attachmentNotice.value = "Private messages cannot be queued. Your draft is kept until the chat is ready."
                attempt.finish("PRIVATE_QUEUE_UNAVAILABLE")
                return
            }
            if (durablePromptQueue != null) {
                if (queueSubmissionPending) {
                    attempt.finish("QUEUE_SAVE_IN_PROGRESS")
                    return
                }
                val roomId = _chatRoom.value.id
                if (roomId == 0) {
                    _attachmentNotice.value = "The conversation is starting. Your draft is kept; send it again when ready."
                    attempt.finish("CONVERSATION_STARTING")
                    return
                }
                queueSubmissionPending = true
                val snapshot = attachments.toList()
                viewModelScope.launch {
                    try {
                        if (attempt.stopped) return@launch
                        durablePromptQueue.enqueue(
                            roomId,
                            questionText,
                            dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload(
                                snapshot.mapNotNull { it.attachment },
                                acceptedProfiles,
                                acceptedModels,
                                acceptedTools,
                                requestId = attempt.requestId,
                                gateway = gatewaySelection,
                                gatewayHandoff = pendingGatewayHandoff,
                                followUpRunId = checks.followUpRunId
                            )
                        )
                        if (attempt.stopped) {
                            cancelVoiceRuns(durablePromptQueue.stopVoiceRequest(roomId, attempt.requestId))
                            return@launch
                        }
                        if (transcriptWindow.value.end != null) returnToLatest()
                        pendingResearchContinuation = null
                        approvedResearchPlan = null
                        attempt.finish("DURABLY_QUEUED")
                        markStartupTurnAccepted(roomId)
                        if (nextMessageProfileUid.value == oneMessageUid) savedStateHandle["nextMessageProfileUid"] = null
                        webSelection.accepted()
                        if (question.text.toString() == questionText) {
                            savedStateHandle["photoTextOnly"] = false
                            question.clearText()
                        }
                        _selectedAttachments.update { current -> current.filterNot { it in snapshot } }
                        _attachmentNotice.value = when {
                            pendingGatewayHandoff != null -> "Saved. The original Gateway task will return its retained tool results first; your new instruction waits for that job to finish."
                            checks.followUpRunId != null -> "Follow-up requested. If the answer can’t accept it, it will stay in the queue."
                            else -> null
                        }
                    } catch (cancellation: CancellationException) {
                        attempt.finish("QUEUE_SAVE_CANCELLED")
                        throw cancellation
                    } catch (failure: Exception) {
                        attempt.finish("QUEUE_SAVE_FAILED")
                        _attachmentNotice.value = failure.message?.takeIf { pendingGatewayHandoff != null && failure is IllegalArgumentException }
                            ?: "Could not save the queued prompt. Your draft is kept."
                    } finally {
                        queueSubmissionPending = false
                    }
                }
                return
            }
            webSelection.accepted()
            savedStateHandle["photoTextOnly"] = false
            queuedPrompts.addLast(QueuedPrompt(questionText, attachments.toList(), oneMessageUid, acceptedTools, githubModel, attempt))
            savedStateHandle["nextMessageProfileUid"] = null
            _queuedPromptCount.value = queuedPrompts.size
            question.clearText()
            _selectedAttachments.value = emptyList()
            if (transcriptWindow.value.end != null) returnToLatest()
            pendingResearchContinuation = null
            approvedResearchPlan = null
            attempt.finish("SESSION_QUEUED")
            return
        }
        savedStateHandle["nextMessageProfileUid"] = null
        sendQuestion(questionText, attachments, profileUid = oneMessageUid, acceptedTools = acceptedTools, githubModel = githubModel, attempt = attempt, combinedPrior = combinedPrior, webSelection = webSelection)
    }

    /** Read-only configuration preview; it neither reserves work nor dispatches a provider request. */
    internal fun configuredComposerProfiles(): List<PlatformV2> {
        val configured = try {
            captureCombinedTools(question.text.toString(), _groupedMessages.value.userMessages)
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        return resolveComposerConfiguredProfiles(
            configuredProfiles = _platformsInApp.value,
            activeProfileUids = _activePlatformUids.value,
            pausedProfileUids = _disabledPlatformUids.value,
            conversationModels = _chatPlatformModels.value,
            nextMessageProfileUid = nextMessageProfileUid.value,
            combinedProfileUids = configured.combined?.requested?.participantUids,
            combinedModels = configured.combined?.requested?.requestedModels.orEmpty()
        )
    }

    private fun captureCombinedTools(text: String, priorUsers: List<MessageV2>): ChatMcpToolConfig {
        val tools = _chatToolConfig.value.let { current ->
            val selected = current.research ?: featureSettings.value.conversationResearch[_chatRoom.value.id]
            when {
                selected == null || !selected.researchToggle || selected.depth <= 0 -> current
                dev.chungjungsoo.gptmobile.data.research.isResearchConversationOnly(text) -> current.copy(research = selected.copy(researchToggle = false, continuation = null))
                else -> {
                    val effort = selected.effortPreset ?: researchPresetForDepth(selected.depth)
                    val link = continuationFor(text)
                    current.copy(research = selected.withEffortPreset(effort).copy(continuation = link), intelligenceEffort = effort)
                }
            }
        }
        val room = _chatRoom.value
        if (room.conversationMode != ConversationMode.COMBINED) return tools.copy(combined = null)
        val recovery = dev.chungjungsoo.gptmobile.data.agent.resolveTaskRecovery(priorUsers + MessageV2(chatId = room.id, content = text, platformType = null))
        val available = _activePlatformUids.value.filterNot { it in _disabledPlatformUids.value }
        val selected = if (recovery?.primaryOnly == true) {
            val primary = room.combinedPrimaryUid ?: room.activePlatform.firstOrNull()
            require(primary != null && primary in available) { "The designated primary is unavailable. Enable it or select an approved primary before continuing." }
            listOf(primary)
        } else {
            available.ifEmpty { _activePlatformUids.value }
        }
        val profiles = _platformsInApp.value.filter { it.enabled }.associateBy { it.uid }
        require(selected.isNotEmpty() && selected.all { it in profiles }) { "Select an available profile before sending." }
        selected.forEach { uid ->
            val profile = resolvePlatformModel(profiles.getValue(uid))
            val reason = dev.chungjungsoo.gptmobile.data.agent.CombinedProviderEligibility.unavailableReason(profile, recovery?.originalRequest ?: text)
            require(reason == null) { "${profile.name} cannot contribute to this Combined request: $reason Review the selected profiles; your draft is kept." }
        }
        val preferences = featureSettings.value.conversationCombined[room.id]
            ?: dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings()
        // The application preflight elects a viable writer from this accepted
        // roster before collection. A primary's output limit must not reject a
        // turn that another selected model can deliver.
        val requested = dev.chungjungsoo.gptmobile.data.agent.CombinedPolicyResolver.accept(
            settings = tools.intelligenceEffort?.takeIf { preferences.isSupported }?.let { preferences.copy(effort = it.combinedStop) } ?: preferences,
            singlePass = true,
            participantUids = selected,
            requestedModels = selected.associateWith { resolvePlatformModel(profiles.getValue(it)).model },
            userPrompt = recovery?.originalRequest ?: text,
            preferredOwnerUid = room.combinedPrimaryUid,
            requestedTemperatures = selected.associateWith { preferences.creativity ?: resolvePlatformModel(profiles.getValue(it)).temperature },
            acceptedResearch = (tools.research ?: featureSettings.value.conversationResearch[room.id])?.normalized()
                ?.takeIf { it.researchToggle && it.depth > 0 && !dev.chungjungsoo.gptmobile.data.research.isResearchConversationOnly(recovery?.originalRequest ?: text) }?.let { research ->
                    dev.chungjungsoo.gptmobile.data.agent.CombinedResearchRequirement(
                        depth = research.depth,
                        sourceGoal = selected.maxOf { uid ->
                            dev.chungjungsoo.gptmobile.data.model.effectiveResearchPlan(featureSettings.value, uid, research).sourceGoal.toLong()
                        }.coerceAtLeast(1),
                        contentScope = research.scope.name,
                        gatewayConnectionUid = research.gatewayConnectionUid,
                        allowNativeFallback = research.allowNativeFallback,
                        examinationRequested = featureSettings.value.researchFeature.enabled && featureSettings.value.researchFeature.autoExamination != dev.chungjungsoo.gptmobile.data.research.feature.AutoExamination.OFF && research.academicEligibleByUi,
                        independentReviewRequested = selected.any { featureSettings.value.delegationFor(it).reviewerEnabled }
                    )
                }
        )
        return tools.copy(
            combined = dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext(
                requested = requested,
                rootBudgetId = UUID.randomUUID().toString(),
                chatId = room.id,
                persistBudget = !room.isTemporary
            )
        )
    }

    private fun isGenerationBusy(): Boolean =
        pendingRunDispatches > 0 ||
            pendingMessageGrouping > 0 ||
            _loadingStates.value.any { it != LoadingState.Idle } ||
            agentRunCoordinator.activeRuns.value.any { (runId, run) -> run.chatId == _chatRoom.value.id && _agentRunsById.value[runId]?.status != AgentRunStatus.WAITING_REMOTE_JOB }

    private fun githubModelCurrent(tools: ChatMcpToolConfig, model: String?): Boolean {
        val uid = tools.github?.mainProfileUid?.takeIf { tools.combined == null } ?: return true
        val profile = _platformsInApp.value.singleOrNull { it.uid == uid && it.enabled } ?: return false
        if (uid !in _activePlatformUids.value || uid in _disabledPlatformUids.value) return false
        return profile.model == model && resolvePlatformModel(profile).model == model
    }

    private fun drainPromptQueueIfIdle() {
        if (durablePromptQueue != null) return
        if (isGenerationBusy() || queuedPrompts.isEmpty() || !hasUnpausedProfile()) return
        val next = queuedPrompts.first()
        val selected = next.profileUid
        if (selected != null && (selected !in _activePlatformUids.value || selected in _disabledPlatformUids.value)) return
        if (!githubModelCurrent(next.tools, next.githubModel)) {
            _attachmentNotice.value = "Restore the original GitHub profile and model to continue this queue."
            return
        }
        queuedPrompts.removeFirst()
        _queuedPromptCount.value = queuedPrompts.size
        sendQuestion(next.text, next.attachments, queued = next, profileUid = next.profileUid, acceptedTools = next.tools, githubModel = next.githubModel, attempt = next.attempt.queuedContinuation())
    }

    fun removeQueuedPrompt(id: String) {
        viewModelScope.launch { durablePromptQueue?.remove(id) }
    }
    fun editQueuedPrompt(expected: PendingPrompt, text: String) {
        viewModelScope.launch {
            try {
                durablePromptQueue?.edit(expected, text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _attachmentNotice.value = error.message ?: "Could not update the queued message."
            }
        }
    }
    fun pauseQueuedPrompt(id: String, paused: Boolean) {
        viewModelScope.launch { durablePromptQueue?.pause(id, paused) }
    }
    fun moveQueuedPrompt(id: String, otherId: String) {
        viewModelScope.launch { durablePromptQueue?.move(id, otherId) }
    }
    fun moveQueuedPromptToEdge(id: String, first: Boolean) {
        viewModelScope.launch { durablePromptQueue?.moveToEdge(id, first) }
    }

    fun setQueuedPromptsPaused(chatId: Int, ids: List<String>, paused: Boolean) {
        viewModelScope.launch {
            try {
                val changed = durablePromptQueue?.setSelectedPaused(chatId, ids, paused) ?: 0
                if (changed == 0 && ids.isNotEmpty()) {
                    _attachmentNotice.value = "The selected messages could not be changed or already have that status."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _attachmentNotice.value = error.message ?: "Could not update the selected queue."
            }
        }
    }

    fun clearQueuedPrompts(chatId: Int, ids: List<String>) {
        viewModelScope.launch {
            try {
                val removed = durablePromptQueue?.clearSelected(chatId, ids) ?: 0
                if (removed < ids.distinct().size) {
                    _attachmentNotice.value = "Some messages had already started or were being added. Their saved work was kept."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _attachmentNotice.value = error.message ?: "Could not clear the selected queue."
            }
        }
    }

    private fun hasUnpausedProfile(): Boolean = _activePlatformUids.value.any { it !in _disabledPlatformUids.value }

    fun togglePlatformDisabled(platformUid: String) {
        if (platformUid !in _activePlatformUids.value) return
        _disabledPlatformUids.update { disabled ->
            if (platformUid in disabled) {
                disabled - platformUid
            } else {
                disabled + platformUid
            }
        }
        durablePromptQueue?.setPausedProfiles(_chatRoom.value.id, _disabledPlatformUids.value)
        advancePendingGeneration()
    }

    fun removeCombinedFailureProfile(platformUid: String) = updatePlatformMembership(platformUid, false, offerUndo = true)

    fun finishRemovedProfileNotice(undo: Boolean) {
        val removed = _removedCombinedProfile.value ?: return
        _removedCombinedProfile.value = null
        if (undo) setPlatformMembership(removed.first, true)
    }

    fun setPlatformMembership(platformUid: String, active: Boolean) {
        if (startupDestination && !_startupFirstTurnAccepted.value) {
            if (active != (platformUid in _startupSelection.value.profileUids)) selectStartupProfile(platformUid)
            return
        }
        updatePlatformMembership(platformUid, active, offerUndo = false)
    }

    private fun updatePlatformMembership(platformUid: String, active: Boolean, offerUndo: Boolean) {
        if (_chatToolConfig.value.github != null) return
        // Reserve the change before launching: a queued turn must not dispatch with
        // membership that has not yet been persisted or given a stable response slot.
        pendingRunDispatches += 1
        viewModelScope.launch {
            try {
                platformMembershipMutex.withLock {
                    val current = _activePlatformUids.value
                    val platform = _platformsInApp.value.firstOrNull { it.uid == platformUid }
                    if (active && platform?.enabled != true) return@withLock
                    val updated = if (active) (current + platformUid).distinct() else current - platformUid
                    if (updated.isEmpty()) {
                        _attachmentNotice.value = "At least one AI profile must remain active."
                        return@withLock
                    }
                    if (updated == current) return@withLock

                    val updatedRoom = agentRunCoordinator.withChatGate(_chatRoom.value.id) {
                        chatRepository.updateChatPlatforms(_chatRoom.value, updated)
                    }
                    _chatRoom.value = updatedRoom
                    applyChatPlatformState(updatedRoom)
                    if (!active && offerUndo) _removedCombinedProfile.value = platformUid to (platform?.name ?: "Profile")
                    if (!active && updatedRoom.conversationMode == ConversationMode.COMBINED) {
                        agentRunCoordinator.removeCombinedProfile(updatedRoom.id, platformUid)
                        _groupedMessages.value.userMessages.forEach { user ->
                            acceptedCombinedTurn(user.id)?.let { accepted -> agentRunCoordinator.resumeCombinedCollection(updatedRoom.id, user.id, accepted.context.rootBudgetId) }
                        }
                    }
                    if (active && platform != null && platformUid !in _chatPlatformModels.value) {
                        _chatPlatformModels.update { it + (platformUid to platform.model) }
                        if (updatedRoom.id > 0) {
                            chatRepository.saveChatPlatformModels(updatedRoom.id, _chatPlatformModels.value)
                        }
                    }
                    updateLocalNetworkRequirement(_platformsInApp.value)
                    loadAvailableChatTools()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not update AI profiles for this conversation."
            } finally {
                pendingRunDispatches -= 1
                advancePendingGeneration()
            }
        }
    }

    fun continueWithTime(turn: Int, profileUid: String?) {
        if (turn != _groupedMessages.value.userMessages.lastIndex || isGenerationBusy() || profileUid !in enabledPlatformsInChat) return
        selectNextMessageProfile(profileUid)
        if (profileUid == null || nextMessageProfileUid.value != profileUid) return
        submitOrQueueQuestion(dev.chungjungsoo.gptmobile.data.github.GitHubExecutionLimits.RENEWAL_EXAMPLE, emptyList())
    }

    // The composer or active turn can change while a chip is fading out.
    private fun canSendReply(expectedTurn: MessageV2): Boolean =
        expectedTurn.chatId == _chatRoom.value.id &&
            _sendPreparation.value.isEmpty() &&
            !newerHistoryAvailable.value &&
            _groupedMessages.value.userMessages.lastOrNull() == expectedTurn &&
            question.text.isEmpty() &&
            _selectedAttachments.value.isEmpty() &&
            _queuedPromptCount.value == 0 &&
            _gatewayQueueState.value == null &&
            !gitHubApprovalPending &&
            !isGenerationBusy()

    internal fun canAnswerVoiceQuestion(user: MessageV2): Boolean =
        !leavingConversation &&
            canSendReply(user) &&
            !questionBlocked() &&
            !voiceReplyPolicy.translationOnly &&
            _chatToolConfig.value.voiceResponsePolicy?.translationOnly != true &&
            _promptDelivery.value == null &&
            _draftQuestion.value == null

    private fun submitReply(request: String, expectedTurn: MessageV2, voice: Boolean) {
        if (leavingConversation || !canSendReply(expectedTurn) || (voice && voiceReplyPolicy.translationOnly)) return
        // Reuse privacy, room readiness and durable admission checks. A blocked send
        // leaves the question editable. Only typed input can act on a GitHub design.
        question.edit { append(request) }
        submitComposer(voiceResponsePolicy = if (voice) voiceReplyPolicy else null, fromSuggestion = true)
    }

    internal fun answerClarification(offer: ReplyQuestion, indices: List<Int>, custom: String = "", onIllustration: ((String, List<String>) -> Unit)? = null, onReview: (() -> Unit)? = null) {
        if (!offer.open || !canSendReply(offer.user) || leavingConversation || questionBlocked()) return
        if (offer.voice && voiceReplyPolicy.translationOnly || _chatToolConfig.value.voiceResponsePolicy?.translationOnly == true) return
        val messages = _groupedMessages.value
        val tab = _indexStates.value.getOrElse(messages.userMessages.lastIndex) { 0 }
        val combined = _chatRoom.value.conversationMode == ConversationMode.COMBINED
        val current = clarificationSource(
            messages.userMessages.lastOrNull(),
            messages.assistantMessages.lastOrNull().orEmpty(),
            tab,
            combined,
            _agentRunsById.value
        )
        if (current == null || current != offer.answer || _promptDelivery.value != null || _draftQuestion.value != null) return
        // A clarification belongs to the answering profile. Never forward its text to other tabs.
        val uid = current.platformType ?: return
        if (!_chatRoom.value.acceptsClarification(current, _activePlatformUids.value, _disabledPlatformUids.value, nextMessageProfileUid.value)) return
        if (actionableClarification(current.content, combined) != offer.prompt) return
        val research = researchPanelsVisible(true, _chatToolConfig.value)
        if (research != (onReview != null)) return
        if (onIllustration != null) {
            val selected = offer.prompt.choiceText(indices, custom) ?: return
            dev.chungjungsoo.gptmobile.studio.StudioConversation.clarification(offer.user.content, selected)?.let {
                val references = offer.user.attachments.filter { photo ->
                    photo.isChatPhoto() && photo.localFilePath !in privatePhotoPaths && photo.filePathForDisplay !in privatePhotoPaths
                }.map { photo -> photo.filePathForDisplay }.take(8)
                offer.open = false
                onIllustration(it, references)
                return
            }
        }
        val request = if (research) {
            offer.researchBrief(indices, custom)
        } else {
            offer.prompt.answerText(indices, custom)
        } ?: return
        if (!combined && _activePlatformUids.value.size > 1) {
            selectNextMessageProfile(uid)
            if (nextMessageProfileUid.value != uid) return
        }
        offer.open = false
        if (onReview != null) {
            // canSendReply requires an empty composer. A cleared report draft no longer owns this reply.
            pendingResearchContinuation = null
            question.edit { append(request) }
            onReview()
        } else {
            submitReply(request, offer.user, voice = offer.voice)
        }
    }

    fun sendContinueResponse(expectedTurn: MessageV2, resumeReview: Boolean, voice: Boolean = false) {
        if (!leavingConversation && canSendReply(expectedTurn) && answerPendingGitHubChoice("continue")) return
        val request = if (resumeReview) "continue" else dev.chungjungsoo.gptmobile.data.research.CONTINUE_PREVIOUS_ANSWER
        submitReply(request, expectedTurn, voice)
    }

    private val designWriteMutex = kotlinx.coroutines.sync.Mutex()
    private val designPreferences = mutableMapOf<String, dev.chungjungsoo.gptmobile.data.github.GitHubDesignPreferences>()

    private fun designWorkspaceScope(key: String): String = key.split(':').getOrNull(1).orEmpty()
    private val _gitHubDesignStates = kotlinx.coroutines.flow.MutableStateFlow<Map<String, dev.chungjungsoo.gptmobile.data.github.GitHubDesignSelection>>(emptyMap())
    internal val gitHubDesignStates = _gitHubDesignStates.asStateFlow()

    internal fun loadGitHubDesign(key: String, design: dev.chungjungsoo.gptmobile.data.github.GitHubDesign) {
        viewModelScope.launch {
            designWriteMutex.lock()
            try {
                val existing = _gitHubDesignStates.value[key]
                val store = designDraftStore ?: return@launch
                val ephemeral = _chatRoom.value.isTemporary || _chatRoom.value.privacyModeLocked
                val scope = designWorkspaceScope(key)
                val preferences = if (ephemeral || scope.isBlank()) {
                    dev.chungjungsoo.gptmobile.data.github.GitHubDesignPreferences()
                } else {
                    designPreferences[scope] ?: (
                        store.read("github-design-preferences:$scope")?.let(dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist::decodePreferences)
                            ?: dev.chungjungsoo.gptmobile.data.github.GitHubDesignPreferences()
                        ).also { designPreferences[scope] = it }
                }
                val saved = existing ?: (if (ephemeral) null else store.read("github-design:$key"))?.let {
                    requireNotNull(dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.decode(it)) { "Invalid saved design" }
                }
                val next = when {
                    saved == null || saved.design.id != design.id ->
                        dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.applyPreferences(design, preferences)
                    saved.design.revision < design.revision ->
                        dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.revise(saved, design)
                    else -> saved
                }
                val synchronized = next.copy(learnPreferences = preferences.enabled && !ephemeral)
                _gitHubDesignStates.value = _gitHubDesignStates.value + (key to synchronized)
                if (!ephemeral && next != saved) store.write("github-design:$key", dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.encode(next))
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                _attachmentNotice.value = "The saved design could not be loaded or updated."
            } finally {
                designWriteMutex.unlock()
            }
        }
    }

    internal fun saveGitHubDesign(key: String, state: dev.chungjungsoo.gptmobile.data.github.GitHubDesignSelection) {
        val previous = _gitHubDesignStates.value[key]
        val ephemeral = _chatRoom.value.isTemporary || _chatRoom.value.privacyModeLocked
        val scope = designWorkspaceScope(key)
        val oldPreferences = designPreferences[scope] ?: dev.chungjungsoo.gptmobile.data.github.GitHubDesignPreferences()
        val preferences = when {
            ephemeral || scope.isBlank() -> oldPreferences
            previous?.learnPreferences != state.learnPreferences && !state.learnPreferences ->
                dev.chungjungsoo.gptmobile.data.github.GitHubDesignPreferences()
            state.learnPreferences && (oldPreferences.enabled || previous?.learnPreferences == false) -> {
                val choices = state.design.features.associate { feature ->
                    "${state.design.id}:${feature.id}" to (feature.id in state.selected)
                }
                dev.chungjungsoo.gptmobile.data.github.GitHubDesignPreferences(true, (oldPreferences.choices + choices).entries.toList().takeLast(1000).associate { it.toPair() })
            }
            else -> oldPreferences
        }
        designPreferences[scope] = preferences
        val normalized = state.copy(learnPreferences = preferences.enabled && !ephemeral)
        _gitHubDesignStates.value = _gitHubDesignStates.value.mapValues { (otherKey, other) ->
            if (designWorkspaceScope(otherKey) == scope) other.copy(learnPreferences = normalized.learnPreferences) else other
        } + (key to normalized)
        if (ephemeral) return
        viewModelScope.launch {
            designWriteMutex.lock()
            try {
                val store = designDraftStore ?: error("Design storage unavailable")
                val latest = _gitHubDesignStates.value[key] ?: return@launch
                store.write("github-design:$key", dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.encode(latest))
                if (scope.isNotBlank()) {
                    store.write("github-design-preferences:$scope", dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.encodePreferences(designPreferences.getValue(scope)))
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                _attachmentNotice.value = "Design selections could not be saved."
            } finally {
                designWriteMutex.unlock()
            }
        }
    }

    private fun currentGitHubDesigns(): Map<String, dev.chungjungsoo.gptmobile.data.github.GitHubDesignSelection> {
        val workspace = chatToolConfig.value.github ?: return emptyMap()
        val prefix = "${_chatRoom.value.id}:${dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions.workspaceKey(workspace)}:"
        return _gitHubDesignStates.value.filterKeys { it.startsWith(prefix) }
    }

    private fun handleGitHubDesignCommand(text: String, queueRequested: Boolean): Boolean {
        val entries = currentGitHubDesigns().entries
        if (entries.isEmpty()) return false
        val implementation = dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.implementationCommand(text)
        if (entries.size > 1 &&
            (
                implementation != null ||
                    entries.any { dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.selectionCommand(it.value, text) != null }
                )
        ) {
            _attachmentNotice.value = "Several designs are available. Use the controls on the intended design."
            return true
        }
        val entry = entries.singleOrNull() ?: return false
        if (implementation != null) {
            val state = when (implementation) {
                dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.Implementation.SELECTED -> entry.value
                dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.Implementation.ALL ->
                    dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.change(entry.value, entry.value.design.features.map { it.id })
            }
            submitGitHubDesign(entry.key, state, queueRequested)
            return true
        }
        val next = dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.selectionCommand(entry.value, text) ?: return false
        saveGitHubDesign(entry.key, next)
        return true
    }

    internal suspend fun loadGitHubDesignProof(
        key: String,
        run: dev.chungjungsoo.gptmobile.data.database.entity.AgentRun,
        response: dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
    ): Set<String> {
        val room = _chatRoom.value
        val workspace = chatToolConfig.value.github ?: return emptySet()
        val prefix = "${room.id}:${dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions.workspaceKey(workspace)}:"
        if (!key.startsWith(prefix) ||
            room.isTemporary ||
            room.privacyModeLocked ||
            run.chatId != room.id ||
            response.chatId != room.id ||
            run.assistantMessageId != response.id ||
            response.currentRunId != run.runId ||
            response.ownershipFence != run.ownershipFence
        ) {
            return emptySet()
        }
        val request = _groupedMessages.value.userMessages.firstOrNull { it.id == run.userMessageId && it.chatId == room.id } ?: return emptySet()
        if (request.content.lineSequence().lastOrNull() != "Design tracking: $key") return emptySet()
        return try {
            val receipt = diagnosticWorkspace?.protectedSynthesisCheckpoint(
                dev.chungjungsoo.gptmobile.data.github.GitHubRunAcceptance.key(run.runId, run.ownershipFence)
            )
            dev.chungjungsoo.gptmobile.data.github.GitHubDesignVerification.read(
                receipt,
                run.runId,
                run.ownershipFence,
                room.id,
                response.id,
                response.content
            )
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            emptySet()
        }
    }

    internal fun implementGitHubDesign(key: String, state: dev.chungjungsoo.gptmobile.data.github.GitHubDesignSelection) {
        submitGitHubDesign(key, state, queueRequested = false)
    }

    private fun submitGitHubDesign(key: String, state: dev.chungjungsoo.gptmobile.data.github.GitHubDesignSelection, queueRequested: Boolean) {
        val room = _chatRoom.value
        val workspace = chatToolConfig.value.github ?: return
        val expectedPrefix = "${room.id}:${dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions.workspaceKey(workspace)}:"
        if (room.id <= 0 || !key.startsWith(expectedPrefix) || state.selected.isEmpty()) return
        val valid = dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.change(state, state.selected)
        val request = dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.implementationRequest(valid) + "\nDesign tracking: $key"
        submitOrQueueQuestion(request, emptyList(), checks = SendChecks(queueRequested = queueRequested))
        saveGitHubDesign(key, valid.copy(submitted = valid.submitted + valid.selected))
    }

    fun sendPromptResponse(promptText: String, expectedTurn: MessageV2, voice: Boolean = false) {
        val request = ChatResponseActionParser.answerRequest(promptText) ?: return
        submitReply(request, expectedTurn, voice)
    }

    internal suspend fun prepareListeningSession(
        states: StateFlow<dev.chungjungsoo.gptmobile.data.voice.VoiceState>,
        profile: PlatformV2,
        config: ChatMcpToolConfig,
        remoteAllowed: Boolean
    ) {
        val room = _chatRoom.value
        if (room.id <= 0 || room.isTemporary || room.privacyModeEnabled || room.privacyModeLocked || !profile.enabled || config.voiceResponsePolicy?.translationOnly == true) return
        fun mayPreviewMemory() = !profile.excludesMemory() &&
            !room.privacyModeEnabled &&
            featureSettings.value.isToolPluginEnabledForProfile(profile.uid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.LOCAL_MEMORY)
        val memory = memoryPreview?.takeIf { mayPreviewMemory() }
        val owner = memory?.openVoice(room.id, profile.uid)
        try {
            dev.chungjungsoo.gptmobile.data.readiness.prepareWhileListening(
                states,
                warmCatalogues = {
                    if (!profile.disableAllTools && !config.allToolsDisabled) {
                        chatRepository.warmVoiceCatalogues(room.id, profile.uid, config, remoteAllowed, _groupedMessages.value.assistantMessages)
                    }
                },
                warmMemory = { if (mayPreviewMemory()) memory?.warmMetadata() },
                searchMemory = { text ->
                    if (owner != null && mayPreviewMemory() && VoiceAssistantCommand.detect(text) == null) {
                        withContext(Dispatchers.Default) {
                            val effort = chatRepository.memoryPreviewEffort(room.id, profile, config.intelligenceEffort) ?: return@withContext
                            memory.previewVoice(owner, text, profile.isPrivateDestination(), profile.compatibleType == ClientType.LITERT_LM, _groupedMessages.value.userMessages.takeLast(2).joinToString("\n") { it.content.takeLast(1000) }, effort = effort)
                        }
                    }
                }
            )
        } finally {
            if (owner != null) memory.closeVoice(owner)
        }
    }

    /** Check the selected account and privacy policy before activating microphone capture. */
    suspend fun preflightVoiceProfile(profile: PlatformV2) {
        val room = _chatRoom.value
        check(_voiceRoomReady.value)
        withContext(dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext(room.id.takeIf { it > 0 }, room.id <= 0 || room.privacyModeEnabled || room.privacyModeLocked)) {
            chatRepository.preflightAnswerPrivacy(profile)
        }
    }

    /** Preserve an unsent recognized draft through the existing durable conversation draft path. */
    fun checkpointVoiceDraft(text: String) {
        if (!_isLoaded.value) return
        // The recognizer emits a review draft before submission. Keep local commands out of the composer.
        if (localVoiceCommand(text) != null) return
        question.edit { replace(0, length, text.take(8000)) }
        checkpointComposer()
    }

    fun selectVoiceProfile(uid: String, complete: (Boolean) -> Unit = {}) {
        if (!_isLoaded.value || _loadingStates.value.any { it != LoadingState.Idle } || pendingRunDispatches > 0 || _chatToolConfig.value.github != null) {
            _attachmentNotice.value = "Finish the current reply before changing the voice profile."
            complete(false)
            return
        }
        val profile = _platformsInApp.value.firstOrNull { it.uid == uid && it.enabled } ?: return complete(false)
        if (rejectUnavailableFreeProfile(profile)) return complete(false)
        pendingRunDispatches++
        viewModelScope.launch {
            try {
                platformMembershipMutex.withLock {
                    val updated = agentRunCoordinator.withChatGate(_chatRoom.value.id) {
                        chatRepository.updateChatPlatforms(_chatRoom.value, listOf(uid))
                    }
                    _chatRoom.value = updated
                    applyChatPlatformState(updated)
                    settingRepository.mutateFeatureSettings { it.copy(voiceProfileUid = uid) }
                    savedStateHandle["nextMessageProfileUid"] = null
                }
                complete(true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not change the voice profile. Try again."
                complete(false)
            } finally {
                pendingRunDispatches--
            }
        }
    }

    /** Voice uses the normal durable chat dispatcher and never bypasses tool approvals. */
    var voiceSubmissionRejection: String? = null
        private set

    private fun localVoiceCommand(text: String): VoiceAssistantCommand? =
        if (voiceAssistant?.options?.value?.enabled == true && !voiceReplyPolicy.translationOnly) voiceAssistant.commandFor(text) else null

    private val pendingSpokenStudio = MutableStateFlow<Triple<Int, Long, String>?>(null)
    internal val spokenStudio = pendingSpokenStudio.asStateFlow()

    internal fun prepareSpokenStudio(prompt: String): Boolean {
        if (!_isLoaded.value || leavingConversation || voiceReplyPolicy.translationOnly || localVoiceCommand(prompt) != null) return false
        val room = _chatRoom.value
        if (!spokenStudioIntent(prompt)) return false
        checkpointVoiceDraft(prompt)
        pendingSpokenStudio.value = Triple(room.id, room.createdAt, prompt)
        return true
    }

    internal fun consumeSpokenStudio(request: Triple<Int, Long, String>) = pendingSpokenStudio.compareAndSet(request, null)

    fun submitVoiceTranscript(text: String): Boolean {
        val profileUid = _activePlatformUids.value.singleOrNull()?.takeIf { uid -> _platformsInApp.value.any { it.uid == uid && it.enabled } }
        voiceSubmissionRejection = when {
            !_isLoaded.value || !_voiceRoomReady.value -> "CONVERSATION_STARTING"
            text.isBlank() -> "VALIDATION_REJECTED"
            !featureSettings.value.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.VOICE_CHAT) -> "VOICE_CHAT_DISABLED"
            profileUid == null -> "PROFILE_UNAVAILABLE"
            _voiceAdmission.value?.stage in setOf(VoiceAdmissionStage.CHECKING, VoiceAdmissionStage.QUEUED) -> "QUEUE_SAVE_IN_PROGRESS"
            else -> null
        }
        if (voiceSubmissionRejection != null || profileUid == null) return false
        val request = VoiceTurnAdmission(UUID.randomUUID().toString(), _chatRoom.value.id, profileUid)
        val assistant = voiceAssistant
        val command = localVoiceCommand(text)
        if (assistant != null && command != null && !assistantAllowed(request.chatId, profileUid)) {
            discardVoiceProposal()
            voiceSubmissionRejection = "VOICE_ASSISTANT_UNAVAILABLE"
            return false
        }
        _voiceAssistantReply.value = null
        assistantJob = null
        updateVoiceAdmission(request)
        if (assistant != null && command != null) {
            submitAssistantCommand(assistant, request, command, text.trim())
            return true
        }
        discardVoiceProposal()
        checkpointVoiceDraft(text.trim())
        val attempt = voiceTrace(request, text.trim(), voiceLearningReceipt(request))
        voiceAttempt = attempt
        submitOrQueueQuestion(text.trim(), emptyList(), attempt)
        return true
    }

    private fun submitAssistantCommand(assistant: VoiceAssistant, request: VoiceTurnAdmission, command: VoiceAssistantCommand, text: String) {
        val uid = request.profileUid
        fun ownsRequest() = _voiceAdmission.value == request && assistantAllowed(request.chatId, uid)
        fun mayRecall() = featureSettings.value.isToolPluginEnabledForProfile(uid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.LOCAL_MEMORY) &&
            _platformsInApp.value.any { it.uid == uid && it.enabled && !it.excludesMemory() }
        assistantJob = viewModelScope.launch {
            val response = try {
                assistant.respond(command, text, uid, request.chatId, ::mayRecall, ::ownsRequest)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "I couldn't confirm that. Check Virtual Assist before trying again."
            }
            if (_voiceAdmission.value != request) return@launch
            if (!ownsRequest()) {
                updateVoiceAdmission(request.copy(stage = VoiceAdmissionStage.FAILED, reason = "VOICE_ASSISTANT_UNAVAILABLE"))
                return@launch
            }
            // No user-message ID, provider, persisted transcript or synthetic model run.
            updateVoiceAdmission(request.copy(stage = VoiceAdmissionStage.ACCEPTED))
            _voiceAssistantReply.value = VoiceAssistantReply(request.requestId, response)
        }
    }

    fun cancelActiveRuns() {
        _chatRoom.value.id.takeIf { it > 0 }?.let(agentRunCoordinator::cancelChat)
    }

    fun requestIntelligenceControl(expected: dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunControlSnapshot, action: dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunAction) {
        val room = _chatRoom.value
        val owner = expected.owner
        val run = _agentRunsById.value[owner.runId] ?: return
        if (room.id != owner.chatId ||
            room.isTemporary ||
            room.privacyModeLocked ||
            run.chatId != owner.chatId ||
            run.assistantMessageId != owner.assistantMessageId ||
            run.userMessageId != owner.userMessageId ||
            run.profileUid != owner.profileUid ||
            run.ownershipFence != owner.ownershipFence ||
            run.status != AgentRunStatus.RUNNING
        ) {
            return
        }
        viewModelScope.launch {
            val accepted = try {
                agentRunCoordinator.requestIntelligenceControl(expected, action)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!accepted && _chatRoom.value.id == owner.chatId) {
                _attachmentNotice.value = "That active-run request is no longer available. The current execution and its saved work were not changed."
            }
        }
    }

    fun stopResearchAttempt(rootWorkId: String) {
        controlResearch(rootWorkId, dev.chungjungsoo.gptmobile.data.research.ResearchRootControl.STOPPED)
    }

    fun pauseResearch(rootWorkId: String) = controlResearch(rootWorkId, dev.chungjungsoo.gptmobile.data.research.ResearchRootControl.PAUSED)

    fun resumePausedResearch(rootWorkId: String) = controlResearch(rootWorkId, dev.chungjungsoo.gptmobile.data.research.ResearchRootControl.RUNNING)

    fun finishResearchNow(rootWorkId: String) = controlResearch(rootWorkId, dev.chungjungsoo.gptmobile.data.research.ResearchRootControl.FINISH_NOW)

    private fun controlResearch(rootWorkId: String, next: dev.chungjungsoo.gptmobile.data.research.ResearchRootControl) {
        val room = _chatRoom.value
        val record = researchExecutionState.value[rootWorkId]?.takeIf { it.accepted.chatId == _chatRoom.value.id && !it.attempt.state.terminal } ?: return
        if (!pendingResearchControls.add(rootWorkId)) return
        viewModelScope.launch {
            try {
                if (_chatRoom.value.id != room.id || _chatRoom.value.isTemporary != room.isTemporary) return@launch
                val managed = record.accepted.researchIntelligencePolicyJson?.let { runCatching { dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy.decode(it).enabled }.getOrDefault(false) } == true
                val accepted = researchSessionStore?.controlResearch(rootWorkId, record.attempt, "user-research-control:${java.util.UUID.randomUUID()}", next, !room.isTemporary) == true
                if (!accepted && managed) {
                    _attachmentNotice.value = "This Research control is no longer available. Refresh the saved task before trying again."
                    return@launch
                }
                when (next) {
                    dev.chungjungsoo.gptmobile.data.research.ResearchRootControl.FINISH_NOW -> researchSessions.value.values.filter { it.chatId == room.id && it.turnId == rootWorkId }.forEach { researchSessionStore?.stop(it.runId) }
                    dev.chungjungsoo.gptmobile.data.research.ResearchRootControl.STOPPED -> {
                        // Persist the root authorization fence before cancelling in-flight work.
                        researchSessionStore?.updateExecution(rootWorkId, record.attempt, dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.CANCELLED, !room.isTemporary, reason = "USER_STOP")
                        val owned = _agentRunsById.value.values.filter { it.chatId == room.id && it.userMessageId == record.accepted.originatingUserMessageId }.mapTo(mutableSetOf()) { it.runId }
                        agentRunCoordinator.cancelRuns(owned)
                    }
                    else -> Unit
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "The Research control could not be saved. Its previous state and retained evidence are unchanged."
            } finally {
                pendingResearchControls.remove(rootWorkId)
            }
        }
    }

    fun retryResearch(rootWorkId: String) {
        val record = researchExecutionState.value[rootWorkId]?.takeIf { it.accepted.chatId == _chatRoom.value.id } ?: return
        if (record.attempt.nextAction == dev.chungjungsoo.gptmobile.data.research.ResearchNextAction.RECONCILE_REQUESTS) return
        resumeResearchAttempt(record)
    }

    fun reviewResearchPlan(rootWorkId: String) {
        val room = _chatRoom.value
        val record = researchExecutionState.value[rootWorkId]?.takeIf { it.accepted.chatId == room.id } ?: return
        if (_researchPlanSaving.value || record.attempt.nextAction == dev.chungjungsoo.gptmobile.data.research.ResearchNextAction.RECONCILE_REQUESTS) return
        if (!record.attempt.state.terminal && record.attempt.state != dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.BLOCKED_CONFIGURATION) return
        if (_groupedMessages.value.assistantMessages.flatten().any { it.linkedMessageId == record.accepted.originatingUserMessageId && it.isCombinedSynthesis() }) {
            _attachmentNotice.value = dev.chungjungsoo.gptmobile.data.research.FROZEN_RESEARCH_SCOPE_MESSAGE
            return
        }
        val request = ++researchPlanReviewRequest
        fun ownsReviewRequest() = researchPlanReviewRequest == request &&
            !_researchPlanSaving.value &&
            _chatRoom.value.id == room.id &&
            _chatRoom.value.isTemporary == room.isTemporary &&
            researchExecutionState.value[rootWorkId]?.let { it.accepted.taskId == record.accepted.taskId && it.attempt == record.attempt } == true
        viewModelScope.launch {
            try {
                val review = researchSessionStore?.questionPlanReview(rootWorkId, !room.isTemporary)
                if (!ownsReviewRequest()) return@launch
                if (review == null || review.plan.questions.size < 2) {
                    _attachmentNotice.value = "This research plan has no smaller question set to select."
                } else {
                    _researchPlanReview.value = review
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (ownsReviewRequest()) _attachmentNotice.value = failure.message ?: "Research scope could not be opened. Saved evidence is retained."
            }
        }
    }

    fun dismissResearchPlanReview() {
        if (!_researchPlanSaving.value) {
            researchPlanReviewRequest++
            _researchPlanReview.value = null
        }
    }

    fun saveResearchQuestionScope(retainedQuestionIds: Set<String>) {
        val room = _chatRoom.value
        val review = _researchPlanReview.value?.takeIf { it.chatId == room.id } ?: return
        if (!_researchPlanSaving.compareAndSet(false, true)) return
        val request = ++researchPlanReviewRequest
        fun ownsReview() = researchPlanReviewRequest == request &&
            _researchPlanReview.value == review &&
            _chatRoom.value.id == room.id &&
            _chatRoom.value.isTemporary == room.isTemporary &&
            researchExecutionState.value[review.rootWorkId]?.accepted?.taskId == review.taskId
        viewModelScope.launch {
            try {
                val saved = researchSessionStore?.narrowQuestionPlan(review, retainedQuestionIds, !room.isTemporary) ?: return@launch
                if (ownsReview() && _researchPlanReview.compareAndSet(review, null)) {
                    _attachmentNotice.value = "Research scope saved: ${saved.plan.questions.size} questions retained. Retry research to continue."
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (ownsReview()) _attachmentNotice.value = failure.message ?: "Research scope could not be saved. Review the current attempt and try again."
            } finally {
                _researchPlanSaving.value = false
            }
        }
    }

    fun reviewInterruptedResearch(rootWorkId: String) {
        val record = researchExecutionState.value[rootWorkId]?.takeIf { it.accepted.chatId == _chatRoom.value.id } ?: return
        if (!record.attempt.state.terminal || record.attempt.nextAction != dev.chungjungsoo.gptmobile.data.research.ResearchNextAction.RECONCILE_REQUESTS) return
        if (record.attempt.attemptId in pendingResearchRecoveries) return
        _interruptedResearchReview.value = ResearchInterruptedReview.capture(
            record,
            "reviewed-research-attempt:${record.attempt.attemptId}:${java.util.UUID.randomUUID()}",
            _agentRunsById.value,
            _platformsInApp.value.associate { it.uid to it.name },
            _groupedMessages.value.assistantMessages.flatten()
        )
    }

    fun dismissInterruptedResearchReview() {
        _interruptedResearchReview.value = null
    }

    fun authorizeReviewedResearchAttempt(actionId: String) {
        val review = _interruptedResearchReview.value?.takeIf { it.actionId == actionId && it.execution.accepted.chatId == _chatRoom.value.id } ?: return
        val current = researchExecutionState.value[review.execution.accepted.rootWorkId]
        if (current?.attempt != review.execution.attempt) {
            _interruptedResearchReview.compareAndSet(review, null)
            _attachmentNotice.value = "This research attempt changed. Review its current requests before starting another attempt."
            return
        }
        if (!_interruptedResearchReview.compareAndSet(review, null)) return
        resumeResearchAttempt(review.execution, review)
    }

    private fun resumeResearchAttempt(record: dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord, reviewed: ResearchInterruptedReview? = null, writingOnly: Boolean = false) {
        val needsReview = record.attempt.nextAction == dev.chungjungsoo.gptmobile.data.research.ResearchNextAction.RECONCILE_REQUESTS
        if (needsReview && reviewed?.execution != record) return
        if (!record.attempt.state.terminal && record.attempt.state != dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.BLOCKED_CONFIGURATION) return
        if (record.requiresFreshDraft(System.currentTimeMillis()) && !writingOnly) {
            prepareResearchDraft(record.accepted.taskText, record.accepted.targetSources, savedEffort = record.accepted.effortPreset)
            return
        }
        val turn = _groupedMessages.value.userMessages.indexOfFirst { it.id == record.accepted.originatingUserMessageId }
        if (turn < 0 || !pendingResearchRecoveries.add(record.attempt.attemptId)) return
        viewModelScope.launch {
            try {
                val responses = _groupedMessages.value.assistantMessages.getOrNull(turn).orEmpty()
                val deliveryRetry = writingOnly || record.attempt.nextAction == dev.chungjungsoo.gptmobile.data.research.ResearchNextAction.RETRY_DELIVERY || (needsReview && responses.any { it.isCombinedSynthesis() })
                val delivery = if (deliveryRetry) {
                    val failed = record.receipts.lastOrNull {
                        it.attemptId == record.attempt.attemptId &&
                            it.generation == record.attempt.generation &&
                            it.state == record.attempt.state
                    }
                    val runs = _agentRunsById.value
                    val owners = responses.mapIndexedNotNull { index, message ->
                        val run = message.currentRunId?.let(runs::get) ?: return@mapIndexedNotNull null
                        if (run.chatId != record.accepted.chatId ||
                            run.userMessageId != record.accepted.originatingUserMessageId ||
                            run.assistantMessageId != message.id ||
                            run.synthesisKey != null ||
                            message.isCombinedSynthesis() ||
                            run.profileUid != message.platformType ||
                            run.profileUid !in record.accepted.participantUids ||
                            run.status in setOf(AgentRunStatus.QUEUED, AgentRunStatus.RUNNING)
                        ) {
                            return@mapIndexedNotNull null
                        }
                        ResearchWriter(index, run.runId, run.profileUid)
                    }
                    researchDeliveryRetry(
                        synthesisPresent = responses.any { it.isCombinedSynthesis() },
                        hasSynthesisOwner = responses.any { message ->
                            val run = message.currentRunId?.let(runs::get)
                            message.isCombinedSynthesis() &&
                                run?.synthesisKey != null &&
                                run.assistantMessageId == message.id &&
                                run.chatId == record.accepted.chatId &&
                                run.userMessageId == record.accepted.originatingUserMessageId
                        },
                        acceptedCombined = acceptedCombinedTurn(record.accepted.originatingUserMessageId) != null,
                        combinedRoom = _chatRoom.value.conversationMode == ConversationMode.COMBINED,
                        failedRunId = failed?.runId,
                        failedProfileUid = failed?.profileUid,
                        writers = owners
                    )
                } else {
                    null
                }
                if (delivery == ResearchDeliveryRetry.Unavailable) {
                    _attachmentNotice.value = "The original writer is unavailable. Reopen this conversation or restore the profile to retry. Saved evidence is retained."
                    return@launch
                }
                if (delivery is ResearchDeliveryRetry.Direct) {
                    if (record.attempt.state == dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.PARTIAL) {
                        val writer = responses[delivery.writer.index]
                        val receipt = writer.timeline.lastOrNull { it.researchDeliveryReceipt != null }?.researchDeliveryReceipt
                        val matches = if (receipt != null && receipt.retryEligible && receipt.revisionId == record.attempt.checkpointId && !writer.hasHistoricalRevisionSelected()) {
                            try {
                                withContext(Dispatchers.IO) { receipt.matchesRevision(chatRepository.resolveCombinedMessage(writer).content) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                false
                            }
                        } else {
                            false
                        }
                        val current = _groupedMessages.value.assistantMessages.getOrNull(turn)?.getOrNull(delivery.writer.index)
                        if (!matches ||
                            _chatRoom.value.id != record.accepted.chatId ||
                            current == null ||
                            current.id != writer.id ||
                            current.currentRunId != writer.currentRunId ||
                            current.ownershipFence != writer.ownershipFence ||
                            current.hasHistoricalRevisionSelected()
                        ) {
                            _attachmentNotice.value = "Reopen the latest report to retry writing. Saved evidence is retained."
                            return@launch
                        }
                    }
                    // Advance only after the normal writer, provider, Gateway and ownership checks succeed.
                    retryChat(
                        turn,
                        delivery.writer.index,
                        dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.RETRY_WRITING,
                        expectedResearch = record
                    )
                    return@launch
                }
                val targets = responses.indices.filter { index ->
                    val response = responses[index]
                    response.platformType in record.accepted.participantUids && !response.isCombinedSynthesis() && response.currentRunId?.let { _agentRunsById.value[it]?.status } in setOf(AgentRunStatus.FAILED, AgentRunStatus.INTERRUPTED, AgentRunStatus.CANCELED, AgentRunStatus.PARTIAL, AgentRunStatus.EVIDENCE_MISSING, AgentRunStatus.BLOCKED)
                }
                if (!deliveryRetry && targets.isEmpty() && record.attempt.state == dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.BLOCKED_CONFIGURATION) {
                    _attachmentNotice.value = "Review the selected profiles, then regenerate this research request. Saved evidence is retained."
                    openChatModelDialog()
                    return@launch
                }
                val resumed = researchSessionStore?.resumeExecution(
                    record.accepted.rootWorkId,
                    reviewed?.actionId ?: "user-research-retry:${record.attempt.attemptId}",
                    !_chatRoom.value.isTemporary,
                    reconciled = needsReview && reviewed != null,
                    expectedAttempt = record.attempt
                ) ?: return@launch
                if (resumed.attempt.generation != record.attempt.generation + 1 || resumed.attempt.state.terminal) return@launch
                when {
                    delivery == ResearchDeliveryRetry.RetrySynthesis -> retryCombinedMerge(turn)
                    delivery == ResearchDeliveryRetry.Combine -> combineAvailableResults(record.accepted.originatingUserMessageId)
                    targets.isEmpty() || record.attempt.state == dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.CANCELLED -> regenerateWithSelectedPrimary(turn)
                    else -> targets.forEach { retryChat(turn, it, dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.RETRY_FAILED_STAGE) }
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                _attachmentNotice.value = failure.message ?: "Research could not resume. Saved evidence is retained."
            } finally {
                pendingResearchRecoveries.remove(record.attempt.attemptId)
            }
        }
    }

    fun refreshLocalNetworkRequirement() {
        // The first resume can race the initial profile read. Restoration checks the selected
        // provider and tool bindings before initialChatLoad completes. Later refreshes stay live.
        if (freshStartupDestination && initialChatLoad.isActive && !_startupSelection.value.ready) return
        fetchEnabledPlatformsInApp()
    }

    override fun onCleared() {
        _selectedAttachments.value.filter { it.id in privatePhotoPaths }.forEach(::deleteDraftFiles)
        photoImportRequests.clear()
        // Navigation can dispose a destination without going through the explicit Back action.
        if (_chatRoom.value.isTemporary && !leavingConversation) leaveConversation {}
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.closeConversation(diagnosticPrivacyOwner)
        AttachmentPayloadCache.clear()
        if (!exitOwnsDiagnosticPrivacy) dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.setPrivateSession(diagnosticPrivacyOwner, false)
        super.onCleared()
    }

    fun closeChatTitleDialog() = _isChatTitleDialogOpen.update { false }

    fun discardMessageEditDialog() {
        _messageEditSession.value?.attachments?.forEach { attachment ->
            if (attachment.cleanupOnDiscard) {
                attachment.preparedFilePath?.let { AttachmentPayloadCache.remove(it) }
                deleteDraftFiles(attachment)
            }
        }
        _messageEditSession.update { null }
    }

    fun finishMessageEditDialog() {
        _messageEditSession.update { null }
    }

    fun closeSelectTextSheet() {
        _isSelectTextSheetOpen.update { false }
        _selectedText.update { "" }
    }

    fun closeChatModelDialog() = _isChatModelDialogOpen.update { false }

    fun openChatTitleDialog() = _isChatTitleDialogOpen.update { true }
    fun openChatModelDialog() {
        if (!_combinedSettingsSaveState.value.isCommitting) {
            _combinedSettingsSaveState.value = dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSaveUiState()
        }
        loadAvailableChatTools()
        _isChatModelDialogOpen.update { true }
    }

    suspend fun loadProfileModels(uid: String): List<dev.chungjungsoo.gptmobile.data.repository.ProfileModelOption> {
        val profile = settingRepository.fetchPlatformV2s().first { it.uid == uid }
        return dev.chungjungsoo.gptmobile.data.repository.ProfileModelCatalog().load(profile)
    }

    private fun suggestionProfiles() = _platformsInApp.value.filter { profile ->
        val selected = nextMessageProfileUid.value?.let { profile.uid == it } ?: (profile.uid in _activePlatformUids.value)
        selected && profile.uid !in _disabledPlatformUids.value && profile.enabled
    }

    internal fun pluginSuggestionProfileUid(): String? = suggestionProfiles().firstOrNull()?.uid

    internal fun pluginSuggestionsPrivate(): Boolean =
        _chatRoom.value.privacyModeLocked || _chatRoom.value.privacyModeEnabled || suggestionProfiles().isEmpty()

    internal fun needsSuggestedPlugin(suggestion: dev.chungjungsoo.gptmobile.data.agent.ChatPluginSuggestion): Boolean {
        val features = featureSettings.value
        val ids = suggestionPluginIds(suggestion)
        return (suggestion.id == ToolPluginId.DEVICE_LOCATION && !features.deviceLocationTool) ||
            suggestionProfiles().any { profile -> ids.any { !features.isToolPluginEnabledForProfile(profile.uid, it) } } ||
            suggestion.toolIds.any { !_chatToolConfig.value.isToolEnabled(it) } ||
            (suggestion.id == ToolPluginId.DEVICE_LOCATION && _availableChatTools.value.none { it.id == "device_location" && it.isEnabled })
    }

    private fun suggestionPluginIds(suggestion: dev.chungjungsoo.gptmobile.data.agent.ChatPluginSuggestion): Set<String> =
        suggestion.marketplace?.let { entry ->
            setOf(entry.id, dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog.forPackage(entry).id)
        } ?: setOf(suggestion.id)

    internal fun enableSuggestedPlugin(suggestion: dev.chungjungsoo.gptmobile.data.agent.ChatPluginSuggestion, done: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val profiles = suggestionProfiles()
                val service = dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog.integrated.firstOrNull { it.id == suggestion.id }
                val local = suggestion.id == ToolPluginId.DEVICE_LOCATION || (suggestion.marketplace == null && service?.usesNetwork == false)
                if (pluginSuggestionsPrivate() || profiles.any { it.disableAllTools || (if (local) it.disableLocalTools else it.disableRemoteTools) }) {
                    done(false)
                    return@launch
                }
                val ids = suggestionPluginIds(suggestion)
                val updated = settingRepository.mutateFeatureSettings { latest ->
                    val enabled = ids.fold(latest) { settings, id -> settings.withToolPluginEnabled(id, true) }
                    profiles.fold(enabled) { settings, profile ->
                        ids.fold(settings) { current, id -> current.withProfileToolPluginEnabled(profile.uid, id, true) }
                    }.let {
                        if (suggestion.id == ToolPluginId.DEVICE_LOCATION) it.withFeature(dev.chungjungsoo.gptmobile.data.model.AppFeature.DEVICE_LOCATION, true) else it
                    }
                }
                if (suggestion.id == ToolPluginId.DEVICE_LOCATION) {
                    profiles.forEach {
                        toolConnectionRepository.setBuiltInToolBinding(it.uid, dev.chungjungsoo.gptmobile.data.database.entity.BuiltInAgentTool.DEVICE_LOCATION, true)
                    }
                }
                if (profiles.any { profile -> ids.any { !updated.isToolPluginEnabledForProfile(profile.uid, it) } }) {
                    done(false)
                    return@launch
                }
                setChatToolsEnabled(suggestion.toolIds, true)
                loadAvailableChatTools()
                done(true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                done(false)
            }
        }
    }

    fun setDeviceLocationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) {
                val features = settingRepository.getFeatureSettings()
                val profiles = settingRepository.fetchPlatformV2s().filter { it.uid in _activePlatformUids.value }
                if (!features.deviceLocationTool || profiles.all { it.disableAllTools || it.disableLocalTools }) {
                    _attachmentNotice.value = "Enable device location in Advanced Settings and allow local tools for an AI profile."
                    return@launch
                }
                profiles.filterNot { it.disableAllTools || it.disableLocalTools }.forEach {
                    toolConnectionRepository.setBuiltInToolBinding(it.uid, dev.chungjungsoo.gptmobile.data.database.entity.BuiltInAgentTool.DEVICE_LOCATION, true)
                }
            }
            setChatToolsEnabled(listOf(dev.chungjungsoo.gptmobile.data.database.entity.BuiltInAgentTool.DEVICE_LOCATION), enabled)
            loadAvailableChatTools()
        }
    }

    fun openChatToolSheet() = _isChatToolSheetOpen.update { true }
    fun closeChatToolSheet() = _isChatToolSheetOpen.update { false }

    fun toggleChatTool(toolId: String) {
        val config = _chatToolConfig.value
        if (config.isToolEnabled(toolId)) {
            _chatToolConfig.update { it.withToolDisabled(toolId) }
            return
        }

        val available = _availableChatTools.value.firstOrNull { it.id == toolId }
        if (!requiresFreeToolConsent(toolId, available?.source)) {
            _chatToolConfig.update { it.withToolEnabled(toolId) }
            return
        }

        viewModelScope.launch {
            val freeProfile = settingRepository.fetchPlatformV2s()
                .map(::resolvePlatformModel)
                .firstOrNull {
                    it.uid in _activePlatformUids.value &&
                        (it.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.FREE || dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.forProfile(it) != null) &&
                        !it.disableAllTools &&
                        !freeModelToolConsentStore.isGranted(it, toolId, _chatRoom.value.id)
                }
            if (freeProfile == null) {
                _chatToolConfig.update { it.withToolEnabled(toolId) }
            } else if (dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.forProfile(freeProfile)?.personalDataAllowed != true) {
                _attachmentNotice.value = "Personal tools are unavailable for this provider route. Public web tools remain available."
            } else {
                _pendingFreeToolConsent.value = FreeToolConsentRequest(
                    profileUid = freeProfile.uid,
                    profileName = freeProfile.name,
                    toolId = toolId,
                    toolName = available?.name ?: toolId,
                    profileSnapshot = freeProfile,
                    chatId = _chatRoom.value.id
                )
            }
        }
    }

    internal fun reviewPrivateGitHubReads() {
        val workspace = _chatToolConfig.value.github ?: return
        val chatId = _chatRoom.value.id.takeIf { it > 0 && !_chatRoom.value.isTemporary } ?: return
        val profile = _platformsInApp.value.singleOrNull { it.uid == workspace.mainProfileUid }?.let(::resolvePlatformModel) ?: return
        if (ProviderPrivacyPolicy.forProfile(profile)?.personalDataAllowed != true || _pendingFreeToolConsent.value != null) return
        val id = FreeGitHubAccess.grantId(workspace)
        viewModelScope.launch {
            try {
                val granted = withContext(Dispatchers.IO) { freeModelToolConsentStore.grantFor(profile, id, chatId)?.chatId == chatId }
                if (_chatRoom.value.id != chatId || _chatToolConfig.value.github?.sameWorkspace(workspace) != true) return@launch
                _pendingFreeToolConsent.compareAndSet(
                    null,
                    FreeToolConsentRequest(profile.uid, profile.name, id, workspace.repository.fullName, profile, chatId, githubWorkspace = workspace, revokePrivateReads = granted)
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not check private GitHub permissions. Review them in Plugins & Tools."
            }
        }
    }

    private suspend fun validatePrivateGitHubGrant(request: FreeToolConsentRequest, current: PlatformV2) {
        val workspace = requireNotNull(request.githubWorkspace)
        val chatId = requireNotNull(request.chatId)
        val settings = settingRepository.getFeatureSettings()
        val connection = toolConnectionRepository.getConnection(workspace.connectionUid)
        val project = GitHubPublicAuthConfiguration.project()
        check(
            project.configured &&
                connection?.type == ToolConnectionType.GITHUB &&
                connection.authType == "OAUTH" &&
                connection.oauthClientId == project.clientId &&
                connection.secretRef != null &&
                GitHubApiOrigins.fromEndpoint(connection.endpointUrl) == GitHubApiOrigins.GITHUB_COM
        ) { "Sign in with the project GitHub App in Plugins & Tools to use private reads." }
        check(
            chatId > 0 &&
                _chatRoom.value.id == chatId &&
                !_chatRoom.value.isTemporary &&
                current.uid == workspace.mainProfileUid &&
                current.uid in _activePlatformUids.value &&
                current.uid !in _disabledPlatformUids.value &&
                _platformsInApp.value.singleOrNull { it.uid == current.uid }?.let(::resolvePlatformModel)?.model == current.model &&
                !current.disableRemoteTools &&
                ProviderPrivacyPolicy.forProfile(current)?.personalDataAllowed == true &&
                request.toolId == FreeGitHubAccess.grantId(workspace) &&
                _chatToolConfig.value.github?.let { it.sameWorkspace(workspace) && it.toolsAutomaticallyAllowed } == true &&
                settings.conversationGitHub[chatId]?.let { it.sameWorkspace(workspace) && it.toolsAutomaticallyAllowed } == true &&
                settings.isToolPluginEnabledForProfile(current.uid, ToolPluginId.GITHUB) &&
                settings.isToolPluginEnabledForProfile(current.uid, ToolPluginId.connection(workspace.connectionUid)) &&
                _chatToolConfig.value.isToolEnabled(listOf("github", workspace.connectionUid, "${workspace.connectionUid}:github"))
        ) { "Check the selected repository, profile and GitHub tool settings before allowing private reads." }
    }

    fun confirmFreeToolConsent(rememberForProfile: Boolean = false) = confirmFreeToolConsent(dev.chungjungsoo.gptmobile.data.permissions.PersonalDataGrantOptions(rememberForProfile = rememberForProfile))

    fun confirmFreeToolConsent(options: dev.chungjungsoo.gptmobile.data.permissions.PersonalDataGrantOptions) {
        val request = _pendingFreeToolConsent.value ?: return
        val privateReads = FreeGitHubAccess.isGrant(request.toolId)
        if (privateReads != (request.githubWorkspace != null) || privateReads && options.rememberForProfile) return
        viewModelScope.launch {
            val captured = request.profileSnapshot ?: return@launch
            val current = settingRepository.fetchPlatformV2s().singleOrNull { it.uid == request.profileUid }?.let(::resolvePlatformModel)
            if (_pendingFreeToolConsent.value != request ||
                current == null ||
                !current.enabled ||
                (current.disableAllTools && !request.revokePrivateReads) ||
                current.uid !in _activePlatformUids.value ||
                request.chatId != _chatRoom.value.id ||
                (request.githubWorkspace != null && _chatToolConfig.value.github?.sameWorkspace(request.githubWorkspace) != true) ||
                !dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(captured, current) ||
                dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.scope(current) != dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.scope(captured)
            ) {
                _pendingFreeToolConsent.value = null
                _attachmentNotice.value = "The profile or conversation changed. Review the tool permission again."
                return@launch
            }
            if (privateReads && request.revokePrivateReads) {
                val key = freeModelToolConsentStore.grantKey(current, request.toolId, requireNotNull(request.chatId))
                val revocation = ToolGrantPersistence.prepareGrantRevocation(null, freeModelToolConsentStore, key, freeModel = true)
                _pendingFreeToolConsent.value = null
                _attachmentNotice.value = try {
                    revocation.commit()
                    "Private GitHub reads are off for this chat."
                } catch (_: Exception) {
                    "Could not save the revocation. Check permissions in Plugins & Tools."
                }
                return@launch
            }
            runSuspendCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    if (privateReads) validatePrivateGitHubGrant(request, current)
                    check(_pendingFreeToolConsent.value == request) { "The sharing request was dismissed." }
                    val category = dev.chungjungsoo.gptmobile.data.permissions.personalDataCategory(request.toolId)
                    freeModelToolConsentStore.grant(
                        current,
                        request.toolId,
                        chatId = request.chatId.takeUnless { options.rememberForProfile },
                        expiresAt = System.currentTimeMillis() + (if (options.rememberForProfile) 30L else 1L) * 24 * 60 * 60_000L,
                        categories = if (category == dev.chungjungsoo.gptmobile.data.permissions.PersonalDataCategory.PRECISE_LOCATION && !options.preciseLocation) setOf(dev.chungjungsoo.gptmobile.data.permissions.PersonalDataCategory.COARSE_LOCATION) else dev.chungjungsoo.gptmobile.data.permissions.personalDataCategories(request.toolId),
                        healthRangeDays = options.healthRangeDays.takeIf { category == dev.chungjungsoo.gptmobile.data.permissions.PersonalDataCategory.HEALTH },
                        downstreamRecipients = if (privateReads) setOf("tool-service:${request.toolId}") else emptySet()
                    )
                }
            }.onSuccess {
                if (_pendingFreeToolConsent.value != request) return@onSuccess
                _pendingFreeToolConsent.value = null
                if (privateReads) {
                    _attachmentNotice.value = "Private GitHub reads allowed for this chat for 24 hours."
                } else if (unlockingAllTools) {
                    enableAllChatTools()
                } else {
                    toggleChatTool(request.toolId)
                }
            }.onFailure {
                if (it is CancellationException) throw it
                _attachmentNotice.value = if (privateReads) "Check the selected repository and GitHub tools. Private reads require sign-in with the project GitHub App in Plugins & Tools." else "Could not save this tool permission."
            }
        }
    }

    fun dismissFreeToolConsent() {
        unlockingAllTools = false
        _pendingFreeToolConsent.value = null
    }

    fun acknowledgeDisplayedReplies(displayed: List<MessageV2>, captured: List<dev.chungjungsoo.gptmobile.data.chat.CompletedGeneration>) {
        val byId = displayed.associateBy { it.id }
        viewModelScope.launch {
            captured.filter { it.chatId == chatRoom.value.id }.forEach { item ->
                byId[item.assistantMessageId]?.let { generationCompletionStore.acknowledge(item, chatRepository.resolveCombinedMessage(it).content) }
            }
        }
    }

    /** Called only by the owned Markdown draw callback; composition and frame scheduling are not proof. */
    fun acknowledgeResearchReportDrawn(messageId: Int, runId: String, fence: Long, reportDigest: String) {
        val room = _chatRoom.value
        val message = _groupedMessages.value.assistantMessages.flatten().singleOrNull {
            it.id == messageId && it.chatId == room.id && it.currentRunId == runId && it.ownershipFence == fence && !it.hasHistoricalRevisionSelected()
        } ?: return
        val receipt = message.effectiveTimeline().lastOrNull { it.researchDeliveryReceipt != null }?.researchDeliveryReceipt ?: return
        if (receipt.revisionId != reportDigest) return
        val run = _agentRunsById.value[runId]?.takeIf { it.chatId == room.id && it.assistantMessageId == messageId && it.ownershipFence == fence } ?: return
        val execution = researchExecutionState.value.values.singleOrNull { it.accepted.chatId == room.id && it.accepted.originatingUserMessageId == run.userMessageId } ?: return
        val managed = execution.accepted.researchIntelligencePolicyJson?.let { runCatching { dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy.decode(it).enabled }.getOrDefault(false) } == true
        if (!managed) return
        val key = "$runId:$fence:$messageId:$reportDigest"
        if (key in acknowledgedResearchDraws || !pendingResearchDraws.add(key)) return
        viewModelScope.launch {
            try {
                val resolved = withContext(Dispatchers.IO) { chatRepository.resolveCombinedMessage(message) }
                if (!receipt.matchesRevision(resolved.content) || _chatRoom.value.id != room.id) return@launch
                val accepted = researchSessionStore?.acknowledgeReport(execution.accepted.rootWorkId, runId, execution.attempt, messageId, reportDigest, drawn = true, persistent = !room.isTemporary) == true
                if (accepted) {
                    if (acknowledgedResearchDraws.size > 256) acknowledgedResearchDraws.clear()
                    acknowledgedResearchDraws += key
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Saved output remains delivery-pending; drawing must not mutate execution into failure.
            } finally {
                pendingResearchDraws.remove(key)
            }
        }
    }

    // A continuation belongs to one explicit send, never to the permanent conversation defaults.
    // Never write draft objectives to settings. The normal send/queue path freezes
    // the reviewed plan only after profile, network and privacy preflight succeed.
    private data class ApprovedResearchLaunch(val plan: ReviewedResearchPlan, val defaults: ResearchIntelligenceSettings?)

    private var approvedResearchPlan: ApprovedResearchLaunch? = null
    private val _pendingResearchEffort = MutableStateFlow(false)
    internal val pendingResearchEffort = _pendingResearchEffort.asStateFlow()
    private var onResearchEffortChosen: ((IntelligenceEffort) -> Unit)? = null

    /** Capability probe only. The question and attachments stay on the phone. Dispatch rechecks authority. */
    internal suspend fun checkResearchGateway(): Boolean {
        val factory = researchRuntimeFactory ?: return false
        val selection = _chatToolConfig.value.research ?: return false
        val settings = selection.intelligence ?: featureSettings.value.researchFeature.intelligence ?: return false
        if (!selection.researchToggle || !settings.enabled || !settings.supported) return false
        val route = settings.researchGatewayRoute() ?: settings.defaultProfile
        if (route.mode == RetrievalProfileMode.DEVICE_LOCAL) return false
        val room = _chatRoom.value
        val active = nextMessageProfileUid.value ?: room.combinedPrimaryUid
            ?: _activePlatformUids.value.firstOrNull { it !in _disabledPlatformUids.value } ?: return false
        return verifyChatResearchGateway(route, active, settingRepository, factory, captureSendSelection())
    }

    internal fun approveResearchPlan(prompt: String, questions: List<ResearchQuestion>, format: String = "Full report"): Boolean {
        approvedResearchPlan = null
        if (prompt.trim() != question.text.toString().trim() || _pendingResearchEffort.value || _sendPreparation.value.isNotEmpty()) {
            _attachmentNotice.value = "Review the current question before starting research."
            return false
        }
        return try {
            approvedResearchPlan = ApprovedResearchLaunch(
                ReviewedResearchPlan.approve(prompt, questions, format),
                featureSettings.value.researchFeature.intelligence
            )
            true
        } catch (error: IllegalArgumentException) {
            _attachmentNotice.value = error.message ?: "Review the research questions."
            false
        }
    }

    internal fun chooseResearchEffort(effort: IntelligenceEffort) {
        if (!effort.isProOrUltra || effort.availableWhen(featureSettings.value.ultraIntelligenceEnabled) != effort) return
        val apply = onResearchEffortChosen ?: return
        cancelResearchEffort()
        apply(effort)
    }

    internal fun cancelResearchEffort() {
        onResearchEffortChosen = null
        _pendingResearchEffort.value = false
    }

    internal fun startNewResearchQuestion() {
        if (question.text.isNotBlank() || _selectedAttachments.value.isNotEmpty() || isGenerationBusy() || _sendPreparation.value.isNotEmpty()) {
            _attachmentNotice.value = "Finish your current task or save your draft before starting a new question."
            return
        }
        if (_chatToolConfig.value.github != null || _chatRoom.value.conversationMode == ConversationMode.GATEWAY) {
            _attachmentNotice.value = "Open Research to start a new question."
            return
        }
        cancelResearchEffort()
        pendingResearchContinuation = null
        approvedResearchPlan = null
        setConversationResearch(startupResearchSelection().copy(researchToggle = true, continuation = null))
        _attachmentNotice.value = "Ask a new question. Your earlier reports stay saved."
    }

    internal fun startNewResearchQuestion(report: SavedResearchReport) {
        if (report.receipt.matchesRevision(report.text)) startNewResearchQuestion()
    }

    private fun restrictedRecheck() = _chatRoom.value.isTemporary ||
        localExtractionOnly() ||
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()

    private var pendingResearchContinuation: PendingResearchRecheck? =
        savedStateHandle.get<String>("pendingResearchContinuation")?.let(PendingResearchRecheck::restore)
        set(value) {
            field = value
            if (value == null || restrictedRecheck()) {
                savedStateHandle.remove<String>("pendingResearchContinuation")
            } else {
                savedStateHandle["pendingResearchContinuation"] = kotlinx.serialization.json.Json.encodeToString(value)
            }
        }

    private fun recheckFor(text: String) = pendingResearchContinuation?.takeIf {
        it.matches(_chatRoom.value.id, text, restrictedRecheck())
    }

    private fun continuationFor(text: String) = recheckFor(text)?.origin

    internal fun reviewResearchDraft(prompt: String, existing: ResearchReviewDraft?): ResearchReviewDraft {
        val recheck = recheckFor(prompt)
        if (recheck == null) pendingResearchContinuation = null
        return existing?.takeIf { it.matchesQuestion(prompt) && it.sourceReportId == recheck?.origin?.reportId }?.copy(open = true)
            ?: recheck?.draft(prompt) ?: ResearchReviewDraft(prompt)
    }

    internal suspend fun loadResearchReport(rootWorkId: String): dev.chungjungsoo.gptmobile.data.research.SavedResearchReport? {
        val room = _chatRoom.value
        val report = researchSessionStore?.reportForDisplay(rootWorkId, room.id, !room.isTemporary) ?: return null
        return report.takeIf { _chatRoom.value.id == room.id && it.chatId == room.id && it.rootWorkId == rootWorkId }
    }

    internal fun continueSavedResearch(report: dev.chungjungsoo.gptmobile.data.research.SavedResearchReport) =
        prepareResearchDraft(report.question, report.snapshot.targetSources, report)

    private fun prepareResearchDraft(
        prompt: String,
        target: Int,
        report: SavedResearchReport? = null,
        savedEffort: IntelligenceEffort? = report?.effortPreset
    ) {
        val room = _chatRoom.value
        val current = _chatToolConfig.value
        val draft = question.text.toString()
        val reason = when {
            prompt.isBlank() || report != null && !report.receipt.matchesRevision(report.text) -> "This saved report is unavailable."
            report != null && restrictedRecheck() -> "Open a regular Research chat to recheck a saved report."
            isGenerationBusy() || _sendPreparation.value.isNotEmpty() -> "Finish the current task before continuing a report."
            draft.isNotBlank() && draft.trim() != prompt.trim() || _selectedAttachments.value.isNotEmpty() -> "Save or clear your draft before continuing a report."
            current.github != null || room.conversationMode == ConversationMode.GATEWAY -> "Open Research to continue this report."
            startupDestination && !_startupFirstTurnAccepted.value && !startupCanEdit() -> "Wait for Research to finish loading."
            else -> null
        }
        if (reason != null) {
            _attachmentNotice.value = reason
            return
        }
        val base = current.research ?: startupResearchSelection()
        val restored = restoredResearchEffort(savedEffort, target)
        val ultraEnabled = featureSettings.value.ultraIntelligenceEnabled
        if ((target == 100 && restored == null) || (restored == IntelligenceEffort.ULTRA && !ultraEnabled)) {
            // No implicit downgrade. Re-check draft ownership and availability when a choice arrives.
            onResearchEffortChosen = { selected ->
                if (_chatRoom.value.id == room.id) prepareResearchDraft(prompt, target, report, selected)
            }
            _pendingResearchEffort.value = true
            return
        }
        cancelResearchEffort()
        approvedResearchPlan = null
        val level = (restored ?: base.effortPreset ?: IntelligenceEffort.BALANCED).availableWhen(ultraEnabled)
        val selection = base.withEffortPreset(level).copy(scope = report?.sourceScope ?: base.scope, continuation = null)
        setConversationResearch(selection)
        pendingResearchContinuation = report?.let { saved ->
            val original = saved.snapshot.reviewedFormat?.let { format ->
                runCatching { ReviewedResearchPlan.approve(prompt, saved.snapshot.questionPlan, format.label) }.getOrNull()
            }
            PendingResearchRecheck(
                origin = dev.chungjungsoo.gptmobile.data.model.ResearchContinuation(
                    saved.id,
                    saved.chatId,
                    saved.rootWorkId,
                    dev.chungjungsoo.gptmobile.data.research.researchHash(prompt.trim())
                ),
                destinationChatId = room.id,
                revision = saved.revision,
                reviewed = original
            )
        }
        question.edit { replace(0, length, prompt) }
        _attachmentNotice.value = if (report == null) {
            "Review your question and send to start a new run with a fresh time limit."
        } else {
            "Continue from version ${report.revision}. Review the source target and send to recheck eligible sources. Your original report stays saved."
        }
    }

    fun setConversationResearch(value: dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection) {
        if (startupDestination && !_startupFirstTurnAccepted.value && !startupCanEdit()) return
        val intent = value.normalized().copy(continuation = null)
        val selectedEffort = intent.effortPreset?.takeIf { intent.researchToggle && intent.depth > 0 }
        if (selectedEffort != null && selectedEffort != _chatToolConfig.value.intelligenceEffort) {
            setComposerSettings(selectedEffort, null)
        }
        _chatToolConfig.update { it.copy(research = intent, intelligenceEffort = selectedEffort ?: it.intelligenceEffort) }
        if (startupDestination && !_startupFirstTurnAccepted.value) {
            savedStateHandle["startupResearchSelection"] = kotlinx.serialization.json.Json.encodeToString(intent)
            refreshStartupNotice()
        }
        val id = _chatRoom.value.id
        if (!value.researchToggle || value.depth <= 0) {
            pendingResearchContinuation = null
            approvedResearchPlan = null
            cancelResearchEffort()
            researchSessionStore?.sessions?.value?.values?.filter { it.chatId == id && !it.snapshot.complete }?.forEach { researchSessionStore?.stop(it.runId) }
        }
        if (id <= 0 || _chatRoom.value.isTemporary) return
        viewModelScope.launch {
            conversationDelegationMutex.withLock {
                settingRepository.mutateFeatureSettings { latest -> latest.copy(conversationResearch = latest.conversationResearch + (id to intent)) }
            }
        }
    }

    fun grantAcademicResearch(profileUid: String, includePapers: Boolean = true) {
        viewModelScope.launch {
            conversationDelegationMutex.withLock {
                val updated = settingRepository.mutateFeatureSettings { latest ->
                    val granted = latest.withToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEEP_RESEARCH, true)
                        .withProfileToolPluginEnabled(profileUid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEEP_RESEARCH, true)
                    val behavior = granted.profileBehavior[profileUid] ?: dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings()
                    granted.copy(profileBehavior = granted.profileBehavior + (profileUid to behavior.copy(researchEnabledOverride = true, academicSourcesAllowed = if (includePapers) true else behavior.academicSourcesAllowed)))
                }
                if (startupDestination && !_startupFirstTurnAccepted.value) refreshStartupNotice(updated)
            }
        }
    }

    fun saveResearchDepthDefault(profileUid: String, depth: Int) {
        viewModelScope.launch {
            conversationDelegationMutex.withLock {
                settingRepository.mutateFeatureSettings { latest ->
                    val behavior = latest.profileBehavior[profileUid] ?: dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings()
                    latest.copy(profileBehavior = latest.profileBehavior + (profileUid to behavior.copy(researchDepthOverride = depth.coerceIn(0, 100))))
                }
            }
        }
    }

    /** Preference for this saved GitHub chat; toggling never enrolls or merges a PR. */
    fun setGitHubCopilotEnabled(enabled: Boolean) {
        val chatId = _chatRoom.value.id
        val context = _chatToolConfig.value.github ?: return
        if (chatId <= 0 || _chatRoom.value.isTemporary) return
        viewModelScope.launch {
            try {
                val identity = settingRepository.ensureConversationIdentity(chatId)
                conversationDelegationMutex.withLock {
                    settingRepository.mutateFeatureSettings { latest ->
                        dev.chungjungsoo.gptmobile.data.github.GitHubCopilotAgentMergePolicy.withPreference(latest, chatId, context, identity, enabled)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not save GitHub Copilot consent for this conversation."
            }
        }
    }

    /** Reject a stale dialog callback before changing the current composer or its saved settings. */
    internal fun applyComposerIntelligenceEffort(
        owner: dev.chungjungsoo.gptmobile.data.model.IntelligenceComposerOwner,
        effort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort?
    ) {
        if (!composerIntelligenceOwnerMatches(owner)) return
        val research = _chatToolConfig.value.research
        if (research != null && research.researchToggle && research.depth > 0) {
            setConversationResearch(research.withEffortPreset(effort ?: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED))
        } else {
            setComposerSettings(effort, null)
        }
    }

    internal fun applyComposerAnswerDetail(owner: dev.chungjungsoo.gptmobile.data.model.IntelligenceComposerOwner, detail: dev.chungjungsoo.gptmobile.data.agent.ResponseDetail?) {
        if (composerIntelligenceOwnerMatches(owner)) setComposerSettings(_chatToolConfig.value.intelligenceEffort, detail)
    }

    private fun composerIntelligenceOwnerMatches(owner: dev.chungjungsoo.gptmobile.data.model.IntelligenceComposerOwner): Boolean {
        val room = _chatRoom.value
        val current = dev.chungjungsoo.gptmobile.data.model.IntelligenceComposerOwner(
            room.id,
            _combinedConversationIdentity.value,
            room.isTemporary
        )
        return owner.canApply(current, _voiceRoomReady.value && _roomLoadError.value == null, _sendPreparation.value.isNotEmpty())
    }

    /** Draft only: never retry a run or automatically dispatch an action from a previous answer. */
    internal fun draftDeeperFollowUp(owner: dev.chungjungsoo.gptmobile.data.model.IntelligenceComposerOwner, expected: DeeperFollowUpTarget) {
        val room = _chatRoom.value
        val tools = _chatToolConfig.value
        if (!composerIntelligenceOwnerMatches(owner) ||
            room.isTemporary ||
            room.privacyModeLocked ||
            room.conversationMode != ConversationMode.STANDARD ||
            tools.intelligenceEffort != dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT ||
            tools.github != null ||
            tools.combined != null ||
            tools.research?.researchToggle == true ||
            tools.voiceResponsePolicy != null ||
            isGenerationBusy() ||
            gitHubApprovalPending ||
            _queuedPromptCount.value != 0 ||
            nextMessageProfileUid.value != null ||
            _activePlatformUids.value.singleOrNull() != expected.run.profileUid ||
            expected.run.profileUid in _disabledPlatformUids.value ||
            question.text.isNotBlank() ||
            _selectedAttachments.value.isNotEmpty()
        ) {
            return
        }
        val runs = _agentRunsById.value
        if (runs.values.any { it.chatId == room.id && (it.status !in AgentRunStatus.terminal || it.status == AgentRunStatus.WAITING_FOR_APPROVAL) }) return
        val grouped = _groupedMessages.value
        val current = deeperFollowUpTarget(
            room.id,
            grouped.userMessages.lastOrNull(),
            grouped.assistantMessages.lastOrNull().orEmpty(),
            runs,
            _toolEventsByRun.value
        )
        if (current != expected) return
        setComposerSettings(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP, null)
        question.edit { append(DEEPER_FOLLOW_UP_DRAFT) }
    }

    /** Affects future admissions only; already queued work retains its accepted configuration. */
    private fun setComposerSettings(
        effort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort?,
        detail: dev.chungjungsoo.gptmobile.data.agent.ResponseDetail?
    ) {
        if (!_voiceRoomReady.value || _roomLoadError.value != null) return
        _chatToolConfig.update { it.copy(intelligenceEffort = effort, answerDetail = detail) }
        val room = _chatRoom.value
        if (room.isTemporary) return
        if (room.id <= 0) {
            savedStateHandle["draftIntelligenceEffort"] = effort?.name ?: dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycle.DRAFT_PROFILE_DEFAULT
            savedStateHandle["draftAnswerDetail"] = detail?.name
            return
        }
        val expectedIdentity = _combinedConversationIdentity.value
        viewModelScope.launch {
            try {
                conversationDelegationMutex.withLock {
                    settingRepository.mutateFeatureSettings { latest ->
                        dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycle.saveComposerSettings(
                            latest,
                            room.id,
                            expectedIdentity,
                            effort,
                            detail
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not save conversation response preferences. Your changes still apply in this session."
            }
        }
    }

    fun setConversationReasoning(enabled: Boolean?) {
        _chatToolConfig.update { it.copy(reasoning = enabled) }
        val chatId = _chatRoom.value.id
        if (chatId > 0) {
            viewModelScope.launch {
                try {
                    conversationDelegationMutex.withLock {
                        settingRepository.mutateFeatureSettings { latest ->
                            val overrides = if (enabled == null) latest.conversationReasoning - chatId else latest.conversationReasoning + (chatId to enabled)
                            latest.copy(conversationReasoning = overrides)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    _attachmentNotice.value = "Could not save reasoning for this conversation. Please try again."
                }
            }
        }
    }

    fun setLocalAssist(enabled: Boolean) {
        viewModelScope.launch {
            try {
                conversationDelegationMutex.withLock {
                    settingRepository.mutateFeatureSettings { latest -> latest.copy(localAssist = enabled) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not save Local Assist. Please try again."
            }
        }
    }

    fun setConversationDelegation(value: ConversationDelegationSettings?) {
        _chatToolConfig.update { it.copy(delegation = value) }
        val chatId = _chatRoom.value.id
        if (chatId <= 0) return
        viewModelScope.launch {
            try {
                persistConversationDelegation(chatId, value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not save delegation for this conversation. Please try again."
            }
        }
    }

    private suspend fun persistConversationDelegation(chatId: Int, value: ConversationDelegationSettings?) {
        conversationDelegationMutex.withLock {
            settingRepository.mutateFeatureSettings { latest ->
                val overrides = if (value == null) latest.conversationDelegation - chatId else latest.conversationDelegation + (chatId to value)
                latest.copy(conversationDelegation = overrides)
            }
        }
    }

    fun setChatToolsEnabled(toolIds: Collection<String>, enabled: Boolean) {
        if (toolIds.isEmpty()) return
        val ids = toolIds.toSet()
        _chatToolConfig.update { config ->
            if (enabled) {
                config.copy(
                    disabledToolIds = config.disabledToolIds - ids,
                    enabledToolIds = config.enabledToolIds + ids,
                    allToolsDisabled = false
                )
            } else {
                val disabled = config.disabledToolIds + ids
                config.copy(
                    disabledToolIds = disabled,
                    enabledToolIds = config.enabledToolIds - ids
                )
            }
        }
    }

    fun enableAllChatTools() {
        viewModelScope.launch {
            val profiles = settingRepository.fetchPlatformV2s().map(::resolvePlatformModel).filter {
                it.uid in _activePlatformUids.value && (it.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.FREE || dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.forProfile(it) != null) && !it.disableAllTools
            }
            for (tool in _availableChatTools.value.filter { requiresFreeToolConsent(it.id, it.source) }) {
                val profile = profiles.firstOrNull { dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.forProfile(it)?.personalDataAllowed == true && !freeModelToolConsentStore.isGranted(it, tool.id, _chatRoom.value.id) }
                if (profile != null) {
                    unlockingAllTools = true
                    _pendingFreeToolConsent.value = FreeToolConsentRequest(profile.uid, profile.name, tool.id, tool.name, profile, _chatRoom.value.id)
                    return@launch
                }
            }
            unlockingAllTools = false
            _chatToolConfig.update { config ->
                val allowed = _availableChatTools.value.filter { tool ->
                    !requiresFreeToolConsent(tool.id, tool.source) ||
                        profiles.all { freeModelToolConsentStore.isGranted(it, tool.id, _chatRoom.value.id) }
                }.mapTo(hashSetOf()) { it.id }
                config.copy(disabledToolIds = _availableChatTools.value.map { it.id }.toSet() - allowed, enabledToolIds = allowed, allToolsDisabled = false)
            }
        }
    }

    fun disableAllChatTools() {
        _chatToolConfig.update { config ->
            config.copy(
                disabledToolIds = _availableChatTools.value.map { it.id }.toSet(),
                enabledToolIds = emptySet(),
                allToolsDisabled = true
            )
        }
    }

    private fun loadAvailableChatTools() {
        if (_chatRoom.value.privacyModeLocked || _chatRoom.value.privacyModeEnabled) {
            _availableChatTools.value = emptyList()
            return
        }
        viewModelScope.launch {
            try {
                val connections = withContext(Dispatchers.IO) { toolConnectionRepository.getAllConnections() }
                _academicGateways.value = connections.filter { it.alias == "deep_research" }.associate { it.connectionUid to it.name }
                val profiles = settingRepository.fetchPlatformV2s().filter { it.uid in _activePlatformUids.value && !it.disableAllTools }
                val features = settingRepository.getFeatureSettings()
                val bindings = profiles.flatMap { toolConnectionRepository.listBindingsByProfile(it.uid) }
                val remoteProfiles = profiles.filterNot { it.disableRemoteTools }.mapTo(mutableSetOf()) { it.uid }
                val localProfiles = profiles.filterNot { it.disableLocalTools }.mapTo(mutableSetOf()) { it.uid }
                val boundConnectionIds = bindings.filter { it.profileUid in remoteProfiles }.mapNotNull { it.connectionUid }.toSet()
                val locationEnabled = features.deviceLocationTool &&
                    bindings.any {
                        it.profileUid in localProfiles && it.toolName == dev.chungjungsoo.gptmobile.data.database.entity.BuiltInAgentTool.DEVICE_LOCATION
                    }
                val available = ChatToolUtils.buildAvailableChatTools(
                    connections.filter {
                        (it.connectionUid in boundConnectionIds || (it.type in setOf(ToolConnectionType.GITHUB, ToolConnectionType.AMAZON_SERPAPI) && remoteProfiles.isNotEmpty())) && it.type != ToolConnectionType.MCP
                    }
                ) + if (features.remoteMcpConnections) {
                    bindings.filter { it.profileUid in remoteProfiles }
                        .mapNotNull { binding ->
                            val connection = connections.firstOrNull { it.connectionUid == binding.connectionUid && it.type == ToolConnectionType.MCP }
                                ?: return@mapNotNull null
                            AvailableChatTool("${connection.connectionUid}:${binding.toolName}", "${connection.name} · ${binding.toolName}", connection.alias, "MCP")
                        }.distinctBy { it.id }
                } else {
                    emptyList()
                }
                val builtIn = listOf(
                    AvailableChatTool("web_search", "Web search", "All enabled web search engines", "Multi-engine", remoteProfiles.isNotEmpty()),
                    AvailableChatTool("device_location", "Device location", "Phone GPS location", "Built-in", locationEnabled)
                )
                if (_chatRoom.value.privacyModeLocked || _chatRoom.value.privacyModeEnabled) return@launch
                _availableChatTools.value = available + builtIn

                // Personal tools require a recipient-scoped grant and a route that permits them.
                val freeProfiles = profiles.map(::resolvePlatformModel).filter { it.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.FREE || dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.forProfile(it) != null }
                if (freeProfiles.isNotEmpty()) {
                    val lockedMcpIds = (available + builtIn)
                        .filter { tool ->
                            requiresFreeToolConsent(tool.id, tool.source) &&
                                freeProfiles.any { profile ->
                                    !freeModelToolConsentStore.isGranted(profile, tool.id, _chatRoom.value.id)
                                }
                        }
                        .mapTo(mutableSetOf()) { it.id }
                    if (lockedMcpIds.isNotEmpty()) {
                        _chatToolConfig.update { config ->
                            config.copy(
                                disabledToolIds = config.disabledToolIds + lockedMcpIds,
                                enabledToolIds = config.enabledToolIds - lockedMcpIds
                            )
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // A damaged database entry, revoked credential or inaccessible MCP service must not
                // cancel viewModelScope or crash a newly opened chat.
                android.util.Log.w("ChatViewModel", "Tool catalog unavailable; continuing without remote tools", error)
                _academicGateways.value = emptyMap()
                _availableChatTools.value = listOf(
                    AvailableChatTool("web_search", "Web search", "All enabled web search engines", "Multi-engine", false),
                    AvailableChatTool("device_location", "Device location", "Phone GPS location", "Built-in", false)
                )
                _attachmentNotice.value = "Some tools are temporarily unavailable. Chat is still ready."
            }
        }
    }

    fun openUserMessageEditDialog(question: MessageV2) {
        _messageEditSession.update {
            MessageEditSession(
                message = question,
                role = MessageEditRole.USER,
                attachments = question.attachments.map(ChatAttachmentDraft::fromAttachment)
            )
        }
    }

    fun openAssistantMessageEditDialog(turnIndex: Int, platformIndex: Int) {
        val selected = _groupedMessages.value.assistantMessages
            .getOrNull(turnIndex)
            ?.getOrNull(platformIndex)
            ?: return
        val userId = _groupedMessages.value.userMessages.getOrNull(turnIndex)?.id ?: return
        viewModelScope.launch {
            val assistantMessage = chatRepository.resolveCombinedMessage(selected)
            _messageEditSession.update {
                MessageEditSession(
                    message = assistantMessage,
                    role = MessageEditRole.ASSISTANT,
                    turnIndex = turnIndex,
                    platformIndex = platformIndex,
                    attachments = assistantMessage.attachments.map(ChatAttachmentDraft::fromAttachment),
                    userId = userId
                )
            }
        }
    }

    fun openSelectTextSheet(content: String) {
        _selectedText.update { content }
        _isSelectTextSheetOpen.update { true }
    }

    fun generateDefaultChatTitle(): String? = chatRepository.generateDefaultChatTitle(_groupedMessages.value.userMessages)

    fun updateChatCreativity(temperature: Float) {
        val clamped = temperature.coerceIn(0f, 2f)
        val targetUids = _activePlatformUids.value.toSet()
        _platformsInApp.update { platforms ->
            platforms.map { platform ->
                if (platform.uid in targetUids) platform.copy(temperature = clamped) else platform
            }
        }
        viewModelScope.launch {
            _platformsInApp.value
                .filter { it.uid in targetUids }
                .forEach { settingRepository.updatePlatformV2(it) }
        }
    }

    fun updateChatPlatformModels(models: Map<String, String>) {
        val sanitizedModels = models
            .filterKeys { it in _activePlatformUids.value }
            .mapValues { (_, model) -> model.trim() }

        _chatPlatformModels.update { it + sanitizedModels }
        if (queuedPrompts.firstOrNull()?.githubModel != null) drainPromptQueueIfIdle()

        if (_chatRoom.value.id > 0) {
            viewModelScope.launch {
                chatRepository.saveChatPlatformModels(_chatRoom.value.id, _chatPlatformModels.value)
            }
        }
    }

    /** The first tab commits only its owned settings; immediate Tools/Privacy edits have separate revisions. */
    fun reviewCombinedPrimary(userMessageId: Int) {
        reviewingCombinedPrimaryTurn = userMessageId
        openChatModelDialog()
    }

    private suspend fun resumeResearchForUserTurn(userMessageId: Int, action: String) {
        val accepted = acceptedHistory(_chatRoom.value.id, userMessageId)
        val source = dev.chungjungsoo.gptmobile.data.agent.resolveTaskRecovery(accepted.userMessages)?.sourceMessageId ?: userMessageId
        val root = "${_chatRoom.value.id}:$source"
        val execution = researchSessionStore?.execution(root, !_chatRoom.value.isTemporary) ?: return
        if (execution.accepted.targetSources > 0 && (execution.attempt.state.terminal || execution.attempt.state == dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.BLOCKED_CONFIGURATION)) {
            researchSessionStore.resumeExecution(root, "$action:${execution.attempt.attemptId}", !_chatRoom.value.isTemporary)
        }
    }

    fun saveCombinedChatSettings(draft: dev.chungjungsoo.gptmobile.data.model.CombinedChatSettingsDraft) {
        if (_combinedSettingsSaveState.value.isCommitting || _chatRoom.value.conversationMode != ConversationMode.COMBINED) return
        _combinedSettingsSaveState.value = dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSaveUiState(dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSavePhase.VALIDATING)
        viewModelScope.launch {
            try {
                val validated = draft.validated()
                check(validated.conversationIdentity == _combinedConversationIdentity.value) { "The dialog belongs to another conversation." }
                val profiles = settingRepository.fetchPlatformV2s().associateBy { it.uid }
                check(validated.participantUids.all { profiles[it]?.enabled == true }) { "A selected AI profile is unavailable." }
                var room = _chatRoom.value
                if (room.id <= 0) {
                    room = chatRepository.createDraftChat(room.activePlatform, ConversationMode.COMBINED, room.title, room.combinedPrimaryUid, privacyModeLocked = room.privacyModeLocked)
                    _chatRoom.value = room
                    settingRepository.ensureConversationIdentity(room.id, _combinedConversationIdentity.value)
                }
                val features = settingRepository.getFeatureSettings()
                val previousSettings = features.conversationCombined[room.id] ?: dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings()
                val previous = dev.chungjungsoo.gptmobile.data.model.CombinedChatSettingsDraft(
                    conversationIdentity = _combinedConversationIdentity.value,
                    chatId = room.id,
                    baseRevision = previousSettings.revision,
                    settings = previousSettings,
                    participantUids = room.activePlatform,
                    models = room.activePlatform.associateWith { _chatPlatformModels.value[it] ?: profiles[it]?.model.orEmpty() },
                    creativity = previousSettings.creativity ?: profiles[room.activePlatform.firstOrNull()]?.temperature ?: 0.7f,
                    primaryProfileUid = room.combinedPrimaryUid
                )
                val next = validated.copy(chatId = room.id)
                savedStateHandle["combinedSettingsOperationId"] = next.operationId
                _combinedSettingsSaveState.value = dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSaveUiState(dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSavePhase.COMMITTING)
                combinedSettingsJournal.save(next, previous) { before, after -> chatRepository.applyCombinedChatSettings(before, after) }
                val committedRoom = checkNotNull(chatRepository.fetchChatRoom(room.id)) { "This conversation is no longer available." }
                _chatRoom.value = committedRoom
                _chatPlatformModels.value = chatRepository.fetchChatPlatformModels(room.id)
                applyChatPlatformState(committedRoom)
                _combinedSettingsSaveState.value = dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSaveUiState(dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSavePhase.COMMITTED)
                _isChatModelDialogOpen.value = false
                loadAvailableChatTools()
                val selectedTurn = reviewingCombinedPrimaryTurn
                reviewingCombinedPrimaryTurn = null
                if (selectedTurn != null && next.primaryProfileUid != null) {
                    val accepted = acceptedCombinedTurn(selectedTurn)
                    if (accepted != null) {
                        try {
                            require(next.primaryProfileUid in accepted.context.requested.participantUids) { "For this saved turn, choose one of its accepted profiles or regenerate with the new selection." }
                            agentRunCoordinator.withChatGate(committedRoom.id) {
                                val latest = chatRepository.fetchMessageReferencesV2(committedRoom.id)
                                require(latest.none { it.linkedMessageId == selectedTurn && it.isCombinedSynthesis() }) { "Final writing has already started. Use a new answer revision to change its writer." }
                                combinedCollectionDecisions?.chooseWriter(accepted.context.rootBudgetId, next.primaryProfileUid, accepted.context.persistBudget)
                                resumeResearchForUserTurn(selectedTurn, "user-selected-writer")
                            }
                            agentRunCoordinator.resumeCombinedCollection(committedRoom.id, selectedTurn, accepted.context.rootBudgetId, "USER_SELECTED_WRITER")
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            _attachmentNotice.value = failure.message ?: "Primary saved. The retained turn could not resume yet."
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _combinedSettingsSaveState.value = dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSaveUiState(
                    dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSavePhase.FAILED,
                    error.message ?: "The Combined setup could not be saved. Your edits are kept."
                )
            }
        }
    }

    fun abortCombinedChatSettingsSave() {
        if (_combinedSettingsSaveState.value.isCommitting) return
        reviewingCombinedPrimaryTurn = null
        viewModelScope.launch {
            try {
                savedStateHandle.get<String>("combinedSettingsOperationId")?.let { operation ->
                    if (_chatRoom.value.id > 0) {
                        combinedSettingsJournal.abort(_chatRoom.value.id, operation) { before, after ->
                            chatRepository.applyCombinedChatSettings(before, after)
                        }
                    }
                }
                savedStateHandle.remove<String>("combinedSettingsOperationId")
                _combinedSettingsSaveState.value = dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSaveUiState(dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSavePhase.ABORTED)
                _isChatModelDialogOpen.value = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _combinedSettingsSaveState.value = dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSaveUiState(dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSavePhase.FAILED, error.message ?: "The discarded save could not be settled. Retry Cancel.")
            }
        }
    }

    /** Explicit fresh scope: never copy the blocked answer, receipts, attachments, or recovery root. */
    fun retryWithoutSavedEvidence(turnIndex: Int, platformIndex: Int) {
        if (branching || _loadingStates.value.any { it == LoadingState.Loading }) return
        val uid = enabledPlatformsInChat.getOrNull(platformIndex) ?: return
        val profile = _platformsInApp.value.firstOrNull { it.uid == uid && it.enabled } ?: return
        val selected = _groupedMessages.value.userMessages.getOrNull(turnIndex)?.takeIf { it.id > 0 } ?: return
        branching = true
        viewModelScope.launch {
            try {
                val users = acceptedHistory(selected.chatId, selected.id).userMessages
                val original = dev.chungjungsoo.gptmobile.data.agent.resolveTaskRecovery(users)?.originalRequest ?: selected.content
                if (original.isBlank()) return@launch
                val saved = chatRepository.createEvidenceFreeRetry(selected.chatId, original, resolvePlatformModel(profile))
                _branchNavigation.value = saved.id
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not create a fresh conversation. The original response is retained."
            } finally {
                branching = false
            }
        }
    }

    private var gitHubWorkflowRecoveryJob: kotlinx.coroutines.Job? = null

    /** Inspection reads the same saved evidence as recovery. It never authorizes a later action. */
    internal suspend fun loadSavedWorkflow(
        run: dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
    ): dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowSnapshot? {
        if (run.chatId != _chatRoom.value.id) return null
        val evidence = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            diagnosticWorkspace?.let { dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowRecovery.load(it, run) }
        } ?: return null
        val current = _agentRunsById.value[run.runId] ?: return null
        if (current.chatId != _chatRoom.value.id || !dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowRecovery.sameAttempt(run, current)) return null
        if (_chatToolConfig.value.github == null && !evidence.hasSavedTask) return null
        return evidence.snapshot
    }

    /** A workspace recovery action targets one saved run, never an unrelated latest message. */
    fun recoverGitHubRun(runId: String, action: dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction) {
        recoverWorkflow(runId, action, null)
    }

    internal fun recoverInspectedWorkflow(expected: dev.chungjungsoo.gptmobile.data.database.entity.AgentRun, action: dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction) {
        recoverWorkflow(expected.runId, action, expected)
    }

    private fun recoverWorkflow(
        runId: String,
        action: dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction,
        inspected: dev.chungjungsoo.gptmobile.data.database.entity.AgentRun?
    ) {
        val run = _agentRunsById.value[runId] ?: return
        if (inspected != null && !dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowRecovery.sameAttempt(inspected, run)) {
            _attachmentNotice.value = "This response changed. Review the current saved work before resuming."
            return
        }
        if (run.chatId != _chatRoom.value.id || isGenerationBusy() || gitHubWorkflowRecoveryJob?.isActive == true) {
            _attachmentNotice.value = "Wait for the current request to finish before resuming this workflow."
            return
        }
        gitHubWorkflowRecoveryJob = viewModelScope.launch {
            val evidence = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    diagnosticWorkspace?.let { dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowRecovery.load(it, run) }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val current = _agentRunsById.value[runId]
            if (evidence == null ||
                current == null ||
                !dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowRecovery.sameAttempt(evidence.run, current) ||
                current.chatId != _chatRoom.value.id ||
                isGenerationBusy()
            ) {
                _attachmentNotice.value = "The saved response or its evidence changed. Reopen the workflow to review its current recovery action."
                return@launch
            }
            // Older ordinary chats may own a native workflow without a GitHub display context.
            // Its durable task is retained; normal retry admission still checks today's tool policy.
            if ((_chatToolConfig.value.github == null && !evidence.hasSavedTask) ||
                action !in evidence.snapshot.recovery ||
                inspected != null &&
                evidence.snapshot.inspectionAction() != action
            ) {
                _attachmentNotice.value = "This recovery action is no longer available. Open Status to review the saved workflow."
                return@launch
            }
            if (evidence.snapshot.sourceReadRecoveryAvailable) {
                val sourceConnection = evidence.sourceConnectionUid
                val permitted = try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val features = settingRepository.getFeatureSettings()
                        val profile = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == current.profileUid && it.enabled }
                        val connection = sourceConnection?.let { toolConnectionRepository.getConnection(it) }
                        profile != null &&
                            connection?.type == dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType.GITHUB &&
                            features.isToolPluginEnabledForProfile(profile.uid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB) &&
                            features.isToolPluginEnabledForProfile(profile.uid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(connection.connectionUid))
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (!permitted) {
                    _attachmentNotice.value = "Restore the saved profile's GitHub access before restoring this read. Its source receipt is retained."
                    return@launch
                }
            }
            if (_chatRoom.value.id != current.chatId || isGenerationBusy() || _agentRunsById.value[runId]?.let { dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowRecovery.sameAttempt(current, it) } != true) return@launch
            val turnIndex = _groupedMessages.value.userMessages.indexOfFirst { it.id == current.userMessageId }
            val row = _groupedMessages.value.assistantMessages.getOrNull(turnIndex).orEmpty()
            val platformIndex = row.indexOfFirst { it.currentRunId == runId && it.platformType == current.profileUid }
            if (platformIndex < 0) {
                _attachmentNotice.value = "The saved response has changed. Open Status to select its current recovery action."
                return@launch
            }
            retryChat(turnIndex, platformIndex, action)
        }
    }

    /** Recovery controls are bound to the card's persisted original turn, never latest chat text. */
    fun recoverResearch(sourceMessageId: Int, command: String) {
        val action = dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.fromText(command) ?: return
        val turnIndex = _groupedMessages.value.userMessages.indexOfFirst { it.id == sourceMessageId }
        if (turnIndex < 0) return
        val row = _groupedMessages.value.assistantMessages.getOrNull(turnIndex).orEmpty()
        val finalIndex = row.indexOfFirst { it.currentRunId?.let { id -> _agentRunsById.value[id]?.synthesisKey != null } == true }
        if (action == dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.RETRY_WRITING && finalIndex >= 0) {
            retryChat(turnIndex, finalIndex, action)
            return
        }
        if (action == dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.RETRY_WRITING) {
            // A direct report has exactly one current writer. Never broadcast recovery across profiles.
            val record = researchExecutionState.value.values.singleOrNull {
                it.accepted.chatId == _chatRoom.value.id && it.accepted.originatingUserMessageId == sourceMessageId && it.accepted.targetSources > 0
            }
            if (record != null) {
                val partial = record.attempt.state == dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState.PARTIAL
                if (record.attempt.readableSources > 0 && (partial || record.attempt.nextAction == dev.chungjungsoo.gptmobile.data.research.ResearchNextAction.RETRY_DELIVERY)) {
                    resumeResearchAttempt(record, writingOnly = true)
                } else {
                    _attachmentNotice.value = "Check the saved report and its evidence before retrying writing."
                }
                return
            }
        }
        row.indices.filter { row[it].platformType in _activePlatformUids.value && row[it].platformType !in _disabledPlatformUids.value }.forEach { index -> retryChat(turnIndex, index, action) }
    }

    private fun reasoningRecoveryRequest(turnIndex: Int, platformIndex: Int): ReasoningRecoveryRequest? {
        val message = _groupedMessages.value.assistantMessages.getOrNull(turnIndex)?.getOrNull(platformIndex) ?: return null
        val run = message.currentRunId?.let { _agentRunsById.value[it] } ?: return null
        val profile = _platformsInApp.value.firstOrNull { it.uid == message.platformType && it.enabled } ?: return null
        if (profile.compatibleType != dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA) return null
        val details = run.terminalError ?: message.timeline.lastOrNull { it.runError != null }?.runError.orEmpty()
        val category = message.timeline.lastOrNull { it.profileFailure != null }?.profileFailure?.category ?: ProfileFailureRecord.classify(details).category
        val kind = profileRecoveryKind(category, details)
        if (!kind.requiresModelRecheck) return null
        val accepted = dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.decode(run.synthesisSnapshot)
        val frozen = _chatRoom.value.conversationMode == ConversationMode.COMBINED
        val failedMode = Regex("\\bREASONING_(ON|OFF)_UNSUPPORTED\\b").find(details)?.groupValues?.get(1)?.let { dev.chungjungsoo.gptmobile.data.context.ReasoningMode.valueOf(it) }
        // Old retained failures do not record a full settings identity. Never replace a frozen mode with today's preference.
        if (frozen && (accepted == null || failedMode == null && accepted.tools.reasoning == null)) return null
        val resolved = resolvePlatformModel(profile).let { current -> current.copy(model = accepted?.context?.requested?.requestedModels?.get(profile.uid) ?: current.model) }
        val mode = if (frozen) {
            dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.forRequest(
                profile.reasoning,
                accepted?.tools?.profileReasoningPreferences?.get(profile.uid) ?: featureSettings.value.profileReasoningPreferences[profile.uid],
                featureSettings.value.llamaReasoningModes[profile.uid],
                accepted?.tools?.reasoning ?: _chatToolConfig.value.reasoning
            )
        } else {
            if (run.profileUid != profile.uid || resolved.model != run.modelSnapshot) return null
            acceptedReasoningRecoverySettings[run.runId]?.reasoningModeFor(profile.uid) ?: return null
        }
        // A profile edit is for new requests. Do not qualify old Off, then let a retry send today's Auto.
        if (failedMode != null && mode != failedMode) return null
        return ReasoningRecoveryRequest(resolved, mode, requireRouteReady = kind == ProfileRecoveryKind.MODEL)
    }

    fun recheckReasoningFailure(userId: Int, profileUid: String) {
        val turn = _groupedMessages.value.userMessages.indexOfFirst { it.id == userId }
        val index = _groupedMessages.value.assistantMessages.getOrNull(turn).orEmpty().indexOfFirst { it.platformType == profileUid }
        if (turn >= 0 && index >= 0) recheckReasoningResponse(turn, index)
    }

    fun recheckReasoningResponse(turnIndex: Int, platformIndex: Int) {
        val message = _groupedMessages.value.assistantMessages.getOrNull(turnIndex)?.getOrNull(platformIndex) ?: return
        val attempt = message.currentRunId ?: return
        val frozen = _chatRoom.value.conversationMode == ConversationMode.COMBINED
        val initialRequest = if (frozen) reasoningRecoveryRequest(turnIndex, platformIndex) else null
        if (frozen && initialRequest == null) {
            _attachmentNotice.value = "The original model configuration could not be verified. Restore its settings and recheck, or start a new request."
            return
        }
        var requestedMode = initialRequest?.mode
        val generation = UUID.randomUUID().toString()
        reasoningRecoveryGenerations[attempt] = generation
        reasoningRecoveryJobs.remove(attempt)?.cancel()
        reasoningRecoveryGate.invalidate(attempt)
        if (!frozen) acceptedReasoningRecoverySettings.remove(attempt)
        _reasoningRecoveries.update { it + (attempt to ReasoningRecoveryUiState(checking = true, requested = requestedMode, frozenRequest = true)) }
        reasoningRecoveryJobs[attempt] = viewModelScope.launch {
            try {
                if (!frozen) {
                    val retained = checkNotNull(chatRepository.acceptedIntelligenceSettings(attempt)) { "The accepted reasoning settings are unavailable." }
                    val current = _groupedMessages.value.assistantMessages.getOrNull(turnIndex)?.getOrNull(platformIndex)
                    if (leavingConversation || reasoningRecoveryGenerations[attempt] != generation || _chatRoom.value.id != message.chatId || current == null || current.id != message.id || current.currentRunId != attempt || current.platformType != message.platformType) {
                        throw CancellationException("The saved reasoning recovery owner changed.")
                    }
                    acceptedReasoningRecoverySettings[attempt] = retained
                }
                val request = initialRequest ?: checkNotNull(reasoningRecoveryRequest(turnIndex, platformIndex)) { "The accepted model and reasoning setting cannot be restored. Start a new turn to use changed settings." }
                requestedMode = request.mode
                _reasoningRecoveries.update { it + (attempt to ReasoningRecoveryUiState(checking = true, requested = request.mode, frozenRequest = true)) }
                suspend fun validateRecoverySelection() {
                    val current = _groupedMessages.value.assistantMessages.getOrNull(turnIndex)?.getOrNull(platformIndex)
                    if (leavingConversation || reasoningRecoveryGenerations[attempt] != generation || current?.currentRunId != attempt || reasoningRecoveryRequest(turnIndex, platformIndex) != request) {
                        throw CancellationException("The selected model recovery owner changed.")
                    }
                }
                val preparation = modelPreparationRepository
                val result = recheckProfileModel(
                    request,
                    ::validateRecoverySelection,
                    check = { reasoningCapabilities?.check(request.profile, request.mode, forceRefresh = true) },
                    prepare = preparation?.let { repository ->
                        suspend {
                            repository.prepareSelectedWhile(request.profile, request.mode, forceRefresh = true, validateSelection = ::validateRecoverySelection) { state ->
                                if (reasoningRecoveryGenerations[attempt] == generation) {
                                    _reasoningRecoveries.update { it + (attempt to ReasoningRecoveryUiState(checking = true, requested = request.mode, frozenRequest = true, detailMessage = state?.message)) }
                                }
                            }
                            Unit
                        }
                    }
                )
                if (reasoningRecoveryGenerations[attempt] != generation) return@launch
                val current = _groupedMessages.value.assistantMessages.getOrNull(turnIndex)?.getOrNull(platformIndex)
                if (current?.currentRunId != attempt || reasoningRecoveryRequest(turnIndex, platformIndex) != request) {
                    _reasoningRecoveries.update { it - attempt }
                    return@launch
                }
                val permitted = result?.let { reasoningRecoveryGate.record(attempt, request, it) } == true
                _reasoningRecoveries.update { it + (attempt to ReasoningRecoveryUiState(requested = request.mode, status = result?.status ?: dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.UNVERIFIED, qualified = permitted, frozenRequest = true, qualifiedAtMillis = result?.observedAtMillis, routeVerified = result?.routeVerified, detailMessage = result?.detailMessage)) }
                refreshCombinedFailures()
            } catch (cancelled: CancellationException) {
                if (reasoningRecoveryGenerations[attempt] == generation) {
                    reasoningRecoveryGate.invalidate(attempt)
                    _reasoningRecoveries.update { it - attempt }
                    refreshCombinedFailures()
                }
                throw cancelled
            } catch (_: Exception) {
                if (reasoningRecoveryGenerations[attempt] != generation) return@launch
                reasoningRecoveryGate.invalidate(attempt)
                _reasoningRecoveries.update { it + (attempt to ReasoningRecoveryUiState(requested = requestedMode, status = dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.UNVERIFIED, frozenRequest = true, detailMessage = "The accepted model and reasoning setting could not be verified. Restore the original settings and recheck, or start a new turn to use changed settings.")) }
            }
        }
    }

    fun switchProfileReasoningToAuto(profileUid: String) {
        val profile = _platformsInApp.value.firstOrNull { it.uid == profileUid && it.enabled && it.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA } ?: return
        viewModelScope.launch {
            try {
                val latest = checkNotNull(settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profile.uid && it.enabled && it.compatibleType == ClientType.LLAMA }) { "The selected profile is unavailable." }
                if (!latest.reasoning) settingRepository.updatePlatformV2(latest.copy(reasoning = true))
                settingRepository.mutateFeatureSettings { current ->
                    val preference = current.profileReasoningPreferences[profile.uid] ?: dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference()
                    current.copy(
                        profileReasoningPreferences = current.profileReasoningPreferences +
                            (profile.uid to preference.copy(mode = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO, origin = dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin.USER)),
                        llamaReasoningModes = current.llamaReasoningModes + (profile.uid to dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO)
                    )
                }
                if (_reasoningAdmissionNotice.value?.profileUid == profileUid) dismissReasoningAdmission()
                _attachmentNotice.value = if (_chatToolConfig.value.reasoning != null) {
                    "${profile.name} is set to Auto for new requests. Choose Use profile settings under Conversation reasoning to use it here. Saved turns retain their accepted setting."
                } else {
                    "${profile.name} now uses Auto for new requests. Saved turns retain their accepted reasoning setting; start a new turn to use Auto."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "Could not finish saving Auto for this profile. Check its current settings before starting a new turn."
            }
        }
    }

    fun dismissReasoningAdmission() {
        ++reasoningSendGeneration
        reasoningSendCheckJob?.cancel()
        reasoningSendCheckJob = null
        reasoningSendChecking = false
        _reasoningAdmissionNotice.value = null
    }

    fun recheckReasoningAdmission() {
        if (reasoningSendChecking) return
        val notice = _reasoningAdmissionNotice.value ?: return
        val profile = _platformsInApp.value.singleOrNull { it.uid == notice.profileUid && it.enabled }?.let(::resolvePlatformModel) ?: return
        if (profile.model != notice.model || profile.uid !in _activePlatformUids.value) {
            dismissReasoningAdmission()
            return
        }
        if (notice.modelReadiness && gatewayModelPreparation.value[notice.profileUid] != null) {
            selectedGatewayModels.recheck(notice.profileUid)
            return
        }
        val generation = ++reasoningSendGeneration
        reasoningSendCheckJob?.cancel()
        _reasoningAdmissionNotice.value = notice.copy(state = notice.state.copy(checking = true))
        reasoningSendCheckJob = viewModelScope.launch {
            try {
                val observation = reasoningCapabilities?.check(profile, notice.requested, forceRefresh = true)
                if (generation == reasoningSendGeneration && _reasoningAdmissionNotice.value?.profileUid == notice.profileUid && _platformsInApp.value.singleOrNull { it.uid == notice.profileUid && it.enabled }?.let(::resolvePlatformModel) == profile) {
                    _reasoningAdmissionNotice.value = notice.copy(state = dev.chungjungsoo.gptmobile.presentation.ui.setting.ReasoningCapabilityUiState(observation = observation))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == reasoningSendGeneration) _reasoningAdmissionNotice.value = notice.copy(state = dev.chungjungsoo.gptmobile.presentation.ui.setting.ReasoningCapabilityUiState())
            }
        }
    }

    fun billingUrlForProfile(profileUid: String): String? = profileBillingUrl(_platformsInApp.value.firstOrNull { it.uid == profileUid })

    private fun permitsReasoningRecovery(turnIndex: Int, platformIndex: Int, attempt: String?): Boolean {
        val request = reasoningRecoveryRequest(turnIndex, platformIndex) ?: return false
        return attempt != null && reasoningRecoveryGate.permits(attempt, request)
    }

    private fun refreshCombinedFailures() {
        if (_reasoningRecoveries.value.isNotEmpty()) {
            val requests = _groupedMessages.value.assistantMessages.flatMapIndexed { turn, row ->
                row.mapIndexedNotNull { index, message -> message.currentRunId?.let { it to reasoningRecoveryRequest(turn, index) } }
            }.toMap()
            _reasoningRecoveries.update { states ->
                states.filterKeys { it in requests }.mapValues { (attempt, state) ->
                    if (state.qualified && requests[attempt]?.let { reasoningRecoveryGate.permits(attempt, it) } != true) {
                        reasoningRecoveryGate.invalidate(attempt)
                        state.copy(status = dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus.UNVERIFIED, qualified = false, qualifiedAtMillis = null)
                    } else {
                        state
                    }
                }
            }
        }
        if (_chatRoom.value.conversationMode != ConversationMode.COMBINED) {
            _combinedFailures.value = emptyList()
            combinedFailureCache.retainTurns(emptySet())
            return
        }
        val grouped = _groupedMessages.value
        combinedFailureCache.retainTurns(grouped.userMessages.mapTo(hashSetOf()) { it.id })
        _combinedFailures.value = grouped.userMessages.indices.flatMap { index ->
            val user = grouped.userMessages[index]
            val row = grouped.assistantMessages.getOrNull(index).orEmpty()
            if (row.any { it.isCombinedSynthesis() }) return@flatMap emptyList()
            val accepted = acceptedCombinedTurn(user.id) ?: return@flatMap emptyList()
            if (!accepted.context.requested.singlePass) return@flatMap emptyList()
            val excluded = combinedCollectionDecisions?.decisions?.value?.get(accepted.context.rootBudgetId)?.excludedProfileUids.orEmpty()
            val activeRows = row.filter { it.platformType in _activePlatformUids.value && it.platformType in accepted.context.requested.participantUids && it.platformType !in excluded }
            if (activeRows.any { _agentRunsById.value[it.currentRunId]?.status == AgentRunStatus.CANCELED }) return@flatMap emptyList()
            val failures = combinedFailureCache.failures(user.id, user.content, activeRows, _agentRunsById.value, _platformsInApp.value.associate { it.uid to it.name }, accepted.context.requested.requestedModels, providerWaitDeadlinesByRun.value)
            // The planner continues without models that no longer exist. Asking about them first would only
            // cover the screen while the other replies are still being written.
            val failed = failures.mapTo(hashSetOf()) { it.attemptId }
            val expectedReplies = activeRows.count { it.currentRunId !in failed && _agentRunsById.value[it.currentRunId]?.status in setOf(AgentRunStatus.QUEUED, AgentRunStatus.RUNNING, AgentRunStatus.COMPLETED) }
            val settled = CombinedCollectionPolicy.withoutUserDecision(failures.map { CombinedCollectionPolicy.Failure(it.attemptId, it.category, it.applicationFailure) }, expectedReplies, user.content)
            failures
                .filterNot { reviewingCombinedFailureTurn != user.id && (it.attemptId in settled || combinedCollectionDecisions?.acknowledged(accepted.context.rootBudgetId, it.attemptId) == true) }
                .map { failure ->
                    val responseIndex = row.indexOfFirst { it.platformType == failure.profileUid && it.currentRunId == failure.attemptId }
                    val qualified = profileRecoveryKind(failure.category, failure.details).requiresModelRecheck && permitsReasoningRecovery(index, responseIndex, failure.attemptId)
                    failure.copy(retryAllowed = failure.retryAllowed || qualified, retrying = "${failure.userMessageId}:${failure.profileUid}:${failure.attemptId}" in pendingCombinedRetries)
                }
        }
    }

    fun reviewCombinedFailures(userMessageId: Int) {
        reviewingCombinedFailureTurn = userMessageId
        refreshCombinedFailures()
    }

    /** Closing an alert must leave paused contributors and their scheduled resumes intact. */
    fun dismissCombinedFailures(userId: Int) {
        val accepted = acceptedCombinedTurn(userId) ?: return
        val decisions = combinedCollectionDecisions ?: return
        val attempts = _combinedFailures.value.filter { it.userMessageId == userId }.mapNotNull { it.attemptId }.toSet()
        val chatId = _chatRoom.value.id
        viewModelScope.launch {
            try {
                agentRunCoordinator.withChatGate(chatId) {
                    decisions.acknowledge(accepted.context.rootBudgetId, attempts, accepted.context.persistBudget)
                }
                if (reviewingCombinedFailureTurn == userId) reviewingCombinedFailureTurn = null
                refreshCombinedFailures()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _attachmentNotice.value = error.message ?: "Could not save your choice. Your replies are retained."
            }
        }
    }

    fun retryCombinedProfile(userId: Int, profileUid: String) {
        val failure = _combinedFailures.value.firstOrNull { it.userMessageId == userId && it.profileUid == profileUid } ?: return
        if (!failure.retryAllowed || failure.retrying || (failure.retryAfterMillis ?: 0) > System.currentTimeMillis() || profileUid !in _activePlatformUids.value) return
        val turn = _groupedMessages.value.userMessages.indexOfFirst { it.id == userId }
        val index = _groupedMessages.value.assistantMessages.getOrNull(turn).orEmpty().indexOfFirst { it.platformType == profileUid }
        if (turn < 0 || index < 0) return
        val row = _groupedMessages.value.assistantMessages[turn]
        if (row[index].currentRunId != failure.attemptId || row.any { it.isCombinedSynthesis() }) return
        val actionKey = "$userId:$profileUid:${failure.attemptId}"
        if (!pendingCombinedRetries.add(actionKey)) return
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("CombinedRetry", "RETRY_ACCEPTED · initiator=USER · userMessageId=$userId · profileUid=$profileUid · priorAttempt=${failure.attemptId} · category=${failure.category}")
        refreshCombinedFailures()
        retryChat(turn, index, dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.RETRY_FAILED_STAGE)
        if (_loadingStates.value.getOrNull(enabledPlatformsInChat.indexOf(profileUid)) != LoadingState.Loading) {
            pendingCombinedRetries.remove(actionKey)
            refreshCombinedFailures()
        }
    }

    fun canCombineAvailable(userId: Int): Boolean {
        val grouped = _groupedMessages.value
        val index = grouped.userMessages.indexOfFirst { it.id == userId }
        val user = grouped.userMessages.getOrNull(index) ?: return false
        val root = acceptedCombinedTurn(userId)?.context?.rootBudgetId
        val excluded = combinedCollectionDecisions?.decisions?.value?.get(root)?.excludedProfileUids.orEmpty()
        val row = grouped.assistantMessages.getOrNull(index).orEmpty().filter { it.platformType in _activePlatformUids.value && it.platformType !in excluded }
        return combinedSynthesisInputs(availableCombinedResponses(row, _agentRunsById.value), _agentRunsById.value, _platformsInApp.value.associate { it.uid to it.name }, _chatPlatformModels.value, user.content) != null
    }

    fun excludeCombinedFailureForTurn(userId: Int, profileUid: String) {
        val failure = _combinedFailures.value.firstOrNull { it.userMessageId == userId && it.profileUid == profileUid } ?: return
        if (failure.retrying || failure.applicationFailure) return
        val accepted = acceptedCombinedTurn(userId) ?: return
        val decisions = combinedCollectionDecisions ?: return
        viewModelScope.launch {
            try {
                val excluded = agentRunCoordinator.withChatGate(_chatRoom.value.id) {
                    val rows = chatRepository.fetchMessagesV2(_chatRoom.value.id).filter { it.linkedMessageId == userId && it.platformType != null }
                    if (rows.any { it.isCombinedSynthesis() } || rows.singleOrNull { it.platformType == profileUid }?.currentRunId != failure.attemptId) return@withChatGate false
                    val excludedUids = decisions.excludedProfiles(accepted.context.rootBudgetId)
                    val remaining = accepted.context.requested.participantUids.filter { it in _activePlatformUids.value && it !in excludedUids && it != profileUid }
                    check(remaining.isNotEmpty()) { "At least one profile must remain included in this turn." }
                    decisions.excludeProfile(accepted.context.rootBudgetId, profileUid, accepted.context.persistBudget)
                    val run = chatRepository.observeAgentRuns(_chatRoom.value.id).first().firstOrNull { it.runId == failure.attemptId }
                    cancelExcludedProviderWait(run, accepted.context.rootBudgetId)
                    true
                }
                if (excluded) {
                    refreshCombinedFailures()
                    agentRunCoordinator.resumeCombinedCollection(_chatRoom.value.id, userId, accepted.context.rootBudgetId, "USER_EXCLUDE_THIS_TURN")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _attachmentNotice.value = error.message ?: "Could not save your choice. Your replies are retained."
            }
        }
    }

    fun combineAvailableResults(userId: Int) {
        val accepted = acceptedCombinedTurn(userId) ?: return
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("CombinedSynthesis", "COMBINE_AVAILABLE · initiator=USER · userMessageId=$userId")
        viewModelScope.launch {
            try {
                agentRunCoordinator.withChatGate(_chatRoom.value.id) {
                    val rows = chatRepository.fetchMessagesV2(_chatRoom.value.id).filter { it.linkedMessageId == userId && it.platformType != null }
                    check(rows.none { it.isCombinedSynthesis() }) { "The final response has already started." }
                    val runs = chatRepository.observeAgentRuns(_chatRoom.value.id).first().associateBy { it.runId }
                    val decisions = combinedCollectionDecisions
                    val excluded = decisions?.excludedProfiles(accepted.context.rootBudgetId).orEmpty()
                    val activeRows = rows.filter { it.platformType in _activePlatformUids.value && it.platformType in accepted.context.requested.participantUids && it.platformType !in excluded }
                    val pendingRows = activeRows.filter { runs[it.currentRunId]?.status in setOf(AgentRunStatus.WAITING_REMOTE_JOB, AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_FOR_APPROVAL) }
                    val pendingProfiles = pendingRows.mapNotNull { it.platformType }
                    if (pendingProfiles.isNotEmpty()) {
                        val savedDecisions = requireNotNull(decisions)
                        check(accepted.context.requested.participantUids.any { it in _activePlatformUids.value && it !in excluded && it !in pendingProfiles }) {
                            if (pendingRows.any { runs[it.currentRunId]?.status == AgentRunStatus.WAITING_FOR_APPROVAL }) {
                                "All remaining profiles are paused. Resolve the existing GitHub approval card before continuing this task."
                            } else {
                                "All remaining profiles are waiting for a provider. Check their saved status or select another profile before combining."
                            }
                        }
                        pendingProfiles.forEach { savedDecisions.excludeProfile(accepted.context.rootBudgetId, it, accepted.context.persistBudget) }
                        pendingRows.forEach { cancelExcludedProviderWait(runs[it.currentRunId], accepted.context.rootBudgetId) }
                    }
                    val attempts = combinedProfileFailures(userId, accepted.context.requested.userPrompt, activeRows, runs, _platformsInApp.value.associate { it.uid to it.name }, accepted.context.requested.requestedModels, providerWaitDeadlinesByRun.value).mapNotNull { it.attemptId }.toSet()
                    decisions?.acknowledge(accepted.context.rootBudgetId, attempts, accepted.context.persistBudget)
                    resumeResearchForUserTurn(userId, "user-combine-available")
                }
                if (reviewingCombinedFailureTurn == userId) reviewingCombinedFailureTurn = null
                refreshCombinedFailures()
                agentRunCoordinator.resumeCombinedCollection(_chatRoom.value.id, userId, accepted.context.rootBudgetId, "USER_COMBINE_AVAILABLE")
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                _attachmentNotice.value = failure.message ?: "Could not save your choice. Your replies are retained."
            }
        }
    }

    /** Excluding one paused contributor must not cancel the accepted Combined turn. */
    private suspend fun cancelExcludedProviderWait(run: AgentRun?, rootBudgetId: String) {
        if (run != null) agentRunCoordinator.cancelExcludedProviderWait(run, rootBudgetId)
    }

    fun retryCombinedMerge(turnIndex: Int) {
        val index = _groupedMessages.value.assistantMessages.getOrNull(turnIndex).orEmpty().indexOfFirst { it.currentRunId?.let { id -> _agentRunsById.value[id]?.synthesisKey != null } == true }
        if (index >= 0) retryChat(turnIndex, index, dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.RETRY_WRITING)
    }

    fun reviseCombinedAnswer(turnIndex: Int, target: dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerRevisionTarget) {
        try {
            val user = requireNotNull(_groupedMessages.value.userMessages.getOrNull(turnIndex)) { "The original question is unavailable." }
            val owner = requireNotNull(_groupedMessages.value.assistantMessages.getOrNull(turnIndex)?.singleOrNull { it.id == target.messageId }) { "The selected answer is unavailable." }
            val selectedRun = requireNotNull(_agentRunsById.value[target.runId]) { "The selected answer run is unavailable." }
            require(user.id == target.userMessageId && user.chatId == target.chatId && _chatRoom.value.conversationMode == ConversationMode.COMBINED) { "The selected answer belongs to a different turn." }
            target.validate(owner, selectedRun)
            regenerateCombinedTurn(owner, user, selectedRun, target)
        } catch (failure: IllegalArgumentException) {
            _attachmentNotice.value = failure.message ?: "The selected answer changed. Review it before creating a revision."
        }
    }

    fun regenerateWithSelectedPrimary(turnIndex: Int) {
        val user = _groupedMessages.value.userMessages.getOrNull(turnIndex) ?: return
        val owner = _groupedMessages.value.assistantMessages.getOrNull(turnIndex).orEmpty().firstOrNull { it.currentRunId != null } ?: return
        val previous = owner.currentRunId?.let { _agentRunsById.value[it] } ?: return
        regenerateCombinedTurn(owner, user, previous)
    }

    fun dismissQueuedJobInspection() {
        inspectionVersion++
        _queuedJobInspection.value = null
    }
    fun checkCombinedQueuedJob(turnIndex: Int) {
        val userId = _groupedMessages.value.userMessages.getOrNull(turnIndex)?.id ?: return
        val run = _agentRunsById.value.values.filter {
            it.chatId == _chatRoom.value.id && it.userMessageId == userId && ResponseStatusPolicy.hasQueuedJob(it)
        }.maxWithOrNull(compareBy({ it.status == AgentRunStatus.WAITING_REMOTE_JOB }, { it.createdAt }, { it.runId })) ?: return
        checkQueuedJob(run.runId)
    }

    /** Read-only inspection of this conversation's retained execution; never polls or resubmits a provider. */
    fun inspectSavedTask(runId: String) {
        val run = _agentRunsById.value[runId]?.takeIf { it.chatId == _chatRoom.value.id } ?: return
        val message = _groupedMessages.value.assistantMessages.flatten().firstOrNull { it.currentRunId == runId }
        val route = message?.timeline?.lastOrNull { it.gatewayRoute?.runId == runId }?.gatewayRoute
        val recovery = message?.timeline?.lastOrNull { it.recovery?.generationId == runId }?.recovery
        val guidance = dev.chungjungsoo.gptmobile.data.github.ExecutionRecoveryGuidance.from(null, run.terminalError.orEmpty())
        inspectionVersion++
        _queuedJobInspection.value = buildString {
            append("Task: ${run.status}\nModel: ${run.modelSnapshot}\n")
            route?.let { append(it.explanation()).append('\n') }
            run.terminalError?.let { ResponseStatusPolicy.failureDetail(it, "") }?.let { append("\nStopped because: ").append(it).append('\n') }
            guidance?.let { append("\n").append(it.explanation).append('\n') }
            if (message == null) {
                append("\nThe saved message is outside the currently loaded history.")
            } else {
                append("\nRetained tool entries: ").append(message.timeline.count { it.type == dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TOOL })
            }
            recovery?.let { append("\nSaved recovery action: ").append(it.action.name.lowercase().replace('_', ' ')) }
            run.gatewayJobId?.let { append("\nOriginal Gateway job: ").append(it) }
            append("\n\nThis inspection did not execute or retry an operation.")
        }
    }

    fun checkQueuedJob(runId: String) {
        val run = _agentRunsById.value[runId]?.takeIf { it.chatId == _chatRoom.value.id } ?: return
        viewModelScope.launch {
            if (!pendingJobChecks.add(runId)) return@launch
            val owner = ++inspectionVersion
            val result = try {
                chatRepository.checkCombinedQueuedJob(runId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "The saved job could not be checked. Review the original profile and connection before checking again."
            } finally {
                pendingJobChecks.remove(runId)
            }
            if (owner == inspectionVersion && run.chatId == _chatRoom.value.id && _agentRunsById.value[runId]?.ownershipFence == run.ownershipFence) {
                _queuedJobInspection.value = result
            }
        }
    }

    fun tryAnotherCombinedWriter(turnIndex: Int) {
        if (isGenerationBusy()) return
        val owner = _groupedMessages.value.assistantMessages.getOrNull(turnIndex).orEmpty().firstOrNull { it.currentRunId?.let { id -> _agentRunsById.value[id]?.synthesisKey != null } == true } ?: return
        viewModelScope.launch {
            if (!agentRunCoordinator.tryAnotherCombinedWriter(owner.chatId, requireNotNull(owner.currentRunId))) {
                _attachmentNotice.value = "No untried selected writer currently meets the capacity, availability and saved-input requirements. Retained replies remain available."
            }
        }
    }

    fun cancelResearchWriting(sourceMessageId: Int) {
        val active = agentRunCoordinator.activeRuns.value.keys
        agentRunCoordinator.cancelRuns(_agentRunsById.value.values.filter { it.userMessageId == sourceMessageId && it.chatId == _chatRoom.value.id && it.runId in active }.mapTo(mutableSetOf()) { it.runId })
    }

    fun useCombinedReply(turnIndex: Int, sourceProfileUid: String) {
        if (isGenerationBusy()) return
        val owner = _groupedMessages.value.assistantMessages.getOrNull(turnIndex).orEmpty().firstOrNull { it.currentRunId?.let { id -> _agentRunsById.value[id]?.synthesisKey != null } == true } ?: return
        viewModelScope.launch {
            agentRunCoordinator.withChatGate(owner.chatId) {
                val published = chatRepository.useCombinedReply(requireNotNull(owner.currentRunId), owner.ownershipFence, sourceProfileUid)
                if (published == null) {
                    _attachmentNotice.value = "The saved reply changed or is no longer available. Refresh the response before selecting it."
                } else {
                    val page = transcriptWindow.value
                    val rows = visibleRows(owner.chatId, page).first()
                    val refreshed = withContext(messageGroupingDispatcher) { groupPersistedMessages(rows, enabledPlatformsInChat, owner.chatId) }
                    if (page == transcriptWindow.value && owner.chatId == _chatRoom.value.id) _groupedMessages.value = refreshed
                }
            }
        }
    }

    fun retryChat(turnIndex: Int, platformIndex: Int) = retryChat(turnIndex, platformIndex, null)

    fun discardInterruptedRun(runId: String) {
        val run = _agentRunsById.value[runId]?.takeIf { it.chatId == _chatRoom.value.id } ?: return
        val message = _groupedMessages.value.assistantMessages.flatten().firstOrNull { it.currentRunId == runId } ?: return
        val failure = message.timeline.lastOrNull { it.profileFailure != null }?.profileFailure
            ?: run.terminalError?.let { ProfileFailureRecord.classify(it) }
        if (!showsInterruptedResponseControls(run.status, failure)) return
        viewModelScope.launch {
            if (run.gatewayJobId != null || agentRunCoordinator.gatewayOwnsRequest(runId)) {
                agentRunCoordinator.cancelRuns(setOf(runId))
                _attachmentNotice.value = "Cancellation requested for the original remote job. Its receipt remains until cancellation is confirmed."
            } else {
                if (chatRepository.discardInterruptedAgentRun(runId, run.ownershipFence, currentTimeStamp)) {
                    _agentRunsById.update { it + (runId to run.copy(status = AgentRunStatus.CANCELED, terminalError = null)) }
                }
            }
        }
    }

    private fun retryChat(
        turnIndex: Int,
        platformIndex: Int,
        requestedRecovery: dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction?,
        answeredDecision: Boolean = false,
        expectedResearch: dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord? = null
    ) {
        val currentAssistantMessage = _groupedMessages.value.assistantMessages
            .getOrNull(turnIndex)
            ?.getOrNull(platformIndex)
            ?: return
        val ownerProfileUid = currentAssistantMessage.platformType ?: return
        val ownerLoadingIndex = enabledPlatformsInChat.indexOf(ownerProfileUid)
        if (_loadingStates.value.getOrNull(ownerLoadingIndex) == LoadingState.Loading) return
        val userMessage = _groupedMessages.value.userMessages.getOrNull(turnIndex) ?: return
        val previousRun = currentAssistantMessage.currentRunId?.let { _agentRunsById.value[it] }
        val failureDetails = previousRun?.terminalError ?: currentAssistantMessage.timeline.lastOrNull { it.runError != null }?.runError
        val recordedFailure = currentAssistantMessage.timeline.lastOrNull { it.profileFailure != null || it.taskVerificationFailure != null }?.profileFailure
        val interruptedResponse = showsInterruptedResponseControls(previousRun?.status, recordedFailure ?: failureDetails?.let { ProfileFailureRecord.classify(it) })
        if (previousRun?.gatewayJobId != null && dev.chungjungsoo.gptmobile.data.agent.GatewayOutcomeRecovery.canReadSavedResult(previousRun)) {
            viewModelScope.launch {
                agentRunCoordinator.recoverInterruptedGatewayRuns()
                _attachmentNotice.value = "Checked the original remote job. Any recovered response appears here; an unknown outcome will not be resubmitted."
            }
            return
        }
        if (previousRun?.status == AgentRunStatus.WAITING_REMOTE_JOB) {
            _attachmentNotice.value = "Check the existing remote job before starting another request."
            return
        }
        if (previousRun?.status in setOf(AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_MEMORY)) return
        if (previousRun?.status == AgentRunStatus.WAITING_FOR_APPROVAL) {
            _attachmentNotice.value = "Resolve the existing GitHub approval card before continuing this task."
            return
        }
        if (!answeredDecision &&
            (
                dev.chungjungsoo.gptmobile.data.github.GitHubExecutionLimits.isExpiredFailure(failureDetails) ||
                    dev.chungjungsoo.gptmobile.data.github.GitHubExecutionLimits.isExpiredFailure(currentAssistantMessage.content)
                )
        ) {
            _attachmentNotice.value = "The time allowance ended. Send “Continue for 10 minutes” to reopen the saved task."
            return
        }
        gitHubApprovalRetryBlock(failureDetails, gitHubApprovalPending)?.let {
            _attachmentNotice.value = it
            return
        }
        val recoveryKind = failureDetails?.let { profileRecoveryKind(recordedFailure?.category ?: ProfileFailureRecord.classify(it).category, it) } ?: ProfileRecoveryKind.NONE
        if (recoveryKind != ProfileRecoveryKind.NONE && (!recoveryKind.requiresModelRecheck || !permitsReasoningRecovery(turnIndex, platformIndex, currentAssistantMessage.currentRunId))) {
            _attachmentNotice.value = when (recoveryKind) {
                ProfileRecoveryKind.REASONING -> "Recheck support for this exact model and reasoning setting before retrying. Explicit Off has not changed."
                ProfileRecoveryKind.MODEL -> "Recheck the selected model before retrying."
                ProfileRecoveryKind.BILLING -> PROVIDER_ALLOWANCE_GUIDANCE
                else -> "Change the rejected configuration and start a new request. Saved replies and tool results remain."
            }
            return
        }
        if (_chatRoom.value.conversationMode != ConversationMode.COMBINED) {
            val error = currentAssistantMessage.timeline.lastOrNull { it.runError != null }?.runError ?: previousRun?.terminalError
            dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.reviewRetryBlock(error)?.takeUnless { answeredDecision }?.let {
                _attachmentNotice.value = it
                return
            }
        }
        val galleryRetry = userMessage.timeline.any { it.galleryRequest } ||
            // Photos inside a written answer belong to an ordinary chat turn and retry with it.
            currentAssistantMessage.timeline.any { it.isPhotoReport() || it.profileFailure?.category?.startsWith("PHOTO_") == true }
        val singlePassAttempt = previousRun?.synthesisSnapshot?.let { raw ->
            dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.decode(raw)?.context?.requested?.singlePass
                ?: runCatching { LenientJson.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(raw).combined?.requested?.singlePass }.getOrNull()
        } == true
        val needsFreshCombinedTurn = previousRun?.status in setOf(AgentRunStatus.COMPLETED, AgentRunStatus.CANCELED, "CANCELLED") || currentAssistantMessage.timeline.any { it.combinedTurn?.deliveryStatus == "MERGE_UNAVAILABLE" }
        if (!galleryRetry && _chatRoom.value.conversationMode == ConversationMode.COMBINED && previousRun != null && !singlePassAttempt && needsFreshCombinedTurn && requestedRecovery != dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.RETRY_WRITING) {
            regenerateCombinedTurn(currentAssistantMessage, userMessage, previousRun)
            return
        }
        val writerUid = previousRun?.profileUid?.takeIf { previousRun.synthesisKey != null } ?: ownerProfileUid
        if (writerUid in _disabledPlatformUids.value) {
            _attachmentNotice.value = "Enable this task's original AI profile to resume. Its saved progress has been retained."
            return
        }
        val platform = _platformsInApp.value.firstOrNull { it.uid == writerUid && it.enabled } ?: run {
            _attachmentNotice.value = "The original AI profile is unavailable. Restore it in profile settings to resume this task."
            return
        }
        val restoreOriginalModel = interruptedResponse || answeredDecision || expectedResearch != null
        if (restoreOriginalModel && previousRun != null && platform.compatibleType.name != previousRun.providerSnapshot) {
            _attachmentNotice.value = "The original profile now uses a different provider. Restore the saved provider before resuming this task."
            return
        }
        val accepted = dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.decode(previousRun?.synthesisSnapshot)
        val platformWithChatModel = resolvePlatformModel(platform).let { current ->
            current.copy(
                model = accepted?.context?.requested?.requestedModels?.get(current.uid) ?: previousRun?.modelSnapshot?.takeIf { restoreOriginalModel } ?: current.model,
                temperature = if (accepted != null) accepted.context.requested.temperatureFor(current.uid, current.temperature) else current.temperature
            )
        }
        if (!galleryRetry && _chatRoom.value.conversationMode != ConversationMode.COMBINED && rejectUnavailableFreeProfile(platformWithChatModel)) return
        var reconciledAnswer: String? = null
        if (currentAssistantMessage.currentRunId?.startsWith(COMBINED_RUN_PREFIX) == true) {
            retryFrozenCombined(turnIndex, platformIndex, currentAssistantMessage, platformWithChatModel)
            return
        }
        val runId = UUID.randomUUID().toString()
        _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == ownerProfileUid) LoadingState.Loading else state } }

        viewModelScope.launch {
            agentRunCoordinator.withChatGate(userMessage.chatId) {
                if (agentRunCoordinator.reattachProviderWait(currentAssistantMessage)) {
                    _attachmentNotice.value = "Saved work is waiting for the provider or already resuming. Its existing continuation and completed tool results are retained."
                    _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == ownerProfileUid) LoadingState.Idle else state } }
                    return@withChatGate
                }
                val contextMessages = try {
                    acceptedHistory(userMessage.chatId, userMessage.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    _attachmentNotice.value = failure.message ?: "The saved turn could not be restored."
                    _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == ownerProfileUid) LoadingState.Idle else state } }
                    return@withChatGate
                }
                val acceptedIntelligence = try {
                    previousRun?.runId?.takeIf { accepted == null }?.let { chatRepository.acceptedIntelligenceSettings(it) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    _attachmentNotice.value = "The accepted intelligence settings could not be restored. The saved reply is kept; start a new turn to use the current settings."
                    _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == ownerProfileUid) LoadingState.Idle else state } }
                    return@withChatGate
                }
                if (galleryRetry && (acceptedIntelligence?.isPhotoTurn != true || expectedResearch != null)) {
                    _attachmentNotice.value = "The original photo search settings are unavailable. Choose Photos and review your public keywords before sending again."
                    _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == ownerProfileUid) LoadingState.Idle else state } }
                    return@withChatGate
                }
                if (accepted == null && recoveryKind.requiresModelRecheck) {
                    val attempt = previousRun?.runId
                    val checked = reasoningRecoveryRequest(turnIndex, platformIndex)
                    if (attempt == null ||
                        acceptedIntelligence == null ||
                        acceptedReasoningRecoverySettings[attempt] != acceptedIntelligence ||
                        checked == null ||
                        checked.profile != platformWithChatModel ||
                        checked.mode != acceptedIntelligence.reasoningModeFor(platform.uid) ||
                        !reasoningRecoveryGate.permits(attempt, checked)
                    ) {
                        _attachmentNotice.value = "The support check no longer matches this turn's accepted model and reasoning setting. Recheck the original configuration, or start a new turn to use changed settings."
                        _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == ownerProfileUid) LoadingState.Idle else state } }
                        return@withChatGate
                    }
                }
                val liveTools = _chatToolConfig.value
                val baseTools = (accepted?.tools?.copy(combined = accepted.context.forRole(dev.chungjungsoo.gptmobile.data.agent.CombinedRunRole.CONTRIBUTOR, platform.uid)) ?: acceptedIntelligence?.applyTo(liveTools, galleryRetry) ?: liveTools).let { tools ->
                    tools.copy(
                        voiceResponsePolicy = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePresentation.resolve(contextMessages.userMessages, tools.voiceResponsePolicy),
                        voicePortuguesePlayback = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePresentation.resolvePortuguesePlayback(contextMessages.userMessages, tools.voiceResponsePolicy, tools.voicePortuguesePlayback)
                    )
                }
                val retryTools = if (expectedResearch == null) {
                    baseTools
                } else {
                    withContext(Dispatchers.Default) {
                        expectedResearch.accepted.restoreDeliveryTools(baseTools, writerUid)
                    } ?: run {
                        _attachmentNotice.value = "The saved Research plan could not be restored. Check that Research is enabled or start a new plan. Saved evidence is retained."
                        _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == ownerProfileUid) LoadingState.Idle else state } }
                        return@withChatGate
                    }
                }
                val prior = dev.chungjungsoo.gptmobile.data.agent.resolveTaskRecovery(contextMessages.userMessages)
                val sourceMessageId = prior?.sourceMessageId ?: userMessage.id
                val recoveryAction = requestedRecovery ?: when {
                    prior?.primaryOnly == true -> dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.CONTINUE_PRIMARY_ONLY
                    interruptedResponse -> dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.CONTINUE_RUN
                    else -> dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.RETRY_FAILED_STAGE
                }
                val recovery = if (retryTools.galleryOnly || recordedFailure?.isUnsentSetup == true && accepted == null && requestedRecovery == null) {
                    null
                } else {
                    dev.chungjungsoo.gptmobile.data.agent.TaskResumeDescriptor(
                        "${userMessage.chatId}:$sourceMessageId",
                        sourceMessageId,
                        runId,
                        recoveryAction,
                        allowUndispatchedBudgetRetry = recoveryAction == dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.RETRY_FAILED_STAGE
                    )
                }
                combinedSynthesisAttempts.reset(userMessage.id)
                persistBeforeProvider(
                    persist = {
                        refreshGatewayWriteBlocker(userMessage.chatId)?.let { error(it) }
                        check(
                            !agentRunCoordinator.gatewayOwnsConversation(userMessage.chatId) &&
                                (previousRun == null || !agentRunCoordinator.gatewayOwnsRequest(previousRun.runId))
                        ) {
                            "Use Jobs to confirm the original gateway request, or send a follow-up in its saved conversation. Retry cannot replace that accepted command."
                        }
                        if (expectedResearch != null) {
                            val original = expectedResearch.accepted
                            val writer = settingRepository.fetchPlatformV2s().singleOrNull { it.uid == writerUid }
                            check(writer != null && writer.enabled && writer.compatibleType == platform.compatibleType) {
                                "Restore the original writer before retrying this report."
                            }
                            dev.chungjungsoo.gptmobile.data.model.researchReadinessReason(
                                requireNotNull(retryTools.research),
                                settingRepository.getFeatureSettings(),
                                writerUid,
                                !writer.disableAllTools && !writer.disableRemoteTools
                            )?.let { error(it) }
                            check(_chatToolConfig.value == liveTools) { "Chat settings changed. Retry writing from the saved report." }
                            val persistent = !_chatRoom.value.isTemporary
                            val previous = expectedResearch.attempt
                            val liveResponse = _groupedMessages.value.assistantMessages.getOrNull(turnIndex)?.getOrNull(platformIndex)
                            check(
                                original.chatId == _chatRoom.value.id &&
                                    original.originatingUserMessageId == userMessage.id &&
                                    recovery?.rootWorkId == original.rootWorkId &&
                                    previousRun != null &&
                                    liveResponse?.currentRunId == previousRun.runId &&
                                    liveResponse.id == currentAssistantMessage.id &&
                                    researchSessionStore?.execution(original.rootWorkId, persistent)?.attempt == previous
                            ) { "This research attempt changed. Reopen the latest attempt to retry writing." }
                            val resumed = researchSessionStore?.resumeExecution(
                                original.rootWorkId,
                                "research-write-retry:${previous.attemptId}",
                                persistent,
                                expectedAttempt = previous
                            )
                            check(resumed != null && resumed.attempt.generation == previous.generation + 1 && !resumed.attempt.state.terminal) {
                                "This research attempt could not resume. Your evidence is retained."
                            }
                        } else {
                            recovery?.let { saved ->
                                researchSessionStore?.execution(saved.rootWorkId, !_chatRoom.value.isTemporary)?.takeIf { it.accepted.targetSources > 0 && it.attempt.state.terminal }?.let {
                                    researchSessionStore.resumeExecution(saved.rootWorkId, "profile-retry:${it.attempt.attemptId}", !_chatRoom.value.isTemporary)
                                }
                            }
                        }
                        if (accepted?.context?.requested?.singlePass == true && previousRun != null) {
                            val durable = chatRepository.fetchMessageReferencesV2(userMessage.chatId)
                            require(durable.singleOrNull { it.id == currentAssistantMessage.id }?.currentRunId == previousRun.runId && durable.none { it.linkedMessageId == userMessage.id && it.isCombinedSynthesis() }) { "This contribution changed or the final answer already started. Use a new answer revision." }
                            reconciledAnswer = chatRepository.reconcileCombinedQueuedContributor(previousRun.runId)
                            require(chatRepository.reopenCombinedContributor(previousRun.runId)) { "This turn was cancelled or already combined. Start a new turn; saved replies are retained." }
                        }
                        chatRepository.persistAgentRetry(
                            PersistAgentRetryRequest(
                                userMessage = userMessage,
                                assistantMessage = currentAssistantMessage.copy(combinedSources = emptyList()),
                                recovery = recovery,
                                run = AgentRunDraft(
                                    runId = runId,
                                    profileUid = platformWithChatModel.uid,
                                    providerSnapshot = platformWithChatModel.compatibleType.name,
                                    modelSnapshot = platformWithChatModel.model,
                                    synthesisSnapshot = accepted?.copy(recoveredProviderAnswer = reconciledAnswer, sourceQueueRunId = if (reconciledAnswer != null) accepted.sourceQueueRunId ?: previousRun?.runId else null)?.encode(),
                                    acceptedIntelligenceSettings = dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceSettings.capture(retryTools),
                                    createdAt = currentTimeStamp
                                )
                            )
                        )
                    },
                    startProvider = { persisted ->
                        _agentRunsById.update { it + (persisted.run.runId to persisted.run) }
                        pendingCombinedRetries.remove("${userMessage.id}:$ownerProfileUid:${previousRun?.runId}")
                        _groupedMessages.update { groupedMessages ->
                            val index = groupedMessages.userMessages.indexOfFirst { it.id == userMessage.id }
                            val slot = groupedMessages.assistantMessages.getOrNull(index).orEmpty().indexOfFirst { it.id == currentAssistantMessage.id && it.platformType == ownerProfileUid }
                            if (slot < 0) groupedMessages else updateAssistantSlot(groupedMessages, index, slot) { persisted.assistantMessage }
                        }
                        agentRunCoordinator.start(
                            listOf(
                                AgentRunRequest(
                                    runId = runId,
                                    chatId = persisted.assistantMessage.chatId,
                                    assistantMessage = persisted.assistantMessage,
                                    platform = platformWithChatModel,
                                    userMessages = contextMessages.userMessages,
                                    // The history above predates persistAgentRetry. Recovery reads the
                                    // generation-bound descriptor from the new assistant timeline.
                                    assistantMessages = if (expectedResearch != null) {
                                        contextMessages.assistantMessages.map { row ->
                                            row.map { if (it.id == persisted.assistantMessage.id) persisted.assistantMessage else it }
                                        }
                                    } else {
                                        contextMessages.assistantMessages
                                    },
                                    chatToolConfig = retryTools,
                                    gatewayAdmissionAllowed = { !_chatToolConfig.value.allToolsDisabled }
                                )
                            )
                        )
                    },
                    onFailure = { error ->
                        pendingCombinedRetries.remove("${userMessage.id}:$ownerProfileUid:${previousRun?.runId}")
                        refreshCombinedFailures()
                        _attachmentNotice.value = error.message ?: "The retry could not be saved. The previous response is retained."
                        _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == ownerProfileUid) LoadingState.Idle else state } }
                    }
                )
            }
        }
    }

    /** Explicit regeneration accepts a new turn policy and all participants before any provider dispatch. */
    private fun regenerateCombinedTurn(owner: MessageV2, user: MessageV2, previousRun: AgentRun, revisionOf: dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerRevisionTarget? = null) {
        if (isGenerationBusy() || _combinedSettingsSaveState.value.isCommitting) {
            _attachmentNotice.value = "Wait for current work and settings changes to finish before regenerating."
            return
        }
        val parentRoot = dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.context(previousRun.synthesisSnapshot)?.rootBudgetId
        combinedSynthesisMessages += user.id
        pendingRunDispatches += 1
        viewModelScope.launch {
            try {
                val original = acceptedHistory(user.chatId, user.id)
                val captured = captureCombinedTools(user.content, original.userMessages.dropLast(1)).copy(
                    voiceResponsePolicy = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePresentation.resolve(original.userMessages),
                    voicePortuguesePlayback = dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePresentation.resolvePortuguesePlayback(original.userMessages)
                )
                val requested = checkNotNull(captured.combined) { "The conversation is no longer in Combined mode." }
                val profiles = requested.requested.participantUids.map { uid ->
                    val profile = requireNotNull(_platformsInApp.value.firstOrNull { it.uid == uid && it.enabled }) { "An accepted Combined profile is unavailable." }
                    resolvePlatformModel(profile).copy(model = requested.requested.requestedModels.getValue(uid), temperature = requested.requested.temperatureFor(uid, profile.temperature))
                }
                val context = original.copy(assistantMessages = original.assistantMessages.dropLast(1) + listOf(emptyList()))
                _loadingStates.value = enabledPlatformsInChat.map { if (it in requested.requested.participantUids) LoadingState.Loading else LoadingState.Idle }
                val planned = chatRepository.prepareCombinedTurn(requested, context.userMessages, context.assistantMessages, profiles, captured)
                val dispatchTools = captured.copy(combined = planned)
                val accepted = dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn(context = planned, tools = dispatchTools, parentRootBudgetId = parentRoot, revisionOf = revisionOf)
                val runs = profiles.map { profile ->
                    AgentRunDraft(UUID.randomUUID().toString(), profile.uid, profile.compatibleType.name, profile.model, currentTimeStamp, synthesisSnapshot = accepted.encode())
                }
                persistBeforeProvider(
                    persist = { chatRepository.regenerateCombinedTurn(user, owner, runs, accepted) },
                    startProvider = { persisted ->
                        _agentRunsById.update { it + persisted.runs.associateBy(AgentRun::runId) }
                        val refreshed = chatRepository.fetchMessageReferencesV2(user.chatId).filter { it.linkedMessageId == user.id && it.platformType != null }.associateBy { it.platformType }
                        _groupedMessages.update { grouped ->
                            val index = grouped.userMessages.indexOfFirst { it.id == user.id }
                            if (index < 0) {
                                grouped
                            } else {
                                grouped.copy(
                                    assistantMessages = grouped.assistantMessages.toMutableList().apply {
                                        this[index] = enabledPlatformsInChat.map { uid -> refreshed[uid] ?: MessageV2(chatId = user.chatId, linkedMessageId = user.id, platformType = uid, content = "") }
                                    }
                                )
                            }
                        }
                        combinedSynthesisAttempts.reset(user.id)
                        agentRunCoordinator.start(
                            profiles.mapIndexed { index, profile ->
                                AgentRunRequest(
                                    runId = persisted.runs[index].runId,
                                    chatId = user.chatId,
                                    assistantMessage = persisted.assistantMessages[index],
                                    platform = profile,
                                    userMessages = context.userMessages,
                                    assistantMessages = context.assistantMessages,
                                    chatToolConfig = dispatchTools.copy(combined = planned.forRole(dev.chungjungsoo.gptmobile.data.agent.CombinedRunRole.CONTRIBUTOR, profile.uid))
                                )
                            }
                        )
                    },
                    onFailure = { failure -> _attachmentNotice.value = failure.message ?: "Combined regeneration could not be saved. The previous revisions are retained." }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _attachmentNotice.value = failure.message ?: "Combined regeneration could not start. The previous revisions are retained."
            } finally {
                combinedSynthesisMessages -= user.id
                pendingRunDispatches -= 1
                syncLoadingStates(_agentRunsById.value)
            }
        }
    }

    private fun retryFrozenCombined(turnIndex: Int, platformIndex: Int, message: MessageV2, platform: PlatformV2) {
        _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == platform.uid) LoadingState.Loading else state } }
        viewModelScope.launch {
            try {
                val snapshot = requireNotNull(chatRepository.prepareCombinedRetry(requireNotNull(message.currentRunId), platform)) { "The original Combined input is unavailable; no replacement was sent." }
                val acceptedPlatform = platform.copy(
                    model = snapshot.model,
                    temperature = if (snapshot.version >= 5 && snapshot.combined != null) snapshot.temperature else platform.temperature,
                    systemPrompt = dev.chungjungsoo.gptmobile.data.agent.combinedWriterSystemPrompt(snapshot.systemPrompt, snapshot.deliveryProtocol, snapshot.userMessage.content, (snapshot.writerRequestPlan?.version ?: 1) >= 2 && snapshot.combined?.requested?.appendContinuations == true, snapshot.acceptedTools?.voiceResponsePolicy, snapshot.acceptedTools?.reviewedResearchPlan?.format),
                    disableAllTools = true,
                    disableLocalTools = true
                )
                val acceptedTools = (snapshot.acceptedTools ?: _chatToolConfig.value).copy(
                    allToolsDisabled = true,
                    delegation = dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings(enabled = false),
                    combined = snapshot.combined?.forRole(dev.chungjungsoo.gptmobile.data.agent.CombinedRunRole.SYNTHESIS, snapshot.profileUid)
                )
                val raw = snapshot.encode()
                val nextRunId = COMBINED_RUN_PREFIX + UUID.randomUUID().toString()
                persistBeforeProvider(
                    persist = {
                        chatRepository.persistAgentRetry(
                            PersistAgentRetryRequest(
                                userMessage = snapshot.userMessage,
                                assistantMessage = message.copy(combinedSources = snapshot.sources),
                                run = AgentRunDraft(
                                    runId = nextRunId,
                                    profileUid = snapshot.profileUid,
                                    providerSnapshot = platform.compatibleType.name,
                                    modelSnapshot = snapshot.model,
                                    synthesisKey = dev.chungjungsoo.gptmobile.data.research.researchHash(raw),
                                    synthesisSnapshot = raw,
                                    createdAt = currentTimeStamp
                                ),
                                resumeCombinedFrom = snapshot.resumeFromRunId,
                                replaceCombinedCorpus = snapshot.combined?.requested?.singlePass == true
                            )
                        )
                    },
                    startProvider = { persisted ->
                        _agentRunsById.update { it + (persisted.run.runId to persisted.run) }
                        _groupedMessages.update { current ->
                            updateAssistantSlot(current, turnIndex, platformIndex) { selected ->
                                if (selected.id == message.id && selected.platformType == message.platformType) persisted.assistantMessage else selected
                            }
                        }
                        agentRunCoordinator.start(
                            listOf(
                                AgentRunRequest(
                                    runId = persisted.run.runId,
                                    chatId = message.chatId,
                                    assistantMessage = persisted.assistantMessage,
                                    platform = acceptedPlatform,
                                    userMessages = snapshot.history + snapshot.userMessage,
                                    assistantMessages = snapshot.replies + listOf(emptyList()),
                                    chatToolConfig = acceptedTools,
                                    stage = snapshot.bindAcceptedStage()
                                )
                            )
                        )
                    },
                    onFailure = { error ->
                        _attachmentNotice.value = error.message ?: "Combined recovery could not be saved. The previous response is retained."
                        _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == platform.uid) LoadingState.Idle else state } }
                    }
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _loadingStates.update { states -> states.mapIndexed { index, state -> if (enabledPlatformsInChat.getOrNull(index) == platform.uid) LoadingState.Idle else state } }
                _attachmentNotice.update { failure.message ?: "Combined recovery could not validate its saved input." }
            }
        }
    }

    fun toggleMessageFavorite(chatId: Int, messageId: Int) {
        if (chatId <= 0 || messageId <= 0 || _chatRoom.value.id != chatId || _chatRoom.value.isTemporary) return
        viewModelScope.launch {
            transcriptEditMutex.withLock {
                val reply = _groupedMessages.value.assistantMessages.asSequence().flatten()
                    .firstOrNull { it.chatId == chatId && it.id == messageId && it.platformType != null } ?: return@withLock
                val favorite = !reply.isFavorite
                try {
                    chatRepository.setMessageFavorite(messageId, favorite)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    _attachmentNotice.value = "Favourites could not be updated. Please try again."
                    return@withLock
                }
                // Earlier turns can be loaded or a platform reordered during the write.
                _groupedMessages.update { it.withSavedFavorite(chatId, messageId, favorite) }
            }
        }
    }

    fun updateChatTitle(title: String) {
        // Should be only used for changing chat title after the chatroom is created.
        if (_chatRoom.value.id > 0) {
            _chatRoom.update { it.copy(title = title, isTitleCustomized = true) }
            viewModelScope.launch {
                chatRepository.updateChatTitle(_chatRoom.value, title, isCustomized = true)
            }
        }
    }

    fun updateChatPlatformIndex(assistantIndex: Int, platformIndex: Int) {
        // Change the message shown in the screen to another platform
        if (assistantIndex >= _indexStates.value.size || assistantIndex < 0) return
        if (platformIndex >= enabledPlatformsInChat.size || platformIndex < 0) return

        _indexStates.update { states -> states.mapIndexed { index, value -> if (index == assistantIndex) platformIndex else value } }
    }

    internal fun studioReferences(drafts: List<ChatAttachmentDraft>): List<String> = drafts.studioPhotoPaths(privatePhotoPaths)

    private fun localExtractionOnly(): Boolean {
        val room = _chatRoom.value
        return room.privacyModeLocked ||
            room.privacyModeEnabled ||
            (startupDestination && !_startupFirstTurnAccepted.value && _startupSelection.value.privacySelected)
    }

    private fun currentPhotoDestination(): ChatPhotoDestination {
        val room = _chatRoom.value
        val features = featureSettings.value
        val active = if (startupDestination && !_startupFirstTurnAccepted.value) {
            _startupSelection.value.profileUids.mapNotNull { id ->
                _platformsInApp.value.singleOrNull { it.uid == id && it.enabled }?.let { resolvePlatformModel(it) }
            }
        } else {
            configuredComposerProfiles()
        }
        val recipients = active.map { profile ->
            val route = when {
                room.conversationMode == ConversationMode.GATEWAY ||
                    room.id in features.gatewayExclusiveChats ||
                    profile.uid in features.localOnlyGatewayProfiles ||
                    dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.explicitlyExclusive(profile, features.gatewayExclusiveConnections) ->
                    PhotoIntelligence.Route.GATEWAY
                profile.compatibleType == ClientType.LITERT_LM -> PhotoIntelligence.Route.PHONE
                else -> PhotoIntelligence.Route.PROFILE
            }
            val vision = when (profile.compatibleType) {
                ClientType.LITERT_LM -> catalogEntries.value.firstOrNull { it.id == profile.model }?.capabilities?.vision
                ClientType.OPENROUTER ->
                    dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
                        .forRequest("OPENROUTER", profile.apiUrl, profile.model)?.takeIf { it.inputModalitiesKnown }?.imageInput
                else -> null
            }
            PhotoIntelligence.Recipient(profile.uid, profile.name, route, vision)
        }
        val privateDraft = _selectedAttachments.value.any { it.id in privatePhotoPaths }
        val plan = PhotoIntelligence.plan(recipients, localExtractionOnly() || privateDraft)
        return ChatPhotoDestination(
            plan.route?.title ?: "Photo options",
            plan.detail,
            plan.canSend,
            plan.count,
            active.map { it.uid to it.model },
            gateway = plan.route == PhotoIntelligence.Route.GATEWAY
        )
    }

    val photoDestination: StateFlow<ChatPhotoDestination> by lazy {
        val participants = combine(_platformsInApp, _activePlatformUids, _disabledPlatformUids, _chatPlatformModels, nextMessageProfileUid) { _, _, _, _, _ -> Unit }
        val mode = combine(_chatRoom, _startupSelection, _startupFirstTurnAccepted, _chatToolConfig, featureSettings) { _, _, _, _, _ -> Unit }
        combine(participants, mode, catalogEntries, _selectedAttachments) { _, _, _, _ -> currentPhotoDestination() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), currentPhotoDestination())
    }

    /** The placeholder exists before a slow picker can yield, so Send cannot race ahead of the copy. */
    fun importChatFile(uri: android.net.Uri) {
        if (leavingConversation) return
        val id = "import-" + java.util.UUID.randomUUID() + ".jpg"
        photoImportRequests[id] = uri
        if (localExtractionOnly()) privatePhotoPaths.add(id)
        _selectedAttachments.update { it + ChatAttachmentDraft(id, cleanupOnDiscard = false) }
        finishImport(id, uri)
    }

    private fun finishImport(id: String, uri: android.net.Uri) {
        val room = _chatRoom.value.id
        // A retry after leaving privacy mode cannot expand the original grant.
        val initialPrivacy = localExtractionOnly()
        if (initialPrivacy) privatePhotoPaths.add(id)
        val restricted = id in privatePhotoPaths
        viewModelScope.launch {
            var pending: String? = null
            try {
                val path = withContext(Dispatchers.IO) {
                    copyFileToAppDirectory(context, uri, restricted).also { pending = it }
                }
                if (leavingConversation || _selectedAttachments.value.none { it.id == id }) return@launch
                val changed = room > 0 && room != _chatRoom.value.id || initialPrivacy != localExtractionOnly()
                if (path == null || changed) {
                    _selectedAttachments.update { drafts ->
                        drafts.map {
                            if (it.id != id) {
                                it
                            } else {
                                it.copy(
                                    status = ChatAttachmentDraft.Status.Failed,
                                    errorMessage = if (changed) "Chat settings changed. Retry in this chat." else "Could not open this file. Retry or choose another file up to 50 MB."
                                )
                            }
                        }
                    }
                    return@launch
                }
                pending = null
                photoImportRequests.remove(id)
                if (restricted) {
                    privatePhotoPaths.add(path)
                    privatePhotoPaths.remove(id)
                }
                _selectedAttachments.update { drafts -> drafts.map { if (it.id == id) ChatAttachmentDraft(path) else it } }
                prepareSelectedPhoto(path)
            } finally {
                pending?.let { java.io.File(it).delete() }
            }
        }
    }

    private fun prepareSelectedPhoto(path: String) {
        preprocessDraftAttachment(
            currentAttachments = { _selectedAttachments.value },
            updateAttachments = { _selectedAttachments.value = it },
            filePath = path,
            onNotice = { _attachmentNotice.value = it }
        )
    }

    fun reuseChatPhoto(attachment: ChatAttachment) {
        if (leavingConversation || !attachment.isChatPhoto() || _selectedAttachments.value.any { it.id == attachment.localFilePath }) return
        if (localExtractionOnly()) privatePhotoPaths.add(attachment.localFilePath)
        val draft = ChatAttachmentDraft.fromAttachment(attachment.copy(providerRefs = emptyList()))
        _selectedAttachments.update { it + draft.copy(status = ChatAttachmentDraft.Status.Preparing) }
        viewModelScope.launch {
            val ready = try {
                withContext(Dispatchers.IO) {
                    val verified = FileUtils.resolveChatImage(context, requireNotNull(draft.attachment))
                    ChatAttachmentDraft.fromAttachment(verified)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                draft.copy(status = ChatAttachmentDraft.Status.Failed, errorMessage = "This photo is unavailable. Choose it again.")
            }
            _selectedAttachments.update { list -> list.map { if (it.id == draft.id) ready else it } }
        }
    }

    suspend fun analyzeChatPhoto(attachment: ChatAttachment, describe: Boolean): String {
        check(!leavingConversation && _selectedAttachments.value.any { it.attachment == attachment && it.status == ChatAttachmentDraft.Status.Ready })
        if (!describe) return dev.chungjungsoo.gptmobile.util.OnDevicePhotoText.read(context, attachment)
        val preferred = _platformsInApp.value.firstOrNull {
            it.uid in _activePlatformUids.value && it.compatibleType == ClientType.LITERT_LM
        }?.let { resolvePlatformModel(it).model }
        return chatRepository.describePhotoLocally(attachment, preferred) ?: throw ChatPhotoSetupRequired()
    }

    fun insertChatPhotoText(drafts: List<ChatAttachmentDraft>, text: String): Boolean {
        if (leavingConversation ||
            text.isBlank() ||
            drafts != _selectedAttachments.value ||
            drafts.none { it.attachment?.isChatPhoto() == true } ||
            drafts.any { it.status != ChatAttachmentDraft.Status.Ready } ||
            _sendPreparation.value.isNotEmpty() ||
            queueSubmissionPending
        ) {
            return false
        }
        val insertion = listOf(question.text.toString().trimEnd(), text.trim()).filter(String::isNotBlank).joinToString("\n\n")
        question.edit { replace(0, length, insertion) }
        savedStateHandle["photoTextOnly"] = true
        drafts.forEach { removeSelectedFile(it.sourceFilePath) }
        _attachmentNotice.value = "Text only. Review the draft before sending."
        return true
    }

    fun addSelectedFile(filePath: String) {
        // A scan or a reply-image import bypasses the platform photo picker.
        if (localExtractionOnly()) privatePhotoPaths.add(filePath)
        addDraftFile(
            currentAttachments = { _selectedAttachments.value },
            updateAttachments = { attachments -> _selectedAttachments.update { attachments } },
            filePath = filePath,
            onNotice = { notice -> _attachmentNotice.update { notice } }
        )
    }

    fun retrySelectedFile(filePath: String) {
        if (_selectedAttachments.value.none { it.sourceFilePath == filePath && it.status == ChatAttachmentDraft.Status.Failed }) return
        _selectedAttachments.update { list -> list.map { if (it.sourceFilePath == filePath) it.copy(status = ChatAttachmentDraft.Status.Preparing, errorMessage = null) else it } }
        val failedReuse = _selectedAttachments.value.firstOrNull { it.id == filePath && !it.cleanupOnDiscard }?.attachment
        if (failedReuse != null) {
            _selectedAttachments.update { drafts -> drafts.filterNot { it.id == filePath } }
            reuseChatPhoto(failedReuse)
            return
        }
        val uri = photoImportRequests[filePath]
        if (uri != null) {
            finishImport(filePath, uri)
        } else {
            prepareSelectedPhoto(filePath)
        }
    }

    fun removeSelectedFile(filePath: String) {
        photoImportRequests.remove(filePath)
        privatePhotoPaths.remove(filePath)
        removeDraftFile(
            currentAttachments = { _selectedAttachments.value },
            updateAttachments = { attachments -> _selectedAttachments.update { attachments } },
            filePath = filePath
        )
    }

    fun addMessageEditFile(filePath: String) {
        addDraftFile(
            currentAttachments = { _messageEditSession.value?.attachments.orEmpty() },
            updateAttachments = ::updateMessageEditAttachments,
            filePath = filePath,
            onNotice = { notice -> _attachmentNotice.update { notice } }
        )
    }

    fun removeMessageEditFile(filePath: String) {
        removeDraftFile(
            currentAttachments = { _messageEditSession.value?.attachments.orEmpty() },
            updateAttachments = ::updateMessageEditAttachments,
            filePath = filePath
        )
    }

    fun clearSelectedFiles() {
        _selectedAttachments.value.forEach { attachment ->
            attachment.preparedFilePath?.let { AttachmentPayloadCache.remove(it) }
            if (attachment.id in privatePhotoPaths) deleteDraftFiles(attachment)
        }
        photoImportRequests.clear()
        privatePhotoPaths.clear()
        _selectedAttachments.update { emptyList() }
    }

    fun consumeAttachmentNotice() {
        _attachmentNotice.update { null }
    }

    fun notifyAttachmentCopyFailed() {
        _attachmentNotice.update { "Failed to copy attachment." }
    }

    fun consumeBranchNavigation() {
        _branchNavigation.value = null
    }

    fun resumeBranchIfReady() {
        if (!modelsRestored || !regenerateBranch || branchResumed || _chatRoom.value.id <= 0 || _platformsInApp.value.isEmpty() || _groupedMessages.value.userMessages.isEmpty()) return
        val last = _groupedMessages.value.assistantMessages.lastOrNull() ?: return
        branchResumed = true
        if (last.any { it.currentRunId != null || it.content.isNotBlank() }) return
        enabledPlatformsInChat.forEachIndexed { index, uid -> if (uid in _activePlatformUids.value) retryChat(_groupedMessages.value.userMessages.lastIndex, index) }
    }

    fun saveUserMessageEdit(editedMessage: MessageV2, attachments: List<ChatAttachmentDraft>): Boolean {
        if (branching || attachments.any { it.status != ChatAttachmentDraft.Status.Ready }) return false
        if (isGenerationBusy()) {
            _attachmentNotice.value = "Stop the active response before branching."
            return false
        }
        branching = true
        viewModelScope.launch {
            try {
                val branch = chatRepository.branchChat(_chatRoom.value, editedMessage.copy(attachments = attachments.mapNotNull { it.attachment }))
                _branchNavigation.value = branch.id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _attachmentNotice.value = "The branch could not be saved. Your original conversation is unchanged."
            } finally {
                branching = false
            }
        }
        return true
    }

    private fun updateDiagnosticPrivacy(room: ChatRoomV2) {
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.setPrivateSession(diagnosticPrivacyOwner, room.diagnosticScope().restricted)
    }

    fun setTemporary(enabled: Boolean) {
        if (isGenerationBusy()) {
            _attachmentNotice.value = "Stop generation before changing Temporary Chat."
            return
        }
        val startupEdit = startupDestination && !_startupFirstTurnAccepted.value
        if (startupEdit && !startupCanEdit()) {
            _attachmentNotice.value = "Finish saving this chat selection before changing Temporary Chat."
            return
        }
        if (startupEdit) _startupSelection.update { it.copy(updating = true) }
        viewModelScope.launch {
            try {
                startupConfigurationMutex.withLock {
                    if (leavingConversation) return@withLock
                    draftMutex.withLock {
                        val updated = chatRepository.updateTemporary(_chatRoom.value, enabled)
                        updateDiagnosticPrivacy(updated)
                        _chatRoom.value = updated
                        if (enabled && updated.id > 0 && composerRestored) {
                            val encoded = encodeDraftAttachments(updated, _selectedAttachments.value.mapNotNull { it.attachment })
                            chatRepository.saveComposerDraft(updated.id, null, encoded, null)
                            _chatRoom.value = updated.copy(draftText = null, draftAttachments = encoded, draftUpdatedAt = null)
                        }
                    }
                }
            } finally {
                if (startupEdit) _startupSelection.update { it.copy(updating = false) }
            }
        }
    }

    fun forgetConversationMemories() {
        viewModelScope.launch {
            chatRepository.forgetChatMemories(_chatRoom.value.id)
            _attachmentNotice.value = "Memories learned from this conversation were removed."
        }
    }

    /** Refresh request context without destroying the controller that owns the unsaved composer. */
    suspend fun bindGitHubContext(context: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val roomId = _chatRoom.value.id
        if (roomId <= 0) return@withContext
        val features = settingRepository.getFeatureSettings()
        val saved = features.conversationGitHub[roomId] ?: return@withContext
        if (!saved.sameWorkspace(context) || _chatRoom.value.id != roomId) return@withContext
        _chatToolConfig.update {
            it.copy(github = saved.copy(commitSha = context.commitSha, prepareIndex = saved.connectionUid in features.githubPrepareIndex))
        }
    }

    internal fun gitHubWriteBlock(connectionUid: String) = GitHubCredentialScope.changes.map {
        withContext(Dispatchers.IO) {
            try {
                val connection = toolConnectionRepository.getConnection(connectionUid)
                if (connection?.type != ToolConnectionType.GITHUB) return@withContext null
                toolConnectionRepository.gitHubWriteBlock(connection)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // This is only a notice. Dispatch always performs its own authorization check.
                null
            }
        }
    }.distinctUntilChanged()

    /** Resolve the selected GitHub host's browser origin for repository links in GitHub chat. */
    suspend fun gitHubWebOrigin(connectionUid: String): String = withContext(Dispatchers.IO) {
        runSuspendCatching {
            toolConnectionRepository.getConnection(connectionUid)
                ?.takeIf { it.type == ToolConnectionType.GITHUB }
                ?.let { dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.fromEndpoint(it.endpointUrl).authorization }
        }.getOrNull() ?: dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.GITHUB_COM.authorization
    }

    /** Save before switching an embedded GitHub tab without marking this conversation as left. */
    fun checkpointComposer() {
        val room = _chatRoom.value
        if (!composerRestored || room.id <= 0 || room.isTemporary) return
        val text = question.text.toString()
        val attachments = _selectedAttachments.value.mapNotNull { it.attachment }
        conversationExitWork.enqueue(room.id) {
            draftMutex.withLock {
                if (_chatRoom.value.id != room.id || _chatRoom.value.isTemporary) return@withLock
                val encoded = kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ChatAttachment.serializer()), attachments)
                chatRepository.saveComposerDraft(room.id, text, encoded, System.currentTimeMillis() / 1000)
            }
        }
    }

    fun leaveConversation(done: () -> Unit) {
        if (leavingConversation) return
        leavingConversation = true
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.closeConversation(diagnosticPrivacyOwner)
        selectedGatewayModels.clear()
        memoryPreview?.clear()
        val room = _chatRoom.value
        val text = question.text.toString()
        val attachments = _selectedAttachments.value.mapNotNull { it.attachment }
        val saveDraft = composerRestored
        // Keep the recorder suppressed through background saving and cleanup, even after the ViewModel is cleared.
        exitOwnsDiagnosticPrivacy = true
        conversationExitWork.enqueue(room.id) {
            suspend fun finishExit(authoritativeRoom: ChatRoomV2) {
                if (authoritativeRoom.isTemporary) {
                    val drafts = _selectedAttachments.value + _messageEditSession.value?.attachments.orEmpty()
                    if (authoritativeRoom.id > 0) {
                        if (database != null && database.chatRoomDao().getChatRoom(authoritativeRoom.id)?.isTemporary != true) return
                        agentRunCoordinator.cancelChatAndJoin(authoritativeRoom.id, dev.chungjungsoo.gptmobile.data.delegation.CancellationOrigin.CHAT_DELETED)
                        draftMutex.withLock { chatRepository.deleteChatsV2(listOf(authoritativeRoom)) }
                    }
                    // The composer can close before its debounce expires, or while an attachment is preparing.
                    val unsaved = drafts.filter { it.cleanupOnDiscard }.flatMap { listOfNotNull(it.sourceFilePath, it.preparedFilePath) }.toSet()
                    if (unsaved.isNotEmpty() && database != null) {
                        val files = dev.chungjungsoo.gptmobile.data.privacy.conversationAttachmentFiles(context, database)
                        unsaved.forEach {
                            AttachmentPayloadCache.remove(it)
                            files.remove(it)
                        }
                    } else if (authoritativeRoom.id <= 0 && database == null) {
                        drafts.forEach(::deleteDraftFiles)
                    }
                } else if (authoritativeRoom.id > 0 && saveDraft) {
                    draftMutex.withLock {
                        val settledText = if (startupDestination) question.text.toString() else text
                        val settledAttachments = if (startupDestination) _selectedAttachments.value.mapNotNull { it.attachment } else attachments
                        val encoded = kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ChatAttachment.serializer()), settledAttachments)
                        chatRepository.saveComposerDraft(authoritativeRoom.id, settledText, encoded, System.currentTimeMillis() / 1000)
                    }
                }
                if (authoritativeRoom.isArchived && !authoritativeRoom.isTemporary) chatRepository.setChatArchived(authoritativeRoom.id, true)
            }
            try {
                if (startupDestination) {
                    // Startup sends allocate their draft under the same mutex. After navigation
                    // cancels generation, its finally blocks release any in-flight admission first.
                    sendPreparation.first { it.isEmpty() }
                    startupConfigurationMutex.withLock {
                        var authoritativeRoom = _chatRoom.value
                        val pendingText = question.text.toString()
                        val pendingAttachments = _selectedAttachments.value.mapNotNull { it.attachment }
                        if (authoritativeRoom.id == 0 && !authoritativeRoom.isTemporary && saveDraft && (pendingText.isNotEmpty() || pendingAttachments.isNotEmpty())) {
                            authoritativeRoom = ensureStartupDraft(pendingText, pendingAttachments)
                        }
                        finishExit(authoritativeRoom)
                    }
                } else {
                    // A retention toggle may have committed between the navigation event and the exit worker.
                    startupConfigurationMutex.withLock {
                        val latest = _chatRoom.value
                        if (latest.id == room.id) finishExit(latest)
                    }
                }
            } finally {
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.setPrivateSession(diagnosticPrivacyOwner, false)
            }
        }
        done()
    }

    fun saveAssistantMessageEdit(
        editedMessage: MessageV2,
        thoughts: String,
        attachments: List<ChatAttachmentDraft>
    ): Boolean {
        if (attachments.any { it.status != ChatAttachmentDraft.Status.Ready }) {
            _attachmentNotice.update { "Wait for attachments to finish processing before saving." }
            return false
        }

        val session = _messageEditSession.value ?: return false
        val turnIndex = session.turnIndex ?: return false
        val platformIndex = session.platformIndex ?: return false
        val currentMessage = _groupedMessages.value.assistantMessages
            .getOrNull(turnIndex)
            ?.getOrNull(platformIndex)
            ?: return false

        if (_groupedMessages.value.userMessages.getOrNull(turnIndex)?.id != session.userId ||
            currentMessage.id != session.message.id ||
            currentMessage.platformType != session.message.platformType ||
            currentMessage.currentRunId != session.message.currentRunId ||
            currentMessage.ownershipFence != session.message.ownershipFence
        ) {
            _attachmentNotice.value = "This reply changed. Open the reply again to edit it."
            return false
        }

        val updatedContent = editedMessage.content
        val updatedThoughts = thoughts
        val updatedAttachments = attachments.mapNotNull { it.attachment }

        val textChanged = session.message.content != updatedContent || session.message.thoughts != updatedThoughts
        val updatedTimeline = if (textChanged) {
            rebuildAssistantTimelineForEdit(
                currentTimeline = session.message.timeline,
                updatedContent = updatedContent,
                updatedThoughts = updatedThoughts,
                hasToolTrace = session.message.currentRunId
                    ?.let(_toolEventsByRun.value::get)
                    .orEmpty()
                    .isNotEmpty()
            )
        } else {
            session.message.timeline
        }
        val updatedRevisions = if (textChanged) {
            session.message.snapshotLatestAssistantRevision(currentTimeStamp)
                ?.let { listOf(it) + session.message.revisions }
                ?: session.message.revisions
        } else {
            session.message.revisions
        }

        val updated = session.message.copy(
            content = updatedContent,
            thoughts = updatedThoughts,
            timeline = updatedTimeline,
            attachments = updatedAttachments,
            revisions = updatedRevisions
        ).resetActiveRevision()
        applyTranscriptEdit(turnIndex, platformIndex, session.message, updated)
        return true
    }

    fun showPreviousAssistantRevision(turnIndex: Int, platformIndex: Int) {
        updateAssistantRevisionSelection(turnIndex, platformIndex) { message ->
            when {
                message.revisions.isEmpty() -> message.activeRevisionIndex
                message.activeRevisionIndex == ACTIVE_REVISION_LATEST -> 0
                message.activeRevisionIndex < message.revisions.lastIndex -> message.activeRevisionIndex + 1
                else -> message.activeRevisionIndex
            }
        }
    }

    fun showNextAssistantRevision(turnIndex: Int, platformIndex: Int) {
        updateAssistantRevisionSelection(turnIndex, platformIndex) { message ->
            when {
                message.activeRevisionIndex == ACTIVE_REVISION_LATEST -> ACTIVE_REVISION_LATEST
                message.activeRevisionIndex == 0 -> ACTIVE_REVISION_LATEST
                else -> message.activeRevisionIndex - 1
            }
        }
    }

    private val _diagnosticExportNotice = MutableStateFlow<String?>(null)
    val diagnosticExportNotice = _diagnosticExportNotice.asStateFlow()

    internal suspend fun resumableDiagnosticSession(owner: DiagnosticExportScope, contentMode: DiagnosticContentMode = DiagnosticContentMode.REDACTED): String? = withContext(Dispatchers.IO) {
        if (!debugMode.value || owner.chatId <= 0 || _chatRoom.value.diagnosticScope() != owner) return@withContext null
        val directory = dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureStorage.directory(context, owner.chatId)
        diagnosticResumeTarget(directory, owner, contentMode)?.first
    }

    private fun checkDiagnosticOwner(owner: DiagnosticExportScope) {
        check(debugMode.value && !leavingConversation && owner.chatId > 0 && _chatRoom.value.diagnosticScope() == owner) {
            "The selected conversation or its privacy policy changed. Review diagnostics again."
        }
    }

    internal suspend fun verifyDiagnosticOwner(owner: DiagnosticExportScope): ChatRoomV2 {
        checkDiagnosticOwner(owner)
        val saved = checkNotNull(chatRepository.fetchChatRoom(owner.chatId)) { "The conversation is no longer available." }
        check(saved.diagnosticScope().sameAuthority(owner)) { "Conversation privacy could not be verified." }
        checkDiagnosticOwner(owner)
        return saved
    }

    internal fun forensicDiagnosticPreview(owner: DiagnosticExportScope): String {
        if (!debugMode.value || _chatRoom.value.diagnosticScope() != owner) return "Review the current conversation again."
        val latest = _groupedMessages.value.userMessages.lastOrNull { it.chatId == owner.chatId }?.content.orEmpty()
        val preview = buildString {
            append("Conversation: ").append(_chatRoom.value.title.take(160))
            if (latest.isNotBlank()) append("\n\nVisible local message sample:\n").append(latest.take(320))
            append("\n\nThe full archive can include earlier original messages, restored answers, model thoughts, workspace content and local network configuration. This preview is a sample, not the complete archive.")
        }
        return (dev.chungjungsoo.gptmobile.data.diagnostics.redactChatDebugData(kotlinx.serialization.json.JsonPrimitive(preview), _platformsInApp.value.mapNotNull { it.token }) as kotlinx.serialization.json.JsonPrimitive).content
    }

    internal suspend fun exportDebugFile(
        directory: java.io.File,
        owner: DiagnosticExportScope,
        reducedMemory: Boolean = false,
        resume: Boolean = false,
        fullHistory: Boolean = false,
        contentMode: DiagnosticContentMode = DiagnosticContentMode.REDACTED,
        forensicConsent: ForensicExportConsent? = null
    ): java.io.File = withContext(Dispatchers.IO) {
        val room = verifyDiagnosticOwner(owner)
        val metadataOnly = owner.restricted && contentMode == DiagnosticContentMode.REDACTED
        val source = checkNotNull(diagnosticDatabase) { "Diagnostic database is unavailable." }
        val memory = dev.chungjungsoo.gptmobile.data.diagnostics.AndroidDiagnosticExportMemory.sample()
        val reduced = reducedMemory || memory.javaHeadroomBytes < maxOf(8L * 1024 * 1024, memory.javaMaxBytes / 16)
        val result = writeStagedChatDiagnostics(
            context = context,
            destinationDirectory = directory,
            room = room,
            profiles = if (metadataOnly) emptyList() else _platformsInApp.value.toList(),
            tools = _chatToolConfig.value,
            features = featureSettings.value,
            draft = if (metadataOnly) "" else question.text.toString(),
            liveMessages = if (metadataOnly) emptyList() else agentRunCoordinator.streamMessages.value.values.filter { it.chatId == room.id },
            database = source,
            research = researchSessionStore,
            workspace = diagnosticWorkspace,
            reducedMemory = reduced,
            resume = resume,
            fullHistory = fullHistory,
            contentMode = contentMode,
            forensicConsent = forensicConsent,
            stillAuthorized = { checkDiagnosticOwner(owner) }
        )
        try {
            verifyDiagnosticOwner(owner)
            _diagnosticExportNotice.value = diagnosticExportSummary(result.manifest)
            result.file
        } catch (failure: Throwable) {
            result.file.delete()
            throw failure
        }
    }

    suspend fun exportChat(format: ChatExportFormat = ChatExportFormat.MARKDOWN): Pair<String, String> {
        require(format != ChatExportFormat.DEBUG) { "Diagnostic exports use exportDebugFile so large histories stay off the heap." }
        // Capture the selected conversation/revision before leaving the UI caller.
        // Formatting, thinking extraction, grouping and redaction may scan the full
        // retained transcript and must not compete with Compose on the main thread.
        val room = _chatRoom.value
        val roomId = room.id
        val github = _chatToolConfig.value.github
        val runSnapshot = _agentRunsById.value
        val visibleSnapshot = _groupedMessages.value
        val liveSnapshot = agentRunCoordinator.streamMessages.value
        val profileSnapshot = _platformsInApp.value
        val selectedPlatforms = enabledPlatformsInChat.toList()
        val includeDebug = debugMode.value
        return withContext(Dispatchers.Default) {
            val runStates = runSnapshot.values.filter { it.chatId == roomId }.map { it.status }
            val visible = persistableMessages(visibleSnapshot).map { chatRepository.resolveCombinedMessage(it) }
            val live = liveSnapshot.values.filter { it.chatId == roomId }.toList()
            val snapshot = chatRepository.fetchMessagesV2(roomId).associateBy { it.id }.toMutableMap().apply {
                visible.filter { it.id > 0 && it.chatId == roomId }.forEach { put(it.id, it) }
                live.filter { it.id > 0 }.forEach { put(it.id, chatRepository.resolveCombinedMessage(it)) }
            }.values.toList().sortedWith(compareBy<MessageV2> { it.createdAt }.thenBy { it.id })
            val exported = groupPersistedMessages(snapshot, selectedPlatforms, roomId)
            val content = if (github != null) {
                val turns = exported.userMessages.mapIndexed { index, user ->
                    user.content to exported.assistantMessages.getOrNull(index).orEmpty().map { reply ->
                        val body = assistantExportDocument(reply, format)
                        val run = reply.currentRunId?.let(runSnapshot::get)
                        if (run == null ||
                            run.chatId != roomId ||
                            run.assistantMessageId != reply.id ||
                            run.userMessageId != user.id ||
                            reply.ownershipFence != run.ownershipFence
                        ) {
                            body
                        } else {
                            val summary = try {
                                val key = dev.chungjungsoo.gptmobile.data.github.GitHubRunAcceptance.key(run.runId, run.ownershipFence)
                                val receipt = diagnosticWorkspace?.protectedSynthesisCheckpoint(key)
                                githubExportVerification(
                                    receipt,
                                    run.runId,
                                    run.ownershipFence,
                                    roomId,
                                    reply.id,
                                    reply.content,
                                    run.status == dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.COMPLETED
                                )
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                "Verification unavailable for this reply."
                            }
                            "$body\n\n$summary"
                        }
                    }
                }
                val transcript = githubConversationExport(
                    room.title,
                    "${github.owner}/${github.repo}",
                    github.ref,
                    github.commitSha,
                    turns,
                    runStates,
                    java.time.Instant.now().toString(),
                    format
                )
                (
                    dev.chungjungsoo.gptmobile.data.diagnostics.redactChatDebugData(
                        kotlinx.serialization.json.JsonPrimitive(transcript),
                        profileSnapshot.mapNotNull { it.token }
                    ) as kotlinx.serialization.json.JsonPrimitive
                    ).content
            } else {
                exported.assistantMessages.flatten()
                    .map { assistantExportDocument(it, format, debugMode = includeDebug) }
                    .filter(String::isNotBlank)
                    .joinToString("\n\n")
            }
            val safeTitle = room.title.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").take(80)
            "export_${safeTitle}_${System.currentTimeMillis()}.${format.extension}" to content
        }
    }

    private fun completeChat(
        onSaved: () -> Unit,
        queued: QueuedPrompt?,
        githubModel: String?,
        oneMessageUid: String? = null,
        acceptedTools: ChatMcpToolConfig = _chatToolConfig.value,
        combinedPrior: GroupedMessages? = null,
        attempt: dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace = dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace()
    ) {
        // Room can emit an older window while admission suspends. The submitted turn owns this snapshot.
        val submittedHistory = _groupedMessages.value
        _loadingStates.update { List(enabledPlatformsInChat.size) { LoadingState.Loading } }
        val turnIndex = submittedHistory.assistantMessages.lastIndex

        pendingRunDispatches += 1
        val readinessLease = dev.chungjungsoo.gptmobile.data.readiness.ReadinessWorkloadSignals.enter()
        viewModelScope.launch {
            var acceptedRunIds = emptyList<String>()
            suspend fun failUndispatched(reason: String) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    acceptedRunIds.forEach { runId ->
                        if (!agentRunCoordinator.gatewayOwnsRequest(runId)) {
                            chatRepository.finishQueuedAgentRun(runId, AgentRunStatus.FAILED, currentTimeStamp, reason)
                        }
                    }
                }
            }
            try {
                refreshGatewayWriteBlocker(_chatRoom.value.id)?.let { error(it) }
                // The model dialog may have changed during either suspended write check.
                fun verifyGitHubModel() {
                    if (githubModelCurrent(acceptedTools, githubModel)) return
                    if (queued != null && !attempt.stopped) {
                        // Keep the original attachments, request ID and order without replacing a newer draft.
                        queuedPrompts.addFirst(queued)
                        _queuedPromptCount.value = queuedPrompts.size
                    }
                    error("The GitHub profile or model changed. Review the selection before sending again.")
                }
                verifyGitHubModel()
                val disabled = _disabledPlatformUids.value
                val activeUids = acceptedTools.combined?.requested?.participantUids?.toSet()
                    ?: _activePlatformUids.value.filterNot { it in disabled }.toSet()
                val selectedPlatforms = resolveSelectedPlatforms(enabledPlatformsInChat, _platformsInApp.value)
                    .filter { it.value.uid in activeUids && (oneMessageUid == null || it.value.uid == oneMessageUid) }
                    .map {
                        val resolved = resolvePlatformModel(it.value)
                        IndexedValue(
                            it.index,
                            resolved.copy(
                                model = acceptedTools.combined?.requested?.requestedModels?.get(resolved.uid) ?: resolved.model,
                                temperature = if (acceptedTools.combined == null) resolved.temperature else acceptedTools.combined.requested.temperatureFor(resolved.uid, resolved.temperature)
                            )
                        )
                    }
                val timestamp = currentTimeStamp
                val userMessage = submittedHistory.userMessages.getOrNull(turnIndex)
                if (userMessage == null) {
                    _loadingStates.update { List(enabledPlatformsInChat.size) { LoadingState.Idle } }
                    attempt.finish("SUBMITTED_TURN_UNAVAILABLE")
                    return@launch
                }
                val priorToCombined = acceptedTools.combined?.let {
                    combinedPrior ?: _chatRoom.value.id.takeIf { it > 0 }?.let { id -> acceptedHistory(id) } ?: GroupedMessages()
                }
                // A display-only command is a new local turn. Resolve it before accepting any
                // contributors. The repository rechecks the same snapshot under its privacy guard.
                val displayOwner = if (priorToCombined != null &&
                    acceptedTools.voiceResponsePolicy == null &&
                    !acceptedTools.photoTextOnly &&
                    dev.chungjungsoo.gptmobile.data.agent.ChartIntelligence.displayRequest(userMessage.content)
                ) {
                    withContext(Dispatchers.Default) {
                        dev.chungjungsoo.gptmobile.data.agent.ChartTurn.combinedDisplayOwner(
                            userMessage,
                            priorToCombined.userMessages,
                            priorToCombined.assistantMessages,
                            selectedPlatforms.mapTo(mutableSetOf()) { it.value.uid }
                        )
                    }
                } else {
                    null
                }
                val platforms = if (displayOwner == null) selectedPlatforms else selectedPlatforms.filter { it.value.uid == displayOwner }
                if (!acceptedTools.galleryOnly && acceptedTools.combined == null && platforms.any { rejectUnavailableFreeProfile(it.value) }) {
                    _loadingStates.update { List(enabledPlatformsInChat.size) { LoadingState.Idle } }
                    attempt.finish("FREE_PROFILE_UNAVAILABLE")
                    return@launch
                }
                val unavailableIndexes = enabledPlatformsInChat.indices - platforms.mapTo(mutableSetOf()) { it.index }
                _loadingStates.update { states ->
                    states.toMutableList().apply {
                        unavailableIndexes.filter { it in indices }.forEach { this[it] = LoadingState.Idle }
                    }
                }
                if (platforms.isEmpty()) {
                    _attachmentNotice.value = "Choose an available profile to send this draft."
                    _loadingStates.update { List(enabledPlatformsInChat.size) { LoadingState.Idle } }
                    attempt.finish("NO_AVAILABLE_PLATFORMS")
                    return@launch
                }
                var dispatchTools = if (displayOwner == null) acceptedTools else acceptedTools.copy(combined = null, research = null, allToolsDisabled = true)
                dispatchTools.combined?.let { accepted ->
                    val prior = checkNotNull(priorToCombined)
                    dispatchTools = acceptedTools.copy(
                        combined = chatRepository.prepareCombinedTurn(
                            accepted,
                            prior.userMessages + userMessage,
                            prior.assistantMessages + listOf(submittedHistory.assistantMessages[turnIndex]),
                            platforms.map { it.value },
                            acceptedTools
                        )
                    )
                }
                val acceptedRecord = dispatchTools.combined?.let {
                    dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn(context = it, tools = dispatchTools).encode()
                }
                val runs = platforms.map { (_, platform) ->
                    AgentRunDraft(
                        runId = UUID.randomUUID().toString(),
                        profileUid = platform.uid,
                        providerSnapshot = platform.compatibleType.name,
                        modelSnapshot = platform.model,
                        createdAt = timestamp,
                        synthesisSnapshot = acceptedRecord,
                        displayRole = if (dispatchTools.isPhotoTurn && _chatRoom.value.conversationMode == ConversationMode.COMBINED) dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole.DIRECT else null,
                        acceptedIntelligenceSettings = dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceSettings.capture(dispatchTools)
                    )
                }
                val chatRoom = _chatRoom.value.copy(
                    title = if (_chatRoom.value.id == 0) {
                        userMessage.content.replace('\n', ' ').take(50)
                    } else {
                        _chatRoom.value.title
                    },
                    updatedAt = timestamp
                )
                persistBeforeProvider(
                    persist = {
                        refreshGatewayWriteBlocker(chatRoom.id)?.let { error(it) }
                        verifyGitHubModel()
                        chatRepository.persistAgentTurn(
                            PersistAgentTurnRequest(
                                chatRoom = chatRoom,
                                userMessage = userMessage,
                                runs = runs,
                                chatPlatformModels = _chatPlatformModels.value.filterKeys { it in chatRoom.enabledPlatform }
                            )
                        )
                    },
                    startProvider = start@{ persisted ->
                        acceptedRunIds = persisted.runs.map { it.runId }
                        markStartupTurnAccepted(persisted.chatRoom.id)
                        if (attempt.stopped) {
                            if (startupDestination) _chatRoom.value = persisted.chatRoom
                            cancelVoiceRuns(acceptedRunIds.toSet())
                            return@start
                        }
                        onSaved()
                        if (transcriptWindow.value.end != null) returnToLatest()
                        attempt.accepted(acceptedRunIds, persisted.chatRoom.id, persisted.userMessage.id)
                        _agentRunsById.update { it + persisted.runs.associateBy(AgentRun::runId) }
                        val wasNewConversation = _chatRoom.value.id <= 0
                        _chatRoom.update { persisted.chatRoom }
                        if (wasNewConversation) {
                            _combinedConversationIdentity.value = settingRepository.ensureConversationIdentity(
                                persisted.chatRoom.id,
                                _combinedConversationIdentity.value
                            )
                        }
                        if (platforms.size == 1 && dispatchTools.combined == null && displayOwner == null) {
                            val usedProfile = platforms.single().value.uid
                            // This display preference can neither delay nor fail an accepted request.
                            viewModelScope.launch {
                                try {
                                    settingRepository.mutateFeatureSettings { latest -> latest.copy(lastChatProfileUids = listOf(usedProfile)) }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    // The next completed selection writes it again.
                                }
                            }
                        }
                        dispatchTools = dispatchTools.copy(combined = dispatchTools.combined?.copy(chatId = persisted.chatRoom.id))
                        val contextMessages = if (dispatchTools.voiceResponsePolicy?.translationOnly == true) {
                            GroupedMessages(listOf(persisted.userMessage), listOf(persisted.assistantMessages))
                        } else {
                            priorToCombined?.let { prior ->
                                GroupedMessages(
                                    prior.userMessages + persisted.userMessage,
                                    prior.assistantMessages + listOf(normalizeAssistantRow(persisted.assistantMessages, enabledPlatformsInChat, persisted.chatRoom.id))
                                )
                            } ?: acceptedHistoryWithPersistedTurn(persisted)
                        }
                        dispatchTools.combined?.let {
                            chatRepository.prepareCombinedTurn(
                                it,
                                contextMessages.userMessages,
                                contextMessages.assistantMessages,
                                platforms.map { entry -> entry.value },
                                dispatchTools
                            )
                        }
                        if (wasNewConversation) _chatToolConfig.value.research?.let(::setConversationResearch)
                        if (wasNewConversation) _chatToolConfig.value.reasoning?.let(::setConversationReasoning)
                        if (wasNewConversation) {
                            val selected = _chatToolConfig.value
                            setComposerSettings(selected.intelligenceEffort, selected.answerDetail)
                            savedStateHandle.remove<String>("draftIntelligenceEffort")
                            savedStateHandle.remove<String>("draftAnswerDetail")
                        }
                        if (wasNewConversation && _chatToolConfig.value.delegation != null) {
                            setConversationDelegation(_chatToolConfig.value.delegation)
                        }
                        _groupedMessages.update { groupedMessages ->
                            // Room can replace the optimistic row while persistence suspends.
                            val persistedIndex = persistedTurnIndex(groupedMessages.userMessages, userMessage, persisted.userMessage)
                                ?: return@update groupedMessages
                            if (persistedIndex !in groupedMessages.assistantMessages.indices) return@update groupedMessages
                            groupedMessages.copy(
                                userMessages = groupedMessages.userMessages.toMutableList().apply {
                                    this[persistedIndex] = persisted.userMessage
                                },
                                assistantMessages = groupedMessages.assistantMessages.toMutableList().apply {
                                    this[persistedIndex] = mergePersistedAssistantRow(
                                        currentRow = this[persistedIndex],
                                        selectedProfileUids = enabledPlatformsInChat,
                                        persistedMessages = persisted.assistantMessages,
                                        chatId = persisted.chatRoom.id
                                    )
                                }
                            )
                        }
                        if (!dispatchTools.isPhotoTurn && displayOwner == null && dispatchTools.voiceResponsePolicy?.translationOnly != true && persisted.userMessage.content.isNotBlank()) {
                            val recoveryTask = dev.chungjungsoo.gptmobile.data.agent.resolveTaskRecovery(contextMessages.userMessages)
                            val originalMessageId = recoveryTask?.sourceMessageId ?: persisted.userMessage.id
                            val taskText = recoveryTask?.originalRequest ?: persisted.userMessage.content
                            val acceptedResearch = dispatchTools.combined?.requested?.acceptedResearch
                            val selectedResearch = dispatchTools.research?.takeIf { it.researchToggle && it.effortPreset != null }?.copy(continuation = null)
                            val acceptedFeatures = if (selectedResearch != null && !persisted.chatRoom.isTemporary) {
                                // The live paper permission check reads persisted preferences. Wait for the
                                // editor write and never roll back newer settings for a queued request.
                                conversationDelegationMutex.withLock {
                                    val roomId = persisted.chatRoom.id
                                    val latest = settingRepository.getFeatureSettings()
                                    val saved = latest.conversationResearch[roomId]
                                    val editor = _chatToolConfig.value.research
                                    if (editor != null && editor.matchesResearchTurn(selectedResearch, latest.researchFeature.intelligence) && (saved == null || saved.effortPreset == null && saved.researchToggle && saved.depth > 0)) {
                                        settingRepository.mutateFeatureSettings { live ->
                                            if (live.conversationResearch[roomId] == saved) live.copy(conversationResearch = live.conversationResearch + (roomId to editor.copy(continuation = null))) else live
                                        }
                                    } else {
                                        latest
                                    }
                                }
                            } else {
                                featureSettings.value
                            }
                            val researchSettings = (dispatchTools.research ?: acceptedFeatures.conversationResearch[persisted.chatRoom.id])?.normalized()
                            val rootWorkId = "${persisted.chatRoom.id}:$originalMessageId"
                            val persistentResearch = !persisted.chatRoom.isTemporary
                            val sourceGoal = acceptedResearch?.sourceGoal?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: if (researchSettings?.researchToggle == true && researchSettings.depth > 0) platforms.maxOfOrNull { dev.chungjungsoo.gptmobile.data.model.effectiveResearchPlan(acceptedFeatures, it.value.uid, researchSettings).sourceGoal } ?: 0 else 0
                            val registeredProfiles = settingRepository.fetchPlatformV2s()
                            val sourceAuthority = dev.chungjungsoo.gptmobile.data.research.researchHash(registeredProfiles.joinToString { "${it.uid}:${it.compatibleType}:${it.apiUrl}:${it.model}:${it.secretRef}:${it.disableAllTools}:${it.disableRemoteTools}" })
                            val ownerUid = dispatchTools.combined?.requested?.preferredOwnerUid ?: persisted.chatRoom.activePlatform.firstOrNull { uid -> platforms.any { it.value.uid == uid } }
                            val policyOwner = platforms.singleOrNull { it.value.uid == ownerUid }?.value ?: platforms.first().value
                            val previousResearch = researchSessionStore?.acceptedTask(rootWorkId, persistentResearch)
                            val intelligencePolicy = previousResearch?.researchIntelligencePolicyJson ?: if (previousResearch == null && researchSessionStore != null) {
                                researchRuntimeFactory?.freeze(policyOwner, acceptedFeatures, registeredProfiles, persisted.chatRoom.id, dispatchTools, sourceGoal, sourceAuthority)?.serializedJson()
                            } else {
                                null
                            }
                            researchSessionStore?.acceptTask(
                                persisted.chatRoom.id, rootWorkId, originalMessageId, taskText,
                                platforms.map { it.value.uid }, policyOwner.uid,
                                dev.chungjungsoo.gptmobile.data.research.researchHash(kotlinx.serialization.json.Json.encodeToString(acceptedFeatures) + kotlinx.serialization.json.Json.encodeToString(dispatchTools)),
                                sourceAuthority,
                                persistentResearch,
                                acceptedPolicyJson = kotlinx.serialization.json.buildJsonObject {
                                    put("features", kotlinx.serialization.json.Json.encodeToJsonElement(dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings.serializer(), acceptedFeatures))
                                    put("chat", kotlinx.serialization.json.Json.encodeToJsonElement(dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig.serializer(), dispatchTools))
                                }.toString(),
                                sourceScope = acceptedResearch?.contentScope ?: researchSettings?.scope?.name.orEmpty(),
                                targetSources = sourceGoal,
                                requestedModels = platforms.associate { it.value.uid to it.value.model },
                                researchIntelligencePolicyJson = intelligencePolicy,
                                acceptedTools = dispatchTools
                            )
                        }
                        if (attempt.stopped) {
                            cancelVoiceRuns(acceptedRunIds.toSet())
                            return@start
                        }
                        agentRunCoordinator.start(
                            platforms.mapIndexed { runIndex, (_, platform) ->
                                AgentRunRequest(
                                    runId = runs[runIndex].runId,
                                    chatId = persisted.chatRoom.id,
                                    assistantMessage = persisted.assistantMessages[runIndex],
                                    platform = platform,
                                    userMessages = contextMessages.userMessages,
                                    assistantMessages = contextMessages.assistantMessages,
                                    chatToolConfig = dispatchTools.copy(
                                        combined = dispatchTools.combined?.forRole(
                                            dev.chungjungsoo.gptmobile.data.agent.CombinedRunRole.CONTRIBUTOR,
                                            platform.uid
                                        )
                                    ),
                                    gatewayAdmissionAllowed = { dispatchTools.voiceResponsePolicy?.translationOnly != true && !_chatToolConfig.value.allToolsDisabled }
                                )
                            }
                        )
                    },
                    onFailure = { error ->
                        attempt.finish("PERSISTENCE_FAILED")
                        failUndispatched(dev.chungjungsoo.gptmobile.data.agent.QueuedRunFailure.retained(error))
                        _gatewayWriteBlocker.value?.let { reason ->
                            if (question.text.isEmpty()) question.edit { append(userMessage.content) }
                            _attachmentNotice.value = reason
                        }
                        showPersistenceFailure(turnIndex, platforms.map { it.index }, error)
                    }
                )
            } catch (cancelled: CancellationException) {
                attempt.finish("PREPARATION_CANCELLED")
                failUndispatched("PREPARATION_CANCELLED_BEFORE_HANDOFF")
                throw cancelled
            } catch (error: Exception) {
                attempt.finish("PREPARATION_FAILED")
                failUndispatched(dev.chungjungsoo.gptmobile.data.agent.QueuedRunFailure.retained(error))
                val user = _groupedMessages.value.userMessages.getOrNull(turnIndex)
                val retainedInQueue = queued != null && queuedPrompts.firstOrNull() === queued
                if (!retainedInQueue && user != null && user.id <= 0 && question.text.isEmpty()) question.edit { append(user.content) }
                _attachmentNotice.value = error.message ?: "The accepted request could not start. Your question is kept."
                showPersistenceFailure(turnIndex, enabledPlatformsInChat.indices.toList(), error)
            } finally {
                updateSendPreparation(SendPreparation.TURN_SAVE, false)
                pendingRunDispatches -= 1
                syncLoadingStates(_agentRunsById.value)
                drainPromptQueueIfIdle()
            }
        }.invokeOnCompletion { readinessLease.close() }
    }

    private fun showPersistenceFailure(turnIndex: Int, platformIndexes: List<Int>, error: Throwable) {
        val message = error.message ?: "Failed to save this turn."
        _groupedMessages.update { groupedMessages ->
            platformIndexes.fold(groupedMessages) { current, platformIndex ->
                updateAssistantSlot(current, turnIndex, platformIndex) { assistantMessage ->
                    assistantMessage.copy(
                        content = buildAssistantErrorContent(assistantMessage.content, message),
                        createdAt = currentTimeStamp
                    )
                }
            }
        }
        _loadingStates.update { states ->
            states.toMutableList().apply {
                platformIndexes.forEach { index ->
                    if (index in indices) this[index] = LoadingState.Idle
                }
            }
        }
    }

    private fun updateMessageEditAttachments(attachments: List<ChatAttachmentDraft>) {
        _messageEditSession.update { session ->
            session?.copy(attachments = attachments)
        }
    }

    private fun addDraftFile(
        currentAttachments: () -> List<ChatAttachmentDraft>,
        updateAttachments: (List<ChatAttachmentDraft>) -> Unit,
        filePath: String,
        onNotice: (String?) -> Unit = {}
    ) {
        if (currentAttachments().any { it.sourceFilePath == filePath }) return

        updateAttachments(currentAttachments() + ChatAttachmentDraft(sourceFilePath = filePath))
        preprocessDraftAttachment(
            currentAttachments = currentAttachments,
            updateAttachments = updateAttachments,
            filePath = filePath,
            onNotice = onNotice
        )
    }

    private fun removeDraftFile(
        currentAttachments: () -> List<ChatAttachmentDraft>,
        updateAttachments: (List<ChatAttachmentDraft>) -> Unit,
        filePath: String
    ) {
        val removedAttachment = currentAttachments().firstOrNull { it.sourceFilePath == filePath }
        removedAttachment?.preparedFilePath?.let { AttachmentPayloadCache.remove(it) }
        if (removedAttachment?.cleanupOnDiscard == true) {
            removedAttachment.let(::deleteDraftFiles)
        }
        updateAttachments(currentAttachments().filter { it.sourceFilePath != filePath })
    }

    private fun preprocessDraftAttachment(
        currentAttachments: () -> List<ChatAttachmentDraft>,
        updateAttachments: (List<ChatAttachmentDraft>) -> Unit,
        filePath: String,
        onNotice: (String?) -> Unit = {}
    ) {
        viewModelScope.launch {
            val mimeType = withContext(Dispatchers.IO) {
                FileUtils.getMimeType(context, filePath)
            }

            if (!FileUtils.isSupportedUploadMimeType(mimeType)) {
                rejectDraftAttachment(
                    currentAttachments = currentAttachments,
                    updateAttachments = updateAttachments,
                    filePath = filePath,
                    notice = "Unsupported attachment type. Use images, documents or MP3, WAV, FLAC, OGG and AAC audio."
                )
                return@launch
            }

            val fileSize = withContext(Dispatchers.IO) {
                FileUtils.getFileSize(context, filePath)
            }

            if (fileSize > FileUtils.MAX_UPLOAD_SIZE_BYTES) {
                rejectDraftAttachment(
                    currentAttachments = currentAttachments,
                    updateAttachments = updateAttachments,
                    filePath = filePath,
                    notice = "Files larger than 50 MB cannot be attached."
                )
                return@launch
            }

            val currentDraftBytes = withContext(Dispatchers.IO) {
                currentAttachments()
                    .filter { it.sourceFilePath != filePath }
                    .sumOf { FileUtils.getFileSize(context, it.sourceFilePath).coerceAtLeast(0L) }
            }

            if (FileUtils.wouldExceedTotalUploadLimit(currentDraftBytes, fileSize)) {
                rejectDraftAttachment(
                    currentAttachments = currentAttachments,
                    updateAttachments = updateAttachments,
                    filePath = filePath,
                    notice = "Total attachments cannot exceed 50 MB."
                )
                return@launch
            }

            var staged: String? = null
            val preparationResult = try {
                withContext(Dispatchers.IO) {
                    attachmentUploadCoordinator.prepareLocalAttachment(context, filePath).also {
                        staged = it?.preparedFilePath?.takeIf { path -> path != filePath }
                    }
                }
            } catch (cancel: CancellationException) {
                // Cancellation may win just after IO produced the unique resized file.
                staged?.let { java.io.File(it).delete() }
                throw cancel
            } catch (error: Exception) {
                rejectDraftAttachment(currentAttachments, updateAttachments, filePath, error.message ?: "Could not read this document.")
                return@launch
            }

            if ((leavingConversation && _chatRoom.value.isTemporary) || currentAttachments().none { it.sourceFilePath == filePath }) {
                if (preparationResult != null && preparationResult.preparedFilePath != filePath) {
                    java.io.File(preparationResult.preparedFilePath).delete()
                }
                return@launch
            }

            updateAttachments(
                currentAttachments().map { attachment ->
                    if (attachment.sourceFilePath != filePath) {
                        attachment
                    } else if (preparationResult == null) {
                        attachment.copy(
                            status = ChatAttachmentDraft.Status.Failed,
                            errorMessage = "Failed to prepare attachment."
                        )
                    } else {
                        attachment.copy(
                            attachment = preparationResult,
                            preparedFilePath = preparationResult.preparedFilePath,
                            mimeType = preparationResult.mimeType,
                            status = ChatAttachmentDraft.Status.Ready,
                            cleanupOnDiscard = attachment.cleanupOnDiscard,
                            notice = if (preparationResult.wasResized) {
                                "Large images are resized before upload."
                            } else {
                                null
                            },
                            errorMessage = null
                        )
                    }
                }
            )

            if (preparationResult?.wasResized == true) {
                onNotice("Large images are resized before upload.")
            } else if (preparationResult == null) {
                onNotice("Failed to prepare attachment.")
            }
        }
    }

    private fun sendQuestion(
        questionText: String,
        attachments: List<ChatAttachmentDraft>,
        queued: QueuedPrompt? = null,
        profileUid: String? = null,
        acceptedTools: ChatMcpToolConfig,
        githubModel: String?,
        combinedPrior: GroupedMessages? = null,
        webSelection: ComposerWebSelection? = null,
        attempt: dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace = dev.chungjungsoo.gptmobile.data.diagnostics.SendAttemptTrace()
    ) {
        val prompt = MessageV2(
            chatId = _chatRoom.value.id,
            content = questionText,
            attachments = attachments.mapNotNull { it.attachment },
            platformType = null,
            createdAt = currentTimeStamp
        )
        addMessage(prompt.withPromptPresentation(acceptedTools, featureSettings.value.ultraIntelligenceEnabled))
        profileUid?.let { uid ->
            val index = enabledPlatformsInChat.indexOf(uid)
            if (index >= 0) _indexStates.update { states -> states.dropLast(1) + index }
        }
        updateSendPreparation(SendPreparation.TURN_SAVE, true)
        completeChat(
            queued = queued,
            onSaved = {
                if (queued == null) {
                    webSelection?.accepted()
                    pendingResearchContinuation = null
                    approvedResearchPlan = null
                }
                if (queued == null && _voiceAdmission.value?.requestId != attempt.requestId) {
                    if (question.text.toString() == questionText) {
                        savedStateHandle["photoTextOnly"] = false
                        question.clearText()
                    }
                    attachments.forEach { it.preparedFilePath?.let(AttachmentPayloadCache::remove) }
                    _selectedAttachments.update { current -> current.filterNot { it in attachments } }
                }
            },
            oneMessageUid = profileUid,
            githubModel = githubModel,
            combinedPrior = combinedPrior,
            acceptedTools = acceptedTools,
            attempt = attempt
        )
    }

    private fun rejectDraftAttachment(
        currentAttachments: () -> List<ChatAttachmentDraft>,
        updateAttachments: (List<ChatAttachmentDraft>) -> Unit,
        filePath: String,
        notice: String
    ) {
        val rejectedAttachment = currentAttachments().firstOrNull { it.sourceFilePath == filePath }
        if (rejectedAttachment?.isChatPhoto() == true) {
            updateAttachments(
                currentAttachments().map {
                    if (it.sourceFilePath == filePath) it.copy(status = ChatAttachmentDraft.Status.Failed, errorMessage = notice) else it
                }
            )
            _attachmentNotice.value = notice
            return
        }
        rejectedAttachment?.preparedFilePath?.let { AttachmentPayloadCache.remove(it) }
        if (rejectedAttachment?.cleanupOnDiscard == true) {
            rejectedAttachment.let(::deleteDraftFiles)
        }
        updateAttachments(currentAttachments().filter { it.sourceFilePath != filePath })
        _attachmentNotice.update { notice }
    }

    private fun deleteDraftFiles(attachment: ChatAttachmentDraft) {
        if (!attachment.cleanupOnDiscard) return
        java.io.File(attachment.sourceFilePath).delete()
        attachment.preparedFilePath
            ?.takeIf { it != attachment.sourceFilePath }
            ?.let { java.io.File(it).delete() }
    }

    /**
     * Assistant revisions are stored newest-first: revisions[0] is the newest
     * saved answer, and ACTIVE_REVISION_LATEST points at the live content.
     */
    private fun updateAssistantRevisionSelection(
        turnIndex: Int,
        platformIndex: Int,
        nextIndex: (MessageV2) -> Int
    ) {
        val previous = _groupedMessages.value.assistantMessages.getOrNull(turnIndex)?.getOrNull(platformIndex) ?: return
        val updated = previous.selectRevision(nextIndex(previous))
        if (updated != previous) applyTranscriptEdit(turnIndex, platformIndex, previous, updated)
    }

    private fun applyTranscriptEdit(turnIndex: Int, platformIndex: Int, before: MessageV2, after: MessageV2) {
        val userId = _groupedMessages.value.userMessages.getOrNull(turnIndex)?.id ?: return
        _groupedMessages.update { updateAssistantSlot(it, turnIndex, platformIndex) { after } }
        if (userId <= 0 || before.chatId <= 0) return
        viewModelScope.launch {
            transcriptEditMutex.withLock {
                try {
                    if (chatRepository.saveTranscriptReply(userId, before, after)) return@withLock
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Restore this optimistic edit only if it is still displayed.
                }
                _attachmentNotice.value = "The reply could not be saved. Reopen the reply to review the latest version."
                _groupedMessages.update { current ->
                    val index = current.userMessages.indexOfFirst { it.id == userId }
                    val slot = current.assistantMessages.getOrNull(index).orEmpty().indexOfFirst { it == after }
                    updateAssistantSlot(current, index, slot) { before }
                }
            }
        }
    }

    private fun formatCurrentDateTime(): String {
        val currentDate = java.util.Date()
        val format = java.text.SimpleDateFormat("yyyy-MM-dd hh:mm a", java.util.Locale.getDefault())
        return format.format(currentDate)
    }

    /** Provider and recovery input is scoped to a durable conversation and user turn, independent of UI pagination. */
    private suspend fun acceptedHistory(chatId: Int, throughUserId: Int? = null): GroupedMessages {
        val slots = enabledPlatformsInChat.toList()
        return withContext(messageGroupingDispatcher) {
            val rows = chatRepository.fetchMessageReferencesV2(chatId)
                .filter { it.chatId == chatId }
                .sortedWith(compareBy(MessageV2::createdAt, MessageV2::id))
            val grouped = groupPersistedMessages(rows, slots, chatId)
            if (throughUserId == null) grouped else historyThroughUser(grouped, throughUserId)
        }
    }

    /**
     * A committed turn can be returned before an eventually updated history source exposes it.
     * Preserve the complete durable history, but bind dispatch to the exact persisted receipt
     * instead of failing or accidentally including a later turn.
     */
    private suspend fun acceptedHistoryWithPersistedTurn(persisted: dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnResult): GroupedMessages {
        val history = acceptedHistory(persisted.chatRoom.id)
        val persistedIndex = history.userMessages.indexOfFirst { it.id == persisted.userMessage.id && it.platformType == null }
        if (persistedIndex >= 0) return groupedMessagesThroughTurn(history, persistedIndex)

        val priorCount = history.userMessages.indexOfFirst { user ->
            compareValuesBy(
                user,
                persisted.userMessage,
                MessageV2::createdAt,
                MessageV2::id
            ) > 0
        }.let { if (it < 0) history.userMessages.size else it }
        val prior = history.copy(
            userMessages = history.userMessages.take(priorCount),
            assistantMessages = history.assistantMessages.take(priorCount)
        )
        return prior.copy(
            userMessages = prior.userMessages + persisted.userMessage,
            assistantMessages = prior.assistantMessages + listOf(
                normalizeAssistantRow(persisted.assistantMessages, enabledPlatformsInChat, persisted.chatRoom.id)
            )
        )
    }

    private data class ReadinessDraftInput(
        val text: String,
        val composing: Boolean,
        val hasAttachments: Boolean,
        val room: ChatRoomV2,
        val profiles: List<PlatformV2>,
        val features: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
    )

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun observeComposerDraft() {
        viewModelScope.launch {
            combine(
                androidx.compose.runtime.snapshotFlow { question.text.toString() to (question.composition != null) },
                _selectedAttachments,
                _chatRoom.distinctUntilChangedBy { listOf(it.id, it.isTemporary, it.privacyModeLocked, it.privacyModeEnabled, it.parentChatId, it.branchMessageId, it.activePlatform) },
                _enabledPlatformsInApp,
                settingRepository.observeFeatureSettings()
            ) { draft, attachments, room, profiles, features ->
                ReadinessDraftInput(draft.first, draft.second, attachments.isNotEmpty(), room, profiles, features)
            }.combine(_chatToolConfig.map { it.intelligenceEffort }.distinctUntilChanged()) { input, effort ->
                input to effort
            }.collectLatest { (input, effort) ->
                memoryPreview?.clear()
                val room = input.room
                val features = input.features
                if (leavingConversation || !composerRestored || room.id <= 0 || room.isTemporary || room.privacyModeLocked || room.privacyModeEnabled || input.composing || input.hasAttachments || !dev.chungjungsoo.gptmobile.presentation.AppForegroundTracker.visibility.value || !features.readiness.enabled || !features.readiness.predictMemory) return@collectLatest
                val profile = input.profiles.firstOrNull { it.uid in room.activePlatform && it.enabled } ?: return@collectLatest
                if (profile.excludesMemory() || !features.isToolPluginEnabledForProfile(profile.uid, dev.chungjungsoo.gptmobile.data.model.ToolPluginId.LOCAL_MEMORY)) return@collectLatest
                memoryPreview?.draft(room.id, profile.uid, input.text, profile.isPrivateDestination(), profile.compatibleType == ClientType.LITERT_LM, _groupedMessages.value.userMessages.takeLast(2).joinToString("\n") { it.content.takeLast(1000) }) {
                    chatRepository.memoryPreviewEffort(room.id, profile, effort)
                }
            }
        }
        viewModelScope.launch {
            combine(
                androidx.compose.runtime.snapshotFlow { question.text.toString() },
                _selectedAttachments,
                _startupSelection.map { it.ready to it.updating }.distinctUntilChanged()
            ) { text, attachments, _ -> text to attachments }
                .debounce(250)
                .collect { (text, attachments) ->
                    if (startupDestination &&
                        _chatRoom.value.id == 0 &&
                        (text.isNotEmpty() || attachments.isNotEmpty()) &&
                        attachments.none { it.status == ChatAttachmentDraft.Status.Preparing } &&
                        startupDraftSaveFailure != (text to attachments) &&
                        !leavingConversation &&
                        startupCanEdit()
                    ) {
                        _startupSelection.update { it.copy(updating = true) }
                        try {
                            startupConfigurationMutex.withLock { if (!leavingConversation) draftMutex.withLock { ensureStartupDraft() } }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            startupDraftSaveFailure = text to attachments
                            _startupSelection.update { it.copy(notice = "Could not save this draft. Keep this screen open and try editing again.") }
                        } finally {
                            _startupSelection.update { it.copy(updating = false) }
                        }
                    }
                    val id = _chatRoom.value.id
                    if (!leavingConversation && composerRestored && id > 0 && attachments.none { it.status == ChatAttachmentDraft.Status.Preparing }) {
                        draftMutex.withLock {
                            val owner = _chatRoom.value
                            if (leavingConversation || owner.id != id) return@withLock
                            // Keep enough metadata to clean up files after a crash without saving unsent private text.
                            val savedText = text.takeIf { it.isNotEmpty() && !owner.isTemporary }
                            val encoded = encodeDraftAttachments(owner, attachments.mapNotNull { it.attachment })
                            chatRepository.saveComposerDraft(id, savedText, encoded, System.currentTimeMillis() / 1000)
                            _chatRoom.update { if (it.id == id) it.copy(draftText = savedText, draftAttachments = encoded) else it }
                        }
                    }
                }
        }
    }

    private fun fetchChatRoom() = viewModelScope.launch {
        try {
            conversationExitWork.awaitPending(chatRoomId)
            if (chatRoomId > 0) {
                try {
                    combinedSettingsJournal.recover(chatRoomId) { before, after -> chatRepository.applyCombinedChatSettings(before, after) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    _combinedSettingsSaveState.value = dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSaveUiState(dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSavePhase.FAILED, error.message)
                }
            }
            var room = if (chatRoomId == 0) {
                ChatRoomV2(
                    id = 0,
                    title = "Untitled Chat",
                    enabledPlatform = initialPlatformUids,
                    activePlatform = initialPlatformUids,
                    conversationMode = requestedConversationMode,
                    privacyModeLocked = if (startupDestination) initialStartupPrivacy else savedStateHandle.get<Boolean>("emptyDraftPrivate") == true
                )
            } else {
                chatRepository.fetchChatRoom(chatRoomId)
                    ?: run {
                        _roomLoadError.value = "This conversation is no longer available. Choose a chat to continue."
                        return@launch
                    }
            }
            if (room.id > 0) {
                _combinedConversationIdentity.value = settingRepository.ensureConversationIdentity(room.id)
                savedStateHandle["combinedConversationIdentity"] = _combinedConversationIdentity.value
            }
            val features = settingRepository.getFeatureSettings()
            features.conversationGitHub[room.id]?.let { github ->
                val normalized = dev.chungjungsoo.gptmobile.data.github.GitHubChatMembership.normalize(room, github)
                if (normalized != room) room = chatRepository.updateChatPlatforms(normalized, listOf(github.mainProfileUid))
            }
            _chatToolConfig.update {
                val workspace = features.conversationGitHub[room.id]
                val restoredEffort = dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycle.restoreIntelligenceEffort(
                    features,
                    room.id,
                    room.isTemporary,
                    savedStateHandle.get<String>("draftIntelligenceEffort")
                )
                val editableResearch = features.conversationResearch[room.id]?.let { saved ->
                    if (saved.researchToggle && saved.depth > 0) {
                        saved.withEffortPreset(saved.effortPreset ?: researchPresetForDepth(saved.depth)).copy(continuation = null)
                    } else {
                        saved
                    }
                }
                it.copy(
                    delegation = features.conversationDelegation[room.id],
                    reasoning = features.conversationReasoning[room.id],
                    intelligenceEffort = editableResearch?.takeIf { it.researchToggle && it.depth > 0 }?.effortPreset ?: restoredEffort,
                    // Advanced saved overrides survive reload. Automatic length is resolved
                    // when the next turn is accepted; queued runs retain their own snapshot.
                    answerDetail = dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycle.restoreAnswerDetail(
                        features,
                        room.id,
                        room.isTemporary,
                        savedStateHandle.get<String>("draftAnswerDetail")
                    ),
                    research = editableResearch,
                    // A GitHub conversation retains the user's ordinary tool selection.
                    // Live profile, connection and per-tool policy still control dispatch.
                    github = workspace
                )
            }
            if (room.id > 0 && targetMessageId > 0) {
                transcriptWindow.value = TranscriptWindow(end = chatRepository.centeredWindowEnd(room.id, targetMessageId, PAGE_TURNS))
            }
            updateDiagnosticPrivacy(room)
            _chatRoom.value = room
            applyChatPlatformState(room)
            if (!composerRestored) {
                if (question.text.isEmpty()) question.edit { append(room.draftText.orEmpty()) }
                val restored = runCatching { kotlinx.serialization.json.Json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(ChatAttachment.serializer()), room.draftAttachments) }.getOrDefault(emptyList())
                _selectedAttachments.value = restored.map(ChatAttachmentDraft::fromAttachment)
                composerRestored = true
                observeComposerDraft()
            }
            if (_platformsInApp.value.isNotEmpty()) initializeChatPlatformModels(_platformsInApp.value)
            _voiceRoomReady.value = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _roomLoadError.value = "This conversation could not be opened. Return to chat selection and try again."
        }
    }

    private fun applyChatPlatformState(room: ChatRoomV2) {
        val slots = room.enabledPlatform.filter(String::isNotBlank).distinct()
        val active = room.activePlatform
            .filter(String::isNotBlank)
            .distinct()
            .ifEmpty { slots }
            .filter { it in slots && !it.startsWith(BATCH_CHAT_PREFIX) }

        platformSlotUids.value = slots
        _activePlatformUids.value = active
        _disabledPlatformUids.update { disabled -> disabled.intersect(active.toSet()) }
        _loadingStates.update { current ->
            List(slots.size) { index -> current.getOrElse(index) { LoadingState.Idle } }
        }
        _groupedMessages.update { grouped ->
            grouped.copy(
                assistantMessages = grouped.assistantMessages.map { row ->
                    normalizeAssistantRow(row, slots, room.id.coerceAtLeast(chatRoomId))
                }
            )
        }
    }

    private fun fetchEnabledPlatformsInApp() = viewModelScope.launch {
        val allPlatforms = settingRepository.fetchPlatformV2s().filter { it.compatibleType != ClientType.LITERT_LM || dev.chungjungsoo.gptmobile.RuntimePlugin.LOCAL.available }

        _platformsInApp.update { allPlatforms }
        initializeChatPlatformModels(allPlatforms)
        updateLocalNetworkRequirement(allPlatforms)
        _enabledPlatformsInApp.update { allPlatforms.filter { it.enabled } }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val palette = settingRepository.getFeatureSettings().profileAttributionColors
                if (allPlatforms.any { it.uid !in palette }) {
                    settingRepository.mutateFeatureSettings { current ->
                        current.copy(profileAttributionColors = dev.chungjungsoo.gptmobile.data.model.ProfileColorRegistry.ensure(current.profileAttributionColors, allPlatforms.map { it.uid }))
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Optional display identity persistence must not block profile loading or generation.
            }
        }
    }

    private suspend fun updateLocalNetworkRequirement(platforms: List<PlatformV2>) {
        val selectedProfiles = platforms.filter { it.uid in _activePlatformUids.value }
        val providerNeedsAccess = selectedProfiles.any { requiresLocalNetworkAccess(it.apiUrl) }
        val requiresAccess = determineLocalNetworkAccessRequirement(
            providerNeedsAccess = providerNeedsAccess,
            toolNeedsAccess = {
                _activePlatformUids.value.any { profileUid ->
                    toolConnectionRepository.listBindingsWithConnections(profileUid).any { binding ->
                        binding.connection?.endpointUrl?.let(::requiresLocalNetworkAccess) == true
                    }
                }
            },
            onLookupFailure = {
                _attachmentNotice.update { context.getString(R.string.local_network_check_failed) }
            }
        )
        _needsLocalNetworkAccess.update { requiresAccess }
    }

    private suspend fun initializeChatPlatformModels(platforms: List<PlatformV2>) {
        val defaultModels = enabledPlatformsInChat.associateWith { uid ->
            platforms.firstOrNull { it.uid == uid }?.model ?: ""
        }
        val persistedModels = if (chatRoomId != 0) {
            chatRepository.fetchChatPlatformModels(chatRoomId)
        } else {
            emptyMap()
        }

        val mergedModels = defaultModels.mapValues { (uid, defaultModel) ->
            persistedModels[uid]?.takeIf { it.isNotBlank() } ?: defaultModel
        }

        _chatPlatformModels.update { mergedModels }
        modelsRestored = _chatRoom.value.id > 0
        resumeBranchIfReady()

        val operation = featureSettings.value.combinedSettingsJournal[chatRoomId]
        if (chatRoomId != 0 && mergedModels != persistedModels && (operation == null || operation.roomSettled || operation.phase == dev.chungjungsoo.gptmobile.data.model.CombinedSettingsSavePhase.COMMITTED)) {
            chatRepository.saveChatPlatformModels(chatRoomId, mergedModels)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observePersistedMessages() {
        viewModelScope.launch {
            StartupRecoveryGate.await()
            _chatRoom
                .map { it.id }
                .distinctUntilChanged()
                .flatMapLatest { chatId ->
                    if (chatId > 0) {
                        transcriptWindow.flatMapLatest { page ->
                            val liveOverlay = ConversationLiveOverlay()
                            val prefixCount = page.end?.let { chatRepository.observeTurnCountThrough(chatId, it) } ?: chatRepository.observeTurnCount(chatId)
                            combine(visibleRows(chatId, page), prefixCount, platformSlotUids) { messages, count, slots ->
                                Triple(messages, count, slots)
                            }.mapLatest { (messages, count, slots) ->
                                pendingMessageGrouping += 1
                                val grouped = try {
                                    withContext(messageGroupingDispatcher) { groupPersistedMessages(messages, slots, chatId) }
                                } finally {
                                    pendingMessageGrouping -= 1
                                }
                                grouped to count
                            }.combine(agentRunCoordinator.streamMessages) { (grouped, count), live ->
                                chatId to Triple(page, liveOverlay.project(grouped, live), count)
                            }
                        }
                    } else {
                        flowOf(chatId to Triple(TranscriptWindow(), GroupedMessages(), 0))
                    }
                }
                .catch { failure ->
                    if (failure !is Exception || failure is CancellationException) throw failure
                    _roomLoadError.value = "Conversation history could not be loaded. Return to chat selection and try again."
                }
                .collect { (chatId, result) ->
                    val (page, groupedMessages, count) = result
                    if (chatId <= 0 || chatId != _chatRoom.value.id || page != transcriptWindow.value) return@collect
                    if (count > 0) markStartupTurnAccepted(chatId)
                    olderHistoryAvailable.value = count > groupedMessages.userMessages.size
                    newerHistoryAvailable.value = page.end != null
                    val previousUsers = _groupedMessages.value.userMessages
                    val changedWindow = previousUsers !== groupedMessages.userMessages
                    if (changedWindow) selectionMemory.retain(previousUsers.map { it.id }, _indexStates.value)
                    _groupedMessages.update { groupedMessages }
                    latestHistoryJump.value = page.latestJump
                    if (changedWindow) {
                        val restored = selectionMemory.restore(groupedMessages.userMessages.map { it.id })
                        _indexStates.value = if (enabledPlatformsInChat.any { it.startsWith(BATCH_CHAT_PREFIX) }) {
                            restored.mapIndexed { turn, selected ->
                                batchReplyIndex(groupedMessages.assistantMessages.getOrNull(turn).orEmpty(), selected, _activePlatformUids.value)
                            }
                        } else {
                            restored
                        }
                    }
                    if (!searchRevisionApplied && searchTarget.revisionKey.isNotBlank()) {
                        val turn = groupedMessages.assistantMessages.indexOfFirst { row -> row.any { it.id == targetMessageId } }
                        val slot = groupedMessages.assistantMessages.getOrNull(turn)?.indexOfFirst { it.id == targetMessageId } ?: -1
                        val target = groupedMessages.assistantMessages.getOrNull(turn)?.getOrNull(slot) ?: groupedMessages.userMessages.firstOrNull { it.id == targetMessageId }
                        if (target == null) {
                            savedStateHandle["searchTargetNotice"] = "The matching message is no longer available. Search again to choose a new result."
                            searchRevisionApplied = true
                            savedStateHandle["searchRevisionApplied"] = true
                        } else {
                            val selected = try {
                                withContext(messageGroupingDispatcher) { searchTarget.revision(target) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                            val currentTarget = _groupedMessages.value.assistantMessages.getOrNull(turn)?.getOrNull(slot) ?: _groupedMessages.value.userMessages.firstOrNull { it.id == targetMessageId }
                            if (page == transcriptWindow.value && chatId == _chatRoom.value.id && currentTarget == target) {
                                if (turn >= 0 && slot >= 0) updateAssistantRevisionSelection(turn, slot) { selected ?: dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST }
                                if (selected == null) savedStateHandle["searchTargetNotice"] = "The matching saved text changed or cannot be identified uniquely. Its current version is shown. Search again to choose a new result."
                                searchRevisionApplied = true
                                savedStateHandle["searchRevisionApplied"] = true
                            }
                        }
                    }
                    _isLoaded.update { true }
                    advancePendingGeneration()
                }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeAgentRuns() {
        viewModelScope.launch {
            StartupRecoveryGate.await()
            _chatRoom
                .map { it.id }
                .distinctUntilChanged()
                .flatMapLatest { chatId ->
                    if (chatId > 0) chatRepository.observeAgentRuns(chatId) else flowOf(emptyList())
                }
                .collect { runs ->
                    val runsById = runs.associateBy(AgentRun::runId)
                    _agentRunsById.update { runsById }
                    _runNoticesById.update { current ->
                        pruneTransientChatRunNotices(
                            current,
                            runsById = runsById,
                            activeRunIds = agentRunCoordinator.activeRuns.value.keys
                        )
                    }
                    advancePendingGeneration()
                }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeProviderWaitDeadlines() {
        viewModelScope.launch {
            StartupRecoveryGate.await()
            _chatRoom
                .map { it.id }
                .distinctUntilChanged()
                .flatMapLatest { chatId ->
                    if (chatId > 0) chatRepository.observeProviderWaitDeadlines(chatId) else flowOf(emptyList())
                }
                .collect { deadlines ->
                    providerWaitDeadlinesByRun.value = deadlines.associateBy(ProviderWaitDeadline::runId)
                    refreshCombinedFailures()
                }
        }
    }

    private fun maybeStartCombinedSynthesis(runsById: Map<String, AgentRun>) {
        val room = _chatRoom.value
        val slotUids = enabledPlatformsInChat
        if (room.conversationMode != ConversationMode.COMBINED || slotUids.isEmpty()) return

        val grouped = _groupedMessages.value
        grouped.userMessages.indices.forEach { turnIndex ->
            val userId = grouped.userMessages[turnIndex].id
            // Optimistic, unsaved turns share ID 0. They have no durable owner
            // and must never consume the one-shot synthesis reservation.
            if (userId <= 0 || userId in combinedSynthesisMessages) return@forEach
            val accepted = acceptedCombinedTurn(userId, runsById)
            if (accepted != null) {
                if (accepted.context.requested.singlePass) {
                    val responses = grouped.assistantMessages.getOrNull(turnIndex).orEmpty()
                    val excluded = combinedCollectionDecisions?.decisions?.value?.get(accepted.context.rootBudgetId)?.excludedProfileUids.orEmpty()
                    if (responses.any { it.isCombinedSynthesis() || it.platformType in _activePlatformUids.value && it.platformType !in excluded && runsById[it.currentRunId]?.status == AgentRunStatus.CANCELED }) return@forEach
                    combinedSynthesisMessages += userId
                    viewModelScope.launch {
                        try {
                            agentRunCoordinator.resumeCombinedCollection(room.id, userId, accepted.context.rootBudgetId)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            _attachmentNotice.value = failure.message ?: "Combined input could not be prepared. Saved replies are retained."
                        } finally {
                            combinedSynthesisMessages -= userId
                        }
                    }
                }
                return@forEach
            }
            val activeCombinedUids = accepted?.context?.requested?.participantUids?.toSet()
                ?: _activePlatformUids.value.filterNot { it in _disabledPlatformUids.value }.toSet()
            val activeSlotIndexes = slotUids.mapIndexedNotNull { index, uid -> index.takeIf { uid in activeCombinedUids } }
            if (activeSlotIndexes.size != activeCombinedUids.size || activeSlotIndexes.isEmpty()) return@forEach
            val row = grouped.assistantMessages.getOrNull(turnIndex).orEmpty()
            if (row.any { it.timeline.any { item -> item.combinedTurn?.deliveryStatus == "MERGE_UNAVAILABLE" } }) return@forEach
            val activeRow = activeSlotIndexes.mapNotNull { row.getOrNull(it) }
            if (activeRow.size != activeSlotIndexes.size) return@forEach
            val sources = combinedSynthesisInputs(activeRow, runsById, _platformsInApp.value.associate { it.uid to it.name }, accepted?.context?.requested?.requestedModels ?: _chatPlatformModels.value, grouped.userMessages[turnIndex].content)
                ?: return@forEach
            if (!combinedSynthesisAttempts.reserve(userId, sources)) return@forEach
            combinedSynthesisMessages += userId
            pendingRunDispatches += 1
            viewModelScope.launch {
                var committed = false
                var scheduleRetry = false
                try {
                    val dispatched = startCombinedSynthesis(grouped, turnIndex, sources, onPersisted = { committed = true })
                    if (!dispatched && !committed) scheduleRetry = combinedSynthesisAttempts.abandonUncommitted(userId, sources)
                } catch (error: CancellationException) {
                    // Parent/user cancellation is not an invitation to automatically
                    // restart generation; an explicit retry or later state change can recover.
                    if (!committed) combinedSynthesisAttempts.abandonUncommitted(userId, sources)
                    throw error
                } catch (error: Throwable) {
                    // A durable run can never be automatically replayed after UI/provider failure.
                    if (!committed) scheduleRetry = combinedSynthesisAttempts.abandonUncommitted(userId, sources)
                    _attachmentNotice.update {
                        error.message?.takeIf(String::isNotBlank)
                            ?: "Could not combine the model responses."
                    }
                } finally {
                    combinedSynthesisMessages -= userId
                    pendingRunDispatches -= 1
                    syncLoadingStates(_agentRunsById.value)
                    drainPromptQueueIfIdle()
                    if (scheduleRetry) {
                        val chatId = room.id
                        // One delayed state recheck, at most three per unchanged source
                        // revision. No retry is permitted after a persisted run.
                        viewModelScope.launch {
                            delay(5_000L)
                            if (_chatRoom.value.id == chatId && _chatRoom.value.conversationMode == ConversationMode.COMBINED) {
                                advancePendingGeneration()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun acceptedCombinedTurn(
        userId: Int,
        runs: Map<String, AgentRun> = _agentRunsById.value,
        grouped: GroupedMessages = _groupedMessages.value
    ): dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn? {
        val turnIndex = grouped.userMessages.indexOfFirst { it.id == userId }
        val currentRunIds = grouped.assistantMessages.getOrNull(turnIndex).orEmpty().mapNotNull { it.currentRunId }.toSet()
        val records = runs.values.filter { it.userMessageId == userId && it.runId in currentRunIds && it.synthesisKey == null }
            .mapNotNull { dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn.decode(it.synthesisSnapshot) }
        if (records.map { it.context.requested.requestedPolicyDigest }.distinct().size > 1) return null
        return records.firstOrNull()
    }

    private suspend fun startCombinedSynthesis(
        grouped: GroupedMessages,
        turnIndex: Int,
        sources: List<CombinedModelResponse>,
        onPersisted: () -> Unit
    ): Boolean {
        val userMessage = grouped.userMessages.getOrNull(turnIndex) ?: return false
        val accepted = acceptedCombinedTurn(userMessage.id, grouped = grouped)
        if (accepted != null && chatRepository.isCombinedTurnCancelled(accepted.context.rootBudgetId)) return false
        val combined = accepted?.context?.copy(chatId = userMessage.chatId)
        val pinnedPrimary = combined?.requested?.preferredOwnerUid ?: _chatRoom.value.combinedPrimaryUid ?: _chatRoom.value.activePlatform.firstOrNull()
        val acceptedUids = combined?.requested?.participantUids ?: sources.map { it.platformUid }.distinct()
        val candidates = CombinedOwnerResolver.eligibleOrder(
            sources,
            acceptedUids,
            pinnedPrimary,
            _platformsInApp.value.filter { it.enabled }.mapTo(hashSetOf()) { it.uid }
        ).mapNotNull { uid ->
            _platformsInApp.value.firstOrNull { it.uid == uid && it.enabled }?.let { profile ->
                val capturedModel = sources.firstOrNull { it.platformUid == uid }?.modelName?.takeIf(String::isNotBlank)
                resolvePlatformModel(profile).let {
                    it.copy(
                        model = capturedModel ?: it.model,
                        temperature = if (combined == null) it.temperature else combined.requested.temperatureFor(it.uid, it.temperature)
                    )
                }
            }
        }
        val leadPlatform = dev.chungjungsoo.gptmobile.data.agent.CombinedWriterPolicy.rank(candidates.filter { sources.none { it.localOnly } || it.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LITERT_LM }, userMessage.content, pinnedPrimary, dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(sources.joinToString("\n") { it.content })).firstOrNull()
        if (leadPlatform == null) {
            combined?.let { chatRepository.markCombinedMergeUnavailable(userMessage.chatId, userMessage.id, it.rootBudgetId) }
            if (sources.any { it.localOnly }) {
                _attachmentNotice.update { "These responses contain local-only memory. Choose a local AI profile to combine them; the individual responses remain available." }
                return false
            }
            val coolingProvider = candidates.firstNotNullOfOrNull { platform ->
                if (platform.compatibleType != dev.chungjungsoo.gptmobile.data.model.ClientType.FREE) return@firstNotNullOfOrNull null
                val provider = dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.fromApiUrl(platform.apiUrl) ?: return@firstNotNullOfOrNull null
                val retryAt = dev.chungjungsoo.gptmobile.data.network.FreeAiRequestLimiter.shared.cooldownUntilMillis(provider, platform.model)
                    ?: return@firstNotNullOfOrNull null
                provider to retryAt
            }
            _attachmentNotice.update {
                coolingProvider?.let { (provider, retryAt) ->
                    "Combined synthesis is paused because ${provider.displayName} is cooling down. Try again in ${((retryAt - System.currentTimeMillis()).coerceAtLeast(0) + 999) / 1000} seconds; no synthesis request was sent."
                } ?: "Combined synthesis could not start because no selected, usable contributor is currently available to finish it. The individual responses remain available."
            }
            return false
        }
        val leadUid = leadPlatform.uid
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
            "CombinedSynthesis",
            "OWNER_SELECTED · preferred=$pinnedPrimary · selected=$leadUid · reason=${if (leadUid == pinnedPrimary) "HEALTHY_PRIMARY" else "HEALTHY_SELECTED_FALLBACK"} · usable=${sources.size}"
        )
        val leadIndex = enabledPlatformsInChat.indexOf(leadUid).takeIf { it >= 0 } ?: return false
        val leadMessage = grouped.assistantMessages.getOrNull(turnIndex)?.getOrNull(leadIndex) ?: return false
        if (leadMessage.id <= 0) return false

        val synthesisRunId = COMBINED_RUN_PREFIX + UUID.randomUUID().toString()

        val normalizedResearchTask = dev.chungjungsoo.gptmobile.data.research.researchHash(userMessage.content.trim())
        val researchTurnId = "${leadMessage.chatId}:${userMessage.id}"
        val turnSessions = researchSessionStore?.recoveryTurn(leadMessage.chatId, setOf(researchTurnId)).orEmpty().filter { session ->
            session.turnId == researchTurnId &&
                dev.chungjungsoo.gptmobile.data.research.researchHash(session.snapshot.task.trim()) == normalizedResearchTask
        }
        // Never widen a source partition just because a contributor finished later.
        val leadAuthority = turnSessions.lastOrNull { it.runId == leadMessage.currentRunId }?.authority
        val sharedEvidence = dev.chungjungsoo.gptmobile.data.research.ResearchCorpus.freezeAll(
            dev.chungjungsoo.gptmobile.data.research.authorizedResearchTransfer(turnSessions, leadAuthority).map { researchSessionStore?.deliveryProjection(leadMessage.chatId, researchTurnId, it) ?: it }
        )
        val turnRuns = _agentRunsById.value.values.filter { it.chatId == userMessage.chatId && it.userMessageId == userMessage.id && !it.runId.startsWith(COMBINED_RUN_PREFIX) }
        val turnRunIds = turnRuns.mapTo(hashSetOf()) { it.runId }
        // Read the committed event rows rather than racing the UI's asynchronous tool-event snapshot.
        val turnEvents = chatRepository.observeToolEvents(userMessage.chatId).first().filter { it.runId in turnRunIds }
        val evidenceLedger = withContext(Dispatchers.Default) {
            dev.chungjungsoo.gptmobile.data.agent.CombinedEvidenceLedger.freeze(sharedEvidence, turnEvents, turnRuns.associate { it.runId to it.profileUid })
        }
        val turnContext = dev.chungjungsoo.gptmobile.data.agent.CombinedTurnContext.capture(userMessage.createdAt)
        var attributedSources = combinedSourcesWithEvidence(sources, sharedEvidence).map { source ->
            val owned = evidenceLedger.records.filter { source.platformUid in it.profileUids || source.content.contains(it.url) }
            source.copy(sourceIds = (source.sourceIds + owned.map { it.id }).distinct(), evidenceRefs = (source.evidenceRefs + owned.map { it.url }).distinct())
        }
        val fullHistory = chatRepository.fetchMessagesV2(userMessage.chatId)
        require(fullHistory.any { it.id == userMessage.id && it.platformType == null }) { "The Combined user turn is no longer available." }
        val priorUsers = fullHistory.filter { it.platformType == null }.takeWhile { it.id != userMessage.id }
        val historicalUsers = dev.chungjungsoo.gptmobile.data.agent.CombinedTaskContract.relevantHistoryIndices(userMessage.content, priorUsers.map { it.content }).map { priorUsers[it] }
        val historicalReplies = historicalUsers.map { prior -> fullHistory.filter { it.linkedMessageId == prior.id && it.platformType != null } }
        val selectedUids = acceptedUids
        val answerContract = dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerPolicy.from(userMessage.content, historicalUsers.takeIf { it.isNotEmpty() }?.joinToString("\n") { it.content })
        val editorialContext = combined?.forRole(dev.chungjungsoo.gptmobile.data.agent.CombinedRunRole.SYNTHESIS, leadUid)
        val (synthesisPrompt, synthesisSnapshot) = withContext(Dispatchers.Default) {
            val prompt = combinedSynthesisPrompt(userMessage.content, attributedSources, sharedEvidence, evidenceLedger, turnContext, combined = editorialContext, answerContract = answerContract)
            val lineage = dev.chungjungsoo.gptmobile.data.agent.ContributionLineage.freeze(selectedUids, attributedSources)
            val inventory = dev.chungjungsoo.gptmobile.data.agent.CombinedClaimInventory.freeze(attributedSources)
            prompt to kotlinx.serialization.json.Json.encodeToString(
                dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot(
                    version = if (combined == null) 4 else 5,
                    deliveryProtocol = "PASSAGES_V2",
                    evidence = evidenceLedger,
                    turnContext = turnContext,
                    userMessage = userMessage,
                    history = historicalUsers,
                    replies = historicalReplies,
                    sources = attributedSources,
                    prompt = prompt,
                    profileUid = leadPlatform.uid,
                    model = leadPlatform.model,
                    temperature = leadPlatform.temperature,
                    systemPrompt = leadPlatform.systemPrompt.orEmpty(),
                    configKey = dev.chungjungsoo.gptmobile.data.benchmark.benchmarkConfigKey(leadPlatform),
                    lineage = lineage,
                    claimInventory = inventory,
                    combined = editorialContext,
                    answerContract = answerContract,
                    revisionId = UUID.randomUUID().toString(),
                    acceptedTools = accepted?.tools
                )
            )
        }
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
            "CombinedSynthesis",
            "SYNTHESIS_INPUT_FROZEN · trigger=LEGACY_STATE_HANDOFF · runId=$synthesisRunId · sourceCount=${attributedSources.size} · profileUids=${attributedSources.map { it.platformUid }.distinct().joinToString(",")} · candidateUnits=${dev.chungjungsoo.gptmobile.data.agent.CombinedClaimSemantics.records(attributedSources).size} · promptChars=${synthesisPrompt.length} · protocol=PASSAGES_V2"
        )
        val run = AgentRunDraft(
            runId = synthesisRunId,
            profileUid = leadPlatform.uid,
            providerSnapshot = leadPlatform.compatibleType.name,
            modelSnapshot = leadPlatform.model,
            synthesisKey = dev.chungjungsoo.gptmobile.data.research.researchHash(synthesisSnapshot),
            synthesisSnapshot = synthesisSnapshot,
            createdAt = currentTimeStamp
        )

        val persisted = chatRepository.persistAgentRetry(
            PersistAgentRetryRequest(
                userMessage = userMessage,
                assistantMessage = leadMessage.copy(combinedSources = attributedSources),
                run = run,
                freezeCombinedSources = true
            )
        )
        // The durable run now owns this answer slot. No automatic retry may
        // replace it, even if UI publication or provider dispatch subsequently fails.
        onPersisted()
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
            "CombinedSynthesis",
            "SYNTHESIS_RUN_PERSISTED · runId=$synthesisRunId · leadProfileUid=$leadUid · sourceCount=${attributedSources.size} · evidenceRecords=${evidenceLedger.records.size}"
        )

        _agentRunsById.update { it + (persisted.run.runId to persisted.run) }
        _groupedMessages.update { current ->
            updateAssistantSlot(current, turnIndex, leadIndex) { persisted.assistantMessage }
        }
        _loadingStates.update {
            List(enabledPlatformsInChat.size) { index ->
                if (index == leadIndex) LoadingState.Loading else LoadingState.Idle
            }
        }

        // The primary edits all original contributions in one pass. The normal run
        // coordinator owns streaming, cancellation, usage, persistence and continuation.
        agentRunCoordinator.start(
            listOf(
                AgentRunRequest(
                    runId = persisted.run.runId,
                    chatId = persisted.assistantMessage.chatId,
                    assistantMessage = persisted.assistantMessage,
                    platform = leadPlatform.copy(
                        systemPrompt = listOfNotNull(leadPlatform.systemPrompt, COMBINED_SYNTHESIS_INSTRUCTION).joinToString("\n\n"),
                        disableAllTools = true,
                        disableLocalTools = true
                    ),
                    userMessages = historicalUsers + userMessage,
                    assistantMessages = historicalReplies + listOf(emptyList()),
                    chatToolConfig = (accepted?.tools ?: _chatToolConfig.value).copy(
                        allToolsDisabled = true,
                        delegation = dev.chungjungsoo.gptmobile.data.model.ConversationDelegationSettings(enabled = false),
                        combined = editorialContext
                    ),
                    stage = kotlinx.serialization.json.Json.decodeFromString<dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot>(synthesisSnapshot).bindAcceptedStage()
                )
            )
        )
        return true
    }

    private fun checkAndGenerateAiTitle(runsById: Map<String, AgentRun>) {
        val room = _chatRoom.value
        // Gateway queue acceptance already saves a local first-prompt title, including
        // offline sends. An auxiliary title model must not bypass the serial job fence.
        if (room.conversationMode == ConversationMode.GATEWAY || olderHistoryAvailable.value) return
        val github = _chatToolConfig.value.github
        if (github != null && room.id > 0 && !room.isTitleCustomized && !autoTitleGenerationInFlight) {
            val firstPrompt = _groupedMessages.value.userMessages.firstOrNull()?.content
            if (!firstPrompt.isNullOrBlank()) {
                val task = dev.chungjungsoo.gptmobile.data.conversation.GitHubConversationSubject.task(firstPrompt, github.owner, github.repo, github.ref)
                val subject = dev.chungjungsoo.gptmobile.data.conversation.GitHubConversationSubject.taskSummary(task)
                autoTitleGenerationInFlight = true
                viewModelScope.launch {
                    try {
                        val current = _chatRoom.value
                        if (current.id == room.id && !current.isTitleCustomized) {
                            chatRepository.updateChatTitle(current, subject, isCustomized = true)
                            if (_chatRoom.value.id == room.id) _chatRoom.update { it.copy(title = subject, isTitleCustomized = true) }
                            lastAutoTitleUserTurnCount = 1
                        }
                    } finally {
                        autoTitleGenerationInFlight = false
                    }
                }
            }
            return
        }
        if (!featureSettings.value.automaticConversationTitles) return
        if (room.id <= 0 || room.isTitleCustomized) return

        val grouped = _groupedMessages.value
        val userTurnCount = grouped.userMessages.size
        if (userTurnCount <= 0) return

        // Automatic subjects are a one-shot operation. Existing generated/manual subjects
        // must not be refreshed when the conversation is reopened.
        if (lastAutoTitleUserTurnCount != 0 || autoTitleGenerationInFlight || userTurnCount < 1) return
        val initialUserTitle = grouped.userMessages.firstOrNull()?.content
            ?.replace('\n', ' ')
            ?.take(50)
            ?.trim()
            .orEmpty()
        val currentTitle = room.title.trim()
        val githubContext = _chatToolConfig.value.github
        val isDefaultGitHubTitle = githubContext != null &&
            (
                currentTitle.equals(githubContext.repo, ignoreCase = true) ||
                    currentTitle.equals("${githubContext.owner}/${githubContext.repo}", ignoreCase = true)
                )
        if (currentTitle.isNotBlank() &&
            currentTitle != "Untitled Chat" &&
            initialUserTitle.isNotBlank() &&
            currentTitle != initialUserTitle &&
            !isDefaultGitHubTitle
        ) {
            lastAutoTitleUserTurnCount = userTurnCount
            return
        }

        val latestAssistantMessages = grouped.assistantMessages.firstOrNull().orEmpty()
        if (latestAssistantMessages.isEmpty()) return

        val activeRunIds = agentRunCoordinator.activeRuns.value.keys
        val anyActive = latestAssistantMessages.any { msg ->
            val runId = msg.currentRunId
            if (runId == null) {
                false
            } else {
                runId in activeRunIds ||
                    runsById[runId]?.status == AgentRunStatus.RUNNING ||
                    runsById[runId]?.status == AgentRunStatus.QUEUED
            }
        }
        if (anyActive) return

        if (room.conversationMode == ConversationMode.COMBINED) {
            val leadRunId = latestAssistantMessages
                .firstOrNull { it.currentRunId?.startsWith(COMBINED_RUN_PREFIX) == true }
                ?.currentRunId
            if (leadRunId?.startsWith(COMBINED_RUN_PREFIX) != true ||
                runsById[leadRunId]?.status != AgentRunStatus.COMPLETED
            ) {
                return
            }
        }

        val rawUserContext = grouped.userMessages.firstOrNull()?.content?.trim()?.takeIf(String::isNotBlank) ?: return
        val userContext = githubContext?.let {
            dev.chungjungsoo.gptmobile.data.conversation.GitHubConversationSubject.task(rawUserContext, it.owner, it.repo, it.ref)
        } ?: rawUserContext
        val assistantContext = latestAssistantMessages
            .map { it.effectiveContent().trim() }
            .filter(String::isNotBlank)
            .joinToString("\n")
            .takeIf(String::isNotBlank)
            ?: return
        val proposedTitle = latestAssistantMessages.asSequence()
            .flatMap { message -> sequenceOf(message.effectiveContent()) + message.effectiveCombinedSources().asSequence().map { it.content } }
            .mapNotNull(dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject::extract)
            .firstOrNull()

        autoTitleGenerationInFlight = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val activeUids = _activePlatformUids.value.toSet()
                val aiTitle = proposedTitle ?: userContext.take(60).takeIf { room.conversationMode == ConversationMode.COMBINED } ?: run {
                    val platform = _platformsInApp.value.firstOrNull { it.uid in activeUids && it.enabled }
                        ?: _platformsInApp.value.firstOrNull()
                        ?: return@launch
                    chatRepository.generateAiTitle(userContext, assistantContext, platform, chatId = room.id)
                }
                val cleaned = dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.clean(aiTitle.orEmpty())
                    ?: dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.clean(userContext)
                val subject = githubContext?.let {
                    dev.chungjungsoo.gptmobile.data.conversation.GitHubConversationSubject.format(it.repo, cleaned, userContext)
                } ?: cleaned
                if (subject != null && !_chatRoom.value.isTitleCustomized) {
                    _chatRoom.update { it.copy(title = subject, isTitleCustomized = true) }
                    chatRepository.updateChatTitle(_chatRoom.value, subject, isCustomized = true)
                    lastAutoTitleUserTurnCount = 1
                }
            } finally {
                autoTitleGenerationInFlight = false
            }
        }
    }

    private fun observeAgentNotices() {
        viewModelScope.launch {
            agentRunCoordinator.notices.collect { notice ->
                if (notice.chatId == _chatRoom.value.id) {
                    _runNoticesById.update { current ->
                        applyChatRunNotice(current, notice.runId, notice.message, notice.persistent)
                    }
                }
            }
        }
        viewModelScope.launch {
            agentRunCoordinator.activeRuns.collect {
                advancePendingGeneration()
            }
        }
    }

    private fun observeGitHubDecisionAnswers() {
        val decisions = gitHubDecisions ?: return
        viewModelScope.launch {
            combine(decisions.decisions, decisions.waiting, _chatRoom, _chatToolConfig, featureSettings) { saved, waiting, room, config, settings ->
                val workspace = config.github?.let(dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions::workspaceKey)
                saved.filter { it.belongsToConversation(room.id, workspace, settings.conversationIdentities[room.id]) && it.awaitingDelivery && it.id !in waiting }.map { it.id }
            }.distinctUntilChanged().collect { answered ->
                pendingGitHubDecisionResumes.restore(answered)
                advancePendingGeneration()
            }
        }
    }

    private fun advancePendingGeneration() {
        refreshCombinedFailures()
        if (pendingRunDispatches > 0 || pendingMessageGrouping > 0) return
        val runs = _agentRunsById.value
        syncLoadingStates(runs)
        // GitHub subjects come from the first persisted prompt and do not wait for a response.
        if (_chatToolConfig.value.github != null) checkAndGenerateAiTitle(runs)
        if (!_isLoaded.value || isGenerationBusy()) return
        val decisionScope = _chatToolConfig.value.github?.let(dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions::workspaceKey)
        val answeredDecisions = gitHubDecisions?.decisions?.value.orEmpty().filter {
            it.belongsToConversation(_chatRoom.value.id, decisionScope, featureSettings.value.conversationIdentities[_chatRoom.value.id]) &&
                it.awaitingDelivery &&
                it.id !in gitHubDecisions?.waiting?.value.orEmpty()
        }.mapTo(mutableSetOf()) { it.id }
        pendingGitHubDecisionResumes.next(answeredDecisions, busy = false)?.let { id ->
            continueGitHubDecision(id)
            return
        }
        if (_combinedFailures.value.isNotEmpty()) return
        maybeStartCombinedSynthesis(runs)
        if (_chatToolConfig.value.github == null) checkAndGenerateAiTitle(runs)
        drainPromptQueueIfIdle()
    }

    private fun syncLoadingStates(runs: List<AgentRun>) {
        syncLoadingStates(runs.associateBy(AgentRun::runId))
    }

    private fun syncLoadingStates(runsById: Map<String, AgentRun>) {
        if (pendingRunDispatches > 0) return
        val activeRunIds = agentRunCoordinator.activeRuns.value.keys
        val latestAssistantRow = _groupedMessages.value.assistantMessages.lastOrNull()
        _loadingStates.update {
            loadingStatesForLatestAssistant(
                platformCount = enabledPlatformsInChat.size,
                latestAssistantRow = latestAssistantRow,
                runsById = runsById,
                activeRunIds = activeRunIds
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeToolEvents() {
        viewModelScope.launch {
            StartupRecoveryGate.await()
            _chatRoom
                .map { it.id }
                .distinctUntilChanged()
                .flatMapLatest { chatId ->
                    if (chatId > 0) chatRepository.observeToolEvents(chatId) else flowOf(emptyList())
                }
                .collect { events ->
                    _toolEventsByRun.update { events.groupBy(ToolEvent::runId) }
                }
        }
    }

    private fun resolvePlatformModel(platform: PlatformV2): PlatformV2 = resolvePlatformModel(platform, _chatPlatformModels.value).let { it.copy(reasoning = _chatToolConfig.value.reasoning ?: it.reasoning) }

    companion object {
        private const val PAGE_TURNS = 40
        internal const val COMBINED_RUN_PREFIX = "combined-synthesis:"
    }
}

data class ChatRunNotice(
    val message: String,
    val persistent: Boolean
)

internal fun applyChatRunNotice(
    noticesByRunId: Map<String, List<ChatRunNotice>>,
    runId: String,
    message: String,
    persistent: Boolean
): Map<String, List<ChatRunNotice>> {
    if (runId.isBlank() || message.isBlank()) return noticesByRunId
    val current = noticesByRunId[runId].orEmpty()
    if (current.any { it.message == message && it.persistent == persistent }) return noticesByRunId
    return noticesByRunId + (runId to (current + ChatRunNotice(message, persistent)))
}

@JvmName("pruneTransientChatRunNoticesByStatus")
internal fun pruneTransientChatRunNotices(
    noticesByRunId: Map<String, List<ChatRunNotice>>,
    runStatuses: Map<String, String>,
    activeRunIds: Set<String>
): Map<String, List<ChatRunNotice>> = pruneTransientChatRunNoticesWithStatusLookup(
    noticesByRunId = noticesByRunId,
    activeRunIds = activeRunIds,
    getStatus = { runStatuses[it] }
)

internal fun pruneTransientChatRunNotices(
    noticesByRunId: Map<String, List<ChatRunNotice>>,
    runsById: Map<String, AgentRun>,
    activeRunIds: Set<String>
): Map<String, List<ChatRunNotice>> = pruneTransientChatRunNoticesWithStatusLookup(
    noticesByRunId = noticesByRunId,
    activeRunIds = activeRunIds,
    getStatus = { runsById[it]?.status }
)

private inline fun pruneTransientChatRunNoticesWithStatusLookup(
    noticesByRunId: Map<String, List<ChatRunNotice>>,
    activeRunIds: Set<String>,
    getStatus: (String) -> String?
): Map<String, List<ChatRunNotice>> = noticesByRunId.mapValues { (runId, notices) ->
    val status = getStatus(runId)
    val isActive = runId in activeRunIds || status == AgentRunStatus.QUEUED || status == AgentRunStatus.RUNNING || status == AgentRunStatus.WAITING_PROVIDER_LIMIT || status == AgentRunStatus.WAITING_MEMORY || status == AgentRunStatus.WAITING_FOR_APPROVAL
    if (isActive) notices else notices.filter { it.persistent }
}.filterValues { it.isNotEmpty() }

internal fun visibleChatRunNotices(
    stored: List<ChatRunNotice>,
    timelineNotices: List<String>,
    isRunActive: Boolean
): List<String> {
    val fromStore = stored.filter { it.persistent || isRunActive }.map { it.message }
    return (timelineNotices + fromStore).distinct()
}

internal fun timelineNoticeMessages(timeline: List<AssistantTimelineItem>): List<String> = timeline.asSequence().filter {
    it.type == AssistantTimelineItemType.NOTICE &&
        it.delegationInvocationId == null &&
        it.delegationProfile == null &&
        !it.delegationRemote &&
        !it.delegatedTool &&
        !it.statusSummary &&
        !it.progressCheckpoint &&
        it.runError == null &&
        it.profileFailure == null &&
        it.taskVerificationFailure == null
}.map { it.content }.filter { it.isNotBlank() }.distinct().toList()

internal fun loadingStatesForLatestAssistant(
    platformCount: Int,
    latestAssistantRow: List<MessageV2>?,
    runsById: Map<String, AgentRun>,
    activeRunIds: Set<String>
): List<ChatViewModel.LoadingState> = List(platformCount) { platformIndex ->
    val runId = latestAssistantRow?.getOrNull(platformIndex)?.currentRunId
    val status = runId?.let(runsById::get)?.status
    if (status != AgentRunStatus.WAITING_REMOTE_JOB && (runId in activeRunIds || status == AgentRunStatus.QUEUED || status == AgentRunStatus.RUNNING || status == AgentRunStatus.WAITING_PROVIDER_LIMIT || status == AgentRunStatus.WAITING_MEMORY)) {
        ChatViewModel.LoadingState.Loading
    } else {
        ChatViewModel.LoadingState.Idle
    }
}

internal fun groupPersistedMessages(
    messages: List<MessageV2>,
    enabledPlatformsInChat: List<String>,
    chatId: Int
): ChatViewModel.GroupedMessages {
    val userMessages = messages.filter { it.platformType == null }
    // Explicit links keep a late dedicated final with its original turn. Old imports
    // without links retain the chronological grouping used before dedicated finals.
    val byTurn = mutableMapOf<Int, MutableList<MessageV2>>()
    var latestUserId: Int? = null
    messages.forEach { message ->
        if (message.platformType == null) {
            latestUserId = message.id
        } else {
            val userId = message.linkedMessageId.takeIf { it > 0 } ?: latestUserId
            if (userId != null) byTurn.getOrPut(userId) { mutableListOf() } += message
        }
    }
    return ChatViewModel.GroupedMessages(
        userMessages = userMessages,
        assistantMessages = userMessages.map { user ->
            normalizeAssistantRow(byTurn[user.id].orEmpty(), enabledPlatformsInChat, chatId)
        }
    )
}

internal fun historyThroughUser(grouped: ChatViewModel.GroupedMessages, userId: Int): ChatViewModel.GroupedMessages {
    val index = grouped.userMessages.indexOfFirst { it.id == userId && it.platformType == null }
    require(userId > 0 && index >= 0) { "The original saved user message is unavailable. Reopen the conversation before retrying." }
    return groupedMessagesThroughTurn(grouped, index)
}

/** Exact current transcript and committed run; this is not a durable evidence or retry authority. */
internal data class DeeperFollowUpTarget(val user: MessageV2, val answer: MessageV2, val run: AgentRun)

internal const val DEEPER_FOLLOW_UP_DRAFT = "Expand on your previous answer to my last question. Reuse the information already established in this conversation, distinguish evidence from assumptions, and address important gaps. Do not repeat previous actions or make external changes."

internal fun deeperFollowUpTarget(
    chatId: Int,
    user: MessageV2?,
    replies: List<MessageV2>,
    runs: Map<String, AgentRun>,
    toolEvents: Map<String, List<ToolEvent>>
): DeeperFollowUpTarget? {
    if (chatId <= 0 ||
        user == null ||
        user.id <= 0 ||
        user.chatId != chatId ||
        user.platformType != null ||
        user.content.isBlank() ||
        user.attachments.isNotEmpty() ||
        user.timeline.any { it.recovery != null || it.voiceResponsePolicy != null }
    ) {
        return null
    }
    val answer = replies.singleOrNull() ?: return null
    val run = answer.currentRunId?.let(runs::get) ?: return null
    if (answer.id <= 0 ||
        answer.chatId != chatId ||
        answer.linkedMessageId != user.id ||
        answer.platformType != run.profileUid ||
        answer.content.isBlank() ||
        answer.attachments.isNotEmpty() ||
        answer.revisions.isNotEmpty() ||
        answer.activeRevisionIndex != dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST ||
        answer.combinedManifest != null ||
        answer.combinedSources.isNotEmpty() ||
        run.chatId != chatId ||
        run.userMessageId != user.id ||
        run.assistantMessageId != answer.id ||
        run.runId != answer.currentRunId ||
        run.ownershipFence != answer.ownershipFence ||
        run.status != AgentRunStatus.COMPLETED ||
        run.completedAt == null ||
        run.terminalError != null ||
        run.gatewayJobId != null ||
        run.synthesisKey != null ||
        run.synthesisSnapshot != null ||
        toolEvents[run.runId].orEmpty().isNotEmpty() ||
        answer.timeline.any {
            it.type in setOf(AssistantTimelineItemType.TOOL, AssistantTimelineItemType.LEGACY_ORDER) ||
                it.toolSequence != null ||
                it.delegationInvocationId != null ||
                it.recovery != null ||
                it.recoveryBlock != null ||
                it.runError != null ||
                it.taskVerificationFailure != null ||
                it.recalledFacts.isNotEmpty() ||
                it.personalData.isNotEmpty() ||
                it.gatewayRoute != null
        }
    ) {
        return null
    }
    return DeeperFollowUpTarget(user, answer, run)
}

internal fun groupedMessagesThroughTurn(
    groupedMessages: ChatViewModel.GroupedMessages,
    turnIndex: Int
): ChatViewModel.GroupedMessages = groupedMessages.copy(
    userMessages = groupedMessages.userMessages.take(turnIndex + 1),
    assistantMessages = groupedMessages.assistantMessages.take(turnIndex + 1)
)

internal fun resolveSelectedPlatforms(
    selectedProfileUids: List<String>,
    configuredPlatforms: List<PlatformV2>
): List<IndexedValue<PlatformV2>> {
    val platformsByUid = configuredPlatforms.associateBy(PlatformV2::uid)
    return selectedProfileUids.mapIndexedNotNull { index, uid ->
        platformsByUid[uid]?.let { IndexedValue(index, it) }
    }
}

internal suspend fun <T> persistBeforeProvider(
    persist: suspend () -> T,
    startProvider: suspend (T) -> Unit,
    onFailure: suspend (Throwable) -> Unit
) {
    val persisted = try {
        persist()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        onFailure(error)
        return
    }
    startProvider(persisted)
}

internal fun mergePersistedAssistantRow(
    currentRow: List<MessageV2>,
    selectedProfileUids: List<String>,
    persistedMessages: List<MessageV2>,
    chatId: Int
): List<MessageV2> {
    val currentByProfile = currentRow.associateBy { it.platformType }
    val persistedByProfile = persistedMessages.associateBy { it.platformType }
    return selectedProfileUids.map { profileUid ->
        persistedByProfile[profileUid]
            ?: currentByProfile[profileUid]
            ?: createEmptyAssistantMessage(chatId, profileUid)
    }
}

@Suppress("UNUSED_PARAMETER")
internal fun formatAssistantExport(
    platformName: String,
    message: MessageV2,
    toolEventsByRun: Map<String, List<ToolEvent>>,
    toolTraceLabels: ToolTraceLabels = ToolTraceLabels.Default,
    legacyOrderNotice: String = LEGACY_ORDER_NOTICE
): String = assistantExportText(message, ChatExportFormat.MARKDOWN)

private fun isPersistableMessage(message: MessageV2): Boolean =
    message.effectiveContent().isNotBlank() ||
        message.effectiveThoughts().isNotBlank() ||
        message.effectiveTimeline().isNotEmpty() ||
        message.attachments.isNotEmpty() ||
        message.currentRunId != null

internal fun persistableMessages(groupedMessages: ChatViewModel.GroupedMessages): List<MessageV2> {
    val estimatedSize = groupedMessages.userMessages.size + (groupedMessages.assistantMessages.size * 2)
    val result = ArrayList<MessageV2>(estimatedSize)
    for (msg in groupedMessages.userMessages) {
        if (isPersistableMessage(msg)) {
            result.add(msg)
        }
    }
    for (row in groupedMessages.assistantMessages) {
        for (msg in row) {
            if (isPersistableMessage(msg)) {
                result.add(msg)
            }
        }
    }
    result.sortBy { it.createdAt }
    return result
}

internal fun createEmptyAssistantMessage(chatId: Int, platformUid: String): MessageV2 = MessageV2(
    chatId = chatId,
    content = "",
    platformType = platformUid
)

internal fun createRetryAssistantMessage(
    currentMessage: MessageV2,
    chatId: Int,
    platformUid: String
): MessageV2 = createEmptyAssistantMessage(chatId, platformUid).copy(
    revisions = currentMessage.revisions
)

internal fun normalizeAssistantRow(
    assistantMessages: List<MessageV2>,
    enabledPlatformsInChat: List<String>,
    chatId: Int
): List<MessageV2> {
    if (enabledPlatformsInChat.isEmpty()) return assistantMessages

    val consumedIndexes = mutableSetOf<Int>()
    val normalizedMessages = enabledPlatformsInChat.map { platformUid ->
        val matchedIndex = assistantMessages.indices.sortedByDescending { assistantMessages[it].isCombinedSynthesis() }.firstOrNull { index ->
            index !in consumedIndexes && assistantMessages[index].platformType == platformUid
        }

        if (matchedIndex == null) {
            createEmptyAssistantMessage(chatId, platformUid)
        } else {
            consumedIndexes += matchedIndex
            assistantMessages[matchedIndex]
        }
    }
    val overflowMessages = assistantMessages.filterIndexed { index, _ -> index !in consumedIndexes }

    return normalizedMessages + overflowMessages
}

internal fun ChatViewModel.GroupedMessages.withSavedFavorite(chatId: Int, messageId: Int, favorite: Boolean): ChatViewModel.GroupedMessages {
    if (chatId <= 0 || messageId <= 0) return this
    assistantMessages.forEachIndexed { turn, replies ->
        val slot = replies.indexOfFirst { it.chatId == chatId && it.id == messageId && it.platformType != null }
        if (slot >= 0) return updateAssistantSlot(this, turn, slot) { it.copy(isFavorite = favorite) }
    }
    return this
}

internal fun updateAssistantSlot(
    groupedMessages: ChatViewModel.GroupedMessages,
    turnIndex: Int,
    platformIndex: Int,
    transform: (MessageV2) -> MessageV2
): ChatViewModel.GroupedMessages {
    if (turnIndex !in groupedMessages.assistantMessages.indices) return groupedMessages

    val currentTurnMessages = groupedMessages.assistantMessages[turnIndex]
    if (platformIndex !in currentTurnMessages.indices) return groupedMessages

    val currentMessage = currentTurnMessages[platformIndex]
    val updatedMessage = transform(currentMessage)
    if (updatedMessage === currentMessage || updatedMessage == currentMessage) return groupedMessages

    val updatedTurnMessages = currentTurnMessages.toMutableList()
    updatedTurnMessages[platformIndex] = updatedMessage
    val updatedAssistantMessages = groupedMessages.assistantMessages.toMutableList()
    updatedAssistantMessages[turnIndex] = updatedTurnMessages

    return groupedMessages.copy(assistantMessages = updatedAssistantMessages)
}

internal fun shouldShowReplyLoadingIndicator(
    isActiveMessage: Boolean,
    loadingStates: List<ChatViewModel.LoadingState>
): Boolean = isActiveMessage && loadingStates.any { it == ChatViewModel.LoadingState.Loading }

internal fun hasAssistantProcessDetails(
    timeline: List<AssistantTimelineItem>,
    fallbackThoughts: String,
    hasToolEvents: Boolean
): Boolean {
    val hasTimelineDetails = timeline.any { item ->
        when (item.type) {
            AssistantTimelineItemType.THINKING -> !item.content.isNullOrBlank()
            AssistantTimelineItemType.TOOL -> true
            AssistantTimelineItemType.TEXT -> {
                val parsed = ThinkingParser.extractThinking(item.content.orEmpty())
                !parsed.thinking.isNullOrBlank()
            }
            AssistantTimelineItemType.NOTICE,
            AssistantTimelineItemType.LEGACY_ORDER -> false
        }
    }
    return hasTimelineDetails || fallbackThoughts.isNotBlank() || hasToolEvents
}
