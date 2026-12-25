package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent

/** State handles preserve live callback reads while each collector group has its own DEX method. */
internal class ChatScreenObservations(
    val conversation: Conversation,
    val composer: Composer,
    val research: Research,
    val decisions: Decisions
) {
    class Conversation(
        val chatRoom: State<dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2>,
        val agentRunsById: State<Map<String, AgentRun>>,
        val providerWaitDeadlines: State<Map<String, dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline>>,
        val featureSettings: State<dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings>,
        val chatToolConfig: State<dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig>,
        val hasOlderHistory: State<Boolean>,
        val hasNewerHistory: State<Boolean>,
        val latestHistoryJump: State<Int>,
        val groupedMessages: State<ChatViewModel.GroupedMessages>,
        val invocationDiagnostics: State<List<dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation>>,
        val isLoaded: State<Boolean>,
        val activeAgentRuns: State<Map<String, dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun>>,
        val runNoticesById: State<Map<String, List<ChatRunNotice>>>,
        val toolEventsByRun: State<Map<String, List<ToolEvent>>>,
        val indexStates: State<List<Int>>,
        val loadingStates: State<List<ChatViewModel.LoadingState>>,
        val pendingReplies: State<List<dev.chungjungsoo.gptmobile.data.chat.CompletedGeneration>>,
        val combinedFailures: State<List<CombinedProfileFailure>>,
        val reasoningRecoveries: State<Map<String, ReasoningRecoveryUiState>>
    )

    class Composer(
        val sendPreparation: State<Set<ChatViewModel.SendPreparation>>,
        val gatewayModelPreparation: State<Map<String, dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationState>>,
        val intelligencePreferenceReady: State<Boolean>,
        val intelligenceConversationIdentity: State<String>,
        val disabledPlatformUids: State<Set<String>>,
        val nextMessageProfileUid: State<String?>,
        val activePlatformUids: State<List<String>>,
        val chatPlatformModels: State<Map<String, String>>,
        val messageEditSession: State<ChatViewModel.MessageEditSession?>,
        val isSelectTextSheetOpen: State<Boolean>,
        val selectedAttachments: State<List<ChatAttachmentDraft>>,
        val pendingPrompts: State<List<dev.chungjungsoo.gptmobile.data.queue.PendingPrompt>>,
        val followUpProgress: State<Map<String, dev.chungjungsoo.gptmobile.data.queue.FollowUpProgress>>,
        val queuedPromptCount: State<Int>,
        val attachmentNotice: State<String?>,
        val needsLocalNetworkAccess: State<Boolean>,
        val appEnabledPlatforms: State<List<PlatformV2>>,
        val appAllPlatforms: State<List<PlatformV2>>,
        val gatewayWriteBlocker: State<String?>,
        val gatewayQueueState: State<dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedChatState?>
    )

    class Research(
        val debugMode: State<Boolean>,
        val debugMemorySources: State<Map<String, DebugMemorySource>>,
        val researchSessions: State<Map<String, dev.chungjungsoo.gptmobile.data.research.ResearchSession>>,
        val researchExecutions: State<Map<String, dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord>>,
        val researchControls: State<Map<String, dev.chungjungsoo.gptmobile.data.research.ResearchRootControl>>,
        val researchStorageRecovery: State<Map<String, dev.chungjungsoo.gptmobile.data.research.ResearchStorageProblem>>,
        val researchProfileStatistics: State<Map<String, List<dev.chungjungsoo.gptmobile.data.research.ResearchProfileStatistics>>>
    )

    class Decisions(
        val githubDecisions: State<List<dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision>>,
        val githubDecisionHistory: State<List<dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision>>,
        val githubWaiting: State<Set<String>>,
        val allInputRequests: State<List<dev.chungjungsoo.gptmobile.data.agent.tool.McpInputRequest>>,
        val allApprovals: State<List<dev.chungjungsoo.gptmobile.data.permissions.ToolApproval>>,
        val delegationRecoveryRequests: State<List<dev.chungjungsoo.gptmobile.data.agent.tool.DelegationRecoveryRequest>>,
        val freeToolConsent: State<ChatViewModel.FreeToolConsentRequest?>
    )
}

/** Collection keeps the screen's LifecycleOwner and the original initial values. */
@Composable
internal fun rememberChatScreenObservations(model: ChatViewModel): ChatScreenObservations = ChatScreenObservations(
    conversation = rememberChatConversationObservations(model),
    composer = rememberChatComposerObservations(model),
    research = rememberChatResearchObservations(model),
    decisions = rememberChatDecisionsObservations(model)
)

