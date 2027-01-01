package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2

/**
 * One list key per turn, from the moment it is sent. A prompt is shown before the database gives it an ID. If its key
 * changed on saving, the list would drop the whole turn, build it again and lose its place while the reply starts.
 */
internal class ChatTurnKeys(saved: Map<Int, String> = emptyMap()) {
    private val sentHere = LinkedHashMap(saved)
    private var draft: MessageV2? = null
    private var draftIndex = -1
    private var room = 0
    private var conversation = 0

    fun key(message: MessageV2, index: Int): String {
        if (message.id <= 0) {
            draft = message
            draftIndex = index
            return "message-${message.createdAt}-$index"
        }
        sentHere[message.id]?.let { return it }
        val sent = draft
        if (sent == null || index != draftIndex || message.createdAt != sent.createdAt) return "message-${message.id}"
        draft = null
        return "message-${sent.createdAt}-$index".also { sentHere[message.id] = it }
    }

    /** The prompt was sent while this chat was open, so its answer gets a full screen of room. */
    fun sentHere(message: MessageV2): Boolean = message.id <= 0 || message.id in sentHere

    /** Changes when another conversation opens, but not when the first message of a new one is saved. */
    fun conversation(roomId: Int): Int {
        if (room != roomId) {
            if (room > 0) conversation++
            room = roomId
        }
        return conversation
    }

    companion object {
        val Saver = listSaver<ChatTurnKeys, String>(
            save = { keys -> keys.sentHere.flatMap { (id, key) -> listOf(id.toString(), key) } },
            restore = { saved -> ChatTurnKeys(saved.chunked(2).associate { (id, key) -> id.toInt() to key }) }
        )
    }
}

@Composable
internal fun rememberChatTurnKeys(): ChatTurnKeys = rememberSaveable(saver = ChatTurnKeys.Saver) { ChatTurnKeys() }
