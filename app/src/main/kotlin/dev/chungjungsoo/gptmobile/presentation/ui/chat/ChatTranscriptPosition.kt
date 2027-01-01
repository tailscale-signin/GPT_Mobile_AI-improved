package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.coroutines.delay

/** With following turned off, a new prompt still comes into view. The answer is then left alone. */
internal fun newPromptFollowMode(followWhileGenerating: Boolean): GitHubScrollMode =
    if (followWhileGenerating) GitHubScrollMode.FOLLOW_BOTTOM else GitHubScrollMode.PIN_PROMPT

/** Reports a prompt that was just sent. Opening a chat, paging through history and deleting a turn are not new prompts. */
@Composable
internal fun ChatNewPromptEffect(loaded: Boolean, promptKey: String?, turnCount: Int, latestLoaded: Boolean, conversation: Int, onNewPrompt: () -> Unit) {
    var seenKey by rememberSaveable(conversation) { mutableStateOf<String?>(null) }
    var seenCount by rememberSaveable(conversation) { mutableIntStateOf(-1) }
    var seenLatest by rememberSaveable(conversation) { mutableStateOf(false) }
    val notify by rememberUpdatedState(onNewPrompt)
    LaunchedEffect(conversation, loaded, promptKey, turnCount, latestLoaded) {
        if (!loaded) return@LaunchedEffect
        val sent = seenCount in 0 until turnCount && promptKey != null && promptKey != seenKey && seenLatest && latestLoaded
        seenKey = promptKey
        seenCount = turnCount
        seenLatest = latestLoaded
        if (sent) notify()
    }
}

/** Saved replies format and load photos for a moment after a chat opens. Stay at the end meanwhile instead of gliding. */
@Composable
internal fun rememberChatOpening(positioned: Boolean, idle: Boolean): Boolean {
    var opening by remember { mutableStateOf(true) }
    LaunchedEffect(positioned) {
        if (positioned) {
            delay(CHAT_OPENING_MILLIS)
            opening = false
        }
    }
    return opening && idle
}

private const val CHAT_OPENING_MILLIS = 700L

/** Holds the first visible turn in place while older or newer messages are added around it. */
internal class ChatHistoryPosition(private val list: LazyListState) {
    private class Held(val key: Any, val offset: Int, val messages: List<Int>)

    private var held: Held? = null

    private fun firstTurn() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key.toString().startsWith("message-") }

    fun capture(messages: List<MessageV2>) {
        held = firstTurn()?.let { Held(it.key, it.offset, messages.map(MessageV2::id)) }
    }

    /** Runs before the changed list is measured, so the old position is never drawn with the new messages. */
    fun restore(messages: List<MessageV2>, keys: ChatTurnKeys, itemOf: (Int) -> Int?) {
        val position = held ?: return
        if (position.messages == messages.map(MessageV2::id)) return
        held = null
        // The reader moved on while the page was loading.
        val now = firstTurn()
        if (list.isScrollInProgress || now?.key != position.key || now.offset != position.offset) return
        val turn = messages.withIndex().firstOrNull { (index, message) -> keys.key(message, index) == position.key }?.index ?: return
        val item = itemOf(turn)
        if (item != null) list.requestScrollToItem(item, -position.offset)
    }
}

@Composable
internal fun rememberChatHistoryPosition(list: LazyListState, messages: List<MessageV2>, keys: ChatTurnKeys, itemOf: (Int) -> Int?): ChatHistoryPosition {
    val position = remember(list) { ChatHistoryPosition(list) }
    SideEffect { position.restore(messages, keys, itemOf) }
    return position
}
