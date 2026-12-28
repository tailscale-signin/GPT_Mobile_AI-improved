package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubNativeApprovalProgress
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatScreen
import dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubTurnApproval
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalGitHubTurnApproval

/** A real Chat destination supplies its own SavedStateHandle and lifecycle to the standard chat renderer. */
@Composable
internal fun GitHubChatConversation(
    chatId: Int,
    targetMessageId: Int,
    headerHeight: Dp,
    headerExpanded: Boolean = false,
    fadeProfile: dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubFadeProfile = dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubFadeProfile.ADAPTIVE,
    profileUid: String,
    context: GitHubConversationContext,
    onBack: () -> Unit,
    onOpenConversation: (Int) -> Unit,
    onReviewEvidenceAccess: () -> Unit,
    onNavigateToLocalModels: () -> Unit,
    registerExit: (((() -> Unit) -> Unit)?) -> Unit,
    recoveryRequest: dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubRecoveryRequest? = null,
    onRecoveryHandled: () -> Unit = {},
    exportRequested: Boolean = false,
    onExportHandled: () -> Unit = {},
    onProfileSettings: (String) -> Unit = {},
    nativeApproval: GitHubTurnApproval? = null,
    nativeDecisions: List<dev.chungjungsoo.gptmobile.data.github.GitHubNativeDecisionReceipt> = emptyList(),
    bottomInteractionContent: (@Composable () -> Unit)? = null
) {
    val expansion by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (headerExpanded) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(280),
        label = "GitHub header fade"
    )
    GitHubChatNavigation(chatId, profileUid, headerHeight, targetMessageId) { currentHeaderHeight ->
        val owner = dev.chungjungsoo.gptmobile.presentation.ui.chat.chatViewModelOwner() ?: return@GitHubChatNavigation
        val model: dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(owner)
        val room by model.chatRoom.collectAsStateWithLifecycle()
        val grouped by model.groupedMessages.collectAsStateWithLifecycle()
        val savedRuns by model.agentRunsById.collectAsStateWithLifecycle()
        androidx.compose.runtime.DisposableEffect(model, nativeApproval != null) {
            model.bindGitHubApprovalPending(nativeApproval != null)
            onDispose { model.bindGitHubApprovalPending(false) }
        }
        androidx.compose.runtime.LaunchedEffect(model, room.id, recoveryRequest, grouped, savedRuns) {
            val request = recoveryRequest?.takeIf { it.chatId == chatId && it.chatId == room.id } ?: return@LaunchedEffect
            val run = savedRuns[request.runId] ?: return@LaunchedEffect
            if (grouped.userMessages.none { it.id == run.userMessageId }) return@LaunchedEffect
            model.bindGitHubContext(context)
            model.recoverGitHubRun(request.runId, request.action)
            onRecoveryHandled()
        }
        androidx.compose.runtime.LaunchedEffect(model, room.id, context) {
            if (room.id == chatId) model.bindGitHubContext(context)
        }
        androidx.compose.runtime.DisposableEffect(model) {
            registerExit { done ->
                model.checkpointComposer()
                done()
            }
            onDispose {
                model.checkpointComposer()
                registerExit(null)
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(
            dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalChatProgressInHeader provides true,
            dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalGitHubFadeProfile provides fadeProfile,
            LocalGitHubTurnApproval provides nativeApproval,
            dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalGitHubNativeDecisions provides nativeDecisions
        ) {
            val typography = MaterialTheme.typography
            fun larger(style: androidx.compose.ui.text.TextStyle) = style.copy(fontSize = (style.fontSize.value + 2).sp, lineHeight = (style.lineHeight.value + 2).sp)
            MaterialTheme(
                typography = typography.copy(
                    bodySmall = larger(typography.bodySmall), bodyMedium = larger(typography.bodyMedium), bodyLarge = larger(typography.bodyLarge),
                    titleSmall = larger(typography.titleSmall), titleMedium = larger(typography.titleMedium), titleLarge = larger(typography.titleLarge),
                    labelSmall = larger(typography.labelSmall), labelMedium = larger(typography.labelMedium), labelLarge = larger(typography.labelLarge),
                    headlineSmall = larger(typography.headlineSmall), headlineMedium = larger(typography.headlineMedium), headlineLarge = larger(typography.headlineLarge),
                    displaySmall = larger(typography.displaySmall), displayMedium = larger(typography.displayMedium), displayLarge = larger(typography.displayLarge)
                )
            ) {
                ChatScreen(
                    chatViewModel = model,
                    onBackAction = onBack,
                    onOpenConversation = { id, _ -> onOpenConversation(id) },
                    onReviewEvidenceAccess = onReviewEvidenceAccess,
                    onProfileSettings = onProfileSettings,
                    onNavigateToLocalModels = onNavigateToLocalModels,
                    showTopBar = false,
                    embeddedHeaderHeight = currentHeaderHeight,
                    embeddedHeaderExpansion = expansion,
                    allowResearchPanels = false,
                    exportRequestedForChatId = chatId.takeIf { exportRequested },
                    onExportHandled = onExportHandled,
                    bottomInteractionContent = bottomInteractionContent
                )
            }
        }
    }
}

/** Pinned under the repository title on every workspace tab. */
@Composable
internal fun GitHubChatProgress(
    state: GitHubProgrammerState,
    engineeringJob: dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob? = null,
    nativeProgress: GitHubNativeApprovalProgress? = null,
    engineeringRunId: String? = null
) {
    val progress = androidx.compose.runtime.remember(state, nativeProgress) { state.progressProjection(nativeProgress) }
    val followsGateway = !progress.waiting && progress.taskRuns.any { it.runId == engineeringRunId && it.status !in AgentRunStatus.terminal }
    val headerJob = engineeringJob.takeIf { followsGateway || !progress.active }
    val active = progress.active || headerJob?.terminal == false
    if (!active && headerJob == null) return
    val fallbackStart = androidx.compose.runtime.saveable.rememberSaveable(state.chatId, active) { System.currentTimeMillis() }
    val trackingAttempt = progress.taskRuns.isNotEmpty() && (progress.waiting || progress.taskRuns.any { it.status !in AgentRunStatus.terminal })
    val started = if (active && !trackingAttempt) fallbackStart else progress.taskRuns.minOfOrNull { it.createdAt * 1000 }
    val completed = if (active) null else progress.taskRuns.mapNotNull { it.completedAt }.maxOrNull()?.times(1000)
    dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatGenerationProgress(
        toolEvents = progress.toolEvents,
        timeline = progress.timeline,
        modifier = Modifier.fillMaxWidth().testTag("github_chat_progress").padding(vertical = 4.dp),
        active = active,
        textSizeIncrease = 0,
        startedAtMillis = started,
        completedAtMillis = completed,
        engineeringJob = headerJob,
        githubPresentation = true,
        statusOverride = progress.description
    )
}
