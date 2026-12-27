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
        run == null -> false
        else -> run.status !in AgentRunStatus.terminal
    }
    val ready = !live &&
        !busy &&
        answer != null &&
        run != null &&
        run.status == AgentRunStatus.COMPLETED &&
        run.terminalError == null &&
        run.chatId == prompt.chatId &&
        answer.chatId == prompt.chatId &&
        run.userMessageId == prompt.id &&
        run.assistantMessageId == answer.id &&
        run.ownershipFence == answer.ownershipFence &&
        !answer.hasHistoricalRevisionSelected() &&
        replies.none { it.currentRunId in activeIds } &&
        (answer.combinedManifest != null || AnswerProjection.hasAnswer(answer.effectiveContent())) &&
        !isAssistantErrorMessage(answer.effectiveContent()) &&
        (!github || !gitHubResponsePresentation(answer.effectiveContent(), answer.effectiveTimeline()).progressOnly)
    return ChatCompletionSignal(id, live, ready)
}

internal class ChatCompletionMotion {
    val tracker = ChatCompletionTracker()
    var reserveTurn by mutableStateOf(false)
    var sweep by mutableStateOf<State<Float>?>(null)
}

@Composable
internal fun rememberChatCompletion(
    conversation: ChatScreenObservations.Conversation,
    newestPromptKey: String?,
    latestTurnItem: Int,
    busy: Boolean,
    positioned: Boolean,
    following: Boolean,
    inspecting: Boolean,
    scrollInput: ChatScrollInput,
    listState: LazyListState,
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
    val signal = remember(prompt, replies, selected, combined, github, runs, active, busy) {
        if (prompt == null || prompt.chatId != room.id) {
            ChatCompletionSignal(null, live = false, ready = false)
        } else {
            chatCompletionSignal(prompt, replies, selected, combined, github, runs, active, busy)
        }
    }
    return rememberCompletionMotion(
        room.id, newestPromptKey, latestTurnItem, signal, positioned, following,
        inspecting || conversation.hasNewerHistory.value, scrollInput, listState,
        conversation.featureSettings.value.responseAnimation &&
            LocalReadingMotionEnabled.current &&
            !LocalReadingComfort.current.reduceDecorativeEffects,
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
    onReposition: () -> Unit
): ChatCompletionMotion {
    val motion = remember(roomId, newestPromptKey, listState) { ChatCompletionMotion() }
    val target by rememberUpdatedState(latestTurnItem)
    val blocked by rememberUpdatedState(inspecting)
    LaunchedEffect(motion, signal, positioned, animate) {
        if (newestPromptKey == null || !positioned && !signal.live) return@LaunchedEffect
        if (!motion.tracker.consume(signal)) return@LaunchedEffect
        fun canPosition() = !blocked && !scrollInput.dragging && !scrollInput.pointerActive && !scrollInput.userFlingActive
        if (!canPosition() || target < 0) return@LaunchedEffect
        // A deliberate visit to older turns, including a deep link, keeps its place.
        if (!following && listState.firstVisibleItemIndex < target && listState.canScrollForward) return@LaunchedEffect

        // Release the streaming follower before taking the scroll mutation. A short
        // answer needs enough space below it for the prompt to reach offset zero.
        motion.reserveTurn = true
        onReposition()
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
        if (!animated) return@LaunchedEffect
        val progress = Animatable(0f)
        try {
            motion.sweep = progress.asState()
            progress.animateTo(1f, tween(ANSWER_SWEEP_MILLIS, easing = LinearEasing))
        } finally {
            motion.sweep = null
        }
    }
    return motion
}
