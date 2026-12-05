package dev.chungjungsoo.gptmobile.data.knowledge

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.util.DocumentTextExtractor
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

data class MemoryAttachment(val chatId: Int, val messageId: Int, val attachment: ChatAttachment) {
    val documentId get() = MemoryDocumentRepository.documentId(chatId.toString(), attachment.resolvedDisplayName, File(attachment.filePathForDisplay).name)
}

data class DocumentIndexResult(val indexed: Int, val skipped: Int)

@Singleton
class AttachmentLibraryRepository @Inject constructor(
    private val database: ChatDatabaseV2,
    private val documents: MemoryDocumentRepository,
    @ApplicationContext private val context: Context
) {
    fun page(query: String, cursor: dev.chungjungsoo.gptmobile.data.chat.search.ConversationCollectionCursor?) =
        rows(query, cursor, 31).map { rows ->
            val selected = rows.take(30)
            val attachments = selected.flatMap { row ->
                row.attachments.filter { it.resolvedDisplayName.contains(query, ignoreCase = true) }.map { MemoryAttachment(row.chatId, row.messageId, it.copy(extractedText = null)) }
            }.distinctBy { it.chatId to it.attachment.filePathForDisplay }
            AttachmentLibraryPage(attachments, selected.lastOrNull()?.takeIf { rows.size > 30 }?.let { dev.chungjungsoo.gptmobile.data.chat.search.ConversationCollectionCursor(it.createdAt, it.messageId) }, cursor, query)
        }.flowOn(Dispatchers.IO)

    private fun rows(query: String, cursor: dev.chungjungsoo.gptmobile.data.chat.search.ConversationCollectionCursor?, limit: Int) =
        database.messageDao().observeAttachmentPage(cursor?.createdAt ?: Long.MAX_VALUE, cursor?.messageId ?: Int.MAX_VALUE, dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchText.literal(query), limit)

    suspend fun indexAll(): DocumentIndexResult = withContext(Dispatchers.IO) {
        var indexed = 0
        var skipped = 0
        var cursor: dev.chungjungsoo.gptmobile.data.chat.search.ConversationCollectionCursor? = null
        do {
            val page = rows("", cursor, 30).first()
            page.flatMap { row -> row.attachments.map { MemoryAttachment(row.chatId, row.messageId, it) } }.filterNot { it.attachment.mimeType.startsWith("image/") }.forEach { entry ->
                val attachment = entry.attachment
                try {
                    val text = attachment.extractedText ?: DocumentTextExtractor.extract(context, File(attachment.filePathForDisplay), attachment.mimeType).text
                    if (text.isNotBlank()) {
                        documents.index(attachment.resolvedDisplayName, text.take(1_000_000), chatId = entry.chatId, sourceKey = File(attachment.filePathForDisplay).name, explicitlyRestore = true)
                        indexed++
                    } else {
                        skipped++
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    skipped++
                }
            }
            cursor = page.lastOrNull()?.let { dev.chungjungsoo.gptmobile.data.chat.search.ConversationCollectionCursor(it.createdAt, it.messageId) }
        } while (cursor != null)
        DocumentIndexResult(indexed, skipped)
    }
}
