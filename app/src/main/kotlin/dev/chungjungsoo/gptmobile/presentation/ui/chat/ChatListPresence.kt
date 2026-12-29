package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch

/**
 * Whether the message list is part of the screen. The code that follows new text lives outside the list, so
 * it can outlive it, for example when the Research start page replaces the list. Compose throws when a list
 * that has left the screen is scrolled.
 */
@Stable
internal class ChatListPresence {
    var present by mutableStateOf(false)
        internal set
}

/** Ends every running scroll in the same step in which the list leaves the screen. */
internal fun Modifier.chatListPresence(presence: ChatListPresence, listState: LazyListState): Modifier = this then ChatListPresenceElement(presence, listState)

private data class ChatListPresenceElement(val presence: ChatListPresence, val listState: LazyListState) : ModifierNodeElement<ChatListPresenceNode>() {
    override fun create() = ChatListPresenceNode(presence, listState)

    override fun update(node: ChatListPresenceNode) {
        if (node.presence !== presence) {
            node.presence.present = false
            presence.present = true
        }
        node.presence = presence
        node.listState = listState
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "chatListPresence"
    }
}

private class ChatListPresenceNode(var presence: ChatListPresence, var listState: LazyListState) : Modifier.Node() {
    override fun onAttach() {
        presence.present = true
    }

    override fun onDetach() {
        presence.present = false
        val list = listState
        if (!list.isScrollInProgress) return
        // Starts at once and takes the list from the running scroll, which can then not draw another frame.
        // It has to finish: cancelled while it waits, it would keep the list locked for every later scroll.
        coroutineScope.launch(NonCancellable, CoroutineStart.UNDISPATCHED) { list.stopScroll(MutatePriority.PreventUserInput) }
    }
}
