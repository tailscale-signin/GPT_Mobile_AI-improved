package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.hasUnavailableAssistantOrder
import dev.chungjungsoo.gptmobile.data.localruntime.DiagnosticsTelemetryProvider
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.photos.PhotoDetail
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.loadPhotoPreview
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskFeed
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjector
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.appBaseBackground
import dev.chungjungsoo.gptmobile.presentation.theme.GPTMobileTheme
import dev.chungjungsoo.gptmobile.presentation.theme.fastEffectsSpec
import dev.chungjungsoo.gptmobile.presentation.ui.thinking.ThinkingParser
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal fun formatMessageTimestamp(timestampMillis: Long?): String {
    if (timestampMillis == null || timestampMillis <= 0) return ""
    return SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(timestampMillis))
}

@Composable
fun UserChatBubble(
    modifier: Modifier = Modifier,
    text: String,
    privacyProtectedValues: List<String> = emptyList(),
    timestamp: Long? = null,
    files: List<ChatAttachment> = emptyList(),
    photoRunStatus: String? = null,
    hasDetails: Boolean = false,
    areDetailsVisible: Boolean = false,
    onToggleDetails: () -> Unit = {},
    canGenerate: Boolean = false,
    onCopyClick: () -> Unit = {},
    onGenerateClick: () -> Unit = {},
    ultraPrompt: Boolean = false,
    animateUltra: Boolean = false,
    proPrompt: Boolean = false,
    animatePro: Boolean = false
) {
    val formattedTime = remember(timestamp) { formatMessageTimestamp(timestamp) }
    val colors = MaterialTheme.colorScheme
    val backing = promptBackingColor(colors.background, colors.primaryContainer)
    val actions = listOf(
        BubbleAction(stringResource(R.string.regenerate), Icons.Rounded.Refresh, canGenerate, onGenerateClick),
        BubbleAction(stringResource(R.string.copy_text), ImageVector.vectorResource(R.drawable.ic_copy), invoke = onCopyClick)
    )
    val senderLabel = stringResource(R.string.user_message)
    val photos = remember(files) { files.filter { it.isChatPhoto() } }
    val otherFiles = remember(files) { files.filterNot { it.isChatPhoto() } }
    ResponseActionHost(
        identity = timestamp ?: text,
        actions = actions,
        persistentChatId = null,
        allowHighlight = false,
        reserveToolbar = true,
        prompt = true,
        timestamp = formattedTime
    ) {
        val pulse = LocalChatTapPulse.current.value
        val face = lerp(colors.primaryContainer, colors.primary, pulse)
        val protectedText = rememberPrivacyProtectedText(
            text = remember(text) { AnnotatedString(text) },
            surface = when {
                ultraPrompt -> ultraPromptInkSurface
                proPrompt -> proPromptInkSurface
                else -> face
            },
            values = privacyProtectedValues,
            sourceText = text
        )
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            val outline = RoundedCornerShape(if (photos.isEmpty()) 35.dp else 27.dp)
            val underlay = if (proPrompt) {
                Modifier.proPromptBackground(photos.isNotEmpty(), animatePro)
            } else if (ultraPrompt) {
                val tint = colors.primary
                val brush = remember(tint) {
                    Brush.horizontalGradient(listOf(tint.copy(alpha = .22f).compositeOver(Color(0xFF070924)), Color(0xFF271556), Color(0xFF53116E)))
                }
                Modifier.background(brush, outline)
            } else {
                Modifier.background(lerp(backing, colors.primary, pulse * .36f), outline)
            }
            Box(
                modifier = modifier
                    .testTag("user_prompt_backing")
                    .shadow((16 * pulse).dp, outline, clip = false, ambientColor = colors.primary, spotColor = colors.primary)
                    .then(underlay)
                    .padding(start = 3.dp, end = 3.dp, top = 1.dp, bottom = 7.dp)
            ) {
                if (ultraPrompt) UltraPromptTrail(colors.primary, photos.isNotEmpty(), animateUltra, pulse)
                Column(
                    Modifier.testTag("user_prompt_face")
                        .semantics { stateDescription = senderLabel }
                        .then(if (ultraPrompt || proPrompt) Modifier else Modifier.background(face, RoundedCornerShape(if (photos.isEmpty()) 32.dp else 24.dp)))
                ) {
                    if (photos.isNotEmpty()) ChatPhotoGrid(photos, Modifier.fillMaxWidth().padding(4.dp))
                    if (ultraPrompt && photos.isNotEmpty() && text.isBlank()) Spacer(Modifier.height(12.dp))
                    if (photos.isEmpty() || text.isNotBlank()) {
                        androidx.compose.foundation.text.selection.SelectionContainer(
                            modifier = if (ultraPrompt) {
                                Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 14.dp)
                            } else {
                                Modifier.padding(horizontal = 16.dp, vertical = if (photos.isEmpty()) 14.dp else 10.dp)
                            }
                        ) {
                            Text(
                                text = protectedText,
                                color = if (ultraPrompt || proPrompt) {
                                    Color.White
                                } else if (pulse == 0f) {
                                    colors.onPrimaryContainer
                                } else if (face.luminance() > 0.179f) {
                                    Color.Black
                                } else {
                                    Color.White
                                },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 16.sp,
                                    lineHeight = 24.sp,
                                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, if (ultraPrompt) LineHeightStyle.Trim.None else LineHeightStyle.Trim.Both)
                                )
                            )
                        }
                    }
                }
            }
            if (hasDetails) {
                Row(
                    modifier = Modifier
                        .wrapContentWidth()
                        .padding(top = 4.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DetailsButton(
                        isVisible = areDetailsVisible,
                        isEnabled = true,
                        onClick = onToggleDetails
                    )
                }
            }
            if (photos.isNotEmpty()) {
                Text(
                    chatPhotoStatus(photos.size, photoRunStatus),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium
                )
            }
            MessageFileThumbnailRow(files = otherFiles, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
fun OpponentChatBubble(
    modifier: Modifier = Modifier,
    canRetry: Boolean,
    isLoading: Boolean,
    isError: Boolean = false,
    text: String,
    privacyProtectedValues: List<String> = emptyList(),
    timestamp: Long? = null,
    thoughts: String = "",
    timeline: List<AssistantTimelineItem> = emptyList(),
    attachments: List<ChatAttachment> = emptyList(),
    agentRun: AgentRun? = null,
    conversationId: Int? = agentRun?.chatId,
    persistResponseHighlights: Boolean = false,
    highlightRunId: String? = agentRun?.runId,
    highlightEditIndex: Int? = null,
    highlightStorageIdentity: String? = null,
    highlightChatId: Int? = conversationId,
    generationTiming: GenerationTiming? = responseGenerationTiming(agentRun),
    runNotices: List<ChatRunNotice> = emptyList(),
    toolEvents: List<ToolEvent> = emptyList(),
    locationToolEvents: List<ToolEvent> = toolEvents,
    sourceToolEvents: List<ToolEvent> = toolEvents,
    sourceProfilesByRun: Map<String, String> = emptyMap(),
    contentIdentity: Any = text,
    canEdit: Boolean = false,
    isFavorite: Boolean = false,
    debugMode: Boolean = false,
    showExecutionTrace: Boolean = true,
    combinedPreview: PreviewTaskFeed? = null,
    combinedTurnId: Int? = null,
    previewIdentity: Any? = null,
    previewEvents: List<ToolEvent> = toolEvents,
    responseIcon: (@Composable () -> Unit)? = null,
    githubTask: String? = null,
    githubStepNotices: Boolean = githubTask != null,
    githubChoicePreview: @Composable () -> Unit = {},
    hasGitHubChoices: Boolean = false,
    awaitingGitHubDelivery: Boolean = false,
    recoveryPanelVisible: Boolean = false,
    generatedStatus: Boolean = false,
    profileColorIdentity: dev.chungjungsoo.gptmobile.data.model.ProfileColorIdentity? = null,
    debugMemorySources: Map<String, DebugMemorySource> = emptyMap(),
    gatewayActiveAgents: Set<Int> = emptySet(),
    invocations: List<dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation> = emptyList(),
    debugSettings: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings = dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings(),
    showReasoning: Boolean = true,
    revisionIndexLabel: String? = null,
    canShowPreviousRevision: Boolean = false,
    canShowNextRevision: Boolean = false,
    isUserTyping: Boolean = false,
    isLastMessage: Boolean = false,
    replyPrompt: String = "",
    replyEffort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    onCopyClick: () -> Unit = {},
    toolbarIdentity: Any = contentIdentity,
    onRetryClick: () -> Unit = {},
    onInspectContext: (() -> Unit)? = null,
    onEditClick: () -> Unit = {},
    onFavoriteClick: (() -> Unit)? = null,
    onFavoriteLongPress: () -> Unit = {},
    onShowPreviousRevision: () -> Unit = {},
    onShowNextRevision: () -> Unit = {},
    onContinueClick: ((resumeReview: Boolean) -> Unit)? = null,
    onActionClick: ((String) -> Unit)? = null,
    onShowQuestionText: (() -> Unit)? = null,
    articleCards: @Composable () -> Unit = {},
    combinedWording: CombinedWordingPresentation? = null,
    showSourceBar: Boolean = true,
    splitForPassageIndicators: Boolean = false,
    passageIndicators: @Composable (String) -> Unit = {},
    retryLabel: String? = null,
    combinedManifest: dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference? = null,
    originalSource: CombinedOriginalSourceReader? = null,
    loadCombinedBlocks: suspend (dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference, Int, Int) -> List<dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock> = { _, _, _ -> emptyList() }
) {
    val effectiveExecutionTrace = debugMode && showExecutionTrace
    var activityExpanded by rememberSaveable(contentIdentity) { mutableStateOf(false) }
    val bubbleColor = animateColorAsState(
        targetValue = if (debugMode && activityExpanded) MaterialTheme.colorScheme.primary.copy(alpha = if (isFavorite) 0.138f else 0.069f) else Color.Transparent,
        animationSpec = tween(durationMillis = 1000),
        label = "activityBackground"
    ).value
    val noticeMessages = remember(runNotices, timeline, isLoading) {
        visibleChatRunNotices(runNotices, timelineNoticeMessages(timeline), isLoading)
    }
    val visibleThoughts = remember(effectiveExecutionTrace, showReasoning, thoughts, text, isLoading) {
        // Do not rescan the entire growing answer on the UI thread for each streaming token.
        // Native reasoning deltas remain visible; legacy inline thinking is parsed on completion.
        if (effectiveExecutionTrace && showReasoning) thoughts.ifBlank { if (isLoading) "" else ThinkingParser.extractThinking(text).thinking.orEmpty() } else ""
    }
    val processToolEvents = if (effectiveExecutionTrace) toolEvents else emptyList()
    val holdGitHubAnswer = githubTask != null && (isLoading || awaitingGitHubDelivery)
    val githubPresentation = remember(text, timeline, githubTask, holdGitHubAnswer) {
        if (githubTask != null) gitHubResponsePresentation(text, timeline, holdGitHubAnswer) else null
    }
    val displayedText = githubPresentation?.text ?: text
    val voicePresentation = dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoiceMessageControls.current != null
    val voiceRichText = remember(displayedText, voicePresentation, isLoading) {
        if (voicePresentation) dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText.richDetails(displayedText, final = !isLoading) else displayedText
    }
    val statusOnly = remember(isLoading, text, timeline, generatedStatus) {
        generatedStatus || !isLoading && ResponseStatusPolicy.statusOnly(text, timeline)
    }
    val aggregateHasAnswer = remember(voiceRichText, isLoading) {
        if (isLoading) voiceRichText.isNotBlank() else dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.hasAnswer(voiceRichText)
    }
    val hasFinalGitHubAnswer =
        !statusOnly &&
            githubTask != null &&
            !holdGitHubAnswer &&
            githubPresentation?.progressOnly != true &&
            (agentRun == null || agentRun.status == AgentRunStatus.COMPLETED) &&
            aggregateHasAnswer
    val finalGitHubColor = if (MaterialTheme.colorScheme.background.luminance() < .5f) {
        Color.White
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val displayedTimeline = githubPresentation?.timeline ?: timeline
    val contentTimeline = remember(displayedTimeline, showReasoning, effectiveExecutionTrace) {
        displayedTimeline.filter {
            if (effectiveExecutionTrace) {
                showReasoning || it.type != AssistantTimelineItemType.THINKING
            } else {
                it.type == AssistantTimelineItemType.TEXT || it.type == AssistantTimelineItemType.LEGACY_ORDER
            }
        }
    }
    val (telemetryNotice, nonTelemetryNotices) = remember(noticeMessages) {
        extractTelemetryNotice(noticeMessages)
    }
    val formattedTime = remember(timestamp) { formatMessageTimestamp(timestamp) }
    var areDetailsVisible by rememberSaveable(contentIdentity) {
        mutableStateOf(isLoading)
    }

    val detailsTimeline = remember(contentTimeline, showReasoning, debugMode) {
        processTimelineForDisplay(contentTimeline, showReasoning, debugMode)
    }
    val hasDetails =
        remember(detailsTimeline, visibleThoughts, processToolEvents) {
            hasAssistantProcessDetails(
                timeline = detailsTimeline,
                fallbackThoughts = visibleThoughts,
                hasToolEvents = processToolEvents.isNotEmpty()
            )
        }

    val showAnswerStreamingIndicator = isLoading
    val showProcessStreamingIndicator = showAnswerStreamingIndicator && text.isBlank()

    // Restored Voice transcripts can have chronological text but no aggregate to speak or copy.
    val hasDocument = combinedManifest != null || originalSource != null
    val progressOnly = githubPresentation?.progressOnly == true
    val showActivityBackground = effectiveExecutionTrace && activityExpanded
    val responseSurface = previewCanvas(appBaseBackground(), if (showActivityBackground) bubbleColor else Color.Transparent)
    val progressInk = if (progressOnly) previewSummaryInk(responseSurface) else null
    val useTimeline = !isLoading &&
        !holdGitHubAnswer &&
        !hasDocument &&
        !progressOnly &&
        displayedText.isBlank() &&
        remember(contentTimeline) { ResponseStatusPolicy.hasTimelineAnswer(contentTimeline) }
    val restoredText = if (useTimeline) {
        remember(contentTimeline, voicePresentation) { ResponseStatusPolicy.restoredMarkup(contentTimeline, voicePresentation) }
    } else {
        null
    }
    val timelineOnlyAnswer = useTimeline && restoredText?.isBlank() != true
    val answerTimeline = remember(contentTimeline, voicePresentation, useTimeline, restoredText) {
        if (restoredText != null || voicePresentation && !useTimeline) {
            contentTimeline.filter { it.type != AssistantTimelineItemType.TEXT && it.type != AssistantTimelineItemType.THINKING }
        } else {
            contentTimeline
        }
    }
    val hasVisibleText = hasDocument ||
        timelineOnlyAnswer ||
        aggregateHasAnswer ||
        (debugMode && showAnswerStreamingIndicator && (!hasDetails || areDetailsVisible))
    val hasVisibleProcess = hasDetails && areDetailsVisible
    val hasVisibleExtras = (debugMode && (nonTelemetryNotices.isNotEmpty() || agentRun != null)) ||
        attachments.isNotEmpty() ||
        locationToolEvents.isNotEmpty() ||
        (!isLoading && (canRetry || canEdit || isError))
    val noAnswer = !isLoading &&
        !holdGitHubAnswer &&
        attachments.isEmpty() &&
        !hasVisibleText
    val terminalFallback = if (noAnswer) ResponseStatusPolicy.emptyNotice(agentRun?.status, isLastMessage, isError, recoveryPanelVisible) else null
    val outcome = taskProgressPresentation(agentRun?.status, isLoading, isError, LocalTaskWaitKind.current)
    val standaloneOutcome = terminalFallback == null &&
        !recoveryPanelVisible &&
        !holdGitHubAnswer &&
        outcome.showCollapsed &&
        (noAnswer || githubTask != null && agentRun?.status in AgentRunStatus.terminal && !ResponseStatusPolicy.paused(agentRun?.status))
    val shouldShowBubble =
        hasGitHubChoices ||
            combinedPreview != null ||
            isLoading ||
            holdGitHubAnswer ||
            contentTimeline.isNotEmpty() ||
            toolEvents.isNotEmpty() ||
            hasVisibleText ||
            hasVisibleProcess ||
            hasVisibleExtras ||
            terminalFallback != null ||
            standaloneOutcome

    var receiptOpen by remember(contentIdentity) { mutableStateOf(false) }
    val receiptRun = agentRun?.takeIf { !isLoading && privacyProtectedValues.isEmpty() }
    if (receiptOpen && receiptRun != null) {
        ExecutionReceiptDialog(receiptRun, timeline, invocations) { receiptOpen = false }
    }
    val actions = buildList {
        if (!isError && !holdGitHubAnswer && !statusOnly && !progressOnly && !noAnswer) {
            if (hasDocument || aggregateHasAnswer) {
                add(BubbleAction(stringResource(R.string.copy_text), ImageVector.vectorResource(R.drawable.ic_copy), !isLoading, onCopyClick))
            }
            onFavoriteClick?.let { favorite ->
                add(BubbleAction(stringResource(if (isFavorite) R.string.unfavorite else R.string.favorite), if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder, !isLoading, favorite))
            }
        }
        if (receiptRun != null && !statusOnly) {
            add(BubbleAction("Execution details", Icons.Rounded.Info) { receiptOpen = true })
        }
        onInspectContext?.takeIf { debugMode }?.let { add(BubbleAction(stringResource(R.string.bubble_context), Icons.Rounded.Description, !isLoading, it)) }
        add(BubbleAction(retryLabel ?: stringResource(R.string.retry), Icons.Rounded.Refresh, canRetry && !isLoading && !holdGitHubAnswer, onRetryClick))
    }
    val senderLabel = stringResource(R.string.assistant_message)
    val showAnswerTools = !isLoading && !statusOnly && !holdGitHubAnswer && !progressOnly && !noAnswer
    // An empty retry has no answer to tap. Keep the way back to the previous answer visible.
    val recoverRevision = !isLoading && (noAnswer || statusOnly || isError) && (canShowPreviousRevision || canShowNextRevision)
    // An observed wait belongs to the turn, even if synthesis replaces a worker
    // row or the response controls remount when the final revision is published.
    val pending = isLoading || holdGitHubAnswer || ResponseStatusPolicy.paused(agentRun?.status)
    val hasAnswer = !isError && !statusOnly && !progressOnly && (hasDocument || aggregateHasAnswer || timelineOnlyAnswer)
    val stars = rememberQuietStars(
        contentIdentity,
        isFavorite,
        eligible = showAnswerTools && !isError && onFavoriteClick != null && onShowQuestionText == null
    )
    val delivery = rememberGhostDelivery(combinedTurnId ?: contentIdentity, pending && combinedManifest == null, hasAnswer)
    // A generated wait notice must never be reused as the first answer snapshot.
    val bodyIdentity = if (generatedStatus) contentIdentity to "waiting" else contentIdentity
    ResponseActionHost(
        identity = contentIdentity,
        actions = actions,
        highlightRunId = highlightRunId,
        highlightEditIndex = highlightEditIndex,
        highlightStorageIdentity = highlightStorageIdentity,
        persistentChatId = highlightChatId?.takeIf { it > 0 && persistResponseHighlights && privacyProtectedValues.isEmpty() && chatRenderCacheRetentionAllowed() },
        allowHighlight = showAnswerTools &&
            !isError &&
            hasVisibleText &&
            (hasDocument || timelineOnlyAnswer || remember(contentTimeline) { ResponseStatusPolicy.permitsAggregateHighlight(contentTimeline) }),
        toolbarIdentity = toolbarIdentity,
        reserveToolbar = showAnswerTools || recoverRevision,
        pinRevisions = recoverRevision,
        inlineCitations = showAnswerTools && showSourceBar && !isError && privacyProtectedValues.isEmpty() && !LocalPrivateChat.current,
        timestamp = formattedTime.takeIf { showAnswerTools }.orEmpty(),
        revision = revisionIndexLabel?.takeIf { (showAnswerTools || recoverRevision) && (canShowPreviousRevision || canShowNextRevision) }?.let { label ->
            @Composable {
                RevisionNavigation(label, canShowPreviousRevision, canShowNextRevision, onShowPreviousRevision, onShowNextRevision)
            }
        },
        sources = if (!isLoading && showSourceBar && !statusOnly) {
            @Composable { ChatResponseSources(answer = text, events = sourceToolEvents, contentIdentity = contentIdentity, isLoading = false, invocations = invocations) }
        } else {
            null
        }
    ) {
        Column(modifier = modifier.semantics { stateDescription = senderLabel }) {
            AnimatedVisibility(
                visible = shouldShowBubble,
                enter = androidx.compose.animation.EnterTransition.None,
                exit = fadeOut(animationSpec = tween(650))
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().then(
                        if (showActivityBackground) {
                            Modifier.background(bubbleColor, RoundedCornerShape(32.dp))
                        } else {
                            Modifier
                        }
                    )
                ) {
                    val hasUnavailableOrder = remember(contentTimeline, text, visibleThoughts, processToolEvents) {
                        hasUnavailableAssistantOrder(contentTimeline, text, visibleThoughts, processToolEvents.isNotEmpty())
                    }

                    val previews = PreviewTaskInput(
                        runId = agentRun?.runId ?: contentIdentity.toString(),
                        timeline = timeline,
                        toolEvents = toolEvents,
                        runStatus = agentRun?.status,
                        active = isLoading,
                        // GitHub's projection already withholds unverified text. A
                        // visible primary stream must not get a second entry fade.
                        answerVisible = aggregateHasAnswer || timelineOnlyAnswer,
                        answer = displayedText.takeIf { !isLoading },
                        wait = LocalPreviewWait.current ?: PreviewTaskProjector.wait(agentRun?.status, LocalTaskWaitKind.current),
                        privateValues = privacyProtectedValues,
                        privateChat = LocalPrivateChat.current,
                        stepNotices = githubStepNotices
                    )
                    ChatReplyPresentation(
                        identity = previewIdentity ?: contentIdentity,
                        delivery = delivery,
                        stars = stars.takeIf { hasAnswer },
                        input = previews,
                        agentInvocations = invocations,
                        gatewayActiveAgents = gatewayActiveAgents,
                        ultra = replyEffort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA,
                        previewBackground = responseSurface,
                        combined = combinedPreview,
                        events = previewEvents,
                        timing = generationTiming,
                        delivered = replyDelivered(
                            agentRun?.status,
                            showAnswerTools && hasVisibleText,
                            pending || recoveryPanelVisible,
                            isError
                        ),
                        pending = pending,
                        running = isLoading,
                        animate = debugSettings.responseAnimation,
                        hasError = isError,
                        showOutcome = terminalFallback == null && !recoveryPanelVisible && !standaloneOutcome,
                        diagnostics = effectiveExecutionTrace && (contentTimeline.any { it.type != AssistantTimelineItemType.TEXT } || visibleThoughts.isNotBlank() || processToolEvents.isNotEmpty()),
                        debugExpanded = activityExpanded,
                        onDebugChange = { activityExpanded = it },
                        icon = responseIcon ?: { GPTMobileIcon(loading = false) },
                        origin = {
                            if (agentRun != null && privacyProtectedValues.isEmpty() && isLoading) {
                                InferenceOrigin(agentRun, timeline, invocations, isLoading, debugMode = debugMode)
                            }
                        }
                    ) {
                        if (onShowQuestionText != null) {
                            if (LocalResponseHighlights.current?.editing != true) {
                                TextButton(onClick = onShowQuestionText) { Text("View question as text") }
                                return@ChatReplyPresentation
                            }
                            // Use the same transition as “View question as text” so the
                            // edited passage stays visible when the user presses Done.
                            LaunchedEffect(contentIdentity) { onShowQuestionText() }
                        }
                        Column(Modifier.fillMaxWidth()) {
                            val photosAllowed = !LocalPrivateChat.current && privacyProtectedValues.isEmpty() && !holdGitHubAnswer && !progressOnly && originalSource == null
                            val answerPhotos = remember(displayedTimeline, photosAllowed) { if (photosAllowed) displayedTimeline.answerPhotos() else emptyList() }
                            // A row can move from the end of a growing answer to its section. Keep its pictures and scroll position.
                            val research = photosAllowed &&
                                !voicePresentation &&
                                combinedManifest == null &&
                                githubPresentation == null &&
                                !isError &&
                                (answerPhotos.isNotEmpty() || toolEvents.any { it.toolName == "web_search" && !it.isError })
                            val accent = if (research) researchAccent(replyEffort) else null
                            val editorial = answerPhotos.isNotEmpty()
                            if (accent != null && replyEffort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO) {
                                ResearchSummary(toolEvents, answerPhotos, contentIdentity, accent, displayedText)
                            }
                            val photoDetail = PhotoDetail.forEffort(replyEffort)
                            val photoRows = remember(contentIdentity, editorial, photoDetail, conversationId) { mutableMapOf<PhotoGroup, @Composable (Boolean) -> Unit>() }
                            dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceAnswerPresentation(
                                text = displayedText,
                                richText = voiceRichText,
                                identity = bodyIdentity,
                                isLoading = isLoading,
                                privacyProtectedValues = privacyProtectedValues,
                                enabled = !holdGitHubAnswer && !useTimeline,
                                animateResponse = debugSettings.responseAnimation,
                                hasAdditionalDetails = combinedManifest != null || originalSource != null || effectiveExecutionTrace && hasDetails,
                                color = if (isError) MaterialTheme.colorScheme.error else progressInk ?: MaterialTheme.colorScheme.onSurface
                            ) {
                                androidx.compose.runtime.CompositionLocalProvider(
                                    LocalResearchAccent provides accent,
                                    LocalEditorialRun provides agentRun?.runId?.takeIf { accent != null }
                                ) {
                                    AssistantChronologicalContent(
                                        previewSummary = progressOnly,
                                        privacyProtectedValues = privacyProtectedValues.takeIf { voiceRichText == displayedText }.orEmpty(),
                                        selectedModel = agentRun?.modelSnapshot,
                                        outputTrace = agentRun?.let { dev.chungjungsoo.gptmobile.data.diagnostics.OutputTraceOwner(it.runId, it.ownershipFence, "0", it.assistantMessageId, it.profileUid) },
                                        animateResponse = debugSettings.responseAnimation,
                                        timeline = answerTimeline,
                                        proseColor = progressInk ?: if (hasFinalGitHubAnswer) {
                                            finalGitHubColor
                                        } else {
                                            profileColorIdentity?.let {
                                                ProfileAttributionPalette.foreground(it, responseSurface)
                                            }
                                        },
                                        responseSurface = responseSurface,
                                        toolEvents = processToolEvents,
                                        fallbackText = restoredText ?: voiceRichText,
                                        fallbackThoughts = if (voicePresentation) "" else visibleThoughts,
                                        contentIdentity = bodyIdentity,
                                        isLoading = isLoading,
                                        debugMode = debugMode,
                                        showExecutionTrace = effectiveExecutionTrace,
                                        showHeader = false,
                                        beforeAnswer = {
                                            if (!LocalPrivateChat.current && privacyProtectedValues.isEmpty() && !isLoading) {
                                                val references = remember(timeline) { timeline.flatMap { it.recalledFacts } }
                                                if (references.isNotEmpty()) MemoryReceipt(conversationId, references)
                                            }
                                            githubChoicePreview()
                                            if (githubPresentation?.progressOnly == true) {
                                                Text(if (isLoading) "Progress update" else "Saved progress", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        },
                                        debugSettings = debugSettings,
                                        debugMemorySources = debugMemorySources,
                                        showReasoning = showReasoning && !voicePresentation,
                                        isError = isError,
                                        expanded = activityExpanded,
                                        onExpandedChange = { activityExpanded = it },
                                        articleCards = articleCards,
                                        combinedWording = combinedWording,
                                        splitForPassageIndicators = splitForPassageIndicators,
                                        passageIndicators = passageIndicators,
                                        combinedManifest = combinedManifest,
                                        originalSource = originalSource,
                                        photos = answerPhotos,
                                        photoRow = { group, showTitle ->
                                            photoRows.getOrPut(group) {
                                                movableContentOf { titled: Boolean ->
                                                    AnswerPhotoRow(
                                                        group,
                                                        titled,
                                                        editorial = editorial,
                                                        loadThumbnail = { loadPhotoPreview(it, conversationId, PhotoDetail.THUMBNAIL) }
                                                    ) { loadPhotoPreview(it, conversationId, photoDetail) }
                                                }
                                            }(showTitle)
                                        },
                                        loadCombinedBlocks = loadCombinedBlocks
                                    )
                                }
                            }
                            if (photosAllowed) {
                                val gallery = remember(displayedTimeline) { displayedTimeline.displayPhotoGroups() }
                                if (gallery.isNotEmpty()) {
                                    androidx.compose.runtime.key(contentIdentity, photoDetail) {
                                        FreePhotoGallery(
                                            gallery,
                                            Modifier.padding(horizontal = 12.dp),
                                            loadViewer = { loadPhotoPreview(it, conversationId, photoDetail) }
                                        ) { loadPhotoPreview(it, conversationId) }
                                    }
                                }
                            }
                        }
                    }
                    if (standaloneOutcome) TaskProgressHeading(outcome, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                    if (terminalFallback != null) {
                        Text(
                            text = terminalFallback,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }

                    if (hasVisibleText && !voicePresentation) {
                        val reports = remember(noticeMessages) { noticeMessages.mapNotNull { ReportSummary.from(it) }.distinct() }
                        reports.forEach { ReportReviewCard(it) }
                    }
                    UniversalMarketplaceResults(sourceToolEvents)

                    AmazonProductResults(
                        toolEvents = sourceToolEvents,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        ownerProfileUid = agentRun?.profileUid,
                        profilesByRun = sourceProfilesByRun,
                        conversationId = conversationId,
                        debugMode = debugMode
                    )

                    AirbnbListingResults(
                        events = sourceToolEvents,
                        owner = agentRun?.profileUid,
                        profilesByRun = sourceProfilesByRun,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )

                    LocationToolMapPreview(
                        toolEvents = locationToolEvents,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )

                    if (attachments.isNotEmpty()) {
                        Box(Modifier.fillMaxWidth()) {
                            if (!hasAnswer) QuietStarsLayer(stars, Modifier.matchParentSize())
                            Column {
                                MessageFileThumbnailRow(
                                    files = attachments,
                                    usePrimaryColors = false,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    if (effectiveExecutionTrace && debugMode && activityExpanded) {
                        ChatDebugDiagnosticsCard(
                            agentRun = agentRun,
                            telemetryNotice = telemetryNotice,
                            notices = (nonTelemetryNotices + contentTimeline.filter { it.type == AssistantTimelineItemType.NOTICE && isContextDiagnostic(it.content) }.map { it.content }).distinct(),
                            invocations = invocations,
                            delivery = timeline.asReversed().firstNotNullOfOrNull { it.answerDelivery?.takeIf { receipt -> receipt.runId == agentRun?.runId } },
                            contentDigest = dev.chungjungsoo.gptmobile.data.research.researchHash(text),
                            assistTasks = contentTimeline.mapNotNull { it.assistDiagnostic },
                            settings = debugSettings,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }

                    val replyEligible = isLastMessage &&
                        !isLoading &&
                        !isUserTyping &&
                        !statusOnly &&
                        !hasGitHubChoices &&
                        !holdGitHubAnswer &&
                        githubPresentation?.progressOnly != true &&
                        !isError
                    val replyCompleted = !recoveryPanelVisible && (agentRun == null || agentRun.status == AgentRunStatus.COMPLETED)
                    val replyBody = rememberCombinedReplyBody(
                        contentIdentity,
                        displayedText,
                        combinedManifest,
                        replyEligible && replyCompleted && (onContinueClick != null || onActionClick != null),
                        loadCombinedBlocks
                    )
                    ReplySuggestions(
                        contentIdentity = contentIdentity,
                        displayedText = replyBody,
                        replyPrompt = replyPrompt,
                        effort = replyEffort,
                        eligible = replyEligible && replyBody.isNotEmpty(),
                        completed = replyCompleted,
                        onContinueClick = onContinueClick,
                        onActionClick = onActionClick
                    )
                }
            }
        }
    }
}

@Composable
internal fun RevisionNavigation(
    label: String,
    previous: Boolean,
    next: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    if (!previous && !next) return
    Row(Modifier.testTag("response_revisions"), verticalAlignment = Alignment.CenterVertically) {
        IconButton(enabled = previous, onClick = onPrevious) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, stringResource(R.string.previous_revision), tint = accent.copy(alpha = if (previous) 1f else 0.38f))
        }
        Text(label, maxLines = 1, color = accent, style = MaterialTheme.typography.labelMedium)
        IconButton(enabled = next, onClick = onNext) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, stringResource(R.string.next_revision), tint = accent.copy(alpha = if (next) 1f else 0.38f))
        }
    }
}

@Composable
fun OpponentResponseContainer(
    isFavorite: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    // The response itself owns its disclosure background, including favourites.
    Column(modifier = modifier, content = content)
}

@Composable
internal fun DetailsButton(
    isVisible: Boolean,
    isEnabled: Boolean,
    onClick: () -> Unit,
    label: String = stringResource(R.string.details)
) {
    val rotation by animateFloatAsState(
        targetValue = if (isVisible) 180f else 0f,
        animationSpec = fastEffectsSpec(),
        label = "detailsArrowRotation"
    )

    val expandedDesc = stringResource(R.string.tool_trace_collapse)
    val collapsedDesc = stringResource(R.string.tool_trace_expand)
    val unavailableDesc = stringResource(R.string.details_unavailable)

    Row(
        modifier = Modifier
            .clip(MaterialTheme.shapes.extraLarge)
            .clickable(
                enabled = isEnabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .semantics {
                role = Role.Button
                stateDescription = if (!isEnabled) {
                    unavailableDesc
                } else if (isVisible) {
                    expandedDesc
                } else {
                    collapsedDesc
                }
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            modifier = Modifier
                .size(16.dp)
                .rotate(rotation),
            tint = if (isEnabled) {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.19f)
            }
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isEnabled) {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.19f)
            }
        )
    }
}

@Composable
fun GPTMobileIcon(loading: Boolean, github: Boolean = false) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .testTag("assistant_response_icon"),
        contentAlignment = Alignment.Center
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(40.dp).testTag("assistant_response_progress"),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.5.dp,
                trackColor = Color.Transparent
            )
        }
        if (github) {
            Icon(ImageVector.vectorResource(R.drawable.ic_github_outline), "GitHub assistant", Modifier.size(30.dp).testTag("assistant_response_glyph"), tint = MaterialTheme.colorScheme.primary)
        } else {
            dev.chungjungsoo.gptmobile.presentation.common.ThemedAppIcon(Modifier.size(30.dp).testTag("assistant_response_glyph"))
        }
    }
}

@Composable
fun PlatformButton(
    isLoading: Boolean,
    name: String,
    selected: Boolean,
    disabled: Boolean = false,
    onPlatformClick: () -> Unit,
    onPlatformLongPress: () -> Unit = {}
) {
    val currentClick by rememberUpdatedState(onPlatformClick)
    val currentLongPress by rememberUpdatedState(onPlatformLongPress)
    val haptic = LocalHapticFeedback.current
    val content: @Composable RowScope.() -> Unit = {
        Spacer(Modifier.width(12.dp))
        if (isLoading) {
            CircularProgressIndicator(Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.width(12.dp))
        if (isLoading) Spacer(Modifier.width(4.dp))
    }
    Surface(
        modifier = Modifier
            .widthIn(max = 160.dp)
            .alpha(if (disabled) 0.5f else 1f)
            .clip(RoundedCornerShape(24.dp))
            .semantics {
                role = Role.Button
                stateDescription = if (disabled) "Paused" else "Active"
                onClick {
                    currentClick()
                    true
                }
                onLongClick(label = if (disabled) "Resume AI profile" else "Pause AI profile") {
                    currentLongPress()
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    val released = withTimeoutOrNull(1000L) {
                        waitForUpOrCancellation()?.let {
                            it.consume()
                            true
                        } ?: false
                    }
                    when (released) {
                        true -> currentClick()
                        false -> Unit
                        null -> {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentLongPress()
                            waitForUpOrCancellation()?.consume()
                        }
                    }
                }
            },
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        shape = RoundedCornerShape(24.dp)
    ) {
        Row(
            modifier = Modifier.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

@Composable
internal fun TelemetryBadge(notice: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.semantics { contentDescription = notice },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Text(
            text = notice,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** One live inspection panel per response; context details never repeat in its timeline. */
@Composable
internal fun ChatDebugDiagnosticsCard(
    agentRun: AgentRun?,
    telemetryNotice: String?,
    assistTasks: List<dev.chungjungsoo.gptmobile.data.assist.AssistTaskState> = emptyList(),
    notices: List<String> = emptyList(),
    invocations: List<dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation> = emptyList(),
    delivery: dev.chungjungsoo.gptmobile.data.agent.AnswerDeliveryReceipt? = null,
    contentDigest: String? = null,
    settings: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings = dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings(),
    modifier: Modifier = Modifier
) {
    val copyContext = androidx.compose.ui.platform.LocalContext.current
    val copyScope = androidx.compose.runtime.rememberCoroutineScope()
    val running = agentRun?.status in setOf("RUNNING", "QUEUED")
    val now = dev.chungjungsoo.gptmobile.presentation.ui.setting.rememberLiveClock(running)
    val hardware = if (settings.debugShowHardware) dev.chungjungsoo.gptmobile.presentation.ui.setting.rememberLiveHardware("Device diagnostics", "See Local Model settings", running) else null
    val contextNotices = notices.filter(::isContextDiagnostic).distinct()
    val uniqueInvocations = invocations.distinctBy { it.id }
    val totalInputTokens = uniqueInvocations.sumOf { it.inputTokens.toLong() }
    val totalOutputTokens = uniqueInvocations.sumOf { it.outputTokens.toLong() }
    val totalTokens = totalInputTokens + totalOutputTokens
    val report = buildString {
        agentRun?.let { appendLine("Run ${it.runId} · ${it.status} · ${it.providerSnapshot} / ${it.modelSnapshot}") }
        uniqueInvocations.forEach { appendLine("${it.id} · ${it.kind} · ${it.status} · ${it.durationMs} ms · input ${it.inputTokens} / output ${it.outputTokens} / total ${it.inputTokens + it.outputTokens}${if (it.estimated) " (estimate)" else ""}") }
        if (uniqueInvocations.isNotEmpty()) appendLine("All requests · input $totalInputTokens / output $totalOutputTokens / total $totalTokens")
        notices.distinct().forEach { appendLine(it) }
        hardware?.let { appendLine(DiagnosticsTelemetryProvider.formatDiagnosticsText(it, telemetryNotice)) }
    }
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (running) "Live diagnostics" else "Response diagnostics", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = { copyScope.launch { dev.chungjungsoo.gptmobile.util.SafeClipboard.copy(copyContext, dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact(report), "Response diagnostics") } }) { Text("Copy") }
            }
            ReadinessDiagnosticsCard(agentRun?.runId, running, agentRun?.ownershipFence, contentDigest, delivery, invocations)
            LocalAssistDiagnosticsCard(assistTasks, invocations)
            val requests = invocations.distinctBy { it.id }
            if (settings.debugShowTokenComparison && requests.isNotEmpty()) {
                TokenComparisonPanel(requests)
            }
            if (invocations.isEmpty()) {
                agentRun?.let { run ->
                    dev.chungjungsoo.gptmobile.presentation.ui.setting.MetricLine("Run Status", run.status.lowercase())
                    if (settings.debugShowTotalTokens) dev.chungjungsoo.gptmobile.presentation.ui.setting.MetricLine("Reported Input / Output", "${run.inputTokens ?: "—"} / ${run.outputTokens ?: "—"}")
                }
            } else {
                uniqueInvocations.forEach { request ->
                    dev.chungjungsoo.gptmobile.presentation.ui.setting.RequestDiagnostic(request, now, settings)
                }
            }
            if (settings.debugShowTotalTokens) contextNotices.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            if (settings.debugShowTokenSpeed) telemetryNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (settings.debugShowRuntime) notices.filterNot(::isContextDiagnostic).distinct().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (settings.debugShowHardware) hardware?.let { dev.chungjungsoo.gptmobile.presentation.ui.setting.HardwareDiagnostic(it, showNetwork = settings.debugShowNetwork) }
            agentRun?.terminalError?.let { ResponseStatusPolicy.failureDetail(it, "") }?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun TokenComparisonPanel(
    requests: List<dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation>
) {
    val models = remember(requests) {
        dev.chungjungsoo.gptmobile.data.accounting.compareModelTokens(requests)
    }
    val totalInput = models.sumOf { it.inputTokens }
    val totalOutput = models.sumOf { it.outputTokens }
    val totalTokens = totalInput + totalOutput
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("Token Comparison", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        dev.chungjungsoo.gptmobile.presentation.ui.setting.MetricLine(
            "All Requests",
            "${models.sumOf { it.requestCount }} · $totalInput input / $totalOutput output / $totalTokens total"
        )
        models.forEach { model ->
            val share = if (totalTokens > 0L) model.totalTokens * 100.0 / totalTokens else 0.0
            val estimate = if (model.estimated) " · includes estimates" else ""
            val roles = model.kinds.joinToString(", ") { it.replace('_', ' ') }
            dev.chungjungsoo.gptmobile.presentation.ui.setting.MetricLine(
                "${model.model} · ${model.provider}",
                "${model.requestCount} requests ($roles) · ${model.inputTokens} in / ${model.outputTokens} out / ${model.totalTokens} total · ${"%.1f".format(share)}%$estimate"
            )
        }
    }
}

internal fun isTelemetryNotice(message: String): Boolean =
    message.startsWith("Local: ") && message.contains("tok/s")

internal fun extractTelemetryNotice(notices: List<String>): Pair<String?, List<String>> {
    val telemetry = notices.firstOrNull(::isTelemetryNotice)
    val remaining = notices.filterNot(::isTelemetryNotice)
    return telemetry to remaining
}

internal fun buildDiagnosticsHudText(
    agentRun: AgentRun?,
    telemetryNotice: String?,
    debugMode: Boolean
): String? {
    if (!debugMode) return null

    val parts = mutableListOf<String>()
    agentRun?.modelSnapshot?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
    agentRunDurationSeconds(agentRun ?: return telemetryNotice)?.let { duration ->
        parts.add("${duration}s")
    }
    telemetryNotice?.takeIf { it.isNotBlank() }?.let { parts.add(it) }

    return if (parts.isNotEmpty()) parts.joinToString(" • ") else telemetryNotice
}

@Preview
@Composable
fun UserChatBubblePreview() {
    val sampleText = "How can I print hello world in Python?"
    GPTMobileTheme {
        UserChatBubble(text = sampleText, files = emptyList())
    }
}

@Composable
internal fun MessageFileThumbnailRow(files: List<ChatAttachment>, modifier: Modifier = Modifier, usePrimaryColors: Boolean = true) {
    if (files.isEmpty()) return
    val photos = remember(files) { files.filter { it.isChatPhoto() } }
    if (photos.isNotEmpty()) ChatPhotoGrid(photos, modifier)
    val validFiles = remember(files) { files.filterNot { it.isChatPhoto() } }
    if (validFiles.isEmpty()) return
    Row(
        modifier = modifier.wrapContentHeight().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { validFiles.forEach { MessageFileThumbnail(it, usePrimaryColors) } }
}

@Composable
private fun MessageFileThumbnail(file: ChatAttachment, usePrimaryColors: Boolean) {
    val container = if (usePrimaryColors) MaterialTheme.colorScheme.primaryContainer.copy(alpha = .7f) else MaterialTheme.colorScheme.surfaceVariant
    val content = if (usePrimaryColors) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier = Modifier.width(56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(container)) {
            Icon(
                ImageVector.vectorResource(R.drawable.ic_file),
                file.resolvedDisplayName,
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                tint = content
            )
        }
        Text(
            file.resolvedDisplayName,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp).width(56.dp)
        )
    }
}

internal fun chatPhotoStatus(count: Int, runStatus: String?): String {
    val photos = if (count == 1) "1 photo" else "$count photos"
    return when (runStatus) {
        AgentRunStatus.QUEUED -> "$photos · Queued"
        AgentRunStatus.RUNNING -> "$photos · Working…"
        AgentRunStatus.COMPLETED -> "$photos · Reply complete"
        AgentRunStatus.FAILED, AgentRunStatus.INTERRUPTED, AgentRunStatus.BLOCKED -> "$photos · Reply unavailable"
        AgentRunStatus.CANCELED -> "$photos · Canceled"
        else -> "$photos attached"
    }
}

@Composable
private fun researchAccent(effort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort?): Color? {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    return when (effort) {
        dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA -> if (dark) Color(0xFFD4AEFF) else Color(0xFF66259F)
        dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO -> if (dark) Color(0xFFA7C6FF) else Color(0xFF153568)
        dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP -> MaterialTheme.colorScheme.primary
        else -> null
    }
}

internal val LocalEditorialRun = androidx.compose.runtime.compositionLocalOf<String?> { null }
internal val LocalResearchAccent = androidx.compose.runtime.compositionLocalOf<Color?> { null }

@Composable
private fun ResearchSummary(events: List<ToolEvent>, groups: List<AnswerPhotos>, identity: Any, accent: Color, answer: String) {
    val completed = remember(events) { events.filter { it.status == "COMPLETED" && !it.isError } }
    val searches = completed.count { it.toolName == "web_search" }
    val pages = completed.count { it.toolName == "read_url" }
    val photos = groups.sumOf { it.group.photos.size }
    if (searches + pages + photos == 0) return
    var expanded by rememberSaveable(identity) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        val label = if (expanded) "Hide sources" else "Sources"
        Text(label, color = accent, fontSize = 13.sp)
    }
    if (expanded) {
        if (searches > 0) Text("Completed searches · $searches", style = MaterialTheme.typography.bodySmall)
        if (pages > 0) Text("Completed page reads · $pages", style = MaterialTheme.typography.bodySmall)
        if (photos > 0) Text("Photos selected · $photos", style = MaterialTheme.typography.bodySmall)
        val handler = androidx.compose.ui.platform.LocalUriHandler.current
        val citations = remember(answer) {
            Regex("""\[[^\]\n]{1,180}]\((https?://[^\s()]+)\)""").findAll(answer.take(65_536)).mapNotNull {
                val uri = runCatching { java.net.URI(it.groupValues[1]) }.getOrNull() ?: return@mapNotNull null
                val host = uri.host?.removePrefix("www.") ?: return@mapNotNull null
                if (uri.userInfo != null) return@mapNotNull null
                host to uri.toASCIIString()
            }.distinct().take(32).toList()
        }
        if (citations.isNotEmpty()) {
            Text("Cited articles · ${citations.size}", style = MaterialTheme.typography.titleSmall)
            var failed by remember(answer) { mutableStateOf(false) }
            var visible by remember(identity) { mutableStateOf(5) }
            citations.take(visible).forEachIndexed { index, (publisher, url) ->
                TextButton(onClick = { failed = runCatching { handler.openUri(url) }.isFailure }) {
                    val article = remember(url) {
                        android.net.Uri.parse(url).lastPathSegment?.replace(Regex("[-_]+"), " ")?.takeIf { it.length >= 12 && it.any(Char::isLetter) }
                    }
                    Column(Modifier.fillMaxWidth()) {
                        Text("${index + 1}  ·  $publisher  ↗", color = accent)
                        if (article != null) Text(article, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (failed) Text("Unable to open this link.", style = MaterialTheme.typography.bodySmall)
            if (citations.size > visible) TextButton(onClick = { visible += 5 }) { Text("More sources") }
        }
    }
}
