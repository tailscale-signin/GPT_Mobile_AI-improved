package dev.chungjungsoo.gptmobile.data.knowledge

import androidx.room.ColumnInfo
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationCollectionCursor
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment

data class AttachmentMessageRow(
    @ColumnInfo(name = "message_id") val messageId: Int,
    @ColumnInfo(name = "chat_id") val chatId: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val attachments: List<ChatAttachment>
)

data class AttachmentLibraryPage(val attachments: List<MemoryAttachment> = emptyList(), val next: ConversationCollectionCursor? = null, val cursor: ConversationCollectionCursor? = null, val query: String = "")
