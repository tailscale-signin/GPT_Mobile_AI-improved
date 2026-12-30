package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2

/** Marks the text of a turn, so the chat can hold it in place while something above it changes. */
internal class ChatAnswerPosition(private val viewport: ChatViewportAnchor, private val turn: Any) {
    val answer: Modifier = viewport.partModifier(turn, ChatViewportAnchor.ANSWER)

    /** One page of a long answer. */
    fun page(index: Int): Modifier = viewport.partModifier(turn, index)
}

internal val LocalChatAnswerPosition = compositionLocalOf<ChatAnswerPosition?> { null }

/** One list item per turn. A turn that [fillsScreen] leaves room under a short answer, so its prompt can stay on top. */
internal fun LazyListScope.chatTurns(
    messages: List<MessageV2>,
    viewport: ChatViewportAnchor,
    key: (Int, MessageV2) -> String,
    fillsScreen: (Int, MessageV2) -> Boolean,
    content: @Composable (Int, MessageV2) -> Unit
) {
    itemsIndexed(items = messages, key = key, contentType = { _, _ -> "chat_turn" }) { index, message ->
        ChatTurnFrame(viewport, key(index, message), fillsScreen(index, message)) { content(index, message) }
    }
}

@Composable
internal fun ChatTurnFrame(viewport: ChatViewportAnchor, key: Any, fillsScreen: Boolean, content: @Composable () -> Unit) {
    val turn = remember(viewport, key) { viewport.turnModifier(key) }
    val position = remember(viewport, key) { ChatAnswerPosition(viewport, key) }
    DisposableEffect(viewport, key) { onDispose { viewport.forget(key) } }
    CompositionLocalProvider(LocalChatAnswerPosition provides position) {
        Box(turn) {
            if (fillsScreen) Spacer(viewport.screenModifier)
            Column { content() }
        }
    }
}
