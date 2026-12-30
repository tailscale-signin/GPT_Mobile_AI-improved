package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider.getUriForFile
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.context.GatewayModelPreparationState
import dev.chungjungsoo.gptmobile.data.conversation.highlightEditIndex
import dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedManifest
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedSources
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveThoughts
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected
import dev.chungjungsoo.gptmobile.data.database.entity.isUltraPrompt
import dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationOwner
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticContentMode
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportScope
import dev.chungjungsoo.gptmobile.data.diagnostics.ForensicExportConsent
import dev.chungjungsoo.gptmobile.data.diagnostics.UiOperationContext
import dev.chungjungsoo.gptmobile.data.model.ProfileColorIdentity
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.model.excludesMemory
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjector
import dev.chungjungsoo.gptmobile.data.privacy.effectivePrivacyProtectedValues
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueueBlockerKind
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedState
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet as ModalBottomSheet
import dev.chungjungsoo.gptmobile.presentation.common.GatewayQueueUi
import dev.chungjungsoo.gptmobile.presentation.common.GlassBackdropBox
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.diagnosticFrameTiming
import dev.chungjungsoo.gptmobile.presentation.ui.mesh.MeshSession
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchTheme
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubAwareChatScaffold
import dev.chungjungsoo.gptmobile.presentation.ui.setting.rememberStandaloneGitHubHeader
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioLaunch
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioSession
import dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalHybridMicrophone
import dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalSpokenMessage
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceFollowButton
import dev.chungjungsoo.gptmobile.presentation.ui.voice.rememberVoiceScrollOwner
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceIdentity
import dev.chungjungsoo.gptmobile.studio.privateStudio
import dev.chungjungsoo.gptmobile.util.isAssistantErrorMessage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