@Composable
private fun rememberChatConversationObservations(model: ChatViewModel): ChatScreenObservations.Conversation = ChatScreenObservations.Conversation(
    chatRoom = model.chatRoom.collectAsStateWithLifecycle(),
    agentRunsById = model.agentRunsById.collectAsStateWithLifecycle(),
    providerWaitDeadlines = model.providerWaitDeadlines.collectAsStateWithLifecycle(),
    featureSettings = model.featureSettings.collectAsStateWithLifecycle(),
    chatToolConfig = model.chatToolConfig.collectAsStateWithLifecycle(),
    hasOlderHistory = model.olderHistoryAvailable.collectAsStateWithLifecycle(),
    hasNewerHistory = model.newerHistoryAvailable.collectAsStateWithLifecycle(),
    latestHistoryJump = model.latestHistoryJump.collectAsStateWithLifecycle(),
    groupedMessages = model.conversationStructure.collectAsStateWithLifecycle(),
    invocationDiagnostics = model.invocationDiagnostics.collectAsStateWithLifecycle(),
    isLoaded = model.isLoaded.collectAsStateWithLifecycle(),
    activeAgentRuns = model.activeAgentRuns.collectAsStateWithLifecycle(),
    runNoticesById = model.runNoticesById.collectAsStateWithLifecycle(),
    toolEventsByRun = model.toolEventsByRun.collectAsStateWithLifecycle(),
    indexStates = model.indexStates.collectAsStateWithLifecycle(),
    loadingStates = model.loadingStates.collectAsStateWithLifecycle(),
    pendingReplies = model.pendingReplies.collectAsStateWithLifecycle(),
    combinedFailures = model.combinedFailures.collectAsStateWithLifecycle(),
    reasoningRecoveries = model.reasoningRecoveries.collectAsStateWithLifecycle()
)

@Composable
private fun rememberChatComposerObservations(model: ChatViewModel): ChatScreenObservations.Composer = ChatScreenObservations.Composer(
    sendPreparation = model.sendPreparation.collectAsStateWithLifecycle(),
    gatewayModelPreparation = model.gatewayModelPreparation.collectAsStateWithLifecycle(),
    intelligencePreferenceReady = model.voiceRoomReady.collectAsStateWithLifecycle(),
    intelligenceConversationIdentity = model.combinedConversationIdentity.collectAsStateWithLifecycle(),
    disabledPlatformUids = model.disabledPlatformUids.collectAsStateWithLifecycle(),
    nextMessageProfileUid = model.nextMessageProfileUid.collectAsStateWithLifecycle(),
    activePlatformUids = model.activePlatformUids.collectAsStateWithLifecycle(),
    chatPlatformModels = model.chatPlatformModels.collectAsStateWithLifecycle(),
    messageEditSession = model.messageEditSession.collectAsStateWithLifecycle(),
    isSelectTextSheetOpen = model.isSelectTextSheetOpen.collectAsStateWithLifecycle(),
    selectedAttachments = model.selectedAttachments.collectAsStateWithLifecycle(),
    pendingPrompts = model.pendingPrompts.collectAsStateWithLifecycle(),
    followUpProgress = model.followUpProgress.collectAsStateWithLifecycle(),
    queuedPromptCount = model.queuedPromptCount.collectAsStateWithLifecycle(),
    attachmentNotice = model.attachmentNotice.collectAsStateWithLifecycle(),
    needsLocalNetworkAccess = model.needsLocalNetworkAccess.collectAsStateWithLifecycle(),
    appEnabledPlatforms = model.enabledPlatformsInApp.collectAsStateWithLifecycle(),
    appAllPlatforms = model.platformsInApp.collectAsStateWithLifecycle(),
    gatewayWriteBlocker = model.gatewayWriteBlocker.collectAsStateWithLifecycle(),
    gatewayQueueState = model.gatewayQueueState.collectAsStateWithLifecycle()
)

@Composable
private fun rememberChatResearchObservations(model: ChatViewModel): ChatScreenObservations.Research = ChatScreenObservations.Research(
    debugMode = model.debugMode.collectAsStateWithLifecycle(),
    debugMemorySources = model.debugMemorySources.collectAsStateWithLifecycle(),
    researchSessions = model.researchSessions.collectAsStateWithLifecycle(),
    researchExecutions = model.researchExecutionState.collectAsStateWithLifecycle(),
    researchControls = model.researchRootControls.collectAsStateWithLifecycle(),
    researchStorageRecovery = model.researchStorageRecovery.collectAsStateWithLifecycle(),
    researchProfileStatistics = model.researchProfileStatistics.collectAsStateWithLifecycle()
)

@Composable
private fun rememberChatDecisionsObservations(model: ChatViewModel): ChatScreenObservations.Decisions = ChatScreenObservations.Decisions(
    githubDecisions = model.githubDecisions.collectAsStateWithLifecycle(),
    githubDecisionHistory = model.githubDecisionHistory.collectAsStateWithLifecycle(),
    githubWaiting = model.waitingGitHubDecisions.collectAsStateWithLifecycle(),
    allInputRequests = model.pendingMcpInput.collectAsStateWithLifecycle(),
    allApprovals = model.pendingToolApprovals.collectAsStateWithLifecycle(emptyList()),
    delegationRecoveryRequests = model.pendingDelegationRecovery.collectAsStateWithLifecycle(),
    freeToolConsent = model.pendingFreeToolConsent.collectAsStateWithLifecycle()
)
