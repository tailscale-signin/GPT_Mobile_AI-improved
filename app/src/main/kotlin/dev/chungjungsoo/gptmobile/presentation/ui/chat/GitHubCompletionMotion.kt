package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.util.isAssistantErrorMessage
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first

internal const val COMPLETION_PROMPT_SCROLL_MILLIS = 320

/** Follow only the displayed profile (the synthesis in Combined), never a hidden worker. */
internal fun chatCompletionSignal(
    prompt: MessageV2,
    replies: List<MessageV2>,
    selectedIndex: Int,
    combined: Boolean,
    github: Boolean,
    runs: Map<String, AgentRun>,
    activeIds: Set<String>,
    busy: Boolean
): ChatCompletionSignal {
    val answer = if (combined) replies.firstOrNull { it.isCombinedSynthesis() } else replies.getOrNull(selectedIndex)
    val id = answer?.currentRunId
    val run = id?.let(runs::get)
    val live = when {
        id == null -> busy
        id in activeIds -> true
        // A newly inserted slot can arrive before the run table. An already
        // populated reply beside a busy profile must never count as a new run.
        run == null -> busy && answer.content.isBlank() && answer.combinedManifest == null
        else -> run.status !in AgentRunStatus.terminal
    }
    // Combined can publish its synthesis at quorum. Deferred contributors
    // may still be running, but only the synthesis owns the displayed answer.
    val ready = !live &&
        (combined || !busy && replies.none { it.currentRunId in activeIds }) &&
        answer != null &&
        run != null &&
        run.runId == id &&
        run.status == AgentRunStatus.COMPLETED &&
        run.terminalError == null &&
        run.chatId == prompt.chatId &&
        answer.chatId == prompt.chatId &&
        run.userMessageId == prompt.id &&
        (answer.linkedMessageId == 0 || answer.linkedMessageId == prompt.id) &&
        run.assistantMessageId == answer.id &&
        run.ownershipFence == answer.ownershipFence &&
        !answer.hasHistoricalRevisionSelected() &&
        answer.hasCompletionContent(github)
    return ChatCompletionSignal(id, live, ready)
}

// Use the same chronological text fallback as the reply renderer. A tool
// checkpoint, reasoning trace or status-only timeline has no answer to reveal.
private fun MessageV2.hasCompletionContent(github: Boolean): Boolean {
    val body = effectiveContent()
    val timeline = effectiveTimeline()
    if (isAssistantErrorMessage(body) || ResponseStatusPolicy.statusOnly(body, timeline)) return false
    if (github && gitHubResponsePresentation(body, timeline).progressOnly) return false
    return combinedManifest != null ||
        AnswerProjection.hasAnswer(body) ||
        (body.isBlank() && ResponseStatusPolicy.hasTimelineAnswer(timeline))
}

internal class ChatCompletionMotion {
    val tracker = ChatCompletionTracker()
    var reserveTurn by mutableStateOf(false)
    var revealingRunId by mutableStateOf<String?>(null)
    var sweep by mutableStateOf<State<Float>?>(null)
}

@Composable
internal fun rememberChatCompletion(
    motion: ChatCompletionMotion,
    spokenRunId: String?,
    conversation: ChatScreenObservations.Conversation,
    newestPromptKey: String?,
    latestTurnItem: Int,
    busy: Boolean,
    positioned: Boolean,
    following: Boolean,
    inspecting: Boolean,
    scrollInput: ChatScrollInput,
    listState: LazyListState,
    tabPositionLocked: Boolean = false,
    returnToPrompt: Boolean = false,
    onReposition: () -> Unit
): ChatCompletionMotion {
    val room by conversation.chatRoom
    val grouped by conversation.groupedMessages
    val prompt = grouped.userMessages.lastOrNull()
    val replies = grouped.assistantMessages.getOrNull(grouped.userMessages.lastIndex).orEmpty()
    val selected = conversation.indexStates.value.getOrElse(grouped.userMessages.lastIndex) { 0 }
    val combined = room.conversationMode == ConversationMode.COMBINED
    val github = conversation.chatToolConfig.value.github != null
    val runs by conversation.agentRunsById
    val active = conversation.activeAgentRuns.value.keys
    val signal = remember(room.id, prompt, replies, selected, combined, github, runs, active, busy) {
        if (prompt == null || prompt.chatId != room.id) {
            ChatCompletionSignal(null, live = false, ready = false)
        } else {
            chatCompletionSignal(prompt, replies, selected, combined, github, runs, active, busy)
        }
    }
    // Disabling live following can leave the prompt below older turns even
    // when nobody has scrolled. Keep explicit navigation in control.
    val initialDrag = remember(room.id, newestPromptKey, scrollInput) { scrollInput.dragSerial }
    val pausedStream = !github && !LocalReadingComfort.current.followWhileGenerating && initialDrag == scrollInput.dragSerial
    return rememberCompletionMotion(
        room.id, newestPromptKey, latestTurnItem, signal, positioned, following || pausedStream,
        inspecting || conversation.hasNewerHistory.value, scrollInput, listState,
        conversation.featureSettings.value.responseAnimation &&
            LocalReadingMotionEnabled.current &&
            !LocalReadingComfort.current.reduceDecorativeEffects,
        tabPositionLocked,
        spokenRunId,
        motion,
        returnToPrompt,
        onReposition
    )
}