internal val LocalGitHubFadeProfile = androidx.compose.runtime.staticCompositionLocalOf { GitHubFadeProfile.ADAPTIVE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    chatViewModel: ChatViewModel? = null,
    onBackAction: () -> Unit,
    onNavigateToLocalModels: () -> Unit = {},
    onReviewEvidenceAccess: () -> Unit = {},
    onProfileSettings: (String) -> Unit = {},
    onOpenConversation: (Int, Boolean) -> Unit = { _, _ -> },
    onInspectContext: ((Int, String) -> Unit)? = null,
    showTopBar: Boolean = true,
    embeddedHeaderHeight: Dp = 0.dp,
    embeddedHeaderExpansion: Float = 0f,
    allowResearchPanels: Boolean = true,
    exportRequestedForChatId: Int? = null,
    onExportHandled: () -> Unit = {},
    bottomInteractionContent: (@Composable () -> Unit)? = null,
    onManageProfiles: () -> Unit = {},
    onNewChat: (() -> Unit)? = null,
    onNewPrivateChat: (() -> Unit)? = null,
    onNewResearch: (() -> Unit)? = null,
    onOpenBatch: (() -> Unit)? = null
) {
    val owner = chatViewModelOwner() ?: return
    val model = chatViewModel ?: hiltViewModel<ChatViewModel>(owner)
    // Resolve both sessions here. The transcript can recompose separately during a pop.
    val studio = hiltViewModel<StudioSession>(owner, key = "studio-chat-" + System.identityHashCode(model))
    val mesh = hiltViewModel<MeshSession>(owner, key = "mesh-chat-" + System.identityHashCode(model))
    val mediaPreview = rememberChatMediaPreview(model.chatRoom, model::addSelectedFile, model::notifyAttachmentCopyFailed)
    val chartDraft: (String) -> Unit = model.question::appendChartQuestion
    // An unknown setting counts as private until the conversation has loaded.
    val ephemeralCharts by remember(model) {
        model.chatRoom.map { it.ephemeralCharts() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = true)
    val privateChat by remember(model) {
        model.chatRoom.map { it.privacyModeLocked || it.privacyModeEnabled }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = true)
    val sourcePins = rememberSourcePins(model)
    CompositionLocalProvider(
        LocalSourcePins provides sourcePins,
        LocalWebRefinement provides model::refineWebSources,
        LocalUniversalProgressInHeader provides false,
        LocalPrivateChat provides privateChat,
        LocalEphemeralCharts provides ephemeralCharts,
        LocalChatMediaPreview provides mediaPreview,
        LocalChatPhotoActions provides remember(model, onNavigateToLocalModels) {
            ChatPhotoActions(
                destination = model.photoDestination,
                reuse = model::reuseChatPhoto,
                analyze = model::analyzeChatPhoto,
                insert = model::insertChatPhotoText,
                setup = onNavigateToLocalModels
            )
        },
        LocalConversationSearchTarget provides model.searchTarget,
        LocalArtifactComposer provides model.question,
        LocalChartQuestion provides chartDraft
    ) {
        PreviewTimelineHost(model) {
            ConversationViewport { viewportWidth, viewportHeight ->
                ChatScreenContent(
                    chatViewModel = model,
                    studio = studio,
                    mesh = mesh,
                    onBackAction = onBackAction,
                    onNavigateToLocalModels = onNavigateToLocalModels,
                    onReviewEvidenceAccess = onReviewEvidenceAccess,
                    onProfileSettings = onProfileSettings,
                    onOpenConversation = onOpenConversation,
                    onInspectContext = onInspectContext,
                    showTopBar = showTopBar,
                    embeddedHeaderHeight = embeddedHeaderHeight,
                    embeddedHeaderExpansion = embeddedHeaderExpansion,
                    allowResearchPanels = allowResearchPanels,
                    exportRequestedForChatId = exportRequestedForChatId,
                    onExportHandled = onExportHandled,
                    bottomInteractionContent = bottomInteractionContent,
                    onManageProfiles = onManageProfiles,
                    onNewChat = onNewChat,
                    onNewPrivateChat = onNewPrivateChat,
                    onNewResearch = onNewResearch,
                    onOpenBatch = onOpenBatch,
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight
                )
            }
        }
    }
}

private fun hasCompletedGitHubAnswer(replies: List<MessageV2>, runs: Map<String, AgentRun>): Boolean = replies.any { reply ->
    reply.currentRunId?.let(runs::get)?.status == AgentRunStatus.COMPLETED &&
        dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.hasAnswer(reply.effectiveContent()) &&
        !gitHubResponsePresentation(reply.effectiveContent(), reply.effectiveTimeline()).progressOnly
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatScreenContent(
    chatViewModel: ChatViewModel,
    studio: StudioSession,
    mesh: MeshSession,
    onBackAction: () -> Unit,
    onNavigateToLocalModels: () -> Unit = {},
    onReviewEvidenceAccess: () -> Unit = {},
    onProfileSettings: (String) -> Unit = {},
    onOpenConversation: (Int, Boolean) -> Unit = { _, _ -> },
    onInspectContext: ((Int, String) -> Unit)? = null,
    showTopBar: Boolean = true,
    embeddedHeaderHeight: Dp,
    embeddedHeaderExpansion: Float,
    allowResearchPanels: Boolean,
    exportRequestedForChatId: Int?,
    onExportHandled: () -> Unit,
    bottomInteractionContent: (@Composable () -> Unit)?,
    onManageProfiles: () -> Unit,
    onNewChat: (() -> Unit)?,
    onNewPrivateChat: (() -> Unit)?,
    onNewResearch: (() -> Unit)?,
    onOpenBatch: (() -> Unit)?,
    viewportWidth: Dp,
    viewportHeight: Dp
) {
    val startup = rememberChatStartupExperience(chatViewModel, onOpenBatch)
    val observations = rememberChatScreenObservations(chatViewModel)
    val voiceControls = dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoiceMessageControls.current
    val debugMode by observations.research.debugMode
    val chatRoom by observations.conversation.chatRoom
    dev.chungjungsoo.gptmobile.presentation.common.PrivateConversationScreenProtection(chatRoom.id, chatRoom.privacyModeLocked)
    val agentRunsById by observations.conversation.agentRunsById
    val providerWaitDeadlines by observations.conversation.providerWaitDeadlines
    val featureSettings by observations.conversation.featureSettings
    val chatToolConfig by observations.conversation.chatToolConfig
    val sendPreparation by observations.composer.sendPreparation
    val gatewayModelPreparation by observations.composer.gatewayModelPreparation
    val githubContextForLinks = chatToolConfig.github
    var githubLinkOrigin by remember(githubContextForLinks) { mutableStateOf<String?>(null) }
    LaunchedEffect(githubContextForLinks) {
        githubLinkOrigin = githubContextForLinks?.let { chatViewModel.gitHubWebOrigin(it.connectionUid) } ?: "https://github.com"
    }
    val githubResponseLinkContext = remember(githubContextForLinks, githubLinkOrigin) {
        val github = githubContextForLinks
        val origin = githubLinkOrigin
        if (github == null || origin == null) null else GitHubAssistantReferenceContext(github.owner, github.repo, origin, github.ref)
    }
    val snackbarHost = rememberChatSnackbarHost(chatRoom)
    ChatScreenLifecycleEffects(chatViewModel, snackbarHost, onOpenConversation)
    val allInputRequests by observations.decisions.allInputRequests
    val allApprovals by observations.decisions.allApprovals
    val pendingInteractions = chatPendingInteractions(chatRoom.id, agentRunsById, allApprovals, allInputRequests)
    val inputRequests = pendingInteractions.inputRequests
    val approvals = pendingInteractions.approvals
    val delegationRecoveryRequests by observations.decisions.delegationRecoveryRequests
    val runAnswers by chatViewModel.runQuestionAnswers.collectAsStateWithLifecycle()
    val runQuestionsByMessage = remember(chatRoom.id, agentRunsById, pendingInteractions, delegationRecoveryRequests, runAnswers) {
        runQuestions(chatRoom.id, agentRunsById, pendingInteractions, delegationRecoveryRequests, runAnswers)
    }
    val freeToolConsent by observations.decisions.freeToolConsent
    val combinedFailures by observations.conversation.combinedFailures
    val reasoningRecoveries by observations.conversation.reasoningRecoveries
    val billingUriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val openProfileBilling: (String) -> Unit = { uid ->
        chatViewModel.billingUrlForProfile(uid)?.let { url -> runCatching { billingUriHandler.openUri(url) } }
    }
    ChatPendingDialogs(
        debugMode = debugMode,
        chatViewModel = chatViewModel,
        chatId = chatRoom.id,
        githubEnabled = chatToolConfig.github != null,
        inputRequests = inputRequests,
        approvals = approvals,
        delegationRecoveryRequests = delegationRecoveryRequests,
        freeToolConsent = freeToolConsent,
        combinedFailures = combinedFailures,
        reasoningRecoveries = reasoningRecoveries,
        openProfileBilling = openProfileBilling,
        gatewayModelPreparation = gatewayModelPreparation,
        profileAttributionColors = featureSettings.profileAttributionColors,
        onProfileSettings = onProfileSettings
    )
    val focusManager = LocalFocusManager.current
    val systemChatMargin = 16.dp
    val maximumUserChatBubbleWidth = (viewportWidth - systemChatMargin).coerceAtLeast(0.dp) * 0.8F
    val maximumOpponentChatBubbleWidth = (viewportWidth - systemChatMargin).coerceAtLeast(0.dp)
    val hasOlderHistory by observations.conversation.hasOlderHistory
    val hasNewerHistory by observations.conversation.hasNewerHistory
    val latestHistoryJump by observations.conversation.latestHistoryJump
    val groupedMessages by observations.conversation.groupedMessages
    val invocationDiagnostics by chatViewModel.conversationUsage.collectAsStateWithLifecycle()
    val invocationsByRun = remember(invocationDiagnostics) { invocationDiagnostics.groupBy { it.parentRunId } }
    val runsByTurn = remember(agentRunsById) { agentRunsById.values.groupBy { it.userMessageId } }
    val hasTargetMessage = chatViewModel.targetMessageId > 0
    val hasTargetAssistant = hasTargetAssistantMessage(groupedMessages.assistantMessages, chatViewModel.targetMessageId)
    var revealedArchivedTurns by rememberSaveable(chatRoom.id) { mutableIntStateOf(0) }
    val shouldCollapseHistory = featureSettings.archiveOlderAssistantReplies &&
        !hasTargetMessage &&
        groupedMessages.userMessages.size > RECENT_EXPANDED_TURNS
    val firstVisibleTurn = if (shouldCollapseHistory) {
        (groupedMessages.userMessages.size - RECENT_EXPANDED_TURNS - revealedArchivedTurns).coerceAtLeast(0)
    } else {
        0
    }
    val hiddenTurnCount = firstVisibleTurn
    val visibleTurnCount = groupedMessages.userMessages.size - firstVisibleTurn
    val visibleUserMessages = remember(groupedMessages.userMessages, firstVisibleTurn) {
        groupedMessages.userMessages.drop(firstVisibleTurn)
    }
    val latestUltraIndex = remember(visibleUserMessages, hasNewerHistory) {
        if (hasNewerHistory) -1 else visibleUserMessages.indexOfLast { it.isUltraPrompt() }
    }
    val historyHeaderCount = (if (hiddenTurnCount > 0) 1 else 0) + (if (hasOlderHistory) 1 else 0)
    // Existing expanded/retained turn counts, not a claim about viewport visibility.
    val transcriptTiming = remember(visibleTurnCount, groupedMessages.userMessages.size) {
        Modifier.diagnosticFrameTiming(
            CombinedOperationOwner(
                screen = "Chat",
                uiContext = UiOperationContext("Transcript", itemCount = visibleTurnCount, retainedItemCount = groupedMessages.userMessages.size)
            )
        )
    }
    val listState = rememberChatListState(
        messageCount = visibleTurnCount + historyHeaderCount,
        hasTargetMessage = hasTargetMessage
    )
    // Layout offsets change on every scroll/animation frame. Only a viewport
    // resize changes the reserved height; avoid invalidating long answer rows.
    val listPresence = remember(listState) { ChatListPresence() }
    val transcriptViewportHeight by remember(listState) {
        derivedStateOf { listState.layoutInfo.viewportSize.height }
    }
    val isUserDragging by listState.interactionSource.collectIsDraggedAsState()
    var isFollowingBottom by remember { mutableStateOf(!hasTargetMessage) }
    var isHoldingEntryCenter by remember { mutableStateOf(hasTargetMessage) }
    var isModelTabPositionLocked by remember { mutableStateOf(false) }
    var entryPositioned by remember { mutableStateOf(false) }
    var targetResponseOffset by remember(chatViewModel.targetMessageId) { mutableStateOf<Int?>(null) }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var showExportOptions by remember { mutableStateOf(false) }
    LaunchedEffect(exportRequestedForChatId, chatRoom.id) {
        if (exportRequestedForChatId != null && exportRequestedForChatId == chatRoom.id && chatRoom.id > 0) {
            showExportOptions = true
            onExportHandled()
        }
    }
    var showProfileManagement by rememberSaveable { mutableStateOf(false) }
    ChatAvailabilityNotices(chatViewModel) { showProfileManagement = true }
    var showStatistics by rememberSaveable(chatRoom.id) { mutableStateOf(false) }
    var showOutline by rememberSaveable { mutableStateOf(false) }
    var pendingJumpKey by rememberSaveable { mutableStateOf<String?>(null) }
    val isLoaded by observations.conversation.isLoaded
    val intelligencePreferenceReady by observations.composer.intelligencePreferenceReady
    val intelligenceConversationIdentity by observations.composer.intelligenceConversationIdentity
    val composerDiagnostics = rememberComposerInputDiagnostics(chatViewModel.question)
    val activeAgentRuns by observations.conversation.activeAgentRuns
    val runNoticesById by observations.conversation.runNoticesById
    val toolEventsByRun by observations.conversation.toolEventsByRun
    val indexStates by observations.conversation.indexStates
    val loadingStates by observations.conversation.loadingStates

    val pendingReplies by observations.conversation.pendingReplies
    var dismissedRecovery by rememberSaveable(chatRoom.id) { mutableStateOf<String?>(null) }
    val recoveryTurn = groupedMessages.assistantMessages.lastIndex
    val blockedResponse = groupedMessages.assistantMessages.lastOrNull()?.withIndex()?.firstOrNull { (_, message) ->
        message.currentRunId != null && message.timeline.any { it.recoveryBlock?.generationId == message.currentRunId }
    }
    val recoveryBlock = blockedResponse?.value?.let { message -> message.timeline.lastOrNull { it.recoveryBlock?.generationId == message.currentRunId }?.recoveryBlock }
    val recoveryKey = recoveryBlock?.let { "${it.generationId}:${it.fingerprint}" }
    var showRecoveryDetails by rememberSaveable(recoveryKey) { mutableStateOf(false) }
    if (showRecoveryDetails && recoveryBlock != null && recoveryKey != dismissedRecovery && blockedResponse != null && loadingStates.none { it == ChatViewModel.LoadingState.Loading }) {
        EvidenceRecoveryDialog(
            recoveryBlock,
            onDismiss = { dismissedRecovery = recoveryKey },
            onReviewAccess = onReviewEvidenceAccess,
            onRetry = {
                dismissedRecovery = recoveryKey
                chatViewModel.retryChat(recoveryTurn, blockedResponse.index)
            },
            onWithoutEvidence = {
                dismissedRecovery = recoveryKey
                chatViewModel.retryWithoutSavedEvidence(recoveryTurn, blockedResponse.index)
            }
        )
    }
    val disabledPlatformUids by observations.composer.disabledPlatformUids
    val nextMessageProfileUid by observations.composer.nextMessageProfileUid
    val activePlatformUids by observations.composer.activePlatformUids
    val chatPlatformModels by observations.composer.chatPlatformModels
    val activePlatformUidSet = remember(activePlatformUids) { activePlatformUids.toSet() }
    val messageEditSession by observations.composer.messageEditSession
    val isSelectTextSheetOpen by observations.composer.isSelectTextSheetOpen
    val selectedAttachments by observations.composer.selectedAttachments
    val pendingPrompts by observations.composer.pendingPrompts
    var inspectingQueue by remember(chatRoom.id) { mutableStateOf(false) }
    val queueOpen = inspectingQueue && pendingPrompts.isNotEmpty()
    val followUpProgress by observations.composer.followUpProgress
    val queuedPromptCount by observations.composer.queuedPromptCount
    val attachmentNotice by observations.composer.attachmentNotice
    var inspectedWorkflow by remember(chatRoom.id) { mutableStateOf<dev.chungjungsoo.gptmobile.data.database.entity.AgentRun?>(null) }
    ChatSavedWorkflowInspectionDialog(chatViewModel, inspectedWorkflow, agentRunsById, chatRoom.id) { inspectedWorkflow = null }
    ChatQueuedJobInspectionDialog(chatViewModel)
    val appEnabledPlatforms by observations.composer.appEnabledPlatforms
    val appAllPlatforms by observations.composer.appAllPlatforms
    LaunchedEffect(chatRoom.id, appAllPlatforms, groupedMessages.userMessages.size, groupedMessages.assistantMessages.size) { chatViewModel.resumeBranchIfReady() }
    val gatewayWriteBlocker by observations.composer.gatewayWriteBlocker
    val gatewayQueueState by observations.composer.gatewayQueueState
    val githubDecisions by observations.decisions.githubDecisions
    val githubDecisionHistory by observations.decisions.githubDecisionHistory
    val githubWaiting by observations.decisions.githubWaiting
    ChatGatewayConversationEffects(chatViewModel, chatRoom.id, chatRoom.isTemporary, chatToolConfig.github != null)
    val githubDecisionScope = chatToolConfig.github?.let(dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions::workspaceKey)
    val (visibleGitHubDecisions, choicesByMessage) = rememberChatDecisions(
        chatViewModel,
        chatRoom.id,
        githubDecisionScope,
        featureSettings.conversationIdentities[chatRoom.id],
        groupedMessages.userMessages,
        githubDecisions,
        githubDecisionHistory
    )
    val (designRuns, designResponses) = rememberDesignTracking(chatRoom.id, groupedMessages.userMessages, groupedMessages.assistantMessages, agentRunsById)
    val nativeDecisions = LocalGitHubNativeDecisions.current
    val turnDecisions = rememberGitHubTurnDecisions(nativeDecisions, groupedMessages.userMessages, pendingPrompts)
    var reopenChoice by remember(chatRoom.id, githubDecisionScope) { mutableStateOf<Pair<String, Int>?>(null) }
    val showResearchPanels = researchPanelsVisible(allowResearchPanels, chatToolConfig)
    val context = LocalContext.current
    val (researchLandingCandidate, allowResearchArchive, openResearchLibrary) = rememberChatResearchEntry(
        chatViewModel,
        observations,
        startup,
        showTopBar,
        allowResearchPanels,
        showResearchPanels,
        onNewResearch,
        onNewChat
    )
    val debugMemorySources by observations.research.debugMemorySources
    val researchSessions by observations.research.researchSessions
    val researchExecutions by observations.research.researchExecutions
    val researchControls by observations.research.researchControls
    val researchStorageRecovery by observations.research.researchStorageRecovery
    val researchStorageProblems = remember(researchStorageRecovery, chatRoom.id) { researchStorageRecovery.values.filter { it.chatId == chatRoom.id } }
    ChatResearchReviewDialogs(chatViewModel, chatRoom.id)
    val researchProfileStatistics by observations.research.researchProfileStatistics
    LaunchedEffect(chatRoom.id) { chatViewModel.loadResearchHistory(chatRoom.id) }
    val enabledPlatformLookup = remember(appAllPlatforms) { appAllPlatforms.associateBy { it.uid } }
    val enabledProfileUids = remember(appEnabledPlatforms) { appEnabledPlatforms.mapTo(mutableSetOf()) { it.uid } }
    val canUseChat = gatewayWriteBlocker == null && activePlatformUids.isNotEmpty() && activePlatformUids.all { it in enabledProfileUids }
    val gitHubCompositionTiming = dev.chungjungsoo.gptmobile.presentation.ui.setting.LocalGitHubCompositionTiming.current
    val isIdle = loadingStates.all { it == ChatViewModel.LoadingState.Idle }
    fun stopGeneration() {
        voiceControls?.stop?.invoke()
        chatViewModel.cancelActiveRuns()
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        val release = dev.chungjungsoo.gptmobile.data.diagnostics.FrameTimingRecorder.screen("Chat")
        onDispose { release() }
    }
    val lastMessageIndex = groupedMessages.userMessages.lastIndex
    val newestPromptKey = groupedMessages.userMessages.lastOrNull()?.let { chatMessagePairKey(it, lastMessageIndex) }
    val githubPromptMode = chatToolConfig.github != null
    val (activeGitHubResponse, githubResponseStarting, pendingGitHubInput, awaitingGitHubTurn) = gitHubTurnPresentation(
        userMessages = groupedMessages.userMessages,
        assistantMessages = groupedMessages.assistantMessages,
        agentRunsById = agentRunsById,
        activeRunIds = activeAgentRuns.keys,
        isIdle = isIdle,
        nativeApproval = LocalGitHubTurnApproval.current,
        approvals = approvals,
        inputRequests = inputRequests,
        visibleDecisions = visibleGitHubDecisions,
        githubPromptMode = githubPromptMode,
        conversationMode = chatRoom.conversationMode
    )
    var observedPromptKey by rememberSaveable(chatRoom.id) { mutableStateOf<String?>(null) }
    var promptTrackingReady by rememberSaveable(chatRoom.id) { mutableStateOf(false) }
    var anchoredPromptKey by rememberSaveable(chatRoom.id) { mutableStateOf<String?>(null) }
    var githubScrollMode by rememberSaveable(chatRoom.id) { mutableStateOf(if (hasTargetMessage) GitHubScrollMode.USER_HISTORY else GitHubScrollMode.FOLLOW_BOTTOM) }
    var promptAnchorRevision by remember(chatRoom.id) { mutableIntStateOf(0) }
    val promptDensity = LocalDensity.current
    val stableWindowHeight = rememberChatWindowHeight()
    val standaloneHeader = rememberStandaloneGitHubHeader(showTopBar, startup.visible, githubDecisionScope, chatRoom.id)
    var regularHeaderExpanded by rememberSaveable(chatRoom.id) { mutableStateOf(false) }
    val chatHeaderExpanded = standaloneHeader?.expanded ?: regularHeaderExpanded
    val chatHeaderExpansion by animateFloatAsState(
        targetValue = if (chatHeaderExpanded) 1f else 0f,
        animationSpec = tween(280),
        label = "Universal chat header fade"
    )
    val renderedLines = remember(chatRoom.id, newestPromptKey) { GitHubRenderedLines() }
    val touchSlop = androidx.compose.ui.platform.LocalViewConfiguration.current.touchSlop
    val promptAnchor = remember(chatRoom.id, touchSlop) { GitHubPromptAnchor(touchSlop, githubScrollMode) }
    LaunchedEffect(isLoaded, newestPromptKey, chatToolConfig.github != null) {
        if (!isLoaded) return@LaunchedEffect
        if (!hasNewerHistory && chatToolConfig.github != null && promptTrackingReady && newestPromptKey != null && newestPromptKey != observedPromptKey) {
            anchoredPromptKey = newestPromptKey
            promptAnchor.followBottom()
            githubScrollMode = promptAnchor.mode
            promptAnchorRevision++
            isFollowingBottom = false
            isHoldingEntryCenter = false
            isModelTabPositionLocked = false
        }
        observedPromptKey = newestPromptKey
        promptTrackingReady = true
    }
    val combinedChat = chatRoom.conversationMode == ConversationMode.COMBINED
    var multiChatTabsVisible by rememberSaveable(chatRoom.id) { mutableStateOf(true) }
    var structureEnabled by rememberSaveable(chatRoom.id) { mutableStateOf(false) }
    val structureProgress = if (combinedChat) {
        androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (structureEnabled) 1f else 0f,
            animationSpec = tween(STRUCTURE_DURATION_MS),
            label = "Combined source structure"
        )
    } else {
        null
    }
    var inspectedCombinedTurn by rememberSaveable(chatRoom.id) { mutableStateOf<String?>(null) }
    var inspectedCombinedProfileUid by rememberSaveable(chatRoom.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(activePlatformUids, inspectedCombinedProfileUid) {
        if (inspectedCombinedProfileUid != null && inspectedCombinedProfileUid !in activePlatformUids && inspectedCombinedProfileUid != chatViewModel.searchTarget.sourceUid) {
            inspectedCombinedProfileUid = null
            inspectedCombinedTurn = null
        }
    }
    var combinedTargetSelected by rememberSaveable(chatRoom.id, chatViewModel.targetMessageId) { mutableStateOf(false) }
    LaunchedEffect(isLoaded, hasTargetAssistant) {
        if (isLoaded && hasTargetAssistant && !combinedTargetSelected) {
            if (chatRoom.conversationMode == ConversationMode.COMBINED) {
                val turnIndex = groupedMessages.assistantMessages.indexOfFirst { responses ->
                    responses.any { it.id == chatViewModel.targetMessageId }
                }
                val replies = groupedMessages.assistantMessages.getOrNull(turnIndex).orEmpty()
                val target = replies.firstOrNull { it.id == chatViewModel.targetMessageId }
                val question = groupedMessages.userMessages.getOrNull(turnIndex)
                if (target != null &&
                    question != null &&
                    primaryPhotoReplyIndex(question, replies) == null &&
                    (!target.isCombinedSynthesis() || chatViewModel.searchTarget.sourceUid.isNotBlank())
                ) {
                    structureEnabled = true
                    inspectedCombinedTurn = chatMessagePairKey(question, turnIndex)
                    inspectedCombinedProfileUid = chatViewModel.searchTarget.sourceUid.takeIf(String::isNotBlank) ?: target.platformType
                }
            }
            combinedTargetSelected = true
        }
    }
    val inspectedTurnIndex = groupedMessages.userMessages.withIndex().indexOfFirst { (index, message) ->
        chatMessagePairKey(message, index) == inspectedCombinedTurn
    }
    val inspectableProfiles = if (inspectedCombinedProfileUid != null) {
        rememberCombinedResponseProfiles(
            responses = groupedMessages.assistantMessages.getOrNull(inspectedTurnIndex).orEmpty(),
            platformUids = chatViewModel.enabledPlatformsInChat,
            profileNames = emptyMap(),
            participatingUids = activePlatformUids.toSet() - disabledPlatformUids,
            preparing = inspectedTurnIndex == lastMessageIndex && !isIdle,
            runsById = agentRunsById
        )
    } else {
        emptyList()
    }
    val inspectingCombinedSource = chatRoom.conversationMode == ConversationMode.COMBINED &&
        inspectableProfiles.any { it.uid == inspectedCombinedProfileUid }
    val backFade = dev.chungjungsoo.gptmobile.presentation.common.rememberBackFade()
    val onBackFromChat: () -> Unit = {
        if (inspectingCombinedSource) {
            backFade.fade {
                inspectedCombinedTurn = null
                inspectedCombinedProfileUid = null
            }
        } else {
            chatViewModel.leaveConversation(onBackAction)
        }
    }
    if (showTopBar) androidx.activity.compose.BackHandler(onBack = onBackFromChat)
    var previousMessageCount by rememberSaveable { mutableIntStateOf(groupedMessages.userMessages.size) }
    var previousLastUserId by rememberSaveable { mutableStateOf(groupedMessages.userMessages.lastOrNull()?.id) }
    var missingAttachment by remember(chatViewModel, chatRoom.id, githubDecisionScope, selectedAttachments) {
        mutableStateOf<GitHubAttachmentReminder?>(null)
    }
    missingAttachment?.let { reminder ->
        LaunchedEffect(reminder) {
            snapshotFlow { chatViewModel.question.text.toString() }.first { it != reminder.draft }
            if (missingAttachment === reminder) missingAttachment = null
        }
    }
    fun submitQuestion() {
        val voice = voiceControls != null
        val reminder = chatViewModel.missingGitHubAttachment(voice)
        missingAttachment = reminder
        if (reminder == null) chatViewModel.requestComposerSend(voice)
    }
    val submitWithPlugins = rememberPluginAwareSubmission(chatViewModel, ::submitQuestion, onProfileSettings)
    val submitWithPermissions = rememberChatQuestionSubmission(
        chatViewModel,
        observations.composer.needsLocalNetworkAccess,
        confirmPhotoRecipients(selectedAttachments, submitWithPlugins)
    )

    val scope = rememberCoroutineScope()
    var requestingBackground by remember(chatRoom.id) { mutableStateOf(false) }
    val backgroundResearch: (String) -> Unit = { rootWorkId ->
        if (chatRoom.isTemporary) {
            Toast.makeText(context, "Keep this temporary chat open while research runs.", Toast.LENGTH_LONG).show()
        } else if (!requestingBackground) {
            val owner = chatRoom.id
            requestingBackground = true
            scope.launch {
                try {
                    val reason = dev.chungjungsoo.gptmobile.presentation.service.AgentRunForegroundService.requestResearchBackground(context, rootWorkId)
                    val current = chatViewModel.chatRoom.value
                    if (current.id == owner && !current.isTemporary) {
                        val status = if (current.privacyModeLocked || current.privacyModeEnabled) "Research running in background." else "Research running in background. Find results in Library."
                        Toast.makeText(context, reason ?: status, Toast.LENGTH_LONG).show()
                        if (reason == null) chatViewModel.leaveConversation(onBackAction)
                    }
                } finally {
                    requestingBackground = false
                }
            }
        }
    }
    LaunchedEffect(pendingJumpKey, firstVisibleTurn, historyHeaderCount) {
        val key = pendingJumpKey ?: return@LaunchedEffect
        val index = groupedMessages.userMessages.withIndex().firstOrNull { (turn, message) -> chatMessagePairKey(message, turn) == key }?.index ?: -1
        if (index >= firstVisibleTurn) {
            if (githubPromptMode) {
                promptAnchor.detach()
                githubScrollMode = promptAnchor.mode
                isFollowingBottom = false
            }
            snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it >= visibleTurnCount + historyHeaderCount }
            listState.animateToGitHubPrompt(index - firstVisibleTurn + historyHeaderCount, animate = featureSettings.responseAnimation)
        }
        pendingJumpKey = null
    }
    if (showExportOptions) {
        val exportOwner = chatRoom.diagnosticScope()
        key(exportOwner, debugMode) {
            ChatExportOptionsDialog(
                chatViewModel = chatViewModel,
                owner = exportOwner,
                debugMode = debugMode && exportOwner.chatId > 0,
                includeUserMessages = chatToolConfig.github != null,
                context = context,
                exportScope = scope,
                onDismiss = { showExportOptions = false }
            )
        }
    }

    LaunchedEffect(isLoaded, groupedMessages.userMessages.size, visibleTurnCount, historyHeaderCount, combinedTargetSelected) {
        if (!isLoaded || entryPositioned || groupedMessages.userMessages.isEmpty()) return@LaunchedEffect
        if (hasTargetAssistant && !combinedTargetSelected) return@LaunchedEffect
        // The first measured layout can still contain the previous loading state.
        val expectedItemCount = visibleTurnCount + historyHeaderCount + 1
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it >= expectedItemCount }
        val targetTurn = groupedMessages.userMessages.indices.firstOrNull { turn ->
            groupedMessages.userMessages[turn].id == chatViewModel.targetMessageId ||
                groupedMessages.assistantMessages.getOrNull(turn)?.any { it.id == chatViewModel.targetMessageId } == true
        }
        if (hasTargetMessage && targetTurn != null) {
            isFollowingBottom = false
            val targetIndex = groupedMessages.assistantMessages.getOrNull(targetTurn).orEmpty()
                .indexOfFirst { it.id == chatViewModel.targetMessageId }
            if (targetIndex >= 0) chatViewModel.updateChatPlatformIndex(targetTurn, targetIndex)
            val itemIndex = targetTurn - firstVisibleTurn + historyHeaderCount
            listState.scrollToConversationEntry(itemIndex)
            if (targetIndex >= 0) {
                // A missing measurement must never leave the conversation invisible.
                val responseOffset = kotlinx.coroutines.withTimeoutOrNull(1_000L) {
                    snapshotFlow { targetResponseOffset }.filterNotNull().first()
                }
                if (responseOffset != null) listState.scrollToConversationEntry(itemIndex, responseOffset, centerResponse = featureSettings.centerUnread)
            }
        } else {
            // Explicitly override a restored list position on each conversation entry.
            listState.scrollToConversationEntry()
            isFollowingBottom = true
        }
        entryPositioned = true
    }

    LaunchedEffect(isUserDragging) {
        if (isUserDragging) isHoldingEntryCenter = false
    }

    LaunchedEffect(entryPositioned, isHoldingEntryCenter, hasTargetAssistant) {
        if (githubPromptMode || !entryPositioned || !isHoldingEntryCenter || !hasTargetAssistant) return@LaunchedEffect
        val targetTurn = groupedMessages.assistantMessages.indexOfFirst { responses -> responses.any { it.id == chatViewModel.targetMessageId } }
        val itemIndex = targetTurn - firstVisibleTurn + historyHeaderCount
        // The composer can shrink after entering a combined profile. Keep the
        // response centered as that animation finishes, until the user scrolls.
        snapshotFlow { Triple(listState.layoutInfo.beforeContentPadding, listState.layoutInfo.afterContentPadding, targetResponseOffset) }
            .distinctUntilChanged()
            .collect { (_, _, offset) ->
                if (offset != null) listState.scrollToConversationEntry(itemIndex, offset, centerResponse = featureSettings.centerUnread)
            }
    }

    LaunchedEffect(isUserDragging) {
        if (isModelTabPositionLocked && isUserDragging) isModelTabPositionLocked = false
    }

    LaunchedEffect(groupedMessages.userMessages.size) {
        val currentCount = groupedMessages.userMessages.size
        val lastUserId = groupedMessages.userMessages.lastOrNull()?.id
        if (!hasNewerHistory && lastUserId != previousLastUserId && currentCount > previousMessageCount && entryPositioned && chatToolConfig.github == null) {
            isHoldingEntryCenter = false
            isModelTabPositionLocked = false
            isFollowingBottom = featureSettings.readingComfort.followWhileGenerating
        }
        previousLastUserId = lastUserId
        previousMessageCount = currentCount
    }

    val latestTurnItem = lastMessageIndex - firstVisibleTurn + historyHeaderCount
    val privateImages = chatRoom.privateStudio || (startup.visible && startup.selection.privacySelected)
    val demoSession = remember(chatRoom.id, chatRoom.createdAt, privateImages, chatRoom.isTemporary, LocalPrivateChat.current) { UiDemoSession() }
    fun followChatBottom() {
        inspectingQueue = false
        isHoldingEntryCenter = false
        isModelTabPositionLocked = false
        isFollowingBottom = true
        promptAnchor.followBottom()
        githubScrollMode = promptAnchor.mode
        promptAnchorRevision++
    }
    val integrationProfile = chatToolConfig.github?.mainProfileUid?.let { uid -> appAllPlatforms.singleOrNull { it.uid == uid } }
    val conflictingModel = dev.chungjungsoo.gptmobile.data.github.GitHubSelectedProfileIdentity.conflictingChatModel(integrationProfile, chatPlatformModels)
    val composerSendEnabled = conflictingModel == null &&
        selectedAttachments.none { it.status != ChatAttachmentDraft.Status.Ready } &&
        (!startup.visible || (canUseChat && startup.canSubmit))
    val privateReview = !allowResearchArchive || privateImages || LocalPrivateChat.current
    var review by rememberResearchReview(chatViewModel.researchReviewOwnerId, privateReview)
    fun reviewOrSend() {
        val prompt = chatViewModel.question.text.toString().trim()
        if (showResearchPanels && prompt.isNotEmpty() && chatViewModel.photoRoute(prompt) == null && !dev.chungjungsoo.gptmobile.data.research.isResearchConversationOnly(prompt)) {
            review = chatViewModel.reviewResearchDraft(prompt, review)
        } else if (!showResearchPanels || canUseChat && composerSendEnabled) {
            submitWithPermissions()
        }
    }
    fun beginReviewOrSend() {
        if (showResearchPanels &&
            review?.matchesQuestion(chatViewModel.question.text.toString()) != true &&
            chatViewModel.offerDraftQuestion(voice = false, beforeResearchReview = true)
        ) {
            return
        }
        reviewOrSend()
    }
    val plan = review
    if (plan != null && isLoaded && showResearchPanels && chatToolConfig.research != null) {
        // OS consent and attachment review may be cancelled. A successful send clears the composer.
        LaunchedEffect(plan.prompt, chatViewModel) {
            snapshotFlow { chatViewModel.question.text.toString() }.first { !plan.matchesQuestion(it) }
            if (review?.prompt == plan.prompt) review = null
        }
        val options = requireNotNull(chatToolConfig.research).forResearchEditor(
            chatToolConfig.intelligenceEffort?.availableWhen(LocalUltraEnabled.current)
        ).availableForReview(LocalUltraEnabled.current)
        if (plan.open && plan.matchesQuestion(chatViewModel.question.text.toString())) {
            ResearchPlanReview(
                draft = plan,
                change = { review = it },
                model = chatViewModel,
                selection = options,
                features = featureSettings,
                profiles = appAllPlatforms,
                participants = if (startup.visible) startup.selection.profileUids else activePlatformUids,
                canSend = canUseChat && composerSendEnabled && sendPreparation.isEmpty(),
                privateSession = !allowResearchArchive,
                temporary = chatRoom.isTemporary,
                attachmentCount = selectedAttachments.size,
                gatewayBlocker = gatewayWriteBlocker,
                onProfileSettings = onProfileSettings,
                onSubmit = {
                    if (chatToolConfig.research?.effortPreset != options.effortPreset) chatViewModel.setConversationResearch(options)
                    submitWithPermissions()
                }
            )
        }
    }
    val lastUser = groupedMessages.userMessages.lastOrNull()
    val combinedStudio = chatRoom.conversationMode == ConversationMode.COMBINED
    val studioAnswer = if (isIdle) {
        clarificationSource(
            lastUser,
            groupedMessages.assistantMessages.lastOrNull().orEmpty(),
            indexStates.getOrElse(groupedMessages.userMessages.lastIndex) { 0 },
            combinedStudio,
            agentRunsById,
            forPrediction = true
        )?.effectiveContent().orEmpty()
    } else {
        ""
    }
    val studios = chatStudios(
        chatViewModel, studio, mesh, chatRoom, chatToolConfig, selectedAttachments,
        imageTurn = groupedMessages.userMessages.lastOrNull()?.id ?: 0,
        privateImages = privateImages,
        isLoaded = isLoaded,
        hasNewerHistory = hasNewerHistory,
        startupReady = !startup.visible || startup.canSubmit,
        imageModeAllowed = gatewayWriteBlocker == null && chatToolConfig.voiceResponsePolicy?.translationOnly != true,
        surface = studioSurface(
            chatRoom.isTemporary,
            privateImages,
            voiceControls != null,
            githubPromptMode,
            showResearchPanels,
            chatRoom.conversationMode == ConversationMode.GATEWAY || chatRoom.id in featureSettings.gatewayExclusiveChats,
            combinedStudio,
            activePlatformUids.size > 1
        ),
        latestPrompt = lastUser?.content.orEmpty(),
        latestSeconds = lastUser?.createdAt ?: 0L,
        latestAnswer = if (combinedStudio) combinedVisibleAnswer(studioAnswer, debugMode = false) else studioAnswer,
        researchLandingCandidate = researchLandingCandidate,
        canSendText = canUseChat && composerSendEnabled && sendPreparation.isEmpty(),
        pauseVoice = voiceControls?.pauseCapture,
        listState = listState,
        submitWithPermissions = ::beginReviewOrSend,
        followChatBottom = ::followChatBottom
    )
    if (voiceControls != null) {
        val spoken by chatViewModel.spokenStudio.collectAsStateWithLifecycle()
        LaunchedEffect(spoken, chatRoom.id, chatRoom.createdAt, isLoaded) {
            val request = spoken ?: return@LaunchedEffect
            if (!isLoaded || !chatViewModel.consumeSpokenStudio(request)) return@LaunchedEffect
            if (request.first == chatRoom.id &&
                request.second == chatRoom.createdAt &&
                request.third == chatViewModel.question.text.toString() &&
                selectedAttachments.isEmpty() &&
                !hasNewerHistory &&
                gatewayWriteBlocker == null &&
                spokenStudioIntent(request.third)
            ) {
                studios.send()
            }
        }
    }
    val chatImages = studios.chatImages
    val studioItems = remember(chatImages, studios.chatMeshes) { studioTimeline(chatImages, studios.chatMeshes) }
    val studioTurns = remember(studioItems) { studioItems.groupBy { it.afterTurn } }
    val researchLanding = studios.researchLanding
    var historyAnchor by remember(chatRoom.id) { mutableStateOf<Triple<String, Int, List<Int>>?>(null) }
    LaunchedEffect(groupedMessages.userMessages, historyAnchor) {
        val (key, offset, before) = historyAnchor ?: return@LaunchedEffect
        if (before == groupedMessages.userMessages.map { it.id }) return@LaunchedEffect
        val turn = groupedMessages.userMessages.indexOfFirst { "message-${it.id}" == key }
        if (turn < 0 || listState.isScrollInProgress) {
            historyAnchor = null
            return@LaunchedEffect
        }
        listState.scrollToItem((turn - firstVisibleTurn).coerceAtLeast(0) + historyHeaderCount, if (turn >= firstVisibleTurn) (-offset).coerceAtLeast(0) else 0)
        historyAnchor = null
    }
    fun browseHistory(load: () -> Unit) {
        historyAnchor = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key.toString().startsWith("message-") }?.let { Triple(it.key.toString(), it.offset, groupedMessages.userMessages.map { message -> message.id }) }
        isHoldingEntryCenter = false
        isFollowingBottom = false
        promptAnchor.detach()
        githubScrollMode = promptAnchor.mode
        load()
    }
    LaunchedEffect(latestHistoryJump) {
        if (latestHistoryJump > 0) {
            followChatBottom()
            androidx.compose.runtime.withFrameNanos { }
            listState.scrollToConversationEntry()
        }
    }
    fun returnToAnswer() {
        inspectingQueue = false
        if (hasNewerHistory) chatViewModel.returnToLatest() else followChatBottom()
    }
    LaunchedEffect(pendingPrompts.isEmpty()) {
        if (pendingPrompts.isEmpty()) inspectingQueue = false
    }
    val completion = remember(chatRoom.id, newestPromptKey, listState) { ChatCompletionMotion() }
    val spokenScroll = rememberVoiceScrollOwner(
        listState,
        groupedMessages.assistantMessages,
        firstVisibleTurn,
        historyHeaderCount,
        revealingRunId = completion.revealingRunId,
        ready = entryPositioned && !queueOpen && !hasNewerHistory && !isModelTabPositionLocked,
        dragging = isUserDragging
    )
    val followingAnswer = spokenScroll == null &&
        !queueOpen &&
        !hasNewerHistory &&
        !isModelTabPositionLocked &&
        if (githubPromptMode) githubScrollMode == GitHubScrollMode.FOLLOW_BOTTOM else isFollowingBottom
    val scrollInput = rememberChatScrollInput(
        listState = listState,
        touchSlop = with(promptDensity) { 48.dp.toPx() },
        roomId = chatRoom.id,
        bottomTolerancePx = with(promptDensity) { 24.dp.toPx() },
        streamingTouchSlopPx = touchSlop.takeIf { !isIdle && followingAnswer },
        promptKey = newestPromptKey.takeUnless { hasNewerHistory },
        queueOpen = queueOpen,
        onDetach = {
            spokenScroll?.detached = true
            inspectingQueue = false
            promptAnchor.detach()
            githubScrollMode = promptAnchor.mode
            isFollowingBottom = false
            isHoldingEntryCenter = false
            isModelTabPositionLocked = false
        },
        onFollow = ::followChatBottom
    )

    rememberChatCompletion(
        motion = completion,
        spokenRunId = spokenScroll?.message?.runId,
        conversation = observations.conversation,
        newestPromptKey = newestPromptKey,
        latestTurnItem = latestTurnItem,
        busy = !isIdle || awaitingGitHubTurn || activeGitHubResponse,
        positioned = entryPositioned,
        following = followingAnswer,
        inspecting = queueOpen ||
            inspectingCombinedSource ||
            isHoldingEntryCenter ||
            pendingJumpKey != null ||
            (spokenScroll != null && (spokenScroll.detached || spokenScroll.message.revision != ACTIVE_REVISION_LATEST)),
        tabPositionLocked = isModelTabPositionLocked,
        scrollInput = scrollInput,
        listState = listState
    ) {
        promptAnchor.detach()
        githubScrollMode = promptAnchor.mode
        isFollowingBottom = false
        isHoldingEntryCenter = false
        isModelTabPositionLocked = false
    }

    GitHubScrollMotion(
        listState = listState,
        enabled = listPresence.present && spokenScroll == null && entryPositioned && !queueOpen && !hasNewerHistory && !isModelTabPositionLocked,
        mode = universalChatScrollMode(githubPromptMode, githubScrollMode, isFollowingBottom),
        dragging = scrollInput.dragging || isUserDragging,
        renderedLines = renderedLines,
        promptKey = anchoredPromptKey ?: newestPromptKey,
        promptItem = latestTurnItem,
        revision = promptAnchorRevision,
        fontScale = promptDensity.fontScale,
        animate = featureSettings.responseAnimation
    )
    // The measured-line follower above now owns scrolling in every chat mode.
    // Never start a second auto-scroll coroutine against the same LazyListState.

    LaunchedEffect(attachmentNotice) {
        attachmentNotice?.let { notice ->
            Toast.makeText(context, notice, Toast.LENGTH_SHORT).show()
            chatViewModel.consumeAttachmentNotice()
        }
    }

    val bottomProfileTurn by remember(groupedMessages.userMessages, listState) {
        derivedStateOf {
            val visibleKeys = listState.layoutInfo.visibleItemsInfo.mapTo(hashSetOf()) { it.key }
            groupedMessages.userMessages.indices.lastOrNull { index ->
                chatMessagePairKey(groupedMessages.userMessages[index], index) in visibleKeys
            } ?: groupedMessages.userMessages.lastIndex
        }
    }

    val effortOwner = dev.chungjungsoo.gptmobile.data.model.IntelligenceComposerOwner(
        chatRoom.id,
        intelligenceConversationIdentity,
        chatRoom.isTemporary
    )
    val effortEnabled = intelligencePreferenceReady && sendPreparation.isEmpty()
    val latestTurn = groupedMessages.userMessages.lastOrNull()
    val (replyQuestion, predictionSession, nextReply, deeperTarget) = rememberChatReplyControls(
        chatViewModel = chatViewModel,
        observations = observations,
        activePlatformUidSet = activePlatformUidSet,
        isIdle = isIdle,
        inspectingCombinedSource = inspectingCombinedSource,
        awaitingGitHubTurn = awaitingGitHubTurn,
        entryPositioned = entryPositioned,
        startupVisible = startup.visible,
        canUseChat = canUseChat,
        composerSendEnabled = composerSendEnabled,
        hasPendingInteraction = approvals.isNotEmpty() || inputRequests.isNotEmpty() || freeToolConsent != null || visibleGitHubDecisions.isNotEmpty(),
        recoveryBlocked = recoveryBlock != null,
        editingImagePrompt = studio.composer.editingPrompt != null,
        effortEnabled = effortEnabled
    )
    var replyOptions by remember(chatRoom.id, predictionSession) { mutableStateOf(false) }
    if (predictionSession != null && replyOptions) {
        dev.chungjungsoo.gptmobile.presentation.ui.setting.ReplyPersonalizationSheet { replyOptions = false }
    }

    val stopInHeader = standaloneHeader?.expanded == true && entryPositioned
    GitHubAwareChatScaffold(
        standalone = standaloneHeader,
        snackbarHost = { androidx.compose.material3.SnackbarHost(snackbarHost) },
        modifier = Modifier.then(backFade.modifier).then(startup.rootModifier)
            .diagnosticFrameTiming("Chat"),
        topBar = {
            if (researchLanding) {
                ResearchTheme { ResearchLaunchBar(startup, chatViewModel::chooseStartupMode, onBackFromChat, openResearchLibrary) }
            } else if (showTopBar) {
                ChatTopBar(
                    startup = startup.visible,
                    revealProgress = startup.progress,
                    profileLabel = startup.profileLabel.takeIf { startup.destination },
                    profileMode = startup.selection.mode,
                    profileModifier = startup.toolbarProfileModifier,
                    onNewChat = onNewChat,
                    startupWorkspace = chatToolConfig.github.takeIf { standaloneHeader != null },
                    onOpenWorkspace = {
                        if (chatRoom.id > 0) chatViewModel.leaveConversation { onOpenConversation(chatRoom.id, false) }
                    },
                    title = chatRoom.title,
                    isTitleCustomized = chatRoom.isTitleCustomized,
                    isMenuItemEnabled = chatRoom.id > 0,
                    isModelItemEnabled = chatViewModel.enabledPlatformsInChat.isNotEmpty(),
                    onBackAction = onBackFromChat,
                    scrollBehavior = scrollBehavior,
                    onChatTitleItemClick = chatViewModel::openChatTitleDialog,
                    onChatModelItemClick = chatViewModel::openChatModelDialog,
                    onDeepenLastAnswer = deeperTarget?.let { target -> { chatViewModel.draftDeeperFollowUp(effortOwner, target) } },
                    onExportChatItemClick = { showExportOptions = true },
                    onDisablePlatformClick = {
                        showProfileManagement = true
                    },
                    onImageLibrary = if (studios.onImages != null && chatImages.isNotEmpty()) {
                        { studio.show(StudioLaunch(library = true)) }
                    } else {
                        null
                    },
                    onOutlineClick = { showOutline = true },
                    onStatisticsClick = { showStatistics = true },
                    expanded = chatHeaderExpanded,
                    onExpandedChange = {
                        if (standaloneHeader == null) {
                            regularHeaderExpanded = it
                        } else if (standaloneHeader.expanded != it) {
                            standaloneHeader.toggle()
                        }
                    },
                    progress = {
                        if (stopInHeader && !isIdle) {
                            val latestRow by remember(newestPromptKey, chatViewModel) { chatViewModel.observeTurnMessages(groupedMessages.userMessages.lastOrNull()?.id ?: 0) }
                                .collectAsStateWithLifecycle(emptyList())
                            val latestReply = latestRow.lastOrNull()
                            val events = latestReply?.effectiveRunId()?.let(toolEventsByRun::get).orEmpty()
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                ChatGenerationProgress(
                                    toolEvents = events,
                                    timeline = latestReply?.effectiveTimeline().orEmpty(),
                                    modifier = Modifier.weight(1f),
                                    active = true,
                                    githubPresentation = true
                                )
                                IconButton(onClick = ::stopGeneration, modifier = Modifier.size(48.dp).testTag("chat_stop")) {
                                    Icon(Icons.Rounded.Stop, stringResource(R.string.cancel_active_runs))
                                }
                            }
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        val density = LocalDensity.current
        var composerHeightPx by remember { mutableIntStateOf(with(density) { 88.dp.roundToPx() }) }
        val composerHeight = with(density) { composerHeightPx.toDp() }

        GlassBackdropBox(
            blurEnabled = isIdle && !listState.isScrollInProgress,
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding())
                .imePadding()
        ) {
            ChatStartupBackground(startup)
            if (researchLanding) {
                val draft = chatToolConfig.research ?: dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection()
                val options = draft.forResearchEditor(chatToolConfig.intelligenceEffort)
                ResearchTheme {
                    ResearchQuestionHost(chatViewModel, chatRoom.id, featureSettings.responseAnimation, ::reviewOrSend) {
                        ResearchLauncher(
                            model = chatViewModel,
                            startup = startup,
                            selection = options,
                            features = featureSettings,
                            profiles = appAllPlatforms,
                            participants = if (startup.visible) startup.selection.profileUids else activePlatformUids,
                            canSend = canUseChat && (!startup.visible || startup.canSubmit),
                            gatewayBlocker = gatewayWriteBlocker,
                            onMeshes = studios.onMeshes,
                            onImages = studios.onImages,
                            meshPanel = studios.meshPanel,
                            meshShortcut = studios.meshShortcut,
                            privateMode = privateImages,
                            onSubmit = studios.send,
                            onTextOnly = ::beginReviewOrSend,
                            onManageProfiles = onManageProfiles,
                            onProfileSettings = onProfileSettings,
                            modifier = Modifier.fillMaxSize().padding(top = innerPadding.calculateTopPadding())
                        )
                    }
                }
                return@GlassBackdropBox
            }
            LazyColumn(
                modifier = Modifier
                    .then(transcriptTiming)
                    .chatListPresence(listPresence, listState)
                    .fillMaxSize()
                    .then(scrollInput.modifier)
                    // Only transcript taps dismiss the keyboard. A screen-wide
                    // clickable can also receive composer/anchor gestures and
                    // clear focus just after the IME has opened.
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) {
                        composerDiagnostics?.release(ComposerInputDiagnostics.Release.BACKGROUND_TAP)
                        focusManager.clearFocus()
                    }
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction("Follow latest messages") {
                                followChatBottom()
                                true
                            }
                        )
                    }
                    .chatMessageBackdrop(
                        topFadeStart = if (embeddedHeaderHeight == 0.dp && LocalGitHubChatCornerInset.current == 0.dp && featureSettings.edgeFades) {
                            (innerPadding.calculateTopPadding() + 16.dp - viewportHeight * 0.05f).coerceAtLeast(0.dp)
                        } else {
                            0.dp
                        },
                        topFade = when {
                            !featureSettings.edgeFades || LocalGitHubChatCornerInset.current > 0.dp -> 0.dp
                            embeddedHeaderHeight > 0.dp -> gitHubTopFadeHeight(embeddedHeaderHeight.value, stableWindowHeight.value, true, embeddedHeaderExpansion, LocalGitHubFadeProfile.current).dp
                            else -> gitHubTopFadeHeight(
                                (innerPadding.calculateTopPadding() + 48.dp - viewportHeight * 0.05f).value,
                                stableWindowHeight.value,
                                true,
                                chatHeaderExpansion,
                                LocalGitHubFadeProfile.current
                            ).dp
                        },
                        // Content continues behind the composer. Fade it from the top edge
                        // of the input surface to transparent halfway through the bar.
                        bottomFadeStartFromBottom = if (featureSettings.edgeFades && !inspectingCombinedSource) composerHeight else 0.dp,
                        bottomFadeEndFromBottom = if (featureSettings.edgeFades && !inspectingCombinedSource) composerHeight * 0.5f else 0.dp,
                        contentVisible = entryPositioned || groupedMessages.userMessages.isEmpty(),
                        topFadeConcentration = if (embeddedHeaderHeight > 0.dp) embeddedHeaderExpansion else chatHeaderExpansion
                    ),
                state = listState,
                contentPadding = PaddingValues(top = innerPadding.calculateTopPadding() + embeddedHeaderHeight, bottom = composerHeight + 16.dp)
            ) {
                if (!startup.visible && chatToolConfig.github != null && isLoaded && canUseChat && isIdle && groupedMessages.userMessages.isEmpty() && pendingPrompts.isEmpty() && !hasOlderHistory && !hasNewerHistory) {
                    item(key = "github-start") {
                        GitHubChatStarters(chatViewModel.question)
                    }
                }
                if (hasOlderHistory) item(key = "load-earlier-messages") { TextButton(onClick = { browseHistory(chatViewModel::loadOlderMessages) }) { Text("Load earlier messages") } }
                if (hiddenTurnCount > 0) {
                    item(key = "archived-history-header") {
                        ArchivedHistoryHeader(
                            hiddenTurnCount = hiddenTurnCount,
                            onExpand = {
                                revealedArchivedTurns = (revealedArchivedTurns + ARCHIVE_REVEAL_STEP)
                                    .coerceAtMost(groupedMessages.userMessages.size)
                            }
                        )
                    }
                }
                if (visibleUserMessages.isEmpty() && !hasOlderHistory) {
                    studioItems.forEach { entry ->
                        item(key = entry.key) { StudioReply(entry, studios, privateImages) }
                    }
                }
                itemsIndexed(
                    items = visibleUserMessages,
                    key = { visibleIndex, message ->
                        chatMessagePairKey(message, firstVisibleTurn + visibleIndex)
                    },
                    contentType = { _, _ -> "chat_turn" }
                ) { visibleIndex, message ->
                    val index = firstVisibleTurn + visibleIndex
                    if (index == 0 && !hasOlderHistory) {
                        studioTurns[0].orEmpty().forEach { entry ->
                            key(entry.key) { StudioReply(entry, studios, privateImages) }
                        }
                    }
                    val pairKey = chatMessagePairKey(message, index)
                    // Read acknowledgment needs visibility transitions, not each
                    // measured position of every item during smooth scrolling.
                    val replyVisible by remember(listState, pairKey) {
                        derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.key == pairKey } }
                    }
                    val liveRow by remember(message.id, chatViewModel) { chatViewModel.observeTurnMessages(message.id) }
                        .collectAsStateWithLifecycle(groupedMessages.assistantMessages.getOrNull(index).orEmpty())
                    val rowMessages = remember(pairKey) { ChatValueProjection<List<MessageV2>>() }.retain(liveRow)
                    val turnRuns = runsByTurn[message.id].orEmpty()
                    val rowRunIds = remember(rowMessages, turnRuns) {
                        buildSet {
                            turnRuns.forEach { add(it.runId) }
                            rowMessages.forEach { reply ->
                                reply.currentRunId?.let(::add)
                                reply.effectiveRunId()?.let(::add)
                                reply.revisions.mapNotNullTo(this) { it.runId }
                                reply.effectiveCombinedSources().mapNotNullTo(this) { it.attemptId }
                            }
                        }
                    }
                    val rowRuns = remember(pairKey) { ChatRunProjection<AgentRun>() }.select(rowRunIds, agentRunsById)
                    val rowWaits = remember(pairKey) { ChatRunProjection<dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline>() }.select(rowRunIds, providerWaitDeadlines)
                    val rowActiveRuns = remember(pairKey) { ChatRunProjection<ActiveAgentRun>() }.select(rowRunIds, activeAgentRuns)
                    val rowNotices = remember(pairKey) { ChatRunProjection<List<ChatRunNotice>>() }.select(rowRunIds, runNoticesById)
                    val rowEvents = remember(pairKey) { ChatRunProjection<List<ToolEvent>>() }.select(rowRunIds, toolEventsByRun)
                    val rowInvocations = remember(pairKey) { ChatRunProjection<List<dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation>>() }.select(rowRunIds, invocationsByRun)
                    val rowMessageIds = remember(rowMessages) { rowMessages.mapTo(mutableSetOf()) { it.id } }
                    val rowReplies = remember(pairKey) { ChatReplyProjection() }.select(chatRoom.id, rowMessageIds, pendingReplies)
                    val rowReasoningRecoveries = remember(pairKey) { ChatRunProjection<ReasoningRecoveryUiState>() }.select(rowRunIds, reasoningRecoveries)
                    val reportRevisions = remember(rowMessages) { rowMessages.associate { item -> item.id to item.effectiveTimeline().lastOrNull { it.researchDeliveryReceipt != null }?.researchDeliveryReceipt?.revisionId } }
                    // A report receipt refreshes the matching draw observer without resetting live chat motion.
                    CompositionLocalProvider(LocalResearchReportRevisions provides reportRevisions, LocalUiDemoSession provides demoSession) {
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalAnswerSweep provides if (index == lastMessageIndex && !inspectingCombinedSource) completion.sweep else null,
                            LocalResearchReportDrawObserver provides { drawn ->
                                val shown = rowMessages.singleOrNull { item ->
                                    drawn.matchesReport(item.id, item.currentRunId, item.ownershipFence, reportRevisions[item.id], item.hasHistoricalRevisionSelected())
                                }
                                shown?.let { item -> chatViewModel.acknowledgeResearchReportDrawn(item.id, drawn.owner.runId, drawn.owner.fence, drawn.contentDigest) }
                            }
                        ) {
                            GitHubLineScope(renderedLines.takeIf { index == lastMessageIndex }, pairKey) {
                                ChatMessagePair(
                                    promptPosition = gitHubPromptPosition(listState, pairKey, LocalGitHubChatCornerInset.current),
                                    replyScroll = scrollInput.replyModifier,
                                    replyQuestion = replyQuestion.takeIf { index == lastMessageIndex },
                                    previousDemoRow = groupedMessages.assistantMessages.getOrNull(index - 1).orEmpty(),
                                    privateDemo = privateImages || chatRoom.isTemporary,
                                    awaitingGitHubTurn = index == lastMessageIndex && awaitingGitHubTurn,
                                    reservedTurnHeight = if (index == lastMessageIndex && (githubPromptMode || completion.reserveTurn)) {
                                        (with(density) { transcriptViewportHeight.toDp() } - composerHeight - 16.dp - innerPadding.calculateTopPadding() - embeddedHeaderHeight).coerceAtLeast(0.dp)
                                    } else {
                                        0.dp
                                    },
                                    replyRevision = rowReplies.hashCode().toLong(),
                                    replyVisible = replyVisible,
                                    latestUltraPrompt = visibleIndex == latestUltraIndex,
                                    onAnswerDisplayed = { displayed -> chatViewModel.acknowledgeDisplayedReplies(listOf(displayed), rowReplies) },
                                    currentResearchTools = { chatViewModel.chatToolConfig.value },
                                    githubAssistantReferences = githubResponseLinkContext,
                                    messageIndex = index,
                                    message = message,
                                    assistantMessages = rowMessages,
                                    githubChoices = choicesByMessage[message.id].orEmpty(),
                                    runQuestions = runQuestionsByMessage[message.id].orEmpty(),
                                    onOpenGitHubChoice = { id -> reopenChoice = id to ((reopenChoice?.second ?: 0) + 1) },
                                    onContinueGitHubChoice = chatViewModel::resumeGitHubDecision,
                                    onStopGitHubChoice = chatViewModel::stopGitHubDecision,
                                    agentRunsById = rowRuns,
                                    providerWaitDeadlines = rowWaits,
                                    activeAgentRuns = rowActiveRuns,
                                    runNoticesById = rowNotices,
                                    toolEventsByRun = rowEvents,
                                    platformIndexState = indexStates.getOrElse(index) { 0 },
                                    loadingStates = if (index == lastMessageIndex) loadingStates else emptyList(),
                                    enabledPlatformsInChat = chatViewModel.enabledPlatformsInChat,
                                    enabledPlatformLookup = enabledPlatformLookup,
                                    disabledPlatformUids = disabledPlatformUids,
                                    activePlatformUids = activePlatformUidSet,
                                    canUseChat = canUseChat,
                                    isIdle = isIdle,
                                    isActiveMessage = index == lastMessageIndex,
                                    maximumUserChatBubbleWidth = maximumUserChatBubbleWidth,
                                    maximumOpponentChatBubbleWidth = maximumOpponentChatBubbleWidth,
                                    debugMode = debugMode,
                                    invocationsByRun = rowInvocations,
                                    debugSettings = featureSettings,
                                    debugMemorySources = debugMemorySources,
                                    showReasoning = featureSettings.showReasoning,
                                    combinedMode = combinedChat,
                                    sourceProgress = structureProgress,
                                    tabsVisible = structureEnabled,
                                    selectedCombinedProfileUid = inspectedCombinedProfileUid.takeIf {
                                        inspectingCombinedSource && inspectedCombinedTurn == chatMessagePairKey(message, index)
                                    },
                                    onCombinedProfileClick = { uid ->
                                        if (uid != null) structureEnabled = true
                                        isHoldingEntryCenter = false
                                        isFollowingBottom = false
                                        isModelTabPositionLocked = true
                                        inspectedCombinedTurn = chatMessagePairKey(message, index).takeIf { uid != null }
                                        inspectedCombinedProfileUid = uid
                                    },
                                    smartSuggestionsEnabled = featureSettings.smartSuggestions && (voiceControls == null || !chatViewModel.voiceReplyPolicy.translationOnly),
                                    replyEffort = if (index == lastMessageIndex) chatToolConfig.intelligenceEffort?.availableWhen(featureSettings.ultraIntelligenceEnabled) else null,
                                    isUserTyping = index == lastMessageIndex && (chatViewModel.question.text.isNotEmpty() || selectedAttachments.isNotEmpty()),
                                    latestTurnAvailable = !hasNewerHistory && queuedPromptCount == 0 && gatewayQueueState == null && sendPreparation.isEmpty(),
                                    targetMessageId = chatViewModel.targetMessageId,
                                    onTargetResponseOffset = { targetResponseOffset = it },
                                    onEditQuestion = chatViewModel::openUserMessageEditDialog,
                                    onEditAssistant = chatViewModel::openAssistantMessageEditDialog,
                                    loadCombinedBlocks = chatViewModel::combinedDocumentBlocks,
                                    loadCombinedSourceBlocks = chatViewModel::combinedSourceBlocks,
                                    resolveCombinedMessage = chatViewModel::resolveCombinedMessage,
                                    onCopyText = { copiedText ->
                                        scope.launch {
                                            dev.chungjungsoo.gptmobile.util.SafeClipboard.copy(context, copiedText)
                                        }
                                    },
                                    onCopyResponse = { copiedText, response ->
                                        scope.launch {
                                            val (projected, provenance) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                                val visible = UiDemoProjection.readable(copiedText)
                                                visible to assistantOutputProvenance(response, visible)
                                            }
                                            dev.chungjungsoo.gptmobile.util.SafeClipboard.copy(context, projected, provenance.label, provenance.clipboardMetadata())
                                        }
                                    },
                                    onPlatformClick = { turn, platform ->
                                        isHoldingEntryCenter = false
                                        isFollowingBottom = false
                                        isModelTabPositionLocked = true
                                        chatViewModel.updateChatPlatformIndex(turn, platform)
                                    },
                                    onPlatformLongPress = chatViewModel::togglePlatformDisabled,
                                    onSelectText = chatViewModel::openSelectTextSheet,
                                    onRetry = chatViewModel::retryChat,
                                    onDiscardInterruptedRun = chatViewModel::discardInterruptedRun,
                                    onContinueWithTime = chatViewModel::continueWithTime,
                                    reasoningRecoveries = rowReasoningRecoveries,
                                    onRecheckReasoning = chatViewModel::recheckReasoningResponse,
                                    onProfileSettings = onProfileSettings,
                                    onManageBilling = openProfileBilling,
                                    onSwitchToAuto = chatViewModel::switchProfileReasoningToAuto,
                                    onRetryCombinedMerge = chatViewModel::retryCombinedMerge,
                                    onReviseCombinedAnswer = chatViewModel::reviseCombinedAnswer,
                                    onTryAnotherCombinedWriter = chatViewModel::tryAnotherCombinedWriter,
                                    onReviewCombinedPrimary = { chatViewModel.reviewCombinedPrimary(message.id) },
                                    onReviewCombinedFailures = { chatViewModel.reviewCombinedFailures(message.id) },
                                    onRegenerateWithSelectedPrimary = chatViewModel::regenerateWithSelectedPrimary,
                                    onCheckCombinedQueuedJob = chatViewModel::checkCombinedQueuedJob,
                                    onCheckQueuedRun = chatViewModel::checkQueuedJob,
                                    onInspectSavedTask = chatViewModel::inspectSavedTask,
                                    onReviewWorkflow = { inspectedWorkflow = it },
                                    onUseCombinedReply = chatViewModel::useCombinedReply,
                                    onInspectContext = onInspectContext?.let { inspect ->
                                        { run -> inspect(chatRoom.id, run) }
                                    },
                                    onFavoriteClick = if (chatRoom.isTemporary) null else chatViewModel::toggleMessageFavorite,
                                    onFavoriteLongPress = {
                                        Toast.makeText(context, R.string.favorite, Toast.LENGTH_SHORT).show()
                                    },
                                    onShowPreviousRevision = chatViewModel::showPreviousAssistantRevision,
                                    onShowNextRevision = chatViewModel::showNextAssistantRevision,
                                    onContinueClick = { resumeReview ->
                                        voiceControls?.pauseCapture?.invoke()
                                        chatViewModel.sendContinueResponse(message, resumeReview, voice = voiceControls != null)
                                    },
                                    onActionClick = { prompt ->
                                        voiceControls?.pauseCapture?.invoke()
                                        chatViewModel.sendPromptResponse(prompt, message, voice = voiceControls != null)
                                    },
                                    designLearningAllowed = !chatRoom.isTemporary && !chatRoom.privacyModeLocked,
                                    persistResponseHighlights = chatRoom.id > 0 && !chatRoom.isTemporary && !chatRoom.privacyModeLocked && !chatRoom.privacyModeEnabled,
                                    gitHubDesignStates = chatViewModel.gitHubDesignStates,
                                    gitHubDesignRuns = designRuns,
                                    gitHubDesignResponses = designResponses,
                                    loadGitHubDesignProof = chatViewModel::loadGitHubDesignProof,
                                    loadGitHubDesign = chatViewModel::loadGitHubDesign,
                                    saveGitHubDesign = chatViewModel::saveGitHubDesign,
                                    implementGitHubDesign = chatViewModel::implementGitHubDesign
                                )
                            }
                        }
                    }
                    GitHubTurnDecisions(turnDecisions[message.id].orEmpty(), busy = !isIdle, onContinue = chatViewModel::resumeGitHubDecision, onStop = chatViewModel::stopGitHubDecision)
                    if (index == lastMessageIndex && isIdle && !combinedChat && chatViewModel.enabledPlatformsInChat.size <= 1) {
                        UnavailableProfilesNotice(groupedMessages.assistantMessages.getOrNull(index).orEmpty()) { showProfileManagement = true }
                    }
                    val chatResearch = researchSessions.values.filter { session ->
                        session.chatId == chatRoom.id && (session.turnId.substringAfterLast(':').toIntOrNull() ?: agentRunsById[session.runId]?.userMessageId) == message.id
                    }
                    val researchExecution = researchExecutions.values.lastOrNull { it.accepted.chatId == chatRoom.id && it.accepted.originatingUserMessageId == message.id && (it.accepted.targetSources > 0 || chatResearch.isNotEmpty()) }
                    researchExecution?.takeIf { showResearchPanels }?.let { execution ->
                        val managed = execution.accepted.researchIntelligencePolicyJson?.let { runCatching { dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy.decode(it).enabled }.getOrDefault(false) } == true
                        val root = execution.accepted.rootWorkId
                        val reportActions = dev.chungjungsoo.gptmobile.presentation.ui.research.researchReportActions(
                            identity = "$root:${execution.attempt.attemptId}",
                            allowDownloads = !chatRoom.isTemporary && !chatRoom.privacyModeLocked && !chatRoom.privacyModeEnabled,
                            onContinue = chatViewModel::continueSavedResearch,
                            onNewResearch = chatViewModel::startNewResearchQuestion,
                            onLibrary = openResearchLibrary
                        ) { chatViewModel.loadResearchReport(root) }
                        ResearchAttemptProgressCard(
                            onOpenReport = reportActions.open,
                            onContinue = reportActions.continueResearch,
                            onBackground = if (chatRoom.isTemporary) null else ({ backgroundResearch(root) }),
                            execution = execution,
                            onStop = { chatViewModel.stopResearchAttempt(execution.accepted.rootWorkId) },
                            onRetry = { chatViewModel.retryResearch(execution.accepted.rootWorkId) },
                            onReviewInterruptedRequests = { chatViewModel.reviewInterruptedResearch(execution.accepted.rootWorkId) },
                            onReviewScope = { chatViewModel.reviewResearchPlan(execution.accepted.rootWorkId) },
                            debugMode = debugMode,
                            profileStatistics = researchProfileStatistics[execution.accepted.rootWorkId].orEmpty(),
                            profileNames = appAllPlatforms.associate { it.uid to it.name },
                            sourceSessions = chatResearch,
                            onPause = if (managed) {
                                { chatViewModel.pauseResearch(root) }
                            } else {
                                null
                            },
                            onResume = if (managed) {
                                { chatViewModel.resumePausedResearch(root) }
                            } else {
                                null
                            },
                            onFinishNow = { chatViewModel.finishResearchNow(root) },
                            paused = researchControls[root] == dev.chungjungsoo.gptmobile.data.research.ResearchRootControl.PAUSED
                        )
                    }
                    if (showResearchPanels && chatResearch.isNotEmpty() && researchExecution == null) {
                        val turnRuns = agentRunsById.values.filter { it.chatId == chatRoom.id && it.userMessageId == message.id }
                        val turnRow = groupedMessages.assistantMessages.getOrNull(index).orEmpty()
                        val selectedUid = inspectedCombinedProfileUid.takeIf { inspectedCombinedTurn == chatMessagePairKey(message, index) }
                        val owner = if (selectedUid != null) {
                            rememberCombinedResponseProfiles(responses = turnRow, platformUids = chatViewModel.enabledPlatformsInChat, profileNames = appAllPlatforms.associate { it.uid to it.name }, participatingUids = activePlatformUids.toSet(), preparing = false, runsById = agentRunsById).firstOrNull { it.uid == selectedUid }?.message
                        } else if (chatRoom.conversationMode == ConversationMode.COMBINED) {
                            turnRow.firstOrNull { it.isCombinedSynthesis() }
                        } else {
                            turnRow.getOrNull(indexStates.getOrElse(index) { 0 })
                        }
                        val displayedTimeline = owner?.effectiveTimeline().orEmpty()
                        val receipt = displayedTimeline.lastOrNull { it.researchDeliveryReceipt != null }?.researchDeliveryReceipt
                        val accepted = receipt?.displayValidityFor(owner?.effectiveContent()) == dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.ACCEPTED
                        val combinedQuality = displayedTimeline.lastOrNull { it.combinedQuality != null }?.combinedQuality
                        val combinedComplete = combinedQuality?.let { it.complete && !it.correctionRequired && it.answerDigest == dev.chungjungsoo.gptmobile.data.research.researchHash(owner?.effectiveContent().orEmpty()) && it.deliveredScopeStatus in setOf("COMPLETED", "COMPLETED_WITH_LIMITS") }
                        val failure = if (accepted || combinedComplete == true) null else displayedTimeline.lastOrNull { it.runError != null }?.runError ?: owner?.takeUnless { it.hasHistoricalRevisionSelected() }?.currentRunId?.let(agentRunsById::get)?.takeIf { it.status == "FAILED" }?.terminalError
                        val reportActions = if (owner != null && receipt != null && receipt.matchesRevision(owner.effectiveContent())) {
                            dev.chungjungsoo.gptmobile.presentation.ui.research.researchReportActions(
                                identity = "${owner.id}:${receipt.revisionId}",
                                allowDownloads = !chatRoom.isTemporary && !chatRoom.privacyModeLocked && !chatRoom.privacyModeEnabled,
                                onContinue = chatViewModel::continueSavedResearch,
                                onNewResearch = chatViewModel::startNewResearchQuestion,
                                onLibrary = openResearchLibrary
                            ) {
                                dev.chungjungsoo.gptmobile.presentation.ui.research.transcriptResearchReport(owner, receipt, chatResearch)
                            }
                        } else {
                            null
                        }
                        ResearchProgressCard(
                            chatResearch,
                            turnRuns.filter { it.runId in activeAgentRuns }.mapTo(mutableSetOf()) { it.runId },
                            chatViewModel::stopResearch,
                            writerFailure = failure,
                            onRecovery = { action -> chatViewModel.recoverResearch(message.id, action) },
                            deliveryReceipt = receipt,
                            cancelWriting = { chatViewModel.cancelResearchWriting(message.id) },
                            deliveryRevisionText = owner?.effectiveContent(),
                            onOpenReport = reportActions?.open,
                            onContinue = reportActions?.continueResearch,
                            onBackground = if (chatRoom.isTemporary) null else ({ backgroundResearch(chatResearch.first().snapshot.rootWorkId) }),
                            profileStatistics = researchProfileStatistics[chatResearch.first().turnId].orEmpty(),
                            profileNames = appAllPlatforms.associate { it.uid to it.name } + turnRuns.associate { run -> run.runId to (appAllPlatforms.firstOrNull { it.uid == run.profileUid }?.name ?: run.profileUid) },
                            deliveryComplete = combinedComplete,
                            debugMode = debugMode
                        )
                    }
                    studioTurns[message.id].orEmpty().forEach { entry ->
                        key(entry.key) { StudioReply(entry, studios, privateImages) }
                    }
                }
                if (hasNewerHistory) {
                    item(key = "load-newer-messages") {
                        Row {
                            TextButton(onClick = { browseHistory(chatViewModel::loadNewerMessages) }) { Text("Load newer messages") }
                            TextButton(onClick = chatViewModel::returnToLatest) { Text("Return to latest") }
                        }
                    }
                }
                if (recoveryBlock != null && blockedResponse != null) {
                    item(key = "research-recovery-access") {
                        androidx.compose.material3.Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Column(Modifier.padding(16.dp)) {
                                Text("Saved work retained", style = MaterialTheme.typography.titleSmall)
                                Text(recoveryBlock.message, style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = {
                                    dismissedRecovery = null
                                    showRecoveryDetails = true
                                }) { Text("Review setup") }
                            }
                        }
                    }
                }
                if (researchStorageProblems.isNotEmpty()) {
                    item(key = "research-storage-recovery") {
                        ResearchStorageRecoveryCard(researchStorageProblems)
                    }
                }
                gatewayWriteBlocker?.let { reason ->
                    item(key = "gateway-conversation-read-only") {
                        Text(reason, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                // Keep actionable recovery visible. Passive local waiting details belong to the drawer.
                gatewayQueueState?.takeIf(GatewayQueueUi::showDetails)?.takeUnless {
                    !queueOpen &&
                        pendingPrompts.isNotEmpty() &&
                        it.state == GatewayQueuedState.QUEUED &&
                        (it.blocker?.chatId == chatRoom.id || it.blocker == null) &&
                        !it.canRetryModelPreparation &&
                        !it.canCancelUnsubmitted
                }?.let { queued ->
                    item(key = "gateway-queue-state") {
                        androidx.compose.material3.Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Column(Modifier.padding(16.dp)) {
                                Text(queued.label, style = MaterialTheme.typography.titleSmall)
                                var queueObservationTime by remember(queued.position) { mutableStateOf(System.currentTimeMillis()) }
                                val queueLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
                                LaunchedEffect(queued.position, queueLifecycle) {
                                    if (queued.position != null) {
                                        queueLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                                            queueObservationTime = System.currentTimeMillis()
                                            while (queued.position.label(queueObservationTime) != null) {
                                                kotlinx.coroutines.delay(1000)
                                                queueObservationTime = System.currentTimeMillis()
                                            }
                                        }
                                    }
                                }
                                queued.queuePositionLabel(queueObservationTime)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
                                GatewayQueueUi.message(queued)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                queued.blocker?.let { blocker ->
                                    blocker.title?.takeIf { it != queued.message }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                    val blockingChat = blocker.chatId
                                    if (blockingChat != null && blockingChat != chatRoom.id) {
                                        TextButton(onClick = { chatViewModel.leaveConversation { onOpenConversation(blockingChat, false) } }) { Text("Open task") }
                                    } else if (blockingChat == null || blocker.kind == GatewayQueueBlockerKind.CONFIGURATION || blocker.kind == GatewayQueueBlockerKind.CONNECTION) {
                                        blocker.connectionProfileUid?.let { uid -> TextButton(onClick = { onProfileSettings(uid) }) { Text("Gateway settings") } }
                                    }
                                }
                                if (queued.state != GatewayQueuedState.PREPARING && queued.state != GatewayQueuedState.QUEUED) {
                                    TextButton(onClick = chatViewModel::checkGatewayQueue) { Text("Check again") }
                                }
                                if (queued.canRetryModelPreparation) {
                                    queued.runId?.let { runId ->
                                        TextButton(onClick = { chatViewModel.retryGatewayModelPreparation(runId) }) { Text("Retry model preparation") }
                                    }
                                }
                                if (queued.canCancelUnsubmitted) TextButton(onClick = chatViewModel::cancelUnsubmittedGateway) { Text("Stop unsubmitted message") }
                            }
                        }
                    }
                }
                if (chatToolConfig.github != null) {
                    chatToolConfig.github?.let { github ->
                        val profile = appAllPlatforms.firstOrNull { it.uid == github.mainProfileUid }
                        if (chatRoom.id > 0 &&
                            !chatRoom.isTemporary &&
                            profile?.enabled == true &&
                            dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.forProfile(profile)?.personalDataAllowed == true
                        ) {
                            item(key = "private-github-reads") {
                                TextButton(onClick = chatViewModel::reviewPrivateGitHubReads, enabled = freeToolConsent == null) {
                                    Text("Manage private GitHub reads")
                                }
                            }
                        }
                        item(key = "gateway-engineering-jobs") { GatewayEngineeringPanel(chatRoom.id, github, profile, debugMode = debugMode) }
                    }
                }
                if (groupedMessages.userMessages.isNotEmpty()) {
                    item(key = "chat-bottom-anchor") {
                        Spacer(Modifier.size(1.dp))
                    }
                }
            }

            if (!queueOpen) {
                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = composerHeight + 12.dp)) {
                    if (spokenScroll != null) {
                        VoiceFollowButton(spokenScroll)
                    } else {
                        if (renderedLines.catchUpAvailable.value) {
                            TextButton(onClick = { renderedLines.catchUpRequested = true }) { Text("Latest output") }
                        }
                        ChatBottomIndicator(
                            listState = listState,
                            following = followingAnswer,
                            generating = entryPositioned &&
                                latestAnswerGenerating(
                                    groupedMessages.assistantMessages.getOrNull(lastMessageIndex).orEmpty(),
                                    activeAgentRuns.keys,
                                    agentRunsById
                                ) &&
                                if (githubPromptMode && chatRoom.conversationMode != ConversationMode.COMBINED) {
                                    awaitingGitHubTurn && !pendingGitHubInput && (activeGitHubResponse || githubResponseStarting)
                                } else {
                                    !isIdle
                                },
                            animate = featureSettings.responseAnimation,
                            scrollInput = scrollInput,
                            showAnchorDots = entryPositioned && groupedMessages.userMessages.isNotEmpty(),
                            onFollow = ::returnToAnswer
                        )
                    }
                }
            }

            if (startup.visible || startup.selection.mode != dev.chungjungsoo.gptmobile.data.model.NewChatType.RESEARCH) {
                ChatStartupOverlay(
                    state = startup,
                    model = chatViewModel,
                    onManageProfiles = onManageProfiles,
                    onManageConnections = onReviewEvidenceAccess,
                    modifier = Modifier.fillMaxSize().padding(top = innerPadding.calculateTopPadding(), bottom = composerHeight + 12.dp)
                )
            }

            CombinedChatComposer(
                visible = true,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { composerHeightPx = it.height }
                    .drawWithContent {
                        drawContent()
                        if (isLoaded && canUseChat) gitHubCompositionTiming?.let { it.trace.composerReady(it.cached) }
                    }
            ) {
                Column(Modifier.navigationBarsPadding()) {
                    if (!githubPromptMode && bottomInteractionContent != null) {
                        Column(
                            Modifier.fillMaxWidth()
                                .heightIn(max = (viewportHeight * 0.42f).coerceAtMost(320.dp))
                                .verticalScroll(rememberScrollState())
                                .testTag("github_saved_action_notifications")
                        ) {
                            bottomInteractionContent()
                        }
                    }
                    if (githubPromptMode) {
                        Column(
                            Modifier.fillMaxWidth()
                                .heightIn(max = (viewportHeight * 0.42f).coerceAtMost(320.dp))
                                .verticalScroll(rememberScrollState())
                                .testTag("github_action_notifications")
                        ) {
                            missingAttachment?.let { reminder ->
                                key(reminder) {
                                    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                                        if (uri != null && missingAttachment === reminder) {
                                            missingAttachment = null
                                            reminder.attach(uri)
                                        }
                                    }
                                    GitHubMissingAttachmentNotice(
                                        onAttach = {
                                            try {
                                                picker.launch("*/*")
                                            } catch (_: android.content.ActivityNotFoundException) {
                                                Toast.makeText(context, "No file picker available. Paste the relevant lines instead.", Toast.LENGTH_LONG).show()
                                            }
                                        },
                                        onKeep = { missingAttachment = null },
                                        onSend = {
                                            if (missingAttachment === reminder) {
                                                missingAttachment = null
                                                reminder.sendWithoutFile()
                                            }
                                        }
                                    )
                                }
                            }
                            chatToolConfig.github?.let { workspace ->
                                key(workspace.connectionUid) {
                                    GitHubWriteNotice(chatViewModel, workspace, onReviewEvidenceAccess)
                                }
                            }
                            GatewayMergeInteractions(chatRoom.id)
                            bottomInteractionContent?.invoke()
                            GitHubDecisionQueue(visibleGitHubDecisions, reopenChoice) { decision ->
                                key(decision.id) {
                                    val timing = remember(decision.id, decision.offeredAtMillis, agentRunsById, invocationsByRun, toolEventsByRun) {
                                        val runs = agentRunsById.values.filter { it.userMessageId == decision.sourceMessageId && it.profileUid == decision.profileUid }
                                        val start = runs.mapNotNull { it.startedAt }.minOrNull()?.times(1000)
                                        val offered = decision.offeredAtMillis
                                        val work = if (start == null || offered == null) {
                                            null
                                        } else {
                                            val intervals = runs.flatMap { run ->
                                                invocationsByRun[run.runId].orEmpty().filter { it.durationMs > 0 }.map { it.startedAt to it.startedAt + it.durationMs } +
                                                    toolEventsByRun[run.runId].orEmpty().filterNot { it.toolName.substringBefore("__") == "github_decide" }.mapNotNull {
                                                        val from = it.startedAt ?: return@mapNotNull null
                                                        val to = it.completedAt ?: return@mapNotNull null
                                                        from * 1000 to to * 1000
                                                    }
                                            }
                                            dev.chungjungsoo.gptmobile.data.github.observedGitHubWorkMillis(start, offered, intervals)
                                        }
                                        start to work
                                    }
                                    GitHubDecisionCard(decision, decision.id in githubWaiting, { option, answer ->
                                        chatViewModel.answerGitHubDecision(decision.id, option, answer)
                                    }, { chatViewModel.resumeGitHubDecision(decision.id) }, { chatViewModel.stopGitHubDecision(decision.id) }, runStartedMs = timing.first, observedWorkMs = timing.second, compact = true, reopen = reopenChoice)
                                }
                            }
                            approvals.forEach { approval ->
                                key(approval.id) {
                                    FocusableQuestion("tool:${approval.id}", reopenChoice) {
                                        ToolApprovalDialog(
                                            approval = approval,
                                            onDeny = { chatViewModel.decideToolApproval(approval.id, false) },
                                            onAllowOnce = { chatViewModel.decideToolApproval(approval.id, true) },
                                            onAllowInConversation = { chatViewModel.allowToolInConversation(approval.id) },
                                            onAlwaysAllowTool = { chatViewModel.alwaysAllowTool(approval.id) },
                                            onAlwaysAllowProvider = { chatViewModel.alwaysAllowToolProvider(approval.id) },
                                            inline = true
                                        )
                                    }
                                }
                            }
                            inputRequests.forEach { request ->
                                key(request.id) { FocusableQuestion("form:${request.id}", reopenChoice) { McpInputDialog(request, inline = true, respond = chatViewModel::respondMcpInput) } }
                            }
                            delegationRecoveryRequests.filter { it.chatId == chatRoom.id }.forEach { request ->
                                key(request.id) {
                                    FocusableQuestion("agent:${request.id}", reopenChoice) {
                                        DelegationRecoveryDialog(
                                            request,
                                            { profileUid -> chatViewModel.respondDelegationRecovery(request.id, profileUid) },
                                            { chatViewModel.respondDelegationRecovery(request.id, null) },
                                            inline = true
                                        )
                                    }
                                }
                            }
                            freeToolConsent?.let { request ->
                                GitHubPendingPrompt { FreeToolConsentDialog(request, chatViewModel::confirmFreeToolConsent, chatViewModel::dismissFreeToolConsent, inline = true) }
                            }
                        }
                    }
                    chatToolConfig.research?.takeIf { showResearchPanels }?.let { selection ->
                        ChatStartupControlReveal(startup) { enabled ->
                            ResearchNextTurn(
                                model = chatViewModel,
                                selection = selection,
                                features = featureSettings,
                                profiles = appAllPlatforms,
                                participants = activePlatformUids,
                                onProfileSettings = onProfileSettings,
                                onLibrary = openResearchLibrary,
                                enabled = enabled && sendPreparation.isEmpty()
                            )
                        }
                    }
                    nextMessageProfileUid?.let { uid ->
                        TextButton(onClick = { showProfileManagement = true }) {
                            Text(stringResource(R.string.next_message_label, enabledPlatformLookup[uid]?.name ?: uid))
                        }
                    }
                    if (!chatRoom.privacyModeLocked && !chatRoom.isTemporary) {
                        val currentRuns = activeAgentRuns.values.filter { it.chatId == chatRoom.id }
                        val currentStatuses = currentRuns.mapNotNull { run ->
                            agentRunsById[run.runId]?.takeIf { it.chatId == chatRoom.id }?.let { run.runId to it.status }
                        }.toMap()
                        ChatActiveIntelligenceControls(currentRuns, currentStatuses, enabledPlatformLookup, chatViewModel)
                    }
                    val pickScanPage = rememberScanPagePicker(chatViewModel.chatRoom, chatViewModel::addSelectedFile)
                    // A single app response has no contributors or pending synthesis to inspect.
                    val photoDock = combinedChat &&
                        groupedMessages.userMessages.getOrNull(bottomProfileTurn)?.let { prompt ->
                            primaryPhotoReplyIndex(prompt, groupedMessages.assistantMessages.getOrNull(bottomProfileTurn).orEmpty())
                        } != null
                    if (conflictingModel != null && integrationProfile != null) {
                        Text(
                            "GitHub chat uses $conflictingModel. The selected profile now uses " + integrationProfile.model.ifBlank { "a server default" } + ". Choose the model for new messages.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (integrationProfile.model.isNotBlank()) {
                            TextButton(
                                enabled = isIdle && sendPreparation.isEmpty() && pendingPrompts.isEmpty() && integrationProfile.uid in activePlatformUidSet,
                                onClick = { chatViewModel.updateChatPlatformModels(mapOf(integrationProfile.uid to integrationProfile.model)) }
                            ) { Text("Use " + integrationProfile.model + " in this chat") }
                        }
                        TextButton(onClick = { onProfileSettings(integrationProfile.uid) }) { Text("Review profile model") }
                    }
                    val integrationBudget = chatToolConfig.github?.let { github ->
                        val profile = integrationProfile
                        val preference = dev.chungjungsoo.gptmobile.data.github.GitHubChatPolicy.settings(featureSettings, github.mainProfileUid, github)
                        dev.chungjungsoo.gptmobile.data.github.GitHubIntegrationBudgetView.resolve(
                            profile = if (profile?.disableAllTools == true || chatToolConfig.allToolsDisabled) 0 else profile?.maxToolCalls,
                            chat = chatToolConfig.maxToolCalls,
                            workflow = preference?.let { dev.chungjungsoo.gptmobile.data.github.GitHubChatPolicy.callLimit(it.engineeringMode) },
                            requested = dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowPreset.selected("test_integration").toolCalls
                        )
                    }
                    if (chatViewModel.question.text.isEmpty() && selectedAttachments.isEmpty() && !queueOpen) {
                        RememberSentWording(predictionSession, chatRoom.id, latestTurn?.id)
                    }
                    PromptDeliveryBar(
                        model = chatViewModel,
                        chatId = chatRoom.id,
                        prompts = pendingPrompts,
                        replyQuestion = replyQuestion,
                        onReview = if (showResearchPanels) ::reviewOrSend else null,
                        onIllustration = studios.onIllustration,
                        canAnswerQuestion = voiceControls?.canAnswerQuestion,
                        pauseVoice = voiceControls?.pauseCapture,
                        progress = followUpProgress,
                        receiptFor = { if (githubPromptMode) gitHubCommitDecisionBubble(it.text, nativeDecisions) else null },
                        expanded = queueOpen,
                        animate = featureSettings.responseAnimation,
                        maxHeight = (viewportHeight * 0.40f).coerceAtMost(360.dp),
                        onOpen = { inspectingQueue = true },
                        onClose = { inspectingQueue = false }
                    ) {
                        val emptyDraft = !startup.destination &&
                            isLoaded &&
                            groupedMessages.userMessages.isEmpty() &&
                            studioItems.allowsDraftPrivacy(chatRoom.id, studio.historyReady, studios.mesh.historyReady) &&
                            !hasOlderHistory &&
                            !hasNewerHistory &&
                            chatRoom.conversationMode in setOf(ConversationMode.STANDARD, ConversationMode.COMBINED) &&
                            dev.chungjungsoo.gptmobile.data.privacy.PrivateWorkflowPolicy.supports(chatToolConfig)
                        ChatInputBox(
                            outlineEffort = chatToolConfig.intelligenceEffort?.availableWhen(featureSettings.ultraIntelligenceEnabled),
                            outlineMotion = !featureSettings.readingComfort.reduceDecorativeEffects,
                            prediction = nextReply?.item,
                            onPredictionSettings = { replyOptions = true },
                            onPredictionAccepted = { predictionSession?.accept(it) },
                            onPredictionDismissed = { predictionSession?.dismiss(it, nextReply?.sources.orEmpty()) },
                            webSearchAction = null,
                            privacyAction = if (startup.visible && startup.selection.ready || emptyDraft) {
                                {
                                    ComposerPrivacyControl(
                                        selected = if (startup.visible) startup.selection.privacySelected else chatRoom.privacyModeLocked || chatRoom.privacyModeEnabled,
                                        enabled = if (startup.visible) {
                                            startup.interactive && StartupChatSelectionPolicy.canTogglePrivacy(startup.selection)
                                        } else {
                                            isIdle && sendPreparation.isEmpty() && pendingPrompts.isEmpty()
                                        },
                                        locked = startup.privacyLocked,
                                        onChanged = chatViewModel::setComposerPrivacy
                                    )
                                }
                            } else {
                                null
                            },
                            placeholder = if (voiceControls != null && canUseChat) "Type a message" else null,
                            outsideAction = if (combinedChat && !photoDock) {
                                {
                                    SourceStructureButton(structureEnabled) { next ->
                                        structureEnabled = next
                                        if (!next) {
                                            isModelTabPositionLocked = false
                                            inspectedCombinedTurn = null
                                            inspectedCombinedProfileUid = null
                                        }
                                    }
                                }
                            } else if (!photoDock && chatViewModel.enabledPlatformsInChat.size > 1) {
                                {
                                    SourceStructureButton(multiChatTabsVisible) { visible ->
                                        multiChatTabsVisible = visible
                                    }
                                }
                            } else {
                                LocalHybridMicrophone.current
                            },
                            workflowInspectionRuns = if (chatToolConfig.github != null) {
                                activeAgentRuns.values.filter { it.chatId == chatRoom.id }.mapNotNull { agentRunsById[it.runId] }
                            } else {
                                emptyList()
                            },
                            onInspectWorkflow = { inspectedWorkflow = it },
                            integrationBudgetSummary = integrationBudget?.summary,
                            integrationEffectiveCalls = integrationBudget?.effective,
                            integrationProfileType = integrationProfile?.compatibleType,
                            integrationAiDefault = dev.chungjungsoo.gptmobile.data.github.GitHubIntegrationExecutionMode.forNewWorkflow(integrationProfile, featureSettings) == dev.chungjungsoo.gptmobile.data.github.GitHubIntegrationExecutionMode.AI_ASSISTED,
                            onPickScanPage = pickScanPage,
                            onImages = studios.onImages,
                            onLibrary = { studio.show(StudioLaunch(library = true)) },
                            onMeshes = studios.onMeshes,
                            imageSettings = studios.settings,
                            editingImagePrompt = studio.composer.editingPrompt?.takeIf { studios.onImages != null },
                            onCancelImagePrompt = {
                                studio.composer.clear()
                                chatViewModel.question.edit { replace(0, length, "") }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            inputState = chatViewModel.question,
                            diagnostics = composerDiagnostics,
                            showWorkflow = chatToolConfig.github != null || startup.visible && startup.selection.mode == dev.chungjungsoo.gptmobile.data.model.NewChatType.GITHUB,
                            workflows = chatToolConfig.github?.let { github ->
                                featureSettings.githubProfileOverrides[github.mainProfileUid]?.quickWorkflows
                                    ?: dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride.newProfile.quickWorkflows
                            }.orEmpty(),
                            chatEnabled = if (startup.visible) startup.selection.ready else canUseChat,
                            sendButtonEnabled = composerSendEnabled,
                            isPreparingSend = sendPreparation.isNotEmpty(),
                            isRunning = !isIdle,
                            selectedAttachments = selectedAttachments,
                            onFileSelected = chatViewModel::importChatFile,
                            onFileRemoved = { filePath -> chatViewModel.removeSelectedFile(filePath) },
                            onFileRetry = chatViewModel::retrySelectedFile,
                            stopInProgress = stopInHeader,
                            onCancelButtonClick = ::stopGeneration,
                            onComposerFocusChanged = { focused ->
                                if (focused) voiceControls?.pauseCapture?.invoke()
                                dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.composerFocusChanged(focused)
                            },
                            composerActions = { leadingActions, trailingActions ->
                                // Reset only the effort editor when its room or send admission changes.
                                // The message field keeps its own focus and draft lifecycle.
                                if (showResearchPanels) {
                                    ChatComposerActionRow(leadingActions, trailingActions)
                                } else {
                                    key(effortOwner, effortEnabled) {
                                        IntelligenceEffortControls(
                                            effort = chatToolConfig.intelligenceEffort,
                                            onSelect = { effort -> chatViewModel.applyComposerIntelligenceEffort(effortOwner, effort) },
                                            enabled = effortEnabled,
                                            leadingActions = leadingActions,
                                            trailingActions = trailingActions
                                        )
                                    }
                                }
                            }
                        ) {
                            studios.send()
                        }
                    }
                    if (!photoDock && (combinedChat || (multiChatTabsVisible && chatViewModel.enabledPlatformsInChat.size > 1))) {
                        val dockTurn = bottomProfileTurn
                        val dockMessage = groupedMessages.userMessages.getOrNull(dockTurn)
                        val dockKey = dockMessage?.let { chatMessagePairKey(it, dockTurn) }
                        val replies = groupedMessages.assistantMessages.getOrNull(dockTurn).orEmpty()
                        val combined = chatRoom.conversationMode == ConversationMode.COMBINED
                        val frozenProfiles = if (combined) {
                            rememberCombinedResponseProfiles(
                                replies,
                                chatViewModel.enabledPlatformsInChat,
                                enabledPlatformLookup.mapValues { it.value.name },
                                activePlatformUids.toSet() - disabledPlatformUids,
                                dockTurn == lastMessageIndex && !isIdle,
                                agentRunsById
                            )
                        } else {
                            emptyList()
                        }
                        val combinedReady = if (combined && dockTurn >= 0) {
                            combinedProfileTabsReady(
                                replies.firstOrNull { it.isCombinedSynthesis() },
                                frozenProfiles,
                                agentRunsById
                            )
                        } else {
                            false
                        }
                        val dockProfiles = combinedVisibleTabs(frozenProfiles, combinedReady)
                        SourceStructureDock(!combined || structureEnabled) {
                            ChatStartupControlReveal(startup, slide = true) { enabled ->
                                ChatProfileDock(
                                    enabled = enabled && (!combined || structureEnabled),
                                    profileUids = if (combined) dockProfiles.map { it.uid } else chatViewModel.enabledPlatformsInChat,
                                    combinedProfilesReady = dockProfiles.isNotEmpty(),
                                    names = enabledPlatformLookup.mapValues { it.value.name } + frozenProfiles.associate { it.uid to it.name },
                                    selectedUid = if (combined) inspectedCombinedProfileUid.takeIf { inspectedCombinedTurn == dockKey && dockProfiles.any { it.uid == inspectedCombinedProfileUid } } else chatViewModel.enabledPlatformsInChat.getOrNull(indexStates.getOrElse(dockTurn) { 0 }),
                                    pausedUids = disabledPlatformUids,
                                    generatingUids = if (combined) frozenProfiles.filter { it.status == CombinedResponseStatus.GENERATING }.mapTo(hashSetOf()) { it.uid } else chatViewModel.enabledPlatformsInChat.filterIndexed { index, _ -> dockTurn == lastMessageIndex && loadingStates.getOrNull(index) == ChatViewModel.LoadingState.Loading }.toSet(),
                                    combined = combined,
                                    combinedWaiting = combined && dockTurn >= 0 && !combinedReady,
                                    combinedGenerating = combined && dockTurn >= 0 && combinedAnswerStatus(replies.firstOrNull { it.isCombinedSynthesis() }, frozenProfiles, agentRunsById) == CombinedResponseStatus.GENERATING,
                                    onSelect = { uid ->
                                        isHoldingEntryCenter = false
                                        isFollowingBottom = false
                                        isModelTabPositionLocked = true
                                        if (combined) {
                                            inspectedCombinedTurn = dockKey.takeIf { uid != null }
                                            inspectedCombinedProfileUid = uid
                                        } else if (uid != null && dockTurn >= 0) {
                                            val index = chatViewModel.enabledPlatformsInChat.indexOf(uid)
                                            if (index >= 0) chatViewModel.updateChatPlatformIndex(dockTurn, index)
                                        }
                                    },
                                    onPause = chatViewModel::togglePlatformDisabled,
                                    failedUids = if (combined) frozenProfiles.filter { it.status == CombinedResponseStatus.FAILED }.mapTo(hashSetOf()) { it.uid } else replies.filter { response -> response.currentRunId?.let(agentRunsById::get)?.status in setOf(AgentRunStatus.FAILED, AgentRunStatus.CANCELED, AgentRunStatus.INTERRUPTED, AgentRunStatus.PARTIAL, AgentRunStatus.EVIDENCE_MISSING, AgentRunStatus.BLOCKED) }.mapNotNull { it.platformType }.toSet(),
                                    responseLabels = frozenProfiles.associate { profile ->
                                        profile.uid to when {
                                            profile.message?.content.isNullOrBlank() -> "No response"
                                            profile.status == CombinedResponseStatus.FAILED -> "Partial answer"
                                            replies.firstOrNull { it.isCombinedSynthesis() }?.effectiveCombinedSources()?.any { it.platformUid == profile.uid } == true -> "Usable contribution"
                                            else -> "Response received"
                                        }
                                    },
                                    combinedLabel = replies.firstOrNull { it.isCombinedSynthesis() }?.effectiveTimeline()?.lastOrNull { it.combinedQuality != null }?.combinedQuality?.let { if (it.complete) "Completion checks passed" else "Partial answer" },
                                    combinedFailed = combined && dockTurn >= 0 && combinedAnswerStatus(replies.firstOrNull { it.isCombinedSynthesis() }, frozenProfiles, agentRunsById) == CombinedResponseStatus.FAILED,
                                    profileColorIdentities = if (combined) {
                                        ProfileAttributionPalette.forSelection(
                                            (chatViewModel.enabledPlatformsInChat + frozenProfiles.map { it.uid }).distinct(),
                                            featureSettings.profileAttributionColors
                                        )
                                    } else {
                                        emptyMap()
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        ChatConfigurationDialogs(chatViewModel, onOpenConversation, onNavigateToLocalModels, onProfileSettings) {
            if (!startup.visible && !chatRoom.privacyModeLocked) {
                val executionUid = chatToolConfig.github?.mainProfileUid ?: nextMessageProfileUid ?: activePlatformUids.singleOrNull()
                val selected = enabledPlatformLookup[executionUid]
                if (selected != null) {
                    GatewayInferenceControl(
                        profile = selected.copy(model = chatPlatformModels[selected.uid] ?: selected.model),
                        locked = selected.uid in featureSettings.localOnlyGatewayProfiles,
                        enabled = isIdle && sendPreparation.isEmpty() && pendingPrompts.isEmpty(),
                        onChange = { chatViewModel.setGatewayLocalOnly(selected.uid, it) }
                    )
                }
            }
        }

        if (showStatistics) {
            val usage by chatViewModel.conversationUsage.collectAsStateWithLifecycle()
            val counts by remember(chatRoom.id) { chatViewModel.conversationMessageCounts(chatRoom.id) }.collectAsStateWithLifecycle(initialValue = null)
            ChatStatisticsDialog(
                groupedMessages.assistantMessages.map { row -> row.count { it.id > 0 } },
                counts,
                toolEventsByRun.values.sumOf { it.size },
                usage
            ) { showStatistics = false }
        }
        if (showOutline) {
            AlertDialog(
                onDismissRequest = { showOutline = false },
                title = { Text("Table of contents") },
                text = {
                    LazyColumn {
                        if (hasOlderHistory) item { TextButton(onClick = { browseHistory(chatViewModel::loadOlderMessages) }) { Text("Load earlier turns") } }
                        itemsIndexed(groupedMessages.userMessages, key = { index, message -> chatMessagePairKey(message, index) }) { index, message ->
                            TextButton(onClick = {
                                isFollowingBottom = false
                                isHoldingEntryCenter = false
                                entryPositioned = true
                                revealedArchivedTurns = groupedMessages.userMessages.size
                                pendingJumpKey = chatMessagePairKey(message, index)
                                showOutline = false
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text((index + 1).toString().padStart(2, '0'), style = MaterialTheme.typography.titleMedium)
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(message.content.take(150), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("${groupedMessages.assistantMessages.getOrNull(index).orEmpty().count { it.id > 0 }} responses", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        if (hasNewerHistory) item { TextButton(onClick = { browseHistory(chatViewModel::loadNewerMessages) }) { Text("Load newer turns") } }
                    }
                },
                dismissButton = {
                    if (hasNewerHistory) {
                        TextButton(onClick = {
                            showOutline = false
                            chatViewModel.returnToLatest()
                        }) { Text("Return to latest") }
                    }
                },
                confirmButton = { TextButton(onClick = { showOutline = false }) { Text(stringResource(R.string.close)) } }
            )
        }
        if (showProfileManagement) {
            ChatProfileManagementDialog(
                profiles = appAllPlatforms.filter { it.uid in activePlatformUids },
                pausedUids = disabledPlatformUids,
                onPause = chatViewModel::togglePlatformDisabled,
                onRemove = { chatViewModel.setPlatformMembership(it, false) },
                onDismiss = { showProfileManagement = false },
                nextMessageUid = nextMessageProfileUid,
                onNextMessage = if (chatRoom.conversationMode != ConversationMode.COMBINED) chatViewModel::selectNextMessageProfile else null
            )
        }

        ChatEditingOverlays(chatViewModel, messageEditSession, isSelectTextSheetOpen)
    }
    if (standaloneHeader?.expanded != false) ChatStartupFlight(startup)
}

private data class ChatReplyControls(
    val question: ReplyQuestion?,
    val session: ReplyPredictionSession?,
    val prediction: NextReply?,
    val deeperTarget: DeeperFollowUpTarget?
)

/** Read the same collected state as the transcript without adding collectors or caching eligibility across turns. */
@Composable
private fun rememberChatReplyControls(
    chatViewModel: ChatViewModel,
    observations: ChatScreenObservations,
    activePlatformUidSet: Set<String>,
    isIdle: Boolean,
    inspectingCombinedSource: Boolean,
    awaitingGitHubTurn: Boolean,
    entryPositioned: Boolean,
    startupVisible: Boolean,
    canUseChat: Boolean,
    composerSendEnabled: Boolean,
    hasPendingInteraction: Boolean,
    recoveryBlocked: Boolean,
    editingImagePrompt: Boolean,
    effortEnabled: Boolean
): ChatReplyControls {
    val voiceControls = dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoiceMessageControls.current
    val chatRoom by observations.conversation.chatRoom
    val groupedMessages by observations.conversation.groupedMessages
    val featureSettings by observations.conversation.featureSettings
    val chatToolConfig by observations.conversation.chatToolConfig
    val agentRunsById by observations.conversation.agentRunsById
    val activeAgentRuns by observations.conversation.activeAgentRuns
    val toolEventsByRun by observations.conversation.toolEventsByRun
    val indexStates by observations.conversation.indexStates
    val combinedFailures by observations.conversation.combinedFailures
    val reasoningRecoveries by observations.conversation.reasoningRecoveries
    val isLoaded by observations.conversation.isLoaded
    val hasNewerHistory by observations.conversation.hasNewerHistory
    val sendPreparation by observations.composer.sendPreparation
    val pendingPrompts by observations.composer.pendingPrompts
    val queuedPromptCount by observations.composer.queuedPromptCount
    val gatewayQueueState by observations.composer.gatewayQueueState
    val selectedAttachments by observations.composer.selectedAttachments
    val nextMessageProfileUid by observations.composer.nextMessageProfileUid
    val disabledPlatformUids by observations.composer.disabledPlatformUids
    val activePlatformUids by observations.composer.activePlatformUids
    val delegationRecoveryRequests by observations.decisions.delegationRecoveryRequests
    val lastMessageIndex = groupedMessages.userMessages.lastIndex
    val combinedChat = chatRoom.conversationMode == ConversationMode.COMBINED
    val githubPromptMode = chatToolConfig.github != null
    val latestTurn = groupedMessages.userMessages.lastOrNull()
    val canUseCompletedAnswer = isIdle &&
        isLoaded &&
        !hasNewerHistory &&
        latestTurn?.chatId == chatRoom.id &&
        (voiceControls == null || !chatViewModel.voiceReplyPolicy.translationOnly) &&
        chatToolConfig.voiceResponsePolicy?.translationOnly != true &&
        !inspectingCombinedSource &&
        !awaitingGitHubTurn &&
        activeAgentRuns.values.none { it.chatId == chatRoom.id }
    val questionSource = if (canUseCompletedAnswer) {
        clarificationSource(
            latestTurn,
            groupedMessages.assistantMessages.lastOrNull().orEmpty(),
            indexStates.getOrElse(lastMessageIndex) { 0 },
            combinedChat,
            agentRunsById
        )
    } else {
        null
    }
    val canOfferReply = entryPositioned &&
        voiceControls?.canAnswerQuestion?.invoke() != false &&
        !startupVisible &&
        canUseChat &&
        composerSendEnabled &&
        sendPreparation.isEmpty() &&
        pendingPrompts.isEmpty() &&
        queuedPromptCount == 0 &&
        gatewayQueueState == null &&
        selectedAttachments.isEmpty() &&
        !hasPendingInteraction &&
        delegationRecoveryRequests.none { it.chatId == chatRoom.id }
    val replyQuestion = rememberReplyQuestion(
        latestTurn,
        questionSource,
        voice = voiceControls != null,
        ephemeral = chatRoom.ephemeralQuestions(),
        edits = voiceControls?.questionEdits ?: rememberReplyQuestionEdits(latestTurn, voiceControls != null, chatRoom.ephemeralQuestions()),
        visible = canOfferReply &&
            chatViewModel.question.text.isEmpty() &&
            chatRoom.acceptsClarification(questionSource, activePlatformUidSet, disabledPlatformUids, nextMessageProfileUid)
    )
    val predictionSession = if (!LocalPrivateChat.current && !chatRoom.ephemeralQuestions() && !startupVisible && isLoaded && chatRoom.id > 0) {
        chatViewModel.replyPredictions
    } else {
        null
    }
    val predictionSource = if (predictionSession != null &&
        canOfferReply &&
        canUseCompletedAnswer &&
        replyQuestion == null &&
        combinedFailures.isEmpty() &&
        !recoveryBlocked &&
        !editingImagePrompt
    ) {
        (
            questionSource ?: clarificationSource(
                latestTurn,
                groupedMessages.assistantMessages.lastOrNull().orEmpty(),
                indexStates.getOrElse(lastMessageIndex) { 0 },
                combinedChat,
                agentRunsById,
                forPrediction = true
            )
            )?.takeIf {
            chatRoom.acceptsClarification(it, activePlatformUidSet, disabledPlatformUids, nextMessageProfileUid) &&
                it.currentRunId !in reasoningRecoveries &&
                !isAssistantErrorMessage(it.content) &&
                (!githubPromptMode || hasCompletedGitHubAnswer(listOf(it), agentRunsById))
        }
    } else {
        null
    }
    val nextReply = rememberNextReply(
        predictionSession,
        predictionSource,
        (
            chatToolConfig.research?.effortPreset ?: chatToolConfig.intelligenceEffort
                ?: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED
            ).availableWhen(featureSettings.ultraIntelligenceEnabled),
        empty = chatViewModel.question.text.isEmpty()
    )
    val deeperTarget = if (effortEnabled &&
        replyQuestion == null &&
        isIdle &&
        !chatRoom.isTemporary &&
        !chatRoom.privacyModeLocked &&
        chatRoom.conversationMode == ConversationMode.STANDARD &&
        chatToolConfig.intelligenceEffort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT &&
        chatToolConfig.github == null &&
        chatToolConfig.combined == null &&
        chatToolConfig.research?.researchToggle != true &&
        chatToolConfig.voiceResponsePolicy == null &&
        queuedPromptCount == 0 &&
        nextMessageProfileUid == null &&
        chatViewModel.question.text.isBlank() &&
        selectedAttachments.isEmpty()
    ) {
        deeperFollowUpTarget(
            chatRoom.id,
            groupedMessages.userMessages.lastOrNull(),
            groupedMessages.assistantMessages.lastOrNull().orEmpty(),
            agentRunsById,
            toolEventsByRun
        )?.takeIf { activePlatformUids.singleOrNull() == it.run.profileUid }
    } else {
        null
    }
    return ChatReplyControls(replyQuestion, predictionSession, nextReply, deeperTarget)
}

private data class ChatResearchEntry(val landing: Boolean, val allowArchive: Boolean, val openLibrary: () -> Unit)

/** Keep the landing decision and its library dialog together, outside the main chat composition method. */
@Composable
private fun rememberChatResearchEntry(
    chatViewModel: ChatViewModel,
    observations: ChatScreenObservations,
    startup: ChatStartupExperience,
    showTopBar: Boolean,
    allowResearchPanels: Boolean,
    showResearchPanels: Boolean,
    onNewResearch: (() -> Unit)?,
    onNewChat: (() -> Unit)?
): ChatResearchEntry {
    val context = LocalContext.current
    val chatRoom by observations.conversation.chatRoom
    val chatToolConfig by observations.conversation.chatToolConfig
    val featureSettings by observations.conversation.featureSettings
    val isLoaded by observations.conversation.isLoaded
    val groupedMessages by observations.conversation.groupedMessages
    val hasOlderHistory by observations.conversation.hasOlderHistory
    val hasNewerHistory by observations.conversation.hasNewerHistory
    val loadingStates by observations.conversation.loadingStates
    val pendingPrompts by observations.composer.pendingPrompts
    val researchLandingCandidate = when {
        !showTopBar || !allowResearchPanels || chatToolConfig.github != null -> false
        chatRoom.privacyModeEnabled || chatRoom.privacyModeLocked -> false
        startup.visible ->
            startup.selection.ready &&
                !startup.selection.privacySelected &&
                startup.selection.mode == dev.chungjungsoo.gptmobile.data.model.NewChatType.RESEARCH &&
                startup.selection.mode in startup.modes
        startup.destination || !isLoaded || !showResearchPanels || chatRoom.id !in featureSettings.researchChatIds -> false
        groupedMessages.userMessages.isNotEmpty() || hasOlderHistory || hasNewerHistory || pendingPrompts.isNotEmpty() -> false
        else -> loadingStates.all { it == ChatViewModel.LoadingState.Idle }
    }
    val pendingEffort by chatViewModel.pendingResearchEffort.collectAsStateWithLifecycle()
    if (pendingEffort && allowResearchPanels) ResearchTheme { ResearchEffortPicker(chatViewModel) }
    val allowResearchArchive = !chatRoom.isTemporary && !chatRoom.privacyModeLocked && !chatRoom.privacyModeEnabled
    var researchLibraryOpen by rememberSaveable { mutableStateOf(false) }
    if (researchLibraryOpen && allowResearchPanels && chatToolConfig.github == null) {
        dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchLibraryDialog(
            onDismiss = { researchLibraryOpen = false },
            allowDownloads = allowResearchArchive,
            chatId = chatRoom.id.takeIf { allowResearchArchive && it > 0 },
            onNewQuestion = {
                researchLibraryOpen = false
                chatViewModel.startNewResearchQuestion(it)
            },
            onContinue = {
                researchLibraryOpen = false
                chatViewModel.continueSavedResearch(it)
            },
            onNewResearch = {
                researchLibraryOpen = false
                when {
                    chatRoom.isTemporary -> Toast.makeText(context, "Close this temporary chat before starting new research.", Toast.LENGTH_LONG).show()
                    onNewResearch != null -> onNewResearch()
                    startup.visible -> chatViewModel.chooseStartupMode(dev.chungjungsoo.gptmobile.data.model.NewChatType.RESEARCH)
                    else -> onNewChat?.invoke()
                }
            }
        )
    }
    return ChatResearchEntry(researchLandingCandidate, allowResearchArchive) { researchLibraryOpen = true }
}

/** Keep per-turn lookups out of the hot transcript method and skip the response index for ordinary chats. */
@Composable
private fun rememberDesignTracking(
    chatId: Int,
    userMessages: List<MessageV2>,
    assistantMessages: List<List<MessageV2>>,
    agentRunsById: Map<String, AgentRun>
): Pair<Map<String, AgentRun>, Map<Int, MessageV2>> {
    val designRuns = remember(userMessages, agentRunsById, chatId) {
        val references = userMessages.filter { it.chatId == chatId }.mapNotNull { message ->
            message.content.lineSequence().lastOrNull { it.startsWith("Design tracking: ") }
                ?.removePrefix("Design tracking: ")?.let { message.id to it }
        }.toMap()
        agentRunsById.values.filter { it.chatId == chatId && it.userMessageId in references }
            .sortedBy { it.createdAt }
            .associate { references.getValue(it.userMessageId) to it }
    }
    val designResponses = remember(assistantMessages, designRuns.isEmpty()) {
        if (designRuns.isEmpty()) emptyMap() else assistantMessages.flatten().associateBy { it.id }
    }
    return designRuns to designResponses
}

@Composable
private fun rememberChatDecisions(
    chatViewModel: ChatViewModel,
    chatId: Int,
    githubDecisionScope: String?,
    conversationIdentity: String?,
    userMessages: List<MessageV2>,
    githubDecisions: List<dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision>,
    githubDecisionHistory: List<dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision>
): Pair<List<dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision>, Map<Int, List<dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision>>> {
    val scopedGitHubDecisions = remember(githubDecisions, chatId, githubDecisionScope) { githubDecisions.filter { it.chatId == chatId && it.workspace == githubDecisionScope } }
    val visibleGitHubDecisions = remember(scopedGitHubDecisions) { scopedGitHubDecisions.filter { it.requiresAnswer } }
    val historyMessageIds = remember(userMessages) { userMessages.map { it.id }.toSet() }
    LaunchedEffect(chatId, githubDecisionScope, conversationIdentity, historyMessageIds) {
        if (githubDecisionScope != null) chatViewModel.loadGitHubDecisionHistory(chatId, githubDecisionScope, historyMessageIds)
    }
    val transcriptDecisions = remember(githubDecisionHistory, scopedGitHubDecisions, chatId, githubDecisionScope) { (githubDecisionHistory.filter { it.chatId == chatId && it.workspace == githubDecisionScope } + scopedGitHubDecisions).associateBy { it.id }.values.toList() }
    val choicesByMessage = remember(transcriptDecisions) { transcriptDecisions.filter { it.requiresAnswer || it.answer != null }.groupBy { it.sourceMessageId } }
    return visibleGitHubDecisions to choicesByMessage
}

/** Independent composition groups keep lifecycle and dialog code outside the oversized screen method. */
@Composable
private fun rememberChatQuestionSubmission(
    chatViewModel: ChatViewModel,
    localNetworkRequired: androidx.compose.runtime.State<Boolean>,
    submitQuestion: () -> Unit
): () -> Unit {
    val context = LocalContext.current
    val needsLocalNetworkAccess by localNetworkRequired
    var requestedNotificationPermission by rememberSaveable { mutableStateOf(false) }
    var sendAfterNotificationPermission by rememberSaveable { mutableStateOf(false) }
    var sendAfterLocalNetworkPermission by rememberSaveable { mutableStateOf(false) }
    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && sendAfterLocalNetworkPermission) {
            submitQuestion()
        } else if (!granted) {
            Toast.makeText(context, R.string.local_network_permission_required, Toast.LENGTH_SHORT).show()
        }
        sendAfterLocalNetworkPermission = false
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        requestedNotificationPermission = true
        if (sendAfterNotificationPermission) {
            if (needsLocalNetworkAccess &&
                Build.VERSION.SDK_INT >= 37 &&
                ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
            ) {
                sendAfterLocalNetworkPermission = true
                localNetworkPermissionLauncher.launch(PERMISSION_ACCESS_LOCAL_NETWORK)
            } else {
                submitQuestion()
            }
        }
        sendAfterNotificationPermission = false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        chatViewModel.refreshLocalNetworkRequirement()
    }
    return {
        if (!requestedNotificationPermission &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            sendAfterNotificationPermission = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (needsLocalNetworkAccess &&
            Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            sendAfterLocalNetworkPermission = true
            localNetworkPermissionLauncher.launch(PERMISSION_ACCESS_LOCAL_NETWORK)
        } else {
            submitQuestion()
        }
    }
}

@Composable
private fun ChatScreenLifecycleEffects(
    chatViewModel: ChatViewModel,
    snackbarHost: androidx.compose.material3.SnackbarHostState,
    onOpenConversation: (Int, Boolean) -> Unit
) {
    val removedProfile by chatViewModel.removedCombinedProfile.collectAsStateWithLifecycle()
    LaunchedEffect(removedProfile) {
        removedProfile?.let { (_, name) ->
            val result = snackbarHost.showSnackbar("$name removed from this chat", actionLabel = "Undo", withDismissAction = true)
            chatViewModel.finishRemovedProfileNotice(result == androidx.compose.material3.SnackbarResult.ActionPerformed)
        }
    }
    // Only a focus bit and non-empty flag are observed on the UI thread.
    androidx.compose.runtime.DisposableEffect(chatViewModel) {
        onDispose { dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.clearComposer() }
    }
    LaunchedEffect(chatViewModel) {
        snapshotFlow { chatViewModel.question.text.isNotEmpty() }
            .distinctUntilChanged()
            .collect { hasDraft ->
                dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.composerDraftChanged(hasDraft)
            }
    }
    val branchNavigation by chatViewModel.branchNavigation.collectAsStateWithLifecycle()
    LaunchedEffect(branchNavigation) {
        branchNavigation?.let {
            chatViewModel.consumeBranchNavigation()
            onOpenConversation(it, true)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatSavedWorkflowInspectionDialog(
    chatViewModel: ChatViewModel,
    inspectedWorkflow: AgentRun?,
    agentRunsById: Map<String, AgentRun>,
    chatId: Int,
    onClear: () -> Unit
) {
    inspectedWorkflow?.let { expected ->
        val current = agentRunsById[expected.runId]
        if (current != null &&
            current.chatId == chatId &&
            dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowRecovery.sameIdentity(expected, current)
        ) {
            SavedWorkflowDialog(
                run = current,
                load = chatViewModel::loadSavedWorkflow,
                onRecover = { action ->
                    onClear()
                    chatViewModel.recoverInspectedWorkflow(current, action)
                },
                onClose = { onClear() }
            )
        } else {
            LaunchedEffect(expected) { onClear() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatQueuedJobInspectionDialog(chatViewModel: ChatViewModel) {
    val queuedJobInspection by chatViewModel.queuedJobInspection.collectAsStateWithLifecycle()
    queuedJobInspection?.let { result ->
        dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog(onDismissRequest = chatViewModel::dismissQueuedJobInspection, title = { Text("Saved task details") }, text = { androidx.compose.foundation.text.selection.SelectionContainer { Text(result) } }, confirmButton = { TextButton(onClick = chatViewModel::dismissQueuedJobInspection) { Text("Close") } })
    }
}

@Composable
private fun ChatGatewayConversationEffects(
    chatViewModel: ChatViewModel,
    chatId: Int,
    isTemporary: Boolean,
    githubMode: Boolean
) {
    GitHubChatPresenceEffect(chatId.takeIf { githubMode })
    val gatewayLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(chatId, isTemporary, gatewayLifecycle) {
        gatewayLifecycle.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            chatViewModel.observeGatewayConversation(chatId)
        }
    }
    LaunchedEffect(chatId, githubMode) { if (githubMode) chatViewModel.loadGitHubDecisions() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatResearchReviewDialogs(chatViewModel: ChatViewModel, chatId: Int) {
    val interruptedResearchReview by chatViewModel.interruptedResearchReview.collectAsStateWithLifecycle()
    val researchPlanReview by chatViewModel.researchPlanReview.collectAsStateWithLifecycle()
    val researchPlanSaving by chatViewModel.researchPlanSaving.collectAsStateWithLifecycle()
    researchPlanReview?.takeIf { it.chatId == chatId }?.let { review ->
        ResearchPlanScopeDialog(review, researchPlanSaving, chatViewModel::dismissResearchPlanReview, chatViewModel::saveResearchQuestionScope)
    }
    interruptedResearchReview?.let { review ->
        ResearchInterruptedRequestsDialog(review, chatViewModel::dismissInterruptedResearchReview, chatViewModel::authorizeReviewedResearchAttempt)
    }
}

@Composable
private fun ChatPendingDialogs(
    debugMode: Boolean,
    chatViewModel: ChatViewModel,
    chatId: Int,
    githubEnabled: Boolean,
    inputRequests: List<dev.chungjungsoo.gptmobile.data.agent.tool.McpInputRequest>,
    approvals: List<dev.chungjungsoo.gptmobile.data.permissions.ToolApproval>,
    delegationRecoveryRequests: List<dev.chungjungsoo.gptmobile.data.agent.tool.DelegationRecoveryRequest>,
    freeToolConsent: ChatViewModel.FreeToolConsentRequest?,
    combinedFailures: List<CombinedProfileFailure>,
    reasoningRecoveries: Map<String, ReasoningRecoveryUiState>,
    openProfileBilling: (String) -> Unit,
    gatewayModelPreparation: Map<String, GatewayModelPreparationState>,
    profileAttributionColors: Map<String, ProfileColorIdentity>,
    onProfileSettings: (String) -> Unit
) {
    delegationRecoveryRequests.firstOrNull { it.chatId == chatId }?.takeIf { !githubEnabled }?.let { request ->
        DelegationRecoveryDialog(
            request = request,
            onSwitch = { profileUid -> chatViewModel.respondDelegationRecovery(request.id, profileUid) },
            onCancelDelegation = { chatViewModel.respondDelegationRecovery(request.id, null) }
        )
    }
    ChatReasoningAdmissionDialog(chatViewModel, gatewayModelPreparation, onProfileSettings)
    ChatCombinedFailuresDialog(
        debugMode,
        chatViewModel,
        combinedFailures,
        reasoningRecoveries,
        profileAttributionColors,
        onProfileSettings,
        openProfileBilling
    )
    inputRequests.firstOrNull()?.takeIf { !githubEnabled }?.let {
        McpInputDialog(it, respond = chatViewModel::respondMcpInput)
    }
    approvals.firstOrNull()?.takeIf { !githubEnabled }?.let { approval ->
        ToolApprovalDialog(
            approval = approval,
            onDeny = { chatViewModel.decideToolApproval(approval.id, false) },
            onAllowOnce = { chatViewModel.decideToolApproval(approval.id, true) },
            onAllowInConversation = { chatViewModel.allowToolInConversation(approval.id) },
            onAlwaysAllowTool = { chatViewModel.alwaysAllowTool(approval.id) },
            onAlwaysAllowProvider = { chatViewModel.alwaysAllowToolProvider(approval.id) }
        )
    }
    freeToolConsent?.takeIf { !githubEnabled }?.let { request ->
        FreeToolConsentDialog(
            request = request,
            onAccept = chatViewModel::confirmFreeToolConsent,
            onDismiss = chatViewModel::dismissFreeToolConsent
        )
    }
}

/** Keep dialog state out of the transcript's captured parameters and observe options only while open. */
@Composable
private fun ChatConfigurationDialogs(
    chatViewModel: ChatViewModel,
    onOpenConversation: (Int, Boolean) -> Unit,
    onNavigateToLocalModels: () -> Unit,
    onProfileSettings: (String) -> Unit,
    gatewayInferenceSettings: @Composable () -> Unit
) {
    val context = LocalContext.current
    val isChatTitleDialogOpen by chatViewModel.isChatTitleDialogOpen.collectAsStateWithLifecycle()
    val isChatModelDialogOpen by chatViewModel.isChatModelDialogOpen.collectAsStateWithLifecycle()
    val locationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
        val granted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true || permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            chatViewModel.setDeviceLocationEnabled(true)
        } else {
            Toast.makeText(context, "Location permission is needed to share phone coordinates with this conversation.", Toast.LENGTH_LONG).show()
        }
    }
    if (!isChatTitleDialogOpen && !isChatModelDialogOpen) return
    val chatRoom by chatViewModel.chatRoom.collectAsStateWithLifecycle()
    if (isChatTitleDialogOpen) {
        ChatTitleDialog(
            initialTitle = chatRoom.title,
            onDefaultTitleMode = chatViewModel::generateDefaultChatTitle,
            onConfirmRequest = { title -> chatViewModel.updateChatTitle(title) },
            onDismissRequest = chatViewModel::closeChatTitleDialog
        )
    }

    if (isChatModelDialogOpen) {
        val appAllPlatforms by chatViewModel.platformsInApp.collectAsStateWithLifecycle()
        val activePlatformUids by chatViewModel.activePlatformUids.collectAsStateWithLifecycle()
        val disabledPlatformUids by chatViewModel.disabledPlatformUids.collectAsStateWithLifecycle()
        val groupedMessages by chatViewModel.conversationStructure.collectAsStateWithLifecycle()
        val indexStates by chatViewModel.indexStates.collectAsStateWithLifecycle()
        val chatPlatformModels by chatViewModel.chatPlatformModels.collectAsStateWithLifecycle()
        val availableChatTools by chatViewModel.availableChatTools.collectAsStateWithLifecycle()
        val downloadedLocalModels by chatViewModel.downloadedLocalModels.collectAsStateWithLifecycle()
        val academicGateways by chatViewModel.academicGateways.collectAsStateWithLifecycle()
        val featureSettings by chatViewModel.featureSettings.collectAsStateWithLifecycle()
        val chatToolConfig by chatViewModel.chatToolConfig.collectAsStateWithLifecycle()
        val dialogPlatformOrder = appAllPlatforms.filter { it.enabled }.map { it.uid }
        val platformNames = appAllPlatforms.associate { it.uid to it.name }
        val locationToolIds = availableChatTools.filter { tool ->
            val searchable = (tool.name + " " + tool.description + " " + tool.source).lowercase()
            "location" in searchable || "maps" in searchable || "geolocation" in searchable
        }.map { it.id }
        val webSearchToolIds = availableChatTools.filter { tool ->
            val searchable = (tool.name + " " + tool.description + " " + tool.source).lowercase()
            "web search" in searchable ||
                "web-search" in searchable ||
                "search web" in searchable ||
                "firecrawl" in searchable ||
                "perplexity" in searchable ||
                "exa" in searchable
        }.map { it.id }
        val initialCreativity = appAllPlatforms
            .filter { it.uid in activePlatformUids }
            .mapNotNull { it.temperature }
            .average()
            .takeIf { !it.isNaN() }
            ?.toFloat()
            ?: 0.5f
        val initialProfileUid = groupedMessages.assistantMessages.lastOrNull()
            ?.getOrNull(indexStates.lastOrNull() ?: 0)?.platformType
            ?.takeIf { it in activePlatformUids && it !in disabledPlatformUids }
            ?: activePlatformUids.firstOrNull { it !in disabledPlatformUids }.orEmpty()
        var currentProfileUid by remember(initialProfileUid) { mutableStateOf(initialProfileUid) }
        val combinedSaveState by chatViewModel.combinedSettingsSaveState.collectAsStateWithLifecycle()
        val combinedConversationIdentity by chatViewModel.combinedConversationIdentity.collectAsStateWithLifecycle()
        val githubCopilotPluginOn =
            dev.chungjungsoo.gptmobile.data.github.GitHubCopilotAgentMergePolicy.pluginEnabled(featureSettings)
        ChatModelDialog(
            intelligenceSettings = { ChatResponsePreferences(chatViewModel, !combinedSaveState.isCommitting, onProfileSettings) },
            gatewayInferenceSettings = gatewayInferenceSettings,
            conversationMode = chatRoom.conversationMode,
            conversationIdentity = combinedConversationIdentity,
            chatId = chatRoom.id,
            combinedSettings = featureSettings.conversationCombined[chatRoom.id] ?: dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings(),
            combinedSaveState = combinedSaveState,
            onConfirmCombined = chatViewModel::saveCombinedChatSettings,
            onSelectedProfileChanged = { currentProfileUid = it },
            isTemporary = chatRoom.isTemporary,
            onTemporaryChanged = chatViewModel::setTemporary,
            onForgetMemories = chatViewModel::forgetConversationMemories,
            parentChatId = chatRoom.parentChatId,
            onOpenParent = { onOpenConversation(it, false) },
            initialSelectedProfile = currentProfileUid,
            platformOrder = dialogPlatformOrder,
            activePlatformUids = activePlatformUids.toSet(),
            initialModels = appAllPlatforms.associate { it.uid to it.model } + chatPlatformModels,
            platformNames = platformNames,
            platformClientTypes = appAllPlatforms.associate { it.uid to it.compatibleType },
            platformApiUrls = appAllPlatforms.associate { it.uid to it.apiUrl },
            downloadedLocalModels = downloadedLocalModels,
            delegationSettings = chatToolConfig.effectiveDelegation(featureSettings.delegationFor(currentProfileUid)),
            delegationProfiles = appAllPlatforms.filter { it.enabled && it.uid !in activePlatformUids && !it.excludesMemory() },
            usesDefaultDelegation = chatToolConfig.delegation == null,
            researchSelection = chatToolConfig.research ?: dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection(depth = featureSettings.delegationFor(currentProfileUid).strategy),
            researchProfiles = appAllPlatforms,
            researchDefaults = featureSettings.researchFeature.intelligence,
            researchEffort = dev.chungjungsoo.gptmobile.data.research.feature.ResearchIntelligenceResolver.resolve(featureSettings, chatRoom.id, chatToolConfig)
                .settings?.takeIf { it.supported && it.enabled }?.let { chatToolConfig.intelligenceEffort ?: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED },
            researchUnlockReason = dev.chungjungsoo.gptmobile.data.model.researchReadinessReason(chatToolConfig.research ?: dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection(), featureSettings, currentProfileUid, appAllPlatforms.firstOrNull { it.uid == currentProfileUid }?.let { !it.disableAllTools && !it.disableRemoteTools } == true),
            academicGateways = academicGateways,
            onResearchChanged = chatViewModel::setConversationResearch,
            onAcademicConsent = { chatViewModel.grantAcademicResearch(currentProfileUid, chatToolConfig.research?.scope != dev.chungjungsoo.gptmobile.data.model.ResearchContentScope.WEB_ONLY) },
            onSaveResearchDefault = { chatViewModel.saveResearchDepthDefault(currentProfileUid, chatToolConfig.research?.depth ?: featureSettings.delegationFor(currentProfileUid).strategy) },
            onDelegationChanged = chatViewModel::setConversationDelegation,
            conversationReasoning = chatToolConfig.reasoning,
            onReasoningChanged = chatViewModel::setConversationReasoning,
            githubConversation = chatToolConfig.github != null,
            githubCopilotAvailable = chatToolConfig.github != null && !chatRoom.isTemporary && githubCopilotPluginOn,
            githubCopilotEnabled = dev.chungjungsoo.gptmobile.data.github.GitHubCopilotAgentMergePolicy.enabled(
                featureSettings,
                chatRoom.id,
                chatToolConfig.github
            ),
            onGitHubCopilotChanged = chatViewModel::setGitHubCopilotEnabled,
            localAssist = featureSettings.localAssist,
            onLocalAssistChanged = chatViewModel::setLocalAssist,
            initialCreativity = initialCreativity,
            locationToolsEnabled = locationToolIds.isNotEmpty() &&
                availableChatTools.any { it.id in locationToolIds && it.isEnabled && chatToolConfig.isToolEnabled(it.id) },
            webSearchToolsEnabled = webSearchToolIds.isNotEmpty() &&
                availableChatTools.any { it.id in webSearchToolIds && it.isEnabled && chatToolConfig.isToolEnabled(it.id) },
            locationToolsAvailable = locationToolIds.isNotEmpty(),
            webSearchToolsAvailable = availableChatTools.any { it.id in webSearchToolIds && it.isEnabled },
            disabledPlatformUids = disabledPlatformUids,
            onPlatformActiveChanged = chatViewModel::setPlatformMembership,
            onLocationToolsChanged = { enabled ->
                if (enabled && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    locationPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                } else {
                    chatViewModel.setDeviceLocationEnabled(enabled)
                    chatViewModel.setChatToolsEnabled(locationToolIds, enabled)
                }
            },
            mcpTools = availableChatTools.filter { it.source == "MCP" },
            isToolEnabled = chatToolConfig::isToolEnabled,
            onToolChanged = { id, enabled -> chatViewModel.setChatToolsEnabled(listOf(id), enabled) },
            loadModels = chatViewModel::loadProfileModels,
            onWebSearchToolsChanged = { enabled ->
                chatViewModel.setChatToolsEnabled(webSearchToolIds, enabled)
            },
            onNavigateToLocalModels = onNavigateToLocalModels,
            onDismissRequest = {
                if (chatRoom.conversationMode == ConversationMode.COMBINED) chatViewModel.abortCombinedChatSettingsSave() else chatViewModel.closeChatModelDialog()
            },
            onConfirmRequest = { models, creativity ->
                chatViewModel.updateChatPlatformModels(models)
                chatViewModel.updateChatCreativity(creativity)
                chatViewModel.closeChatModelDialog()
            }
        )
    }
}

/** Observe advanced response preferences only while Conversation Settings is open. */
@Composable
private fun ChatResponsePreferences(chatViewModel: ChatViewModel, enabled: Boolean, onProfileSettings: (String) -> Unit) {
    val room by chatViewModel.chatRoom.collectAsStateWithLifecycle()
    val identity by chatViewModel.combinedConversationIdentity.collectAsStateWithLifecycle()
    val ready by chatViewModel.voiceRoomReady.collectAsStateWithLifecycle()
    val preparing by chatViewModel.sendPreparation.collectAsStateWithLifecycle()
    val config by chatViewModel.chatToolConfig.collectAsStateWithLifecycle()
    val features by chatViewModel.featureSettings.collectAsStateWithLifecycle()
    val allProfiles by chatViewModel.platformsInApp.collectAsStateWithLifecycle()
    val active by chatViewModel.activePlatformUids.collectAsStateWithLifecycle()
    val disabled by chatViewModel.disabledPlatformUids.collectAsStateWithLifecycle()
    val models by chatViewModel.chatPlatformModels.collectAsStateWithLifecycle()
    val nextProfile by chatViewModel.nextMessageProfileUid.collectAsStateWithLifecycle()
    val history by chatViewModel.conversationStructure.collectAsStateWithLifecycle()
    val owner = dev.chungjungsoo.gptmobile.data.model.IntelligenceComposerOwner(room.id, identity, room.isTemporary)
    ConversationResponseSettings(
        effort = config.intelligenceEffort,
        onSelectEffort = { chatViewModel.applyComposerIntelligenceEffort(owner, it) },
        answerDetail = config.answerDetail,
        onSelectAnswerDetail = { chatViewModel.applyComposerAnswerDetail(owner, it) },
        enabled = enabled && ready && preparing.isEmpty(),
        profilePreview = { selectedEffort ->
            val profiles = remember(room, allProfiles, active, disabled, models, nextProfile, config, features, history, chatViewModel.question.text.toString()) {
                chatViewModel.configuredComposerProfiles()
            }
            if (profiles.isEmpty()) Text(stringResource(R.string.composer_profiles_unavailable), style = MaterialTheme.typography.bodySmall)
            profiles.forEach { profile ->
                val preference = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.capture(
                    profile.reasoning,
                    features.profileReasoningPreferences[profile.uid],
                    features.llamaReasoningModes[profile.uid].takeIf { profile.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA }
                )
                val preview = dev.chungjungsoo.gptmobile.presentation.ui.setting.effectiveProfileSettings(profile, preference, selectedEffort, config.reasoning)
                Text(profile.name, style = MaterialTheme.typography.titleSmall)
                Text(preview.summary, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    if (room.conversationMode == ConversationMode.COMBINED) chatViewModel.abortCombinedChatSettingsSave() else chatViewModel.closeChatModelDialog()
                    onProfileSettings(profile.uid)
                }, enabled = enabled) {
                    Text(stringResource(R.string.composer_edit_profile, profile.name))
                }
            }
        }
    )
}

/** Keep the active-row iteration outside the large transcript composable's DEX method. */
@Composable
private fun ChatActiveIntelligenceControls(
    currentRuns: List<ActiveAgentRun>,
    currentStatuses: Map<String, String>,
    enabledPlatformLookup: Map<String, PlatformV2>,
    chatViewModel: ChatViewModel
) {
    currentRuns.forEach { run ->
        run.intelligenceControl?.takeIf { currentStatuses[run.runId] == AgentRunStatus.RUNNING }?.let { control ->
            key(control.owner, control.revision) {
                IntelligenceActiveRunControls(
                    control,
                    enabledPlatformLookup[run.profileUid]?.name.orEmpty(),
                    onAction = { action -> chatViewModel.requestIntelligenceControl(control, action) }
                )
            }
        }
    }
}

/** Notice state belongs to its dialog group rather than the transcript composition. */
@Composable
internal fun ChatAvailabilityNotices(chatViewModel: ChatViewModel, onChooseProvider: () -> Unit) {
    val searchTargetNotice by chatViewModel.searchTargetNotice.collectAsStateWithLifecycle()
    searchTargetNotice?.let { notice ->
        AlertDialog(
            onDismissRequest = chatViewModel::clearSearchTargetNotice,
            title = { Text("Search result changed") },
            text = { Text(notice, Modifier.testTag("conversation-search-target-unavailable")) },
            confirmButton = { TextButton(onClick = chatViewModel::clearSearchTargetNotice) { Text("OK") } }
        )
    }
    val freeProviderNotice by chatViewModel.freeProviderNotice.collectAsStateWithLifecycle()
    freeProviderNotice?.let { notice ->
        AlertDialog(
            onDismissRequest = chatViewModel::dismissFreeProviderNotice,
            title = { Text("Provider unavailable") },
            text = { Text(notice) },
            confirmButton = {
                androidx.compose.material3.Button(onClick = {
                    chatViewModel.dismissFreeProviderNotice()
                    onChooseProvider()
                }) { Text("Choose another provider") }
            },
            dismissButton = { TextButton(onClick = chatViewModel::dismissFreeProviderNotice) { Text("Keep draft") } }
        )
    }
}

/** Dialog-local state stays conditional; exports use the parent scope after dismissal. */
@Composable
private fun ChatExportOptionsDialog(
    chatViewModel: ChatViewModel,
    owner: DiagnosticExportScope,
    debugMode: Boolean,
    includeUserMessages: Boolean,
    context: Context,
    exportScope: kotlinx.coroutines.CoroutineScope,
    onDismiss: () -> Unit
) {
    val diagnosticNotice by chatViewModel.diagnosticExportNotice.collectAsStateWithLifecycle()
    var resumableCapture by remember { mutableStateOf(false) }
    var resumableForensicSession by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(owner, diagnosticNotice) {
        resumableCapture = chatViewModel.resumableDiagnosticSession(owner) != null
        resumableForensicSession = chatViewModel.resumableDiagnosticSession(owner, DiagnosticContentMode.FULL_FORENSIC)
    }
    ChatExportDialog(
        onDismiss = { onDismiss() },
        debugMode = debugMode,
        includeUserMessages = includeUserMessages,
        diagnosticNotice = diagnosticNotice,
        restrictedDiagnostics = owner.restricted,
        forensicPreview = { chatViewModel.forensicDiagnosticPreview(owner) },
        onForensicDebugExport = {
            val consent = ForensicExportConsent.confirmed(owner)
            onDismiss()
            exportScope.launch { exportChat(context, chatViewModel, ChatExportFormat.DEBUG, owner, fullHistory = true, contentMode = DiagnosticContentMode.FULL_FORENSIC, forensicConsent = consent) }
        },
        onResumeForensicExport = resumableForensicSession?.let { reviewedSession ->
            {
                val consent = ForensicExportConsent.confirmed(owner, reviewedSession)
                onDismiss()
                exportScope.launch { exportChat(context, chatViewModel, ChatExportFormat.DEBUG, owner, resume = true, contentMode = DiagnosticContentMode.FULL_FORENSIC, forensicConsent = consent) }
            }
        },
        onFullDebugExport = {
            onDismiss()
            exportScope.launch { exportChat(context, chatViewModel, ChatExportFormat.DEBUG, owner, fullHistory = true) }
        },
        onReducedDebugExport = {
            onDismiss()
            exportScope.launch { exportChat(context, chatViewModel, ChatExportFormat.DEBUG, owner, reducedMemory = true) }
        },
        onResumeDebugExport = if (resumableCapture) {
            {
                onDismiss()
                exportScope.launch { exportChat(context, chatViewModel, ChatExportFormat.DEBUG, owner, resume = true) }
            }
        } else {
            null
        }
    ) { format ->
        onDismiss()
        exportScope.launch { exportChat(context, chatViewModel, format, owner) }
    }
}

@Composable
private fun ChatReasoningAdmissionDialog(
    chatViewModel: ChatViewModel,
    gatewayModelPreparation: Map<String, GatewayModelPreparationState>,
    onProfileSettings: (String) -> Unit
) {
    val reasoningAdmission by chatViewModel.reasoningAdmissionNotice.collectAsStateWithLifecycle()
    reasoningAdmission?.let { notice ->
        val tools by chatViewModel.chatToolConfig.collectAsStateWithLifecycle()
        dev.chungjungsoo.gptmobile.presentation.ui.setting.ReasoningAdmissionDialog(
            notice.copy(
                state = gatewayModelPreparation[notice.profileUid]?.takeIf { notice.modelReadiness && it.model == notice.model && it.observation?.requested == notice.requested }?.let {
                    notice.state.copy(checking = it.busy, observation = it.observation, preparation = it)
                } ?: notice.state
            ),
            onRecheck = chatViewModel::recheckReasoningAdmission,
            onSwitchToAuto = { chatViewModel.switchProfileReasoningToAuto(notice.profileUid) },
            onUseProfileSettings = tools.reasoning?.let {
                {
                    chatViewModel.setConversationReasoning(null)
                    chatViewModel.dismissReasoningAdmission()
                }
            },
            onSettings = {
                chatViewModel.dismissReasoningAdmission()
                onProfileSettings(notice.profileUid)
            },
            onChooseModel = {
                chatViewModel.dismissReasoningAdmission()
                chatViewModel.openChatModelDialog()
            },
            onDismiss = chatViewModel::dismissReasoningAdmission
        )
    }
}

@Composable
private fun ChatCombinedFailuresDialog(
    debugMode: Boolean,
    chatViewModel: ChatViewModel,
    combinedFailures: List<CombinedProfileFailure>,
    reasoningRecoveries: Map<String, ReasoningRecoveryUiState>,
    profileAttributionColors: Map<String, ProfileColorIdentity>,
    onProfileSettings: (String) -> Unit,
    openProfileBilling: (String) -> Unit
) {
    val failureTurn = combinedFailures.firstOrNull()?.userMessageId
    if (failureTurn != null) {
        CombinedFailuresDialog(
            debugMode = debugMode,
            failures = combinedFailures.filter { it.userMessageId == failureTurn },
            identities = ProfileAttributionPalette.forSelection(combinedFailures.map { it.profileUid }, profileAttributionColors),
            onRetry = chatViewModel::retryCombinedProfile,
            onRemove = chatViewModel::removeCombinedFailureProfile,
            onContinue = { chatViewModel.combineAvailableResults(failureTurn) },
            onDismiss = { chatViewModel.dismissCombinedFailures(failureTurn) },
            canContinue = chatViewModel.canCombineAvailable(failureTurn),
            onExclude = chatViewModel::excludeCombinedFailureForTurn,
            onCheckQueuedJob = chatViewModel::checkQueuedJob,
            onInspectSavedTask = chatViewModel::inspectSavedTask,
            recoveryStates = reasoningRecoveries,
            billingProfiles = combinedFailures.mapNotNull { it.profileUid.takeIf { uid -> chatViewModel.billingUrlForProfile(uid) != null } }.toSet(),
            onChangeSettings = onProfileSettings,
            onManageBilling = openProfileBilling,
            onRecheckReasoning = chatViewModel::recheckReasoningFailure,
            onSwitchToAuto = chatViewModel::switchProfileReasoningToAuto
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatEditingOverlays(
    chatViewModel: ChatViewModel,
    messageEditSession: ChatViewModel.MessageEditSession?,
    isSelectTextSheetOpen: Boolean
) {
    messageEditSession?.let { session ->
        when (session.role) {
            ChatViewModel.MessageEditRole.USER -> {
                UserMessageEditDialog(
                    initialQuestion = session.message,
                    attachments = session.attachments,
                    onFileSelected = chatViewModel::addMessageEditFile,
                    onCopyFailed = chatViewModel::notifyAttachmentCopyFailed,
                    onFileRemoved = chatViewModel::removeMessageEditFile,
                    onDismissRequest = chatViewModel::discardMessageEditDialog,
                    onConfirmRequest = { question ->
                        if (chatViewModel.saveUserMessageEdit(question, session.attachments)) {
                            chatViewModel.finishMessageEditDialog()
                        }
                    }
                )
            }

            ChatViewModel.MessageEditRole.ASSISTANT -> {
                AssistantMessageEditDialog(
                    initialMessage = session.message,
                    attachments = session.attachments,
                    onFileSelected = chatViewModel::addMessageEditFile,
                    onCopyFailed = chatViewModel::notifyAttachmentCopyFailed,
                    onFileRemoved = chatViewModel::removeMessageEditFile,
                    onDismissRequest = chatViewModel::discardMessageEditDialog,
                    onConfirmRequest = { message, thoughts ->
                        if (chatViewModel.saveAssistantMessageEdit(message, thoughts, session.attachments)) {
                            chatViewModel.finishMessageEditDialog()
                        }
                    }
                )
            }
        }
    }

    if (isSelectTextSheetOpen) {
        val selectedText by chatViewModel.selectedText.collectAsStateWithLifecycle()
        ModalBottomSheet(onDismissRequest = chatViewModel::closeSelectTextSheet) {
            SelectionContainer(
                modifier = Modifier
                    .padding(24.dp)
                    .heightIn(min = 200.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(selectedText)
            }
        }
    }
}

@Composable
internal fun ChatMessagePair(
    promptPosition: Modifier = Modifier,
    replyScroll: Modifier = Modifier,
    replyQuestion: ReplyQuestion? = null,
    previousDemoRow: List<MessageV2> = emptyList(),
    privateDemo: Boolean = false,
    reservedTurnHeight: Dp = 0.dp,
    awaitingGitHubTurn: Boolean = false,
    replyRevision: Long,
    replyVisible: Boolean,
    onAnswerDisplayed: (MessageV2) -> Unit,
    currentResearchTools: () -> dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig,
    githubAssistantReferences: GitHubAssistantReferenceContext? = null,
    messageIndex: Int,
    message: MessageV2,
    assistantMessages: List<MessageV2>,
    githubChoices: List<dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision> = emptyList(),
    onOpenGitHubChoice: (String) -> Unit = {},
    runQuestions: List<RunQuestion> = emptyList(),
    onContinueGitHubChoice: (String) -> Unit = {},
    onStopGitHubChoice: (String) -> Unit = {},
    agentRunsById: Map<String, AgentRun>,
    providerWaitDeadlines: Map<String, dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline>,
    activeAgentRuns: Map<String, ActiveAgentRun>,
    runNoticesById: Map<String, List<ChatRunNotice>>,
    toolEventsByRun: Map<String, List<ToolEvent>>,
    platformIndexState: Int,
    loadingStates: List<ChatViewModel.LoadingState>,
    enabledPlatformsInChat: List<String>,
    enabledPlatformLookup: Map<String, PlatformV2>,
    disabledPlatformUids: Set<String>,
    activePlatformUids: Set<String>,
    canUseChat: Boolean,
    isIdle: Boolean,
    isActiveMessage: Boolean,
    maximumUserChatBubbleWidth: Dp,
    maximumOpponentChatBubbleWidth: Dp,
    debugMode: Boolean = false,
    debugMemorySources: Map<String, DebugMemorySource> = emptyMap(),
    invocationsByRun: Map<String, List<dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation>> = emptyMap(),
    debugSettings: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings = dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings(),
    showReasoning: Boolean = true,
    combinedMode: Boolean = false,
    sourceProgress: androidx.compose.runtime.State<Float>? = null,
    tabsVisible: Boolean = true,
    selectedCombinedProfileUid: String? = null,
    onCombinedProfileClick: (String?) -> Unit = {},
    smartSuggestionsEnabled: Boolean = true,
    replyEffort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    latestUltraPrompt: Boolean = false,
    latestTurnAvailable: Boolean = true,
    isUserTyping: Boolean = false,
    targetMessageId: Int = -1,
    onTargetResponseOffset: (Int) -> Unit = {},
    onEditQuestion: (MessageV2) -> Unit,
    onEditAssistant: (Int, Int) -> Unit,
    onCopyText: (String) -> Unit,
    onCopyResponse: (String, MessageV2?) -> Unit = { text, _ -> onCopyText(text) },
    onPlatformClick: (Int, Int) -> Unit,
    onPlatformLongPress: (String) -> Unit,
    onSelectText: (String) -> Unit,
    onRetry: (Int, Int) -> Unit,
    onDiscardInterruptedRun: (String) -> Unit = {},
    onContinueWithTime: (Int, String?) -> Unit = { _, _ -> },
    reasoningRecoveries: Map<String, ReasoningRecoveryUiState> = emptyMap(),
    onRecheckReasoning: (Int, Int) -> Unit = { _, _ -> },
    onProfileSettings: (String) -> Unit = {},
    onManageBilling: (String) -> Unit = {},
    onSwitchToAuto: (String) -> Unit = {},
    onRetryCombinedMerge: (Int) -> Unit = {},
    onReviseCombinedAnswer: (Int, dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerRevisionTarget) -> Unit = { _, _ -> },
    onTryAnotherCombinedWriter: (Int) -> Unit = {},
    onReviewCombinedPrimary: () -> Unit = {},
    onReviewCombinedFailures: () -> Unit = {},
    onRegenerateWithSelectedPrimary: (Int) -> Unit = {},
    onCheckCombinedQueuedJob: (Int) -> Unit = {},
    onCheckQueuedRun: (String) -> Unit = {},
    onInspectSavedTask: (String) -> Unit = {},
    onReviewWorkflow: ((dev.chungjungsoo.gptmobile.data.database.entity.AgentRun) -> Unit)? = null,
    onUseCombinedReply: (Int, String) -> Unit = { _, _ -> },
    onInspectContext: ((String) -> Unit)? = null,
    onFavoriteClick: ((chatId: Int, messageId: Int) -> Unit)?,
    onFavoriteLongPress: () -> Unit,
    onShowPreviousRevision: (Int, Int) -> Unit,
    onShowNextRevision: (Int, Int) -> Unit,
    onContinueClick: (resumeReview: Boolean) -> Unit = {},
    onActionClick: (String) -> Unit = {},
    designLearningAllowed: Boolean = false,
    persistResponseHighlights: Boolean = false,
    gitHubDesignRuns: Map<String, AgentRun> = emptyMap(),
    gitHubDesignResponses: Map<Int, MessageV2> = emptyMap(),
    loadGitHubDesignProof: suspend (String, AgentRun, MessageV2) -> Set<String> = { _, _, _ -> emptySet() },
    gitHubDesignStates: kotlinx.coroutines.flow.StateFlow<Map<String, dev.chungjungsoo.gptmobile.data.github.GitHubDesignSelection>> = kotlinx.coroutines.flow.MutableStateFlow(emptyMap()),
    loadGitHubDesign: (String, dev.chungjungsoo.gptmobile.data.github.GitHubDesign) -> Unit = { _, _ -> },
    saveGitHubDesign: (String, dev.chungjungsoo.gptmobile.data.github.GitHubDesignSelection) -> Unit = { _, _ -> },
    implementGitHubDesign: (String, dev.chungjungsoo.gptmobile.data.github.GitHubDesignSelection) -> Unit = { _, _ -> },
    loadCombinedBlocks: suspend (dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference, Int, Int) -> List<dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock>,
    resolveCombinedMessage: suspend (MessageV2) -> MessageV2,
    loadCombinedSourceBlocks: suspend (dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference, dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse, Int, Int) -> List<dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock> = { _, _, _, _ -> emptyList() }
) {
    val documentScope = rememberCoroutineScope()
    val combinedSynthesisIndex = assistantMessages.indexOfFirst { it.isCombinedSynthesis() }
    val participatingUids = activePlatformUids - disabledPlatformUids
    val photoReply = if (combinedMode && combinedSynthesisIndex < 0) {
        remember(message.chatId, message.id, assistantMessages) { primaryPhotoReplyIndex(message, assistantMessages) }
    } else {
        null
    }
    val combinedProfiles = if (combinedMode && photoReply == null) {
        rememberCombinedResponseProfiles(
            responses = assistantMessages,
            platformUids = enabledPlatformsInChat,
            profileNames = enabledPlatformLookup.mapValues { it.value.name },
            participatingUids = participatingUids,
            preparing = isActiveMessage && !isIdle,
            runsById = agentRunsById
        )
    } else {
        emptyList()
    }
    val combinedIdentities = remember(combinedProfiles, debugSettings.profileAttributionColors) {
        if (!combinedMode) {
            emptyMap()
        } else {
            ProfileAttributionPalette.forSelection(
                (combinedProfiles.map { it.uid } + assistantMessages.flatMap { it.effectiveCombinedSources() }.map { it.platformUid }).distinct(),
                debugSettings.profileAttributionColors
            )
        }
    }
    val attributionSurface = MaterialTheme.colorScheme.surface
    val attributionColors = remember(combinedIdentities, attributionSurface) {
        combinedIdentities.mapValues { (_, identity) ->
            ProfileAttributionPalette.foreground(identity, attributionSurface)
        }
    }
    LaunchedEffect(combinedIdentities, attributionColors, attributionSurface) {
        if (combinedMode && dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.enabled == true) {
            combinedIdentities.forEach { (uid, identity) ->
                val color = attributionColors.getValue(uid)
                if (CombinedAttributionDiagnostics.changed("palette:$uid", "$identity|$color|$attributionSurface")) dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("CombinedPalette", "DISPLAY_COLOUR · profile=$uid · marker=${identity.marker} · hue=${identity.hue} · foreground=$color · background=$attributionSurface · contrast=${ProfileAttributionPalette.contrast(color, attributionSurface)}")
            }
        }
    }
    val hasCombinedTabs = combinedMode && (combinedSynthesisIndex >= 0 || combinedProfiles.isNotEmpty())
    val combinedTabsReady = combinedMode &&
        combinedProfileTabsReady(
            assistantMessages.getOrNull(combinedSynthesisIndex),
            combinedProfiles,
            agentRunsById
        )
    val tabProfiles = combinedVisibleTabs(combinedProfiles, combinedTabsReady)
    val selectedProfile = tabProfiles.firstOrNull { it.uid == selectedCombinedProfileUid }
    val isSourceResponse = selectedProfile != null
    val isCombinedConversation = combinedMode && photoReply == null && !isSourceResponse
    // Keep profile-coloured prose visible in chat; verbose match diagnostics are opt-in and debug-only.
    val combinedStatus = combinedAnswerStatus(assistantMessages.getOrNull(combinedSynthesisIndex), combinedProfiles, agentRunsById)
    val targetAssistantIndex = assistantMessages.indexOfFirst { targetMessageId > 0 && it.id == targetMessageId }
    val displayPlatformIndex = when {
        photoReply != null -> photoReply
        selectedProfile != null -> selectedProfile.assistantIndex
        isCombinedConversation -> combinedSynthesisIndex.takeIf { it >= 0 } ?: combinedProfiles.firstOrNull()?.assistantIndex ?: 0
        else -> platformIndexState
    }
    val synthesisMessage = assistantMessages.getOrNull(combinedSynthesisIndex)
    val sourceManifest = synthesisMessage?.effectiveCombinedManifest()
    val selectedSource = synthesisMessage?.effectiveCombinedSources()?.firstOrNull { it.platformUid == selectedProfile?.uid }
    val selectedSourceLoader = remember(sourceManifest, loadCombinedSourceBlocks) { combinedInspectionLoader(sourceManifest, loadCombinedSourceBlocks) }
    val selectedSourceReader = remember(selectedSource, selectedSourceLoader) {
        selectedSource?.takeIf { it.originalDocument != null }?.let {
            CombinedOriginalSourceReader(it, selectedSourceLoader, CombinedOperationOwner(messageId = synthesisMessage?.id, runId = sourceManifest?.runId, revisionId = sourceManifest?.revisionId, digest = it.originalDocument?.digest, profileUid = it.platformUid))
        }
    }
    DisposableEffect(selectedSourceReader) {
        selectedSourceReader?.beginTabTransition()
        onDispose { selectedSourceReader?.endTabTransition() }
    }
    val selectedAssistantMessage = if (selectedProfile != null) selectedProfile.message else assistantMessages.getOrNull(displayPlatformIndex)
    val responseInsetPx = with(LocalDensity.current) { 12.dp.roundToPx() }
    val synthesisStarted = isCombinedConversation && combinedSynthesisIndex >= 0
    val selectedRunId = selectedAssistantMessage?.effectiveRunId()
    // A contributor can be a retained projection of the synthesis row or a
    // standalone reply. Only the latter is eligible for that row's star and ink.
    val storedReply = selectedAssistantMessage?.takeIf { reply ->
        val stored = assistantMessages.getOrNull(displayPlatformIndex)
        reply.id > 0 &&
            reply.chatId == message.chatId &&
            stored != null &&
            stored.id == reply.id &&
            (!isSourceResponse || !stored.isCombinedSynthesis() && stored.effectiveRunId() == selectedRunId)
    }
    val retainedSource = if (storedReply == null &&
        selectedSource != null &&
        synthesisMessage != null &&
        synthesisMessage.chatId == message.chatId &&
        synthesisMessage.id > 0
    ) {
        retainedHighlightIdentity(
            synthesisMessage.id,
            synthesisMessage.effectiveRunId() ?: "revision:${synthesisMessage.activeRevisionIndex}",
            selectedSource.platformUid,
            selectedSource.attemptId ?: selectedSource.originalDocument?.digest ?: selectedSource.sourceDigest
        )
    } else {
        null
    }
    val agentRun = selectedRunId?.let(agentRunsById::get)
    val waitingForProvider = agentRun?.status in setOf(AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_MEMORY)
    val waitingForApproval = agentRun?.status == AgentRunStatus.WAITING_FOR_APPROVAL
    val visibleWait = selectedRunId?.let(providerWaitDeadlines::get)?.takeIf { it.runId == selectedRunId && it.fence == agentRun?.ownershipFence }
    val providerRetryAt = visibleWait?.effectiveRetryAt
    val effectiveAssistantContent = if (selectedSourceReader != null) "" else selectedAssistantMessage?.effectiveContent().orEmpty()
    val rawAssistantContent = remember(effectiveAssistantContent) {
        dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.withoutMetadata(effectiveAssistantContent)
    }
    val assistantContent = when {
        selectedSourceReader != null -> ""
        rawAssistantContent.isBlank() && selectedAssistantMessage?.currentRunId?.let(agentRunsById::get)?.status == AgentRunStatus.WAITING_REMOTE_JOB -> "Waiting for the saved remote job. Check its status without submitting another generation."
        rawAssistantContent.isBlank() && agentRun?.status == AgentRunStatus.INTERRUPTED ->
            dev.chungjungsoo.gptmobile.data.agent.interruptedConversationReport(selectedAssistantMessage?.effectiveTimeline().orEmpty())
        rawAssistantContent.isBlank() && waitingForApproval -> stringResource(R.string.github_approval_wait_saved)
        rawAssistantContent.isBlank() && isCombinedConversation && combinedStatus == CombinedResponseStatus.PAUSED && !waitingForProvider -> stringResource(R.string.provider_wait_saved)
        isCombinedConversation && !synthesisStarted && combinedStatus == CombinedResponseStatus.FAILED -> stringResource(R.string.combined_all_profiles_failed)
        isCombinedConversation && !synthesisStarted -> ""
        isSourceResponse && selectedProfile.status == CombinedResponseStatus.FAILED && isAssistantErrorMessage(rawAssistantContent) -> ""
        isSourceResponse && selectedProfile.status == CombinedResponseStatus.FAILED && selectedAssistantMessage?.content.isNullOrBlank() -> stringResource(R.string.combined_profile_no_response)
        isCombinedConversation -> combinedVisibleAnswer(rawAssistantContent, debugMode = false)
        else -> if (LocalChatProgressInHeader.current) rawAssistantContent.trimStart('\n', '\r') else rawAssistantContent
    }
    val designWorkspace = currentResearchTools().github
    val design = remember(assistantContent, designWorkspace, isSourceResponse) {
        if (designWorkspace != null && !isSourceResponse && !isCombinedConversation) {
            dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.parse(assistantContent)
        } else {
            null
        }
    }
    val displayedAssistantContent = if (design != null) {
        dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist.visibleText(assistantContent)
    } else {
        assistantContent
    }
    val assistantThoughts = if (isCombinedConversation && !synthesisStarted) {
        ""
    } else {
        selectedAssistantMessage?.effectiveThoughts().orEmpty()
    }
    val assistantTimeline = if (isCombinedConversation && !synthesisStarted) {
        emptyList()
    } else {
        selectedAssistantMessage?.effectiveTimeline().orEmpty().let { timeline ->
            if (isCombinedConversation && rawAssistantContent != assistantContent) {
                combinedVisibleTimeline(timeline, assistantContent)
            } else {
                timeline
            }
        }
    }
    val githubTask = message.content.takeIf { LocalChatProgressInHeader.current && !hasCombinedTabs }
    val savedFailure = visibleResponseFailure(assistantTimeline.lastOrNull { it.runError != null }?.runError, agentRun?.terminalError, agentRun?.status)
    val nativeDecisions = LocalGitHubNativeDecisions.current
    val approvalCardOrReceipt = LocalGitHubTurnApproval.current?.appliesTo(message) == true || nativeDecisions.any { it.chatId == message.chatId && it.sourceMessageId == message.id }
    val awaitingGitHubDelivery = awaitingGitHubTurn || githubTask != null && gitHubApprovalRetryBlock(savedFailure, approvalCardOrReceipt) != null
    val voiceReply = dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoiceMessageControls.current != null
    val readAssistantActionText: suspend () -> String = {
        val original = when {
            selectedSourceReader != null -> selectedSourceReader.readAll()
            githubTask != null && !combinedMode && selectedAssistantMessage?.effectiveCombinedManifest() == null ->
                gitHubResponsePresentation(displayedAssistantContent, assistantTimeline).text
            selectedAssistantMessage?.effectiveCombinedManifest() != null -> resolveCombinedMessage(selectedAssistantMessage).effectiveContent()
            else -> displayedAssistantContent
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val source = dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.withoutMetadata(original)
            val visible = when {
                '<' !in source -> source
                voiceReply -> dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText.richDetails(source)
                else -> dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText.withoutReasoning(source)
            }
            dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection.markdown(visible)
        }
    }
    val readLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val readLifecycleState by readLifecycle.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val retainedFailure = remember(selectedAssistantMessage, agentRun?.terminalError) { selectedAssistantMessage?.let { dev.chungjungsoo.gptmobile.data.agent.CombinedRecoveryFailure.retained(it, agentRun?.terminalError) } }
    val needsAnswerCorrection = isCombinedConversation && retainedFailure?.category == dev.chungjungsoo.gptmobile.data.agent.CombinedRecoveryCategory.REQUIREMENTS_UNMET
    val revisionTarget = remember(selectedAssistantMessage, agentRun, needsAnswerCorrection) {
        if (needsAnswerCorrection && selectedAssistantMessage != null && agentRun != null) runCatching { dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerRevisionTarget.capture(selectedAssistantMessage, agentRun) }.getOrNull() else null
    }
    val activeAgentRun = if (isCombinedConversation) {
        assistantMessages.asSequence().mapNotNull { it.currentRunId?.let(activeAgentRuns::get) }.firstOrNull()
    } else {
        selectedRunId?.let(activeAgentRuns::get)
    }
    val toolEvents = selectedRunId?.let(toolEventsByRun::get).orEmpty()
    val provenanceToolEvents = toolEventsForResponse(
        selected = selectedAssistantMessage,
        responses = assistantMessages,
        combined = isCombinedConversation,
        activeProfileUids = activePlatformUids - disabledPlatformUids,
        eventsByRun = toolEventsByRun
    )
    val referenceReceipts = remember(githubAssistantReferences != null, provenanceToolEvents) {
        if (githubAssistantReferences == null) {
            emptyList()
        } else {
            provenanceToolEvents.takeLast(128).filter { it.arguments.length <= 8_192 && it.result.orEmpty().length <= 32_768 }.map { event ->
                GitHubReferenceReceipt(event.toolName, event.arguments, event.result)
            }
        }
    }
    val receiptScopedGitHubReferences = if (githubAssistantReferences == null) null else rememberGitHubReceiptReferences(githubAssistantReferences, referenceReceipts)
    val canShowPreviousRevision = !isSourceResponse &&
        (
            selectedAssistantMessage?.let { assistantMessage ->
                assistantMessage.revisions.isNotEmpty() &&
                    assistantMessage.activeRevisionIndex < assistantMessage.revisions.lastIndex
            } ?: false
            )
    val canShowNextRevision = !isSourceResponse &&
        (
            selectedAssistantMessage?.let { assistantMessage ->
                assistantMessage.revisions.isNotEmpty() &&
                    assistantMessage.activeRevisionIndex != ACTIVE_REVISION_LATEST
            } ?: false
            )
    val selectedPlatformUid = selectedProfile?.uid ?: selectedAssistantMessage?.platformType ?: enabledPlatformsInChat.getOrElse(displayPlatformIndex) { "" }
    val assistantManifest = selectedAssistantMessage?.effectiveCombinedManifest()
    val assistantMessageId = selectedAssistantMessage?.id
    val assistantRevisionIndex = selectedAssistantMessage?.activeRevisionIndex
    val assistantTiming = remember(assistantMessageId, selectedRunId, assistantManifest?.revisionId, assistantRevisionIndex, selectedPlatformUid, assistantTimeline.size, assistantManifest?.blockCount) {
        Modifier.diagnosticFrameTiming(
            CombinedOperationOwner(
                screen = "Chat",
                messageId = assistantMessageId,
                runId = selectedRunId,
                revisionId = assistantManifest?.revisionId ?: assistantRevisionIndex?.let { "selected:$it" },
                profileUid = selectedPlatformUid.takeIf(String::isNotBlank),
                uiContext = UiOperationContext("Assistant", itemCount = assistantTimeline.size, blockCount = assistantManifest?.blockCount)
            )
        )
    }
    val isCurrentPlatformLoading = when {
        isCombinedConversation -> combinedStatus == CombinedResponseStatus.GENERATING
        isSourceResponse -> selectedProfile.status == CombinedResponseStatus.GENERATING
        else -> isActiveMessage && loadingStates.getOrElse(displayPlatformIndex) { ChatViewModel.LoadingState.Idle } == ChatViewModel.LoadingState.Loading
    }
    val isResponseLoading = if (hasCombinedTabs) isCurrentPlatformLoading else shouldShowAssistantResponseProgress(isCurrentPlatformLoading, activeAgentRun != null, agentRun?.status)
    val answerCanBeAcknowledged = githubTask == null || !awaitingGitHubDelivery && !isResponseLoading
    LaunchedEffect(replyRevision, replyVisible, selectedAssistantMessage, rawAssistantContent, readLifecycleState, answerCanBeAcknowledged) {
        if (answerCanBeAcknowledged && replyVisible && !isSourceResponse && readLifecycle.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            androidx.compose.runtime.withFrameNanos { }
            selectedAssistantMessage?.let { onAnswerDisplayed(it.copy(content = rawAssistantContent)) }
        }
    }
    val responseFailure = savedFailure.takeUnless { awaitingGitHubDelivery || ResponseStatusPolicy.paused(agentRun?.status) }
    // The typed notice and runError can be stored in separate timeline entries.
    val failureNotice = responseFailure?.let {
        assistantTimeline.lastOrNull { item -> item.profileFailure != null || item.taskVerificationFailure != null }
    }
    val responseFailureRecord = responseFailure?.let { error ->
        failureNotice?.profileFailure ?: dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.classify(error)
    }
    val interruptedResponse = showsInterruptedResponseControls(agentRun?.status, responseFailureRecord)
    val gatewayAdmission = gatewayAdmissionPresentation(responseFailureRecord)
    val repairGatewayProfile = debugSettings.githubProfileOverrides[selectedPlatformUid]?.engineeringGatewayProfileUid
        ?.let(enabledPlatformLookup::get)
    val approvalRetryBlock = gitHubApprovalRetryBlock(responseFailure, approvalCardOrReceipt)
    val recoveryPanelVisible = responseFailure != null && approvalRetryBlock == null
    val generatedWait = rawAssistantContent.isBlank() && assistantContent.isNotBlank() && ResponseStatusPolicy.paused(agentRun?.status)
    val reviewRetryBlock = approvalRetryBlock ?: dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.reviewRetryBlock(responseFailure)
    val responseRecoveryKind = responseFailureRecord?.let { profileRecoveryKind(it.category, responseFailure.orEmpty()) } ?: ProfileRecoveryKind.NONE
    val reviewWorkflow = if (onReviewWorkflow != null &&
        agentRun != null &&
        !hasCombinedTabs &&
        !isSourceResponse &&
        !waitingForProvider &&
        !waitingForApproval &&
        !awaitingGitHubDelivery &&
        gatewayAdmission == null &&
        responseRecoveryKind == ProfileRecoveryKind.NONE &&
        (failureNotice?.taskVerificationFailure != null || responseFailureRecord?.isTaskVerification == true) &&
        (githubTask != null || currentResearchTools().github != null) &&
        agentRun.status in setOf(AgentRunStatus.PARTIAL, AgentRunStatus.EVIDENCE_MISSING, AgentRunStatus.BLOCKED, AgentRunStatus.FAILED)
    ) {
        { onReviewWorkflow(agentRun) }
    } else {
        null
    }
    val gitHubChat = githubTask != null || designWorkspace != null
    val commitDecision = remember(gitHubChat, message.content, nativeDecisions) { if (gitHubChat) gitHubCommitDecisionBubble(message.content, nativeDecisions) else null }
    val visiblePrompt = remember(gitHubChat, message.content) {
        if (gitHubChat && message.content.startsWith("GitHub workspace: ")) {
            val prompt = dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.request(message.content)
            val preset = dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowPreset.fromRequest(prompt)
            if (preset == null) prompt else prompt.removeSuffix("\n[github-workflow-preset:${preset.id}]").trimEnd()
        } else {
            message.content
        }
    }
    val visibleQuestion = replyQuestion?.takeIf { it.answer == selectedAssistantMessage && !isSourceResponse }
    val canReply = visibleQuestion == null &&
        latestTurnAvailable &&
        isActiveMessage &&
        isIdle &&
        canUseChat &&
        !isSourceResponse &&
        selectedAssistantMessage != null &&
        !selectedAssistantMessage.hasHistoricalRevisionSelected() &&
        !isResponseLoading &&
        !awaitingGitHubDelivery &&
        !waitingForApproval &&
        !waitingForProvider &&
        !needsAnswerCorrection &&
        activeAgentRun == null &&
        githubChoices.isEmpty() &&
        runQuestions.isEmpty()
    val rowTiming = remember(selectedRunId, assistantMessages.size) {
        Modifier.diagnosticFrameTiming(CombinedOperationOwner(screen = "Chat", runId = selectedRunId, uiContext = UiOperationContext("ChatTurn", itemCount = assistantMessages.size)))
    }
    StableChatResponseViewport(contentKey = if (isCombinedConversation) "combined" else selectedPlatformUid, reservedHeight = reservedTurnHeight) {
        Column(
            modifier = Modifier.then(rowTiming)
                .fillMaxWidth()
                .onSizeChanged {
                    if (targetAssistantIndex >= 0) onTargetResponseOffset(it.height + responseInsetPx)
                }
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.End
        ) {
            Box(promptPosition) {
                if (commitDecision != null) {
                    GitHubDecisionBubble(commitDecision, Modifier.widthIn(max = maximumUserChatBubbleWidth))
                } else {
                    UserChatBubble(
                        modifier = Modifier.widthIn(max = if (message.attachments.any { it.isChatPhoto() }) maximumUserChatBubbleWidth * 1.075f else maximumUserChatBubbleWidth),
                        text = visiblePrompt,
                        ultraPrompt = message.isUltraPrompt(),
                        animateUltra = message.isUltraPrompt(),
                        privacyProtectedValues = remember(message) { message.effectivePrivacyProtectedValues() },
                        timestamp = (message.createdAt * 1000L).takeIf { debugSettings.messageTimestamps },
                        files = message.attachments,
                        photoRunStatus = agentRun?.status,
                        canGenerate = canUseChat && isIdle && selectedAssistantMessage != null,
                        onCopyClick = { onCopyText(visiblePrompt) },
                        onGenerateClick = { onRetry(messageIndex, displayPlatformIndex) }
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .then(replyScroll)
                .then(assistantTiming)
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = if (LocalChatProgressInHeader.current) 0.dp else 12.dp, bottom = 12.dp)
        ) {
            OpponentResponseContainer(
                isFavorite = selectedAssistantMessage?.isFavorite ?: false,
                modifier = Modifier
                    .fillMaxWidth()
                    .responseProfileSwipe(
                        count = if (combinedMode) (if (tabsVisible) tabProfiles.size + 1 else 1) else enabledPlatformsInChat.size,
                        selected = if (combinedMode) tabProfiles.indexOfFirst { it.uid == selectedProfile?.uid } + 1 else displayPlatformIndex,
                        select = { next ->
                            if (combinedMode) {
                                if (tabsVisible && tabProfiles.isNotEmpty()) onCombinedProfileClick(tabProfiles.getOrNull(next - 1)?.uid)
                            } else {
                                onPlatformClick(messageIndex, next)
                            }
                        }
                    )
            ) {
                if (isCombinedConversation && !isSourceResponse && combinedStatus == CombinedResponseStatus.COMPLETED) {
                    Text(
                        "Combined answer",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                if (isSourceResponse && selectedProfile.status == CombinedResponseStatus.FAILED) {
                    val failure = remember(selectedProfile, agentRunsById, message.content) {
                        combinedProfileFailures(
                            message.id,
                            message.content,
                            listOfNotNull(selectedProfile.message),
                            agentRunsById,
                            mapOf(selectedProfile.uid to selectedProfile.name),
                            emptyMap()
                        ).firstOrNull()
                    }
                    val details = selectedProfile.message?.effectiveRunId()?.let(agentRunsById::get)?.terminalError
                    Surface(
                        color = Color(0xFF353535),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("This profile couldn't finish", color = Color(0xFFF1F1F1), style = MaterialTheme.typography.titleSmall)
                            Text(combinedFailureHelp(failure?.category, details), color = Color(0xFFF1F1F1), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (isCombinedConversation && combinedSynthesisIndex < 0) {
                    val unavailable = assistantMessages.flatMap { it.timeline }.lastOrNull { it.combinedTurn?.deliveryStatus == "MERGE_UNAVAILABLE" }?.combinedTurn
                    if (unavailable != null) {
                        val anyUsableReply = combinedProfiles.any { it.message?.content?.isNotBlank() == true }
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (anyUsableReply) "Choose a primary for this answer" else "No usable replies yet", style = MaterialTheme.typography.titleSmall)
                            Text(unavailable.deliveryReason ?: if (anyUsableReply) "The selected primary cannot complete this answer. Your available replies are saved." else "The original request and saved drafts are available. Retry a profile or review the selection.", style = MaterialTheme.typography.bodySmall)
                            if (!anyUsableReply) TextButton(onClick = onReviewCombinedFailures) { Text("Review profile replies") }
                            TextButton(onClick = onReviewCombinedPrimary) { Text(if (anyUsableReply) "Review primary" else "Review profiles") }
                            TextButton(onClick = { onRegenerateWithSelectedPrimary(messageIndex) }, enabled = isIdle && canUseChat) { Text("Regenerate with selected primary") }
                        }
                    }
                }
                if (hasCombinedTabs && combinedStatus != CombinedResponseStatus.GENERATING) {
                    if (combinedStatus == CombinedResponseStatus.FAILED || needsAnswerCorrection || isSourceResponse) {
                        androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                            Column(Modifier.padding(12.dp)) {
                                Text(if (needsAnswerCorrection) "Draft saved" else stringResource(if (isSourceResponse) R.string.audit_saved_reply else R.string.audit_combining_failed), style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(R.string.audit_replies_saved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                retainedFailure?.let { failure ->
                                    Text(
                                        if (needsAnswerCorrection) {
                                            assistantTimeline.lastOrNull { it.combinedQuality?.finalAssessment == true }
                                                ?.combinedQuality
                                                ?.let(dev.chungjungsoo.gptmobile.data.agent.CombinedVerdict::explanation)
                                                ?: "The draft needs a correction before it can be finalized."
                                        } else if (failure.remoteJobStatus == "PENDING") {
                                            "The local wait ended; the remote job is still pending. Its receipt is saved. Use Check queued job to inspect it without submitting again."
                                        } else {
                                            "Final delivery: ${failure.category.name.lowercase().replace('_', ' ')}"
                                        },
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                                    if (combinedSynthesisIndex >= 0 && (combinedStatus == CombinedResponseStatus.FAILED || needsAnswerCorrection)) {
                                        if (needsAnswerCorrection) {
                                            TextButton(onClick = { revisionTarget?.let { onReviseCombinedAnswer(messageIndex, it) } }, enabled = isIdle && canUseChat && revisionTarget != null) { Text("Fix answer") }
                                        } else {
                                            TextButton(onClick = { onRetryCombinedMerge(messageIndex) }, enabled = isIdle && canUseChat) { Text(stringResource(R.string.audit_retry_combining)) }
                                        }
                                    }
                                    if (combinedSynthesisIndex >= 0 && combinedStatus == CombinedResponseStatus.FAILED && !needsAnswerCorrection) TextButton(onClick = { onTryAnotherCombinedWriter(messageIndex) }, enabled = isIdle && canUseChat) { Text("Try another writer") }
                                    if (!isSourceResponse) {
                                        androidx.compose.material3.FilledTonalButton(onClick = {
                                            val useful = combinedProfiles.firstOrNull { profile ->
                                                CombinedContributionUsability.assess(null, profile.message?.effectiveContent().orEmpty(), allowPartial = true, request = message.content, demo = profile.name.contains("PorchLM", true)).admitted
                                            } ?: combinedProfiles.firstOrNull()
                                            useful?.let { onCombinedProfileClick(it.uid) }
                                        }) { Text(stringResource(R.string.audit_view_replies)) }
                                    }
                                    if (isSourceResponse && combinedSynthesisIndex >= 0 && (assistantContent.isNotBlank() || selectedSourceReader != null)) TextButton(onClick = { selectedProfile?.let { onUseCombinedReply(messageIndex, it.uid) } }, enabled = isIdle && canUseChat) { Text("Use reply") }
                                }
                            }
                        }
                    }
                }
                val queuedForThisTurn = if (hasCombinedTabs) {
                    agentRunsById.values.any {
                        it.chatId == message.chatId && it.userMessageId == message.id && ResponseStatusPolicy.hasQueuedJob(it)
                    }
                } else {
                    agentRun?.status == AgentRunStatus.WAITING_REMOTE_JOB
                }
                if (queuedForThisTurn) {
                    TextButton(
                        onClick = {
                            if (hasCombinedTabs) onCheckCombinedQueuedJob(messageIndex) else selectedRunId?.let(onCheckQueuedRun)
                        },
                        enabled = isIdle && canUseChat
                    ) {
                        Text(if (hasCombinedTabs && combinedStatus == CombinedResponseStatus.COMPLETED) "Check earlier queued job" else "Check queued job")
                    }
                }
                if (hasCombinedTabs && selectedProfile == null) {
                    if (selectedAssistantMessage?.hasHistoricalRevisionSelected() == true && selectedAssistantMessage.effectiveCombinedSources().isEmpty()) {
                        Text(
                            stringResource(R.string.combined_archived_sources_unavailable),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                        )
                    }
                }
                val combinedPreviewVisible = isCombinedConversation && (combinedStatus == CombinedResponseStatus.GENERATING || combinedStatus == CombinedResponseStatus.PAUSED) && combinedProfiles.isNotEmpty()
                val hasCombinedHistory = synthesisStarted && combinedStatus == CombinedResponseStatus.COMPLETED && combinedProfiles.isNotEmpty()
                val combinedPreview = if (combinedPreviewVisible || hasCombinedHistory) {
                    rememberCombinedPreview(
                        profiles = combinedProfiles,
                        synthesizing = synthesisStarted && combinedStatus == CombinedResponseStatus.GENERATING,
                        toolEventsByRun = toolEventsByRun
                    )
                } else {
                    null
                }
                val previewWait = if (waitingForProvider) {
                    val formatter = android.text.format.DateFormat.getTimeFormat(androidx.compose.ui.platform.LocalContext.current)
                    PreviewTaskProjector.wait(agentRun?.status, visibleWait?.kind, providerRetryAt?.let { formatter.format(java.util.Date(it)) })
                } else {
                    null
                }
                if (previewWait != null && combinedPreviewVisible) {
                    CombinedWaitPreview(
                        wait = previewWait,
                        observed = selectedRunId?.let(activeAgentRuns::containsKey) == true,
                        otherLive = combinedPreview?.first?.live == true,
                        animate = debugSettings.responseAnimation
                    )
                }
                val featured = if (sourceProgress != null && !isResponseLoading) {
                    val origins = if (isSourceResponse) listOfNotNull(selectedSource) else synthesisMessage?.effectiveCombinedSources().orEmpty()
                    rememberFeaturedSourceIndex(provenanceToolEvents, origins.flatMap { it.evidenceRefs })
                } else {
                    FeaturedSourceIndex()
                }
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalUiDemoHost provides rememberUiDemoHost(
                        message.content,
                        selectedAssistantMessage,
                        previousDemoRow,
                        complete = !isResponseLoading &&
                            !isSourceResponse &&
                            !awaitingGitHubDelivery &&
                            (agentRun == null || agentRun.status == AgentRunStatus.COMPLETED) &&
                            (!isCombinedConversation || combinedStatus == CombinedResponseStatus.COMPLETED),
                        privateMode = privateDemo || LocalPrivateChat.current
                    ),
                    LocalSpokenMessage provides if (voiceReply) selectedAssistantMessage?.voiceIdentity() else null,
                    LocalDrawProfile provides selectedPlatformUid,
                    LocalStructureProgress provides sourceProgress,
                    LocalFeaturedSources provides featured,
                    LocalGitHubAssistantReferences provides receiptScopedGitHubReferences,
                    LocalTaskWaitKind provides visibleWait?.kind,
                    LocalReplyTint provides if (isActiveMessage && !isSourceResponse && selectedAssistantMessage?.hasHistoricalRevisionSelected() != true) {
                        val accepted = agentRun?.acceptedIntelligenceSettings
                        val initialEffort = remember(message.id, selectedPlatformUid, selectedRunId) {
                            replyEffort.takeIf { isResponseLoading }
                        }
                        replyTint(if (accepted != null) accepted.effort else initialEffort)
                    } else {
                        null
                    },
                    LocalPreviewWait provides previewWait
                ) {
                    selectedAssistantMessage?.let { response ->
                        dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMessageSpeaker(response, assistantContent)
                    }
                    // The profile dock marks a paused profile. Its saved replies retain full contrast.
                    OpponentChatBubble(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp)
                            .widthIn(max = maximumOpponentChatBubbleWidth),
                        canEdit = canUseChat && isIdle && !isSourceResponse,
                        canRetry = !ResponseStatusPolicy.paused(agentRun?.status) &&
                            (!recoveryPanelVisible || isCombinedConversation) &&
                            reviewWorkflow == null &&
                            gatewayAdmission == null &&
                            responseRecoveryKind == ProfileRecoveryKind.NONE &&
                            if (isCombinedConversation) {
                                canUseChat &&
                                    isIdle &&
                                    !isCurrentPlatformLoading &&
                                    activeAgentRun == null &&
                                    selectedAssistantMessage != null &&
                                    (!needsAnswerCorrection || revisionTarget != null) &&
                                    selectedPlatformUid in participatingUids &&
                                    enabledPlatformLookup[selectedPlatformUid]?.enabled == true
                            } else {
                                reviewRetryBlock == null &&
                                    !isSourceResponse &&
                                    canUseChat &&
                                    (isActiveMessage || agentRun?.status in setOf(AgentRunStatus.FAILED, AgentRunStatus.INTERRUPTED, AgentRunStatus.CANCELED, AgentRunStatus.PARTIAL, AgentRunStatus.EVIDENCE_MISSING, AgentRunStatus.BLOCKED)) &&
                                    !isCurrentPlatformLoading &&
                                    selectedPlatformUid in participatingUids
                            },
                        retryLabel = if (needsAnswerCorrection) {
                            "Fix answer"
                        } else if (isCombinedConversation) {
                            stringResource(if (combinedStatus == CombinedResponseStatus.FAILED) R.string.combined_retry else R.string.combined_regenerate)
                        } else if (interruptedResponse) {
                            "Resume"
                        } else {
                            stringResource(R.string.audit_generate_again)
                        },
                        isLoading = isResponseLoading,
                        isError = agentRun?.status == AgentRunStatus.FAILED && isAssistantErrorMessage(assistantContent),
                        isFavorite = selectedAssistantMessage?.isFavorite ?: false,
                        debugMode = debugMode,
                        showExecutionTrace = !isCombinedConversation,
                        combinedPreview = combinedPreview?.first,
                        combinedTurnId = if (isCombinedConversation) message.id else null,
                        // The selected message changes from a worker to synthesis within the same turn.
                        previewIdentity = if (combinedPreview != null) {
                            Triple(message.id, combinedProfiles.map { it.uid to it.message?.effectiveRunId() }, synthesisMessage?.activeRevisionIndex ?: -1)
                        } else {
                            null
                        },
                        previewEvents = combinedPreview?.second ?: toolEvents,
                        githubTask = githubTask,
                        // Standalone GitHub shares workspace progress without taking over delivery.
                        githubStepNotices = gitHubChat && !hasCombinedTabs,
                        awaitingGitHubDelivery = awaitingGitHubDelivery,
                        recoveryPanelVisible = recoveryPanelVisible || generatedWait || waitingForProvider,
                        generatedStatus = generatedWait,
                        responseIcon = if (githubTask != null) {
                            { GPTMobileIcon(loading = isResponseLoading, github = true) }
                        } else {
                            null
                        },
                        profileColorIdentity = selectedProfile?.uid?.let(combinedIdentities::get).takeIf { isSourceResponse },
                        invocations = invocationsByRun[selectedRunId].orEmpty(),
                        debugSettings = debugSettings,
                        debugMemorySources = debugMemorySources,
                        showReasoning = showReasoning,
                        text = displayedAssistantContent,
                        onShowQuestionText = visibleQuestion?.takeIf { it.open }?.let { question -> { question.open = false } },
                        privacyProtectedValues = remember(selectedAssistantMessage) { selectedAssistantMessage?.effectivePrivacyProtectedValues().orEmpty() },
                        combinedManifest = selectedAssistantMessage?.effectiveCombinedManifest(),
                        originalSource = selectedSourceReader,
                        loadCombinedBlocks = loadCombinedBlocks,
                        timestamp = selectedAssistantMessage?.let {
                            (agentRun?.createdAt ?: it.revisions.getOrNull(it.activeRevisionIndex)?.createdAt ?: it.createdAt) * 1000L
                        }?.takeIf { debugSettings.messageTimestamps },
                        thoughts = assistantThoughts,
                        timeline = assistantTimeline,
                        attachments = selectedAssistantMessage?.attachments.orEmpty(),
                        agentRun = agentRun,
                        hasGitHubChoices = githubChoices.isNotEmpty() || runQuestions.isNotEmpty(),
                        githubChoicePreview = {
                            runQuestions.forEach { question ->
                                key(question.runId, question.key) { RunQuestionPreview(question, onOpenGitHubChoice) }
                            }
                            GitHubChoicePreview(githubChoices, busy = !isIdle, onContinue = onContinueGitHubChoice, onStop = onStopGitHubChoice, onPending = onOpenGitHubChoice)
                        },
                        conversationId = selectedAssistantMessage?.chatId,
                        persistResponseHighlights = persistResponseHighlights && (storedReply != null || retainedSource != null),
                        highlightRunId = storedReply?.effectiveRunId(),
                        highlightEditIndex = storedReply?.highlightEditIndex(),
                        highlightChatId = message.chatId,
                        highlightStorageIdentity = retainedSource,
                        showSourceBar = !combinedMode,
                        combinedWording = if (hasCombinedTabs && selectedProfile == null) {
                            CombinedWordingPresentation(
                                assistantMessages.getOrNull(combinedSynthesisIndex)?.effectiveCombinedSources().orEmpty(),
                                attributionColors,
                                assistantMessages.getOrNull(combinedSynthesisIndex)?.effectiveTimeline()?.lastOrNull { it.combinedQuality != null }?.combinedQuality?.passages.orEmpty(),
                                assistantMessages.getOrNull(combinedSynthesisIndex)?.effectiveContent().orEmpty(),
                                profileMarkers = combinedIdentities.mapValues { it.value.marker.toString() },
                                loadSourceBlocks = remember(selectedAssistantMessage?.effectiveCombinedManifest(), loadCombinedSourceBlocks) { combinedInspectionLoader(selectedAssistantMessage?.effectiveCombinedManifest(), loadCombinedSourceBlocks) }
                            )
                        } else {
                            null
                        },
                        // Shared contribution controls render inside the mapped Markdown tree.
                        articleCards = {
                            if (debugSettings.researchFeature.articleCards) {
                                selectedAssistantMessage?.let { articleMessage ->
                                    dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchCitationCards(articleMessage, selectedPlatformUid.orEmpty(), debugSettings.researchFeature.compactCards, currentResearchTools, isStreaming = isCurrentPlatformLoading)
                                }
                            }
                        },
                        generationTiming = responseGenerationTiming(
                            agentRun.takeUnless { isCombinedConversation && !synthesisStarted },
                            if (isCombinedConversation) combinedProfiles.mapNotNull { it.message?.effectiveRunId()?.let(agentRunsById::get) } else emptyList()
                        ),
                        runNotices = selectedRunId?.let(runNoticesById::get).orEmpty(),
                        toolEvents = toolEvents,
                        locationToolEvents = provenanceToolEvents,
                        sourceToolEvents = provenanceToolEvents,
                        sourceProfilesByRun = remember(agentRunsById) { agentRunsById.mapValues { it.value.profileUid } },
                        contentIdentity = "${selectedAssistantMessage?.id ?: "turn:$messageIndex"}:$selectedPlatformUid:${selectedRunId.orEmpty()}:${selectedAssistantMessage?.activeRevisionIndex}:${selectedSource?.originalDocument?.digest.orEmpty()}",
                        toolbarIdentity = "${message.chatId}:${selectedAssistantMessage?.id ?: message.id}:$selectedPlatformUid",
                        revisionIndexLabel = selectedAssistantMessage?.takeIf { !isSourceResponse && it.revisions.isNotEmpty() }?.let { reply ->
                            val count = reply.revisions.size + 1
                            val current = if (reply.hasHistoricalRevisionSelected()) count - 1 - reply.activeRevisionIndex else count
                            stringResource(R.string.revision_counter, current, count)
                        },
                        canShowPreviousRevision = canShowPreviousRevision,
                        canShowNextRevision = canShowNextRevision,
                        onCopyClick = {
                            documentScope.launch { onCopyResponse(readAssistantActionText(), selectedAssistantMessage) }
                        },
                        onRetryClick = {
                            if (needsAnswerCorrection) revisionTarget?.let { onReviseCombinedAnswer(messageIndex, it) } else onRetry(messageIndex, displayPlatformIndex)
                        },
                        onInspectContext = selectedRunId?.let { id ->
                            onInspectContext?.let { inspect -> { inspect(id) } }
                        },
                        onEditClick = { onEditAssistant(messageIndex, displayPlatformIndex) },
                        onFavoriteClick = onFavoriteClick?.let { save ->
                            storedReply?.let { reply -> { save(reply.chatId, reply.id) } }
                        },
                        onFavoriteLongPress = onFavoriteLongPress,
                        onShowPreviousRevision = { onShowPreviousRevision(messageIndex, displayPlatformIndex) },
                        onShowNextRevision = { onShowNextRevision(messageIndex, displayPlatformIndex) },
                        isUserTyping = isUserTyping,
                        isLastMessage = isActiveMessage && !isSourceResponse,
                        replyPrompt = visiblePrompt,
                        replyEffort = replyEffort,
                        onContinueClick = onContinueClick.takeIf { canReply && (smartSuggestionsEnabled || ChatResponseActionParser.canResumeReview(assistantContent)) },
                        onActionClick = onActionClick.takeIf { canReply && smartSuggestionsEnabled }
                    )
                }
                if (visibleQuestion != null && !visibleQuestion.open) {
                    TextButton(onClick = { visibleQuestion.open = true }, modifier = Modifier.testTag("reopen_clarification")) {
                        Text("Show choices")
                    }
                }
                if (combinedMode && !isResponseLoading && (isSourceResponse || synthesisStarted)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
                        if (!isSourceResponse && combinedStatus == CombinedResponseStatus.COMPLETED && tabsVisible) {
                            val firstReply = tabProfiles.firstOrNull()
                            if (firstReply != null) {
                                TextButton(onClick = { onCombinedProfileClick(firstReply.uid) }) { Text("Model replies") }
                            }
                        }
                        CombinedChatSourcePicker(
                            identity = "${message.id}:${selectedProfile?.uid}:${selectedRunId.orEmpty()}:$assistantRevisionIndex",
                            answer = displayedAssistantContent,
                            events = provenanceToolEvents,
                            invocationsByRun = invocationsByRun,
                            sources = if (isSourceResponse) listOfNotNull(selectedSource) else synthesisMessage?.effectiveCombinedSources().orEmpty(),
                            manifest = sourceManifest,
                            finalAnswer = isCombinedConversation,
                            loadAnswer = loadCombinedBlocks,
                            loadSource = loadCombinedSourceBlocks
                        )
                    }
                }
                if (design != null && designWorkspace != null && message.id > 0) {
                    val scopeKey = dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions.workspaceKey(designWorkspace)
                    val designKey = "${message.chatId}:$scopeKey:${design.id}"
                    val designRun = gitHubDesignRuns[designKey]
                    GitHubDesignCard(
                        design = design,
                        storageKey = designKey,
                        learningAllowed = designLearningAllowed,
                        run = designRun,
                        response = designRun?.let { gitHubDesignResponses[it.assistantMessageId] },
                        loadProof = loadGitHubDesignProof,
                        states = gitHubDesignStates,
                        load = loadGitHubDesign,
                        save = saveGitHubDesign,
                        implement = implementGitHubDesign,
                        enabled = canUseChat && isIdle
                    )
                }
                responseFailure?.takeUnless { approvalRetryBlock != null }?.let { error ->
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            if (gatewayAdmission != null) {
                                gatewayAdmission.title
                            } else if (agentRun?.status == AgentRunStatus.PARTIAL) {
                                "Work remaining"
                            } else if (agentRun?.status == AgentRunStatus.EVIDENCE_MISSING) {
                                "Evidence needed"
                            } else if (agentRun?.status == AgentRunStatus.BLOCKED) {
                                if (debugMode) "Work blocked" else "Unable to complete"
                            } else {
                                stringResource(R.string.audit_response_interrupted)
                            },
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                        if (debugMode) {
                            val detail = remember(error, displayedAssistantContent) { ResponseStatusPolicy.failureDetail(error, displayedAssistantContent) }
                            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        } else {
                            Text(photoFailureMessage(responseFailureRecord?.category) ?: friendlyFailureMessage(error), style = MaterialTheme.typography.bodySmall)
                        }
                        gatewayAdmission?.let { admission ->
                            Text(admission.guidance, style = MaterialTheme.typography.bodySmall)
                            repairGatewayProfile?.let { gateway ->
                                TextButton(onClick = { onProfileSettings(gateway.uid) }, enabled = isIdle && canUseChat) {
                                    Text("Gateway connection settings · ${gateway.name}")
                                }
                            }
                            if (admission.canRetryAfterRepair && !hasCombinedTabs) {
                                TextButton(onClick = { onRetry(messageIndex, displayPlatformIndex) }, enabled = isIdle && canUseChat && reviewRetryBlock == null) {
                                    Text("Recheck gateway and retry")
                                }
                            }
                        }
                        if (!queuedForThisTurn && error.contains("QUEUE_") && selectedRunId != null) TextButton(onClick = { onCheckQueuedRun(selectedRunId) }) { Text(stringResource(R.string.audit_check_status)) }
                        if (!hasCombinedTabs) {
                            if (debugMode) reviewRetryBlock?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            if (dev.chungjungsoo.gptmobile.data.github.GitHubExecutionLimits.isExpiredFailure(error) ||
                                dev.chungjungsoo.gptmobile.data.github.GitHubExecutionLimits.isExpiredFailure(selectedAssistantMessage?.content)
                            ) {
                                if (isActiveMessage) {
                                    TextButton(onClick = { onContinueWithTime(messageIndex, selectedPlatformUid) }, enabled = isIdle && canUseChat) { Text("Continue for 10 minutes") }
                                }
                            } else if (reviewWorkflow != null && approvalRetryBlock == null) {
                                TextButton(onClick = reviewWorkflow, modifier = Modifier.testTag("chat_review_workflow")) {
                                    Text("Review requirements and saved work")
                                }
                            } else if (gatewayAdmission == null && responseRecoveryKind == ProfileRecoveryKind.NONE && approvalRetryBlock == null) {
                                if (interruptedResponse && agentRun != null) {
                                    Button(onClick = { onRetry(messageIndex, displayPlatformIndex) }, enabled = isIdle && canUseChat && reviewRetryBlock == null) { Text("Resume") }
                                    Text(if (agentRun.gatewayJobId != null) "Reconnects to the original remote job." else "Continues from the saved checkpoint. Exact stream recovery depends on provider support.", style = MaterialTheme.typography.bodySmall)
                                    TextButton(onClick = { onDiscardInterruptedRun(agentRun.runId) }, enabled = isIdle) { Text("Discard task") }
                                } else if (responseFailureRecord?.retryAllowed == true && responseFailureRecord.requestReplayAllowed != false) {
                                    TextButton(onClick = { onRetry(messageIndex, displayPlatformIndex) }, enabled = isIdle && canUseChat && reviewRetryBlock == null) { Text(if (agentRun?.status in setOf(AgentRunStatus.PARTIAL, AgentRunStatus.EVIDENCE_MISSING) && githubTask != null) "Resume saved task" else stringResource(R.string.audit_generate_again)) }
                                } else if (selectedRunId != null && reviewRetryBlock == null && !queuedForThisTurn) {
                                    TextButton(onClick = { onInspectSavedTask(selectedRunId) }, enabled = isIdle) { Text("Inspect saved task") }
                                }
                            } else if (gatewayAdmission == null && responseRecoveryKind != ProfileRecoveryKind.NONE) {
                                ProfileRecoveryActions(
                                    kind = responseRecoveryKind,
                                    profileName = enabledPlatformLookup[selectedPlatformUid]?.name ?: "Saved profile",
                                    state = reasoningRecoveries[selectedRunId],
                                    canManageBilling = profileBillingUrl(enabledPlatformLookup[selectedPlatformUid]) != null,
                                    onSettings = { onProfileSettings(selectedPlatformUid) },
                                    onBilling = { onManageBilling(selectedPlatformUid) },
                                    onRecheck = { onRecheckReasoning(messageIndex, displayPlatformIndex) },
                                    onSwitchToAuto = { onSwitchToAuto(selectedPlatformUid) },
                                    onRetry = { onRetry(messageIndex, displayPlatformIndex) },
                                    enabled = isIdle && canUseChat,
                                    failureDetail = error,
                                    failureCategory = responseFailureRecord?.category,
                                    onInspectCheckpoint = selectedRunId?.let { id -> { onInspectSavedTask(id) } }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchivedHistoryHeader(
    hiddenTurnCount: Int,
    onExpand: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onExpand)
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "^",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Light,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.72f),
            modifier = Modifier.semantics {
                contentDescription = "Show older conversation history ($hiddenTurnCount hidden)"
            }
        )
    }
}

private const val RECENT_EXPANDED_TURNS = 3
private const val ARCHIVE_REVEAL_STEP = 3

private fun chatMessagePairKey(message: MessageV2, index: Int): String = if (message.id > 0) {
    "message-${message.id}"
} else {
    "message-${message.createdAt}-$index"
}

@Composable
internal fun rememberChatListState(
    messageCount: Int,
    hasTargetMessage: Boolean = false
): LazyListState = key(if (hasTargetMessage) "target" else (messageCount > 0)) {
    rememberLazyListState(initialFirstVisibleItemIndex = if (hasTargetMessage) 0 else messageCount)
}

internal fun shouldAutoScrollToBottom(
    isFollowing: Boolean,
    isUserDragging: Boolean,
    isScrollInProgress: Boolean,
    isScrollingAway: Boolean,
    followIntentIsExplicit: Boolean = false
): Boolean = isFollowing &&
    !isUserDragging &&
    // GitHub's nested-scroll owner clears explicit follow intent on upward input.
    // The last direction may still describe that old gesture when our animation starts.
    (followIntentIsExplicit || !(isScrollInProgress && isScrollingAway))

@Composable
internal fun ChatBottomAutoScroller(
    listState: LazyListState,
    isEnabled: Boolean,
    animate: Boolean = true,
    githubMotion: Boolean = false
) {
    LaunchedEffect(listState, isEnabled, animate, githubMotion) {
        if (!isEnabled) return@LaunchedEffect

        // Observe measured growth, not token count. User gestures cancel the animation.
        snapshotFlow {
            val info = listState.layoutInfo
            // The final item is a fixed-height bottom anchor. Follow growth in
            // measured message rows and composer/keyboard viewport changes too,
            // without reacting to their scroll offsets or individual text tokens.
            Triple(
                info.totalItemsCount,
                info.visibleItemsInfo.map { it.index to it.size },
                Triple(info.viewportSize.height, info.beforeContentPadding, info.afterContentPadding)
            )
        }.distinctUntilChanged().conflate().collect { (totalItems, _, _) ->
            // Coalesce on the UI frame clock so layout, animation and Compose
            // idling all observe the pending scroll. A wall-clock delay can leave
            // the initial/growing viewport idle before following has started.
            androidx.compose.runtime.withFrameNanos { }
            if (totalItems > 0 && listState.canScrollForward) {
                val nearBottom = listState.gitHubDistanceToBottom() < listState.layoutInfo.viewportSize.height
                listState.animateToGitHubBottom(animate, durationMillis = if (githubMotion || !nearBottom) GITHUB_BOTTOM_FOLLOW_MILLIS else 240)
            }
        }
    }
}

internal suspend fun LazyListState.scrollToConversationEntry(targetItem: Int? = null, responseOffset: Int = 0, centerResponse: Boolean = false) {
    snapshotFlow { layoutInfo }.first { it.totalItemsCount > (targetItem ?: 0) && it.viewportSize.height > 0 }
    val index = targetItem ?: (layoutInfo.totalItemsCount - 1)
    val offset = if (centerResponse) {
        responseOffset - conversationEntryCenter(
            viewportStart = layoutInfo.viewportStartOffset,
            viewportEnd = layoutInfo.viewportEndOffset,
            topInset = layoutInfo.beforeContentPadding,
            bottomInset = layoutInfo.afterContentPadding
        )
    } else {
        responseOffset
    }
    if (index >= 0) scrollToItem(index, if (targetItem == null) 0 else offset)
}

internal suspend fun LazyListState.animateScrollToLatestChatMessage() {
    animateToGitHubBottom()
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun ChatTopBar(
    title: String,
    isTitleCustomized: Boolean,
    isMenuItemEnabled: Boolean,
    isModelItemEnabled: Boolean,
    onBackAction: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    onChatTitleItemClick: () -> Unit,
    onChatModelItemClick: () -> Unit,
    onExportChatItemClick: () -> Unit,
    onDisablePlatformClick: () -> Unit = {},
    onOutlineClick: () -> Unit = {},
    onStatisticsClick: () -> Unit = {},
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    startup: Boolean = false,
    revealProgress: Float = 1f,
    profileLabel: String? = null,
    profileMode: dev.chungjungsoo.gptmobile.data.model.NewChatType = dev.chungjungsoo.gptmobile.data.model.NewChatType.SINGLE,
    profileModifier: Modifier = Modifier,
    onNewChat: (() -> Unit)? = null,
    onDeepenLastAnswer: (() -> Unit)? = null,
    startupWorkspace: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext? = null,
    onOpenWorkspace: () -> Unit = {},
    onImageLibrary: (() -> Unit)? = null,
    progress: @Composable () -> Unit
) {
    var isDropDownMenuExpanded by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        TopAppBar(
            title = {
                if (profileLabel != null) {
                    Box(
                        profileModifier.clickable(enabled = revealProgress >= 1f, onClick = onChatModelItemClick)
                            .then(if (revealProgress >= 1f) Modifier.semantics { contentDescription = "AI profile: $profileLabel" } else Modifier.clearAndSetSemantics { })
                    ) {
                        ChatStartupProfileToken(profileLabel, profileMode)
                    }
                } else {
                    Text(
                        text = title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (isTitleCustomized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = isMenuItemEnabled, onClick = onChatTitleItemClick)
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            },
            navigationIcon = {
                IconButton(
                    onClick = onBackAction,
                    colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = if (startup) Icons.Rounded.Menu else Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = if (startup) "Chat history" else stringResource(R.string.go_back),
                        modifier = Modifier.size(21.dp)
                    )
                }
            },
            actions = {
                Row(
                    Modifier.graphicsLayer {
                        alpha = revealProgress
                        translationY = (1f - revealProgress) * 16.dp.toPx()
                    }.then(if (revealProgress < 1f) Modifier.clearAndSetSemantics { } else Modifier)
                ) {
                    IconButton(
                        onClick = {
                            isDropDownMenuExpanded = false
                            onExpandedChange(!expanded)
                        },
                        enabled = revealProgress >= 1f,
                        modifier = Modifier.testTag("chat_header_toggle").semantics {
                            stateDescription = if (expanded) "Expanded" else "Collapsed"
                        }
                    ) {
                        Icon(
                            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            if (expanded) "Collapse chat header" else "Expand chat header",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (onImageLibrary != null) {
                        IconButton(onClick = onImageLibrary, enabled = revealProgress >= 1f, modifier = Modifier.testTag("studio.chat.library")) {
                            Icon(Icons.Rounded.PhotoLibrary, "Image library", tint = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    IconButton(onClick = {
                        // A collapsed GitHub bar would also remove the menu anchor.
                        if (!isDropDownMenuExpanded && startupWorkspace == null) onExpandedChange(false)
                        isDropDownMenuExpanded = !isDropDownMenuExpanded
                    }, enabled = revealProgress >= 1f, modifier = Modifier.testTag("chat_options")) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.options), tint = MaterialTheme.colorScheme.primary)
                    }
                    ChatDropdownMenu(
                        onNewChat = onNewChat,
                        onConversationSettings = onChatModelItemClick,
                        settingsEnabled = isModelItemEnabled,
                        onDeepenLastAnswer = onDeepenLastAnswer,
                        isDropdownMenuExpanded = isDropDownMenuExpanded,
                        isMenuItemEnabled = isMenuItemEnabled,
                        onDismissRequest = { isDropDownMenuExpanded = false },
                        onChatTitleItemClick = {
                            onChatTitleItemClick()
                            isDropDownMenuExpanded = false
                        },
                        onExportChatItemClick = onExportChatItemClick,
                        onDisablePlatformClick = {
                            onDisablePlatformClick()
                            isDropDownMenuExpanded = false
                        },
                        onOutlineClick = {
                            onOutlineClick()
                            isDropDownMenuExpanded = false
                        }
                    )
                }
            },
            expandedHeight = 48.dp,
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = Color.Transparent,
                scrolledContainerColor = Color.Transparent
            ),
            scrollBehavior = scrollBehavior
        )
        startupWorkspace?.let { workspace ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    .graphicsLayer { alpha = revealProgress }
                    .then(if (revealProgress < 1f) Modifier.clearAndSetSemantics { } else Modifier),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${workspace.owner}/${workspace.repo} · ${workspace.ref}",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                TextButton(onClick = onOpenWorkspace, enabled = revealProgress >= 1f, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Workspace")
                }
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = tween(280)) + fadeIn(tween(280)),
            exit = shrinkVertically(animationSpec = tween(280)) + fadeOut(tween(280))
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onChatModelItemClick,
                    enabled = isModelItemEnabled,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("chat_header_conversation_settings").semantics { contentDescription = "Conversation settings" }
                ) {
                    Icon(Icons.Rounded.Build, null, Modifier.size(16.dp))
                    Text(stringResource(R.string.composer_settings_short), Modifier.padding(start = 4.dp), maxLines = 1)
                }
                androidx.compose.material3.FilledTonalButton(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                    onClick = onOutlineClick,
                    enabled = isMenuItemEnabled,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.List, null, Modifier.size(16.dp))
                    Text("Outline", modifier = Modifier.padding(start = 4.dp))
                }
                OutlinedButton(
                    onClick = onStatisticsClick,
                    enabled = isMenuItemEnabled,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) { Text("Statistics") }
            }
        }
        progress()
    }
}

@Composable
fun ChatDropdownMenu(
    isDropdownMenuExpanded: Boolean,
    isMenuItemEnabled: Boolean,
    onDismissRequest: () -> Unit,
    onChatTitleItemClick: () -> Unit,
    onExportChatItemClick: () -> Unit,
    onDisablePlatformClick: () -> Unit = {},
    onOutlineClick: () -> Unit = {},
    onNewChat: (() -> Unit)? = null,
    onConversationSettings: (() -> Unit)? = null,
    settingsEnabled: Boolean = true,
    onDeepenLastAnswer: (() -> Unit)? = null
) {
    DropdownMenu(
        modifier = Modifier.wrapContentSize(),
        expanded = isDropdownMenuExpanded,
        onDismissRequest = onDismissRequest
    ) {
        onConversationSettings?.let { settings ->
            DropdownMenuItem(
                enabled = settingsEnabled,
                text = { Text(stringResource(R.string.composer_conversation_settings)) },
                leadingIcon = { Icon(Icons.Rounded.Build, null, tint = MaterialTheme.colorScheme.primary) },
                modifier = Modifier.testTag("chat_overflow_conversation_settings"),
                onClick = {
                    onDismissRequest()
                    settings()
                }
            )
        }
        dev.chungjungsoo.gptmobile.presentation.ui.setting.BatchChatToolsMenuItem(onDismissRequest)
        onDeepenLastAnswer?.let { deepen ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.composer_expand_last_answer)) },
                onClick = {
                    onDismissRequest()
                    deepen()
                }
            )
        }
        onNewChat?.let { create ->
            DropdownMenuItem(
                text = { Text("New chat") },
                leadingIcon = { Icon(Icons.Rounded.Add, null) },
                onClick = {
                    onDismissRequest()
                    create()
                }
            )
        }
        DropdownMenuItem(
            colors = androidx.compose.material3.MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.primary, leadingIconColor = MaterialTheme.colorScheme.primary, trailingIconColor = MaterialTheme.colorScheme.primary, disabledTextColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f), disabledLeadingIconColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f), disabledTrailingIconColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)),
            enabled = isMenuItemEnabled,
            text = { Text(text = stringResource(R.string.update_chat_title)) },
            onClick = onChatTitleItemClick
        )
        /* Export Chat */
        DropdownMenuItem(
            colors = androidx.compose.material3.MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.primary, leadingIconColor = MaterialTheme.colorScheme.primary, trailingIconColor = MaterialTheme.colorScheme.primary, disabledTextColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f), disabledLeadingIconColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f), disabledTrailingIconColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)),
            enabled = isMenuItemEnabled,
            text = { Text(text = stringResource(R.string.export_chat)) },
            onClick = {
                onExportChatItemClick()
                onDismissRequest()
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.outline_open)) },
            onClick = {
                onOutlineClick()
                onDismissRequest()
            },
            enabled = isMenuItemEnabled
        )
        /* Manage profiles in current conversation */
        DropdownMenuItem(
            colors = androidx.compose.material3.MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.primary, leadingIconColor = MaterialTheme.colorScheme.primary, trailingIconColor = MaterialTheme.colorScheme.primary, disabledTextColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f), disabledLeadingIconColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f), disabledTrailingIconColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)),
            enabled = isMenuItemEnabled,
            text = { Text(text = stringResource(R.string.manage_chat_profiles)) },
            onClick = {
                onDisablePlatformClick()
                onDismissRequest()
            }
        )
    }
}

private suspend fun exportChat(
    context: Context,
    chatViewModel: ChatViewModel,
    format: ChatExportFormat,
    owner: DiagnosticExportScope,
    reducedMemory: Boolean = false,
    resume: Boolean = false,
    fullHistory: Boolean = false,
    contentMode: DiagnosticContentMode = DiagnosticContentMode.REDACTED,
    forensicConsent: ForensicExportConsent? = null
) {
    var pendingDebugFile: File? = null
    try {
        if (format == ChatExportFormat.DEBUG) {
            Toast.makeText(context, "Preparing detailed conversation diagnostics…", Toast.LENGTH_SHORT).show()
        }
        val file = if (format == ChatExportFormat.DEBUG) {
            withContext(Dispatchers.IO) {
                val output = dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureStorage.shareDirectory(context, owner.chatId)
                chatViewModel.exportDebugFile(output, owner, reducedMemory, resume, fullHistory, contentMode, forensicConsent).also { pendingDebugFile = it }
            }
        } else {
            val (fileName, fileContent) = chatViewModel.exportChat(format)
            if (fileContent.isBlank()) {
                Toast.makeText(context, "No AI responses to export yet.", Toast.LENGTH_SHORT).show()
                return
            }
            withContext(Dispatchers.IO) {
                val output = File(context.cacheDir, "chat-exports").apply { mkdirs() }
                val destination = File(output, fileName)
                val staging = File(destination.parentFile, ".${destination.name}.partial")
                try {
                    staging.writeText(fileContent)
                    check(staging.renameTo(destination)) { "Unable to publish the completed export" }
                    destination
                } finally {
                    staging.delete()
                }
            }
        }
        if (format == ChatExportFormat.DEBUG) {
            chatViewModel.diagnosticExportNotice.value?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        }
        val uri = withContext(Dispatchers.IO) {
            check(file.isFile && file.length() > 0L) { "Export is missing or empty." }
            val provided = getUriForFile(context, "${context.packageName}.fileprovider", file)
            context.contentResolver.openInputStream(provided)?.use { stream ->
                check(stream.read() != -1) { "Export provider returned an empty file." }
            } ?: error("Export provider cannot open the file.")
            provided
        }
        if (format == ChatExportFormat.DEBUG) chatViewModel.verifyDiagnosticOwner(owner)
        context.startActivity(chatExportChooser(uri, file.name, format.mimeType))
        pendingDebugFile = null
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportBusy) {
        Toast.makeText(context, "Another diagnostic export is running. Wait for it to finish, then retry.", Toast.LENGTH_LONG).show()
    } catch (_: dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred) {
        Toast.makeText(context, "Not enough memory to export yet. Stop generation or reopen the chat, then try again.", Toast.LENGTH_LONG).show()
    } catch (e: Exception) {
        if (format != ChatExportFormat.DEBUG && !owner.restricted) Log.e("ChatExport", "Failed to export chat", e)
        val message = if (format == ChatExportFormat.DEBUG) "Could not share diagnostics. Review this chat and try again." else "Failed to export chat"
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    } finally {
        pendingDebugFile?.delete()
    }
}

private fun Context.toolTraceLabels(): ToolTraceLabels = ToolTraceLabels(
    expandToolTrace = getString(R.string.tool_trace_expand_content_description),
    collapseToolTrace = getString(R.string.tool_trace_collapse_content_description),
    expand = getString(R.string.tool_trace_expand),
    collapse = getString(R.string.tool_trace_collapse),
    call = getString(R.string.tool_trace_call_singular),
    calls = getString(R.string.tool_trace_call_plural),
    running = getString(R.string.tool_trace_status_running),
    failed = getString(R.string.tool_trace_status_failed),
    completedWithErrors = getString(R.string.tool_trace_status_completed_with_errors),
    canceled = getString(R.string.tool_trace_status_canceled),
    completed = getString(R.string.tool_trace_status_completed),
    status = getString(R.string.tool_trace_status),
    callId = getString(R.string.tool_trace_call_id),
    connection = getString(R.string.tool_trace_connection),
    tool = getString(R.string.tool_trace_tool),
    modelTool = getString(R.string.tool_trace_model_tool),
    timing = getString(R.string.tool_trace_timing),
    error = getString(R.string.tool_trace_error),
    arguments = getString(R.string.tool_trace_arguments),
    result = getString(R.string.tool_trace_result),
    exportHeader = { count -> getString(R.string.tool_trace_export_header, count) },
    startedAt = getString(R.string.tool_trace_timing_started_at)
)

@Composable
private fun rememberComposerInputDiagnostics(inputState: TextFieldState): ComposerInputDiagnostics? {
    val enabled by dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.state.collectAsStateWithLifecycle()
    val privateSession by dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents.privateSession.collectAsStateWithLifecycle()
    val epoch by dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots.originEpoch.collectAsStateWithLifecycle()
    return remember(inputState, enabled, privateSession, epoch) {
        if (!enabled || privateSession) return@remember null
        val origin = dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots.captureOrigin() ?: return@remember null
        val generation = ComposerInputDiagnostics.nextGeneration() ?: return@remember null
        ComposerInputDiagnostics(
            generation = generation,
            originIsCurrent = { dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots.isCurrent(origin) },
            publish = { fields, capturedAt ->
                dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnostics.fromFields("MANUAL_REPORT", fields, capturedAt)?.let {
                    dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots.retain(it, origin)
                }
            },
            elapsedMillis = android.os.SystemClock::elapsedRealtime
        )
    }
}

@Preview
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun ChatInputBox(
    modifier: Modifier = Modifier,
    inputState: TextFieldState = rememberTextFieldState(),
    chatEnabled: Boolean = true,
    sendButtonEnabled: Boolean = true,
    isRunning: Boolean = false,
    selectedAttachments: List<ChatAttachmentDraft> = emptyList(),
    onFileSelected: (android.net.Uri) -> Unit = {},
    onFileRemoved: (String) -> Unit = {},
    onCancelButtonClick: () -> Unit = {},
    onFileRetry: (String) -> Unit = {},
    onComposerFocusChanged: (Boolean) -> Unit = {},
    placeholder: String? = null,
    attachmentsEnabled: Boolean = true,
    workflows: List<dev.chungjungsoo.gptmobile.data.github.GitHubQuickWorkflow> = emptyList(),
    showWorkflow: Boolean = workflows.isNotEmpty(),
    workflowInspectionRuns: List<AgentRun> = emptyList(),
    onInspectWorkflow: (AgentRun) -> Unit = {},
    integrationBudgetSummary: String? = null,
    integrationEffectiveCalls: Int? = null,
    integrationProfileType: dev.chungjungsoo.gptmobile.data.model.ClientType? = null,
    integrationAiDefault: Boolean = false,
    isPreparingSend: Boolean = false,
    stopInProgress: Boolean = false,
    diagnostics: ComposerInputDiagnostics? = null,
    onPickScanPage: (() -> Unit)? = null,
    onMeshes: (() -> Unit)? = null,
    onImages: (() -> Unit)? = null,
    onLibrary: (() -> Unit)? = null,
    imageSettings: (@Composable () -> Unit)? = null,
    editingImagePrompt: String? = null,
    onCancelImagePrompt: () -> Unit = {},
    composerActions: (@Composable (leadingActions: @Composable () -> Unit, trailingActions: @Composable () -> Unit) -> Unit)? = null,
    outsideAction: (@Composable () -> Unit)? = null,
    privacyAction: (@Composable () -> Unit)? = null,
    webSearchAction: (@Composable () -> Unit)? = null,
    prediction: ComposerPrediction? = null,
    onPredictionAccepted: (ComposerPrediction) -> Unit = {},
    onPredictionDismissed: (ComposerPrediction) -> Unit = {},
    onPredictionSettings: (() -> Unit)? = null,
    outlineEffort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    outlineMotion: Boolean = true,
    onSendButtonClick: () -> Unit = {}
) {
    val localStyle = LocalTextStyle.current
    val baseColors = rememberComposerColors()
    val composerTint = replyTint(outlineEffort)
    var hasFocused by remember(outlineEffort) { mutableStateOf(false) }
    var tintFocused by remember(inputState) { mutableStateOf(false) }
    val focusMix by animateFloatAsState(
        if (composerTint != null && tintFocused) 1f else 0f,
        tween(if (outlineMotion) 1500 else 0),
        label = "composer ink"
    )
    val lastTint = remember { mutableStateOf(composerTint) }
    androidx.compose.runtime.SideEffect { if (composerTint != null) lastTint.value = composerTint }
    val palette = composerTint ?: lastTint.value
    fun tintInk(color: Color, target: Color? = palette?.light) =
        androidx.compose.ui.graphics.lerp(color, (target ?: color).copy(alpha = color.alpha), focusMix)
    val composerColors = baseColors.copy(
        text = tintInk(baseColors.text),
        placeholder = tintInk(baseColors.placeholder),
        accent = tintInk(baseColors.accent),
        button = tintInk(baseColors.button, palette?.accent)
    )
    val mergedStyle = MaterialTheme.typography.bodyLarge.merge(localStyle).merge(TextStyle(color = composerColors.text))
    val hasQuestionText = inputState.text.isNotBlank()
    val hasDraft = hasQuestionText || selectedAttachments.isNotEmpty() || isPreparingSend
    val showStop = isRunning && !stopInProgress
    val showSend = hasDraft || (!isRunning && !showWorkflow)
    val inputFocus = remember(inputState) { androidx.compose.ui.focus.FocusRequester() }
    val composerContainerFocus = remember(inputState) { androidx.compose.ui.focus.FocusRequester() }
    val composerFocusManager = LocalFocusManager.current
    val composerKeyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val reportComposerFocus by androidx.compose.runtime.rememberUpdatedState(onComposerFocusChanged)
    var composerFocused by remember(inputState) { mutableStateOf(false) }
    var composerGroupFocused by remember(inputState) { mutableStateOf(false) }
    var composerEditingActive by remember(inputState) { mutableStateOf(false) }
    val composerSelected = composerEditingActive && composerGroupFocused
    val overlayAnchor = remember(inputState) { ComposerOverlayAnchor() }
    var attachmentMenu by remember { mutableStateOf(false) }
    val composerWindow = androidx.compose.ui.platform.LocalWindowInfo.current
    val composerLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var composerForeground by remember(composerLifecycle) { mutableStateOf(composerLifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val predictionEditor = rememberComposerPrediction(
        input = inputState,
        prediction = prediction?.takeIf { chatEnabled && sendButtonEnabled && !isRunning && !isPreparingSend && selectedAttachments.isEmpty() && editingImagePrompt == null && composerForeground },
        focused = { composerFocused && composerForeground && composerWindow.isWindowFocused && !overlayAnchor.open && !attachmentMenu },
        onAccepted = onPredictionAccepted,
        onDismissed = onPredictionDismissed
    )
    val visiblePrediction = predictionEditor.visible
    val expansion by androidx.compose.animation.core.animateFloatAsState(
        if (composerSelected || visiblePrediction != null) 1f else 0f,
        animationSpec = tween(COMPOSER_TRANSFORM_MILLIS),
        label = "composerExpansion"
    )
    val inputShape = RoundedCornerShape((28f - 6f * expansion).dp)
    var imageActionWidth by remember(inputState) { mutableIntStateOf(0) }
    LaunchedEffect(editingImagePrompt, chatEnabled) {
        if (editingImagePrompt != null && chatEnabled) inputFocus.requestFocus()
    }
    val inputBackground by androidx.compose.animation.animateColorAsState(composerColors.surface, tween(250), label = "composerBackground")
    androidx.compose.runtime.SideEffect {
        tintFocused = composerSelected
        if (composerSelected) hasFocused = true
    }
    val modeColor = composerTint?.accent?.takeIf { composerSelected || !hasFocused }
    val baseOutline = if (composerSelected) composerColors.focusedOutline else composerColors.outline
    val outlineClock = rememberPreviewClock(modeColor != null, composerForeground, outlineMotion && rememberPreviewMotionAllowed())
    val outlineTint = androidx.compose.animation.animateColorAsState(
        modeColor ?: baseOutline,
        tween(if (outlineMotion) 1500 else 0),
        label = "composerOutline"
    )
    val outlineStrength = animateFloatAsState(if (modeColor == null) 0f else 1f, tween(if (outlineMotion) 1500 else 0), label = "outlineStrength")
    val inputOutline = outlineTint.value
    androidx.compose.runtime.SideEffect {
        overlayAnchor.radius = (28f - 6f * expansion).dp
        overlayAnchor.restoreEditorFocus = { inputFocus.requestFocus() }
    }
    val composerImeVisible by androidx.compose.runtime.rememberUpdatedState(WindowInsets.isImeVisible)
    val composerDiagnostics = diagnostics ?: rememberComposerInputDiagnostics(inputState)
    val composerInputMode = androidx.compose.ui.platform.LocalInputModeManager.current
    fun observedComposerState() = ComposerInputDiagnostics.State(
        focused = composerFocused,
        imeVisible = composerImeVisible,
        enabled = chatEnabled,
        windowFocused = composerWindow.isWindowFocused,
        lifecycle = ComposerInputDiagnostics.LifecycleState.valueOf(composerLifecycle.lifecycle.currentState.name),
        inputMode = if (composerInputMode.inputMode == androidx.compose.ui.input.InputMode.Keyboard) ComposerInputDiagnostics.InputMode.KEYBOARD else ComposerInputDiagnostics.InputMode.TOUCH
    )
    DisposableEffect(inputState, composerDiagnostics) {
        composerDiagnostics?.attach(observedComposerState())
        onDispose {
            // Retiring this capture is not evidence of a navigation action.
            composerDiagnostics?.detach()
        }
    }
    DisposableEffect(composerDiagnostics, composerLifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            composerForeground = composerLifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            val observedEvent = when (event) {
                Lifecycle.Event.ON_CREATE -> ComposerInputDiagnostics.LifecycleEvent.CREATE
                Lifecycle.Event.ON_START -> ComposerInputDiagnostics.LifecycleEvent.START
                Lifecycle.Event.ON_RESUME -> ComposerInputDiagnostics.LifecycleEvent.RESUME
                Lifecycle.Event.ON_PAUSE -> ComposerInputDiagnostics.LifecycleEvent.PAUSE
                Lifecycle.Event.ON_STOP -> ComposerInputDiagnostics.LifecycleEvent.STOP
                Lifecycle.Event.ON_DESTROY -> ComposerInputDiagnostics.LifecycleEvent.DESTROY
                Lifecycle.Event.ON_ANY -> null
            }
            observedEvent?.let {
                composerDiagnostics?.lifecycle(it, ComposerInputDiagnostics.LifecycleState.valueOf(composerLifecycle.lifecycle.currentState.name))
            }
        }
        composerLifecycle.lifecycle.addObserver(observer)
        onDispose {
            composerLifecycle.lifecycle.removeObserver(observer)
        }
    }
    val focusRecovery = remember(inputState) { ComposerFocusRecovery() }
    val hasHardwareKeyboard = androidx.compose.ui.platform.LocalConfiguration.current.keyboard == android.content.res.Configuration.KEYBOARD_QWERTY
    LaunchedEffect(inputState, composerDiagnostics, composerWindow, composerInputMode, composerLifecycle, chatEnabled, hasHardwareKeyboard, composerKeyboard) {
        snapshotFlow { observedComposerState() }.collect { observed ->
            composerDiagnostics?.observe(observed)
            if (focusRecovery.observe(observed, hasHardwareKeyboard) && observedComposerState() == observed) composerKeyboard?.show()
        }
    }
    var restingFocusEnabled by remember(inputState) { mutableStateOf(false) }
    var restingFocused by remember(inputState) { mutableStateOf(false) }
    fun releaseComposerInput(actor: ComposerInputDiagnostics.Release, disposing: Boolean = false) {
        overlayAnchor.open = false
        composerEditingActive = false
        focusRecovery.release()
        composerDiagnostics?.observe(observedComposerState())
        composerDiagnostics?.release(actor)
        // A tab can remove only the composer while the parent chat stays mounted.
        // Release this editor's input session without dismissing another field's focus.
        if (composerFocused) {
            composerKeyboard?.hide()
            if (disposing) {
                composerFocusManager.clearFocus(force = true)
                composerFocused = false
            } else {
                // Clearing the Compose owner can immediately refocus its first editor
                // in keyboard mode. Keep focus on this noneditable container instead.
                inputFocus.freeFocus()
                restingFocusEnabled = true
                if (composerContainerFocus.requestFocus()) {
                    // Send callbacks must observe release before dispatch, even if a
                    // focus observer is refreshed after this successful transfer.
                    composerFocused = false
                } else {
                    restingFocusEnabled = false
                }
            }
        }
        composerDiagnostics?.observe(observedComposerState())
        reportComposerFocus(composerFocused)
    }
    val releaseOnDispose = key(inputState) {
        androidx.compose.runtime.rememberUpdatedState {
            releaseComposerInput(ComposerInputDiagnostics.Release.DISPOSE, disposing = true)
        }
    }
    // Keep physical cleanup after the capture effect: Compose forgets effects in
    // reverse order, so release is recorded before that capture is detached.
    DisposableEffect(inputState) {
        onDispose { releaseOnDispose.value() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { releaseComposerInput(ComposerInputDiagnostics.Release.LIFECYCLE_STOP) }
    LaunchedEffect(chatEnabled) {
        if (!chatEnabled) releaseComposerInput(ComposerInputDiagnostics.Release.DISABLED)
    }
    // Sending explicitly releases the editor. Run-state changes can also come
    // from restored or background work while the user is typing a different draft.
    val haptic = dev.chungjungsoo.gptmobile.presentation.common.rememberAppHaptic()
    fun sendComposer(actor: ComposerInputDiagnostics.Release) {
        if (chatEnabled && sendButtonEnabled && !isPreparingSend && (inputState.text.isNotBlank() || selectedAttachments.isNotEmpty())) {
            haptic(dev.chungjungsoo.gptmobile.presentation.common.AppHaptic.CONFIRMATION)
            releaseComposerInput(actor)
            onSendButtonClick()
        }
    }
    val sendAction = { sendComposer(ComposerInputDiagnostics.Release.SEND) }
    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(onFileSelected)
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(8)) { uris ->
        uris.distinct().forEach(onFileSelected)
    }

    Box(
        modifier = modifier
            .focusRequester(composerContainerFocus)
            .focusProperties { canFocus = restingFocusEnabled }
            .onFocusChanged {
                // This is a temporary destination, never an extra keyboard tab stop.
                if (restingFocused && !it.isFocused) restingFocusEnabled = false
                restingFocused = it.isFocused
            }
            .focusTarget()
            .fillMaxWidth()
            .background(Color.Transparent)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(Modifier.fillMaxWidth()) {
            ChatMemoryStatus()
            if (editingImagePrompt != null) StudioPromptStatus(editingImagePrompt, onCancelImagePrompt)
            if (editingImagePrompt == null && chatEnabled && !isPreparingSend && hasQuestionText) {
                UiDemoDraftChoice(inputState)
            }
            if (selectedAttachments.isNotEmpty()) {
                FileThumbnailRow(selectedAttachments, onFileRemoved, onFileRetry, offerPhotoTools = true)
            }
            if (privacyAction != null) {
                val besideStop = !showWorkflow && showStop && showSend
                val trailingSlots = listOf(outsideAction != null, besideStop).count { it }
                Row(
                    // Centre the 52 dp switch on the 48 dp Send target, which has an 8 dp inset.
                    Modifier.fillMaxWidth().padding(end = 6.dp + 48.dp * trailingSlots, bottom = 4.dp).testTag("chat_privacy_above_send"),
                    horizontalArrangement = Arrangement.End
                ) { privacyAction() }
            }
            PredictionGuide(visiblePrediction, predictionEditor, onPredictionSettings) { inputFocus.requestFocus() }
            ComposerBubble(
                outsideAction = outsideAction,
                modifier = Modifier.fillMaxWidth().semantics { isTraversalGroup = true }
                    .trackComposerAnchor(overlayAnchor)
                    .drawWithContent {
                        drawContent()
                        if (outlineClock.animated && outlineStrength.value > 0f) {
                            val phase = outlineClock.millis % 3600L * (2.0 * kotlin.math.PI / 3600.0)
                            val pulse = (0.5 - 0.5 * kotlin.math.cos(phase)).toFloat()
                            drawRoundRect(
                                color = inputOutline,
                                cornerRadius = androidx.compose.ui.geometry.CornerRadius((28f - 6f * expansion).dp.toPx()),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()),
                                alpha = pulse * outlineStrength.value * (if (composerSelected) .18f else 1f)
                            )
                        }
                    }
                    .testTag("chat_input_glass"),
                shape = inputShape,
                color = inputBackground,
                contentColor = composerColors.text,
                border = androidx.compose.foundation.BorderStroke(1.dp, inputOutline)
            ) {
                Box(
                    Modifier.onFocusChanged {
                        composerGroupFocused = it.hasFocus
                        if (!it.hasFocus) composerEditingActive = false
                    }.focusGroup()
                ) {
                    val leadingActions: @Composable () -> Unit = {
                        if (attachmentsEnabled) {
                            val attachmentItemColors = androidx.compose.material3.MenuDefaults.itemColors(
                                textColor = composerColors.text,
                                leadingIconColor = composerColors.accent,
                                disabledTextColor = composerColors.placeholder.copy(alpha = 0.5f)
                            )
                            Box {
                                IconButton(enabled = chatEnabled, colors = IconButtonDefaults.iconButtonColors(contentColor = composerColors.accent, disabledContentColor = composerColors.accent.copy(alpha = 0.38f)), onClick = { attachmentMenu = true }, modifier = Modifier.size(48.dp).testTag("chat_attach")) {
                                    Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.attach_file))
                                }
                                androidx.compose.material3.DropdownMenu(expanded = attachmentMenu, onDismissRequest = { attachmentMenu = false }, containerColor = composerColors.surface, tonalElevation = 0.dp, shadowElevation = 0.dp) {
                                    if (onMeshes != null) {
                                        DropdownMenuItem(colors = attachmentItemColors, text = { Text("3D Studio Alpha") }, onClick = {
                                            attachmentMenu = false
                                            onMeshes()
                                        })
                                    }
                                    if (onImages != null) {
                                        DropdownMenuItem(colors = attachmentItemColors, text = { Text("Create or edit image") }, onClick = {
                                            attachmentMenu = false
                                            onImages()
                                        })
                                        if (onLibrary != null) {
                                            DropdownMenuItem(colors = attachmentItemColors, text = { Text("Image library") }, onClick = {
                                                attachmentMenu = false
                                                onLibrary()
                                            })
                                        }
                                    }
                                    listOf(R.string.attach_images to "image/*", R.string.attach_audio to "audio/*", R.string.attach_documents to "application/pdf", R.string.attach_any_file to "*/*").forEach { (label, mime) ->
                                        DropdownMenuItem(colors = attachmentItemColors, text = { Text(stringResource(label)) }, onClick = {
                                            attachmentMenu = false
                                            if (mime == "image/*") {
                                                photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                            } else {
                                                filePickerLauncher.launch(mime)
                                            }
                                        })
                                    }
                                    if (onPickScanPage != null) {
                                        DropdownMenuItem(colors = attachmentItemColors, text = { Text("Attach scanned PDF page") }, onClick = {
                                            attachmentMenu = false
                                            onPickScanPage()
                                        })
                                    }
                                }
                            }
                        }
                        webSearchAction?.invoke()
                    }
                    val sendControl: @Composable () -> Unit = {
                        if (imageSettings != null && chatEnabled && !isPreparingSend) {
                            Box(Modifier.onSizeChanged { imageActionWidth = it.width }) { imageSettings() }
                        }
                        FilledIconButton(
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = composerColors.button,
                                contentColor = composerColors.onButton,
                                disabledContainerColor = composerColors.button.copy(alpha = 0.45f),
                                disabledContentColor = composerColors.placeholder.copy(alpha = 0.5f)
                            ),
                            enabled = chatEnabled && sendButtonEnabled && !isPreparingSend && (hasQuestionText || selectedAttachments.isNotEmpty()),
                            onClick = sendAction,
                            modifier = Modifier.size(48.dp).testTag("chat_send")
                        ) {
                            if (isPreparingSend || selectedAttachments.any { it.status == ChatAttachmentDraft.Status.Preparing }) {
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.ArrowUpward, stringResource(if (isRunning) R.string.delivery_options else R.string.send))
                            }
                        }
                    }
                    val trailingActions: @Composable () -> Unit = {
                        // A draft remains actionable throughout focus changes and the one-second expansion.
                        if (showSend && !showWorkflow) sendControl()
                        if (showStop) {
                            FilledIconButton(
                                onClick = onCancelButtonClick,
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = composerColors.button, contentColor = composerColors.onButton),
                                modifier = Modifier.size(48.dp).testTag("chat_stop")
                            ) { Icon(Icons.Rounded.Stop, contentDescription = stringResource(R.string.cancel_active_runs)) }
                        }
                        if (showWorkflow && !hasDraft) {
                            GitHubWorkflowButton(workflows, composerButton = composerColors.button, enabled = chatEnabled && sendButtonEnabled && !isPreparingSend && !hasQuestionText && selectedAttachments.isEmpty(), running = isRunning, inspectionRuns = workflowInspectionRuns, onInspect = onInspectWorkflow, integrationBudgetSummary = integrationBudgetSummary, integrationEffectiveCalls = integrationEffectiveCalls, integrationProfileType = integrationProfileType, integrationAiDefault = integrationAiDefault) { workflow ->
                                inputState.edit { replace(0, length, workflow.prompt) }
                                sendAction()
                            }
                        } else if (showWorkflow) {
                            sendControl()
                        }
                    }
                    val density = LocalDensity.current
                    val availableHeight = with(density) {
                        (composerWindow.containerSize.height - WindowInsets.ime.getBottom(this)).coerceAtLeast(1).toDp()
                    }
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalComposerOverlayAnchor provides overlayAnchor,
                        LocalComposerEditing provides ComposerEditingState(
                            composerSelected,
                            composerImeVisible,
                            composerForeground && (composerWindow.isWindowFocused || overlayAnchor.open),
                            controlsSettled = expansion >= 0.999f
                        )
                    ) {
                        AdaptiveComposerLayout(
                            progress = expansion,
                            text = visiblePrediction?.text ?: inputState.text.toString(),
                            textStyle = mergedStyle,
                            maxHeight = availableHeight * if (visiblePrediction != null) 0.60f else 0.40f,
                            // The compact layout already reserves one action. Keep the editor clear of the second.
                            extraTrailingWidth = with(density) {
                                val secondAction = if (showStop && (showSend || showWorkflow)) 48.dp.roundToPx() else 0
                                secondAction + if (showSend && imageSettings != null && chatEnabled && !isPreparingSend) imageActionWidth else 0
                            },
                            attachmentsEnabled = attachmentsEnabled,
                            webSearchEnabled = webSearchAction != null,
                            editor = {
                                androidx.compose.runtime.CompositionLocalProvider(
                                    androidx.compose.foundation.text.selection.LocalTextSelectionColors provides androidx.compose.foundation.text.selection.TextSelectionColors(composerColors.accent, composerColors.accent.copy(alpha = 0.3f))
                                ) {
                                    PredictionInput(predictionEditor) {
                                        BasicTextField(
                                            state = inputState,
                                            modifier = Modifier.fillMaxWidth()
                                                .predictionDescription(visiblePrediction)
                                                .testTag("chat_message_input").focusRequester(inputFocus).semantics { contentDescription = "Message input" }.onPreviewKeyEvent {
                                                    if (overlayAnchor.open) {
                                                        overlayAnchor.onEditorKey?.invoke(it)
                                                        true
                                                    } else if (it.isCtrlPressed && it.key == androidx.compose.ui.input.key.Key.Enter) {
                                                        if (it.type == androidx.compose.ui.input.key.KeyEventType.KeyUp) sendComposer(ComposerInputDiagnostics.Release.SHORTCUT)
                                                        true
                                                    } else {
                                                        predictionEditor.onKey(it)
                                                    }
                                                }.onFocusChanged {
                                                    composerFocused = it.isFocused
                                                    if (it.isFocused) composerEditingActive = true
                                                    composerDiagnostics?.observe(observedComposerState())
                                                    reportComposerFocus(it.isFocused)
                                                },
                                            enabled = chatEnabled,
                                            textStyle = mergedStyle,
                                            cursorBrush = SolidColor(composerColors.accent),
                                            lineLimits = if (composerSelected) TextFieldLineLimits.MultiLine(maxHeightInLines = 20) else TextFieldLineLimits.SingleLine,
                                            decorator = { innerTextField ->
                                                Box(Modifier.fillMaxWidth()) {
                                                    if (visiblePrediction != null && inputState.text.isEmpty()) {
                                                        PredictionGhost(visiblePrediction, mergedStyle)
                                                    } else if (inputState.text.isEmpty()) {
                                                        Text(
                                                            color = composerColors.placeholder,
                                                            text = placeholder ?: if (chatEnabled) stringResource(R.string.write_a_message) else stringResource(R.string.some_platforms_disabled)
                                                        )
                                                    }
                                                    innerTextField()
                                                }
                                            }
                                        )
                                    }
                                }
                            },
                            actions = {
                                if (composerActions != null) composerActions(leadingActions, trailingActions) else ChatComposerActionRow(leadingActions, trailingActions)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun FileThumbnailRow(
    selectedAttachments: List<ChatAttachmentDraft>,
    onFileRemoved: (String) -> Unit,
    onFileRetry: ((String) -> Unit)? = null,
    offerPhotoTools: Boolean = false
) {
    DraftPhotoRow(selectedAttachments, onFileRemoved, onFileRetry, offerPhotoTools)
}

@Composable
internal fun FileThumbnail(
    attachment: ChatAttachmentDraft,
    onRemove: () -> Unit,
    onRetry: () -> Unit = {}
) {
    val file = File(attachment.preparedFilePath ?: attachment.sourceFilePath)
    Column(
        modifier = Modifier.width(72.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(R.drawable.ic_file),
                contentDescription = file.name,
                modifier = Modifier.fillMaxSize().padding(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )

            IconButton(
                onClick = onRemove,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(48.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .background(
                            MaterialTheme.colorScheme.error,
                            RoundedCornerShape(8.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.remove),
                        tint = MaterialTheme.colorScheme.onError,
                        modifier = Modifier.size(10.dp)
                    )
                }
            }

            if (attachment.status == ChatAttachmentDraft.Status.Preparing) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 4.dp)
                        .size(18.dp),
                    strokeWidth = 2.dp
                )
            }
        }

        Text(
            text = file.name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier
                .padding(top = 4.dp)
                .width(72.dp)
        )

        attachment.attachment?.sizeBytes?.let { size ->
            Text(android.text.format.Formatter.formatShortFileSize(LocalContext.current, size), style = MaterialTheme.typography.labelSmall)
        }
        Text(
            stringResource(
                when (attachment.status) {
                    ChatAttachmentDraft.Status.Preparing -> R.string.attachment_preparing
                    ChatAttachmentDraft.Status.Ready -> R.string.attachment_ready
                    ChatAttachmentDraft.Status.Failed -> R.string.attachment_failed
                }
            ),
            style = MaterialTheme.typography.labelSmall
        )
        if (attachment.status == ChatAttachmentDraft.Status.Failed) TextButton(onClick = onRetry) { Text(stringResource(R.string.attachment_retry)) }
        attachment.notice?.let { notice ->
            Text(
                text = notice,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.width(72.dp)
            )
        }

        attachment.errorMessage?.let { errorMessage ->
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.width(72.dp)
            )
        }
    }
}

internal fun copyFileToAppDirectory(context: Context, uri: android.net.Uri, privatePhoto: Boolean = false): String? {
    var staging: File? = null
    try {
        val content = context.contentResolver
        val folder = if (privatePhoto) File(context.cacheDir, "chat-private") else File(context.filesDir, "attachments")
        if (!folder.isDirectory && !folder.mkdirs()) return null
        val name = sanitizeFileName(getFileName(context, uri))
        val mime = content.getType(uri).orEmpty()
        val image = mime.startsWith("image/")
        if (privatePhoto && !image) return null
        val extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            ?.takeIf { it.matches(Regex("[a-zA-Z0-9]{1,10}")) }
        val targetName = when {
            image && extension != null -> name.substringBeforeLast('.') + "." + extension
            extension != null && '.' !in name -> "$name.$extension"
            else -> name
        }
        val preferred = File(folder, targetName)
        if (preferred.canonicalFile.parentFile != folder.canonicalFile) return null
        // Claim a unique path before opening the stream. Two picker entries may have the same name.
        val target = if (!privatePhoto && preferred.createNewFile()) {
            preferred
        } else {
            val suffix = targetName.substringAfterLast('.', "").take(12).takeIf(String::isNotBlank)?.let { ".$it" }.orEmpty()
            File.createTempFile("attachment-", suffix, folder)
        }
        staging = target
        content.openInputStream(uri)?.use { source ->
            target.outputStream().use { output ->
                if (!dev.chungjungsoo.gptmobile.util.FileUtils.copyWithinLimit(source, output)) return null
            }
        } ?: return null
        if (target.length() == 0L) return null
        staging = null
        return target.absolutePath
    } catch (_: Exception) {
        return null
    } finally {
        staging?.delete()
    }
}

private fun getFileName(context: Context, uri: android.net.Uri): String {
    var fileName = "attachment_${System.currentTimeMillis()}"

    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
        if (cursor.moveToFirst() && nameIndex != -1) {
            fileName = cursor.getString(nameIndex) ?: fileName
        }
    }

    return fileName
}

private fun sanitizeFileName(fileName: String): String {
    val maxLength = 200

    // Remove path separators and ".." segments
    val withoutPathTraversal = fileName
        .replace("..", "")
        .replace("/", "")
        .replace("\\", "")

    // Keep only safe characters: alphanumerics, dash, underscore, dot
    val sanitized = withoutPathTraversal
        .filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
        .take(maxLength)
        .trim('.')

    // If sanitized name is empty, generate a fallback
    return sanitized.ifEmpty { "attachment_${System.currentTimeMillis()}" }
}

internal const val CHAT_INPUT_OPACITY = 0.85f