@Composable
internal fun rememberCompletionMotion(
    roomId: Int,
    newestPromptKey: String?,
    latestTurnItem: Int,
    signal: ChatCompletionSignal,
    positioned: Boolean,
    following: Boolean,
    inspecting: Boolean,
    scrollInput: ChatScrollInput,
    listState: LazyListState,
    animate: Boolean,
    tabPositionLocked: Boolean = false,
    spokenRunId: String? = null,
    motion: ChatCompletionMotion = remember(roomId, newestPromptKey, listState) { ChatCompletionMotion() },
    returnToPrompt: Boolean = false,
    onReposition: () -> Unit
): ChatCompletionMotion {
    val target by rememberUpdatedState(latestTurnItem)
    // Speech can already be following this reply when its final text arrives.
    // Playback of a different reply must keep control of the transcript.
    val speakingAnswer = !spokenRunId.isNullOrBlank() && spokenRunId == signal.runId
    val blocked by rememberUpdatedState(inspecting || (spokenRunId != null && !speakingAnswer))
    val followLatest by rememberUpdatedState(following || speakingAnswer)
    val switchedProfile by rememberUpdatedState(tabPositionLocked)
    val reposition by rememberUpdatedState(onReposition)
    val returns by rememberUpdatedState(returnToPrompt)
    suspend fun sweep() {
        try {
            val progress = Animatable(0f)
            motion.sweep = progress.asState()
            progress.animateTo(1f, tween(ANSWER_SWEEP_MILLIS, easing = LinearEasing))
        } finally {
            motion.sweep = null
        }
    }
    LaunchedEffect(motion, signal, positioned, animate, scrollInput) {
        if (newestPromptKey == null || !positioned && !signal.live) return@LaunchedEffect
        if (!motion.tracker.consume(signal)) return@LaunchedEffect
        if (!returns) {
            // The reader keeps their place. Only the light passes over the finished answer.
            val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == target }
            if (visible && animate && currentCoroutineContext()[MotionDurationScale]?.scaleFactor != 0f) sweep()
            return@LaunchedEffect
        }
        val dragAtCompletion = scrollInput.dragSerial
        fun interrupted() = blocked || scrollInput.dragging || scrollInput.userFlingActive || scrollInput.dragSerial != dragAtCompletion
        fun canPosition() = !interrupted() && !scrollInput.pointerActive
        // Wait for a resting finger. A swipe, even one that starts and ends
        // between two frames, takes priority over this automatic return.
        if (scrollInput.pointerActive) {
            snapshotFlow { !scrollInput.pointerActive || interrupted() }.first { it }
        }
        if (!canPosition() || target < 0) return@LaunchedEffect
        // A tab switch holds the viewport during streaming. Once the selected
        // answer finishes, return to it only if the latest turn is still in view.
        if (!followLatest && listState.firstVisibleItemIndex < target && listState.canScrollForward) {
            val layout = listState.layoutInfo
            if (!switchedProfile ||
                layout.visibleItemsInfo.none {
                    it.key == newestPromptKey && it.offset < layout.viewportEndOffset - layout.afterContentPadding
                }
            ) {
                return@LaunchedEffect
            }
        }

        // Release the streaming follower before taking the scroll mutation. A short
        // answer needs enough space below it for the prompt to reach offset zero.
        motion.revealingRunId = signal.runId
        try {
            motion.reserveTurn = true
            reposition()
            withFrameNanos { }
            if (!canPosition()) return@LaunchedEffect
            val animated = animate && currentCoroutineContext()[MotionDurationScale]?.scaleFactor != 0f
            if (listState.firstVisibleItemIndex != target || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateToGitHubPrompt(
                    target,
                    shouldAnchor = { canPosition() },
                    currentTargetItem = { target },
                    animate = animated,
                    durationMillis = COMPLETION_PROMPT_SCROLL_MILLIS
                )
            }
            if (!canPosition()) return@LaunchedEffect
            // Resolve lazy estimates and subpixel rounding once, never pin the reader.
            if (listState.firstVisibleItemIndex != target || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(target)
            }
            if (animated) sweep()
        } finally {
            motion.revealingRunId = null
        }
    }
    return motion
}
