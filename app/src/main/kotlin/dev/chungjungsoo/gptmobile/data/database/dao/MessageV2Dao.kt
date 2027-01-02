package dev.chungjungsoo.gptmobile.data.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import dev.chungjungsoo.gptmobile.data.chat.decodedArchiveText
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Dao
interface MessageV2Dao : CombinedDocumentDao {
    @Query("SELECT COALESCE(MAX(message_id), 0) FROM messages_v2 WHERE chat_id=:chatId AND platform_type IS NULL")
    suspend fun latestUserId(chatId: Int): Int

    @Query("SELECT EXISTS(SELECT 1 FROM workspace_records WHERE chatId=:chatId AND kind='assist_chat')")
    suspend fun isAssistantChat(chatId: Int): Boolean

    @Query("SELECT m.message_id FROM messages_v2 m LEFT JOIN agent_runs r ON r.run_id=m.current_run_id WHERE m.chat_id=:chatId AND m.platform_type IS NOT NULL AND LENGTH(TRIM(m.content)) > 0 AND (m.current_run_id IS NULL OR r.status='COMPLETED') ORDER BY m.created_at DESC, LENGTH(m.combined_sources) DESC, m.message_id DESC LIMIT 1")
    suspend fun newestAssistantMessageId(chatId: Int): Int?

    @Query("SELECT * FROM messages_v2 WHERE chat_id = :chatId ORDER BY created_at DESC, message_id DESC LIMIT 120")
    suspend fun rawComparisonHistory(chatId: Int): List<MessageV2>

    @Query("SELECT * FROM messages_v2 WHERE attachments != '[]' ORDER BY created_at DESC, message_id DESC")
    fun rawObserveAttachments(): Flow<List<MessageV2>>

    @Query("SELECT m.message_id,m.chat_id,m.created_at,m.attachments FROM messages_v2 m JOIN chats_v2 c ON c.chat_id=m.chat_id WHERE m.attachments!='[]' AND c.is_temporary=0 AND (m.created_at<:beforeTime OR (m.created_at=:beforeTime AND m.message_id<:beforeId)) AND m.attachments LIKE :pattern ESCAPE '\\' ORDER BY m.created_at DESC,m.message_id DESC LIMIT :limit")
    fun observeAttachmentPage(beforeTime: Long, beforeId: Int, pattern: String, limit: Int): Flow<List<dev.chungjungsoo.gptmobile.data.knowledge.AttachmentMessageRow>>

    @Query(
        """SELECT m.message_id, m.chat_id, m.created_at, m.attachments
           FROM messages_v2 m JOIN chats_v2 c ON c.chat_id=m.chat_id
           LEFT JOIN agent_runs r ON r.run_id=m.current_run_id
           WHERE c.is_archived=0 AND c.is_temporary=0 AND c.privacy_mode_enabled=0 AND c.privacy_mode_locked=0
             AND m.created_at >= c.created_at AND m.created_at >= :since
             AND LENGTH(TRIM(m.platform_type)) > 0 AND (m.current_run_id IS NULL OR r.status='COMPLETED')
             AND m.attachments LIKE '%video/%'
           ORDER BY m.created_at DESC, m.message_id DESC LIMIT 32"""
    )
    fun observeAssistVideos(since: Long): Flow<List<dev.chungjungsoo.gptmobile.data.knowledge.AttachmentMessageRow>>

    @Query("SELECT * FROM messages_v2 WHERE message_id = :id")
    suspend fun rawMessage(id: Int): MessageV2?

    @Query("SELECT * FROM messages_v2 WHERE chat_id=:chatInt")
    suspend fun rawLoadMessages(chatInt: Int): List<MessageV2>

    @Query("SELECT * FROM messages_v2 ORDER BY created_at, message_id")
    suspend fun rawGetMessageList(): List<MessageV2>

    @Query("SELECT * FROM messages_v2 WHERE chat_id = :chatId ORDER BY created_at, message_id")
    fun rawObserveMessages(chatId: Int): Flow<List<MessageV2>>

    @Query("SELECT DISTINCT m.chat_id FROM messages_v2 m JOIN messages_search s ON s.rowid=m.message_id JOIN chats_v2 c ON c.chat_id=m.chat_id WHERE c.is_archived=0 AND messages_search MATCH :query")
    suspend fun searchMessagesFts(query: String): List<Int>

    suspend fun searchMessagesByContent(query: String): List<Int> {
        val escaped = dev.chungjungsoo.gptmobile.data.database.entity.messageSearchQuery(query)
        if (escaped.isBlank()) return emptyList()
        val terms = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val archived = (rawArchivedSearchMessages() + rawDocumentSearchMessages()).distinctBy { it.id }.map { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, it.decodedArchiveText()) }.filter { message ->
            val text = message.content + " " + message.revisions.joinToString(" ") { it.content }
            terms.all { text.contains(it, ignoreCase = true) }
        }.map { it.chatId }
        return (searchMessagesFts(escaped) + archived).distinct()
    }

    @Query(
        """WITH page AS (
               SELECT message_id FROM messages_v2 WHERE chat_id=:chatId AND platform_type IS NULL
               ORDER BY message_id DESC LIMIT (:offset + 1)
           )
           SELECT m.* FROM messages_v2 m WHERE m.chat_id=:chatId AND (
               m.message_id IN (SELECT message_id FROM page)
               OR (m.platform_type IS NOT NULL AND m.linked_message_id IN (SELECT message_id FROM page))
               OR (m.platform_type IS NOT NULL AND m.linked_message_id<=0 AND (
                   SELECT p.message_id FROM messages_v2 p WHERE p.chat_id=m.chat_id AND p.platform_type IS NULL
                   AND (p.created_at,p.message_id)<=(m.created_at,m.message_id) ORDER BY p.created_at DESC,p.message_id DESC LIMIT 1
               ) IN (SELECT message_id FROM page))
           ) ORDER BY m.created_at,m.message_id"""
    )
    fun rawObserveWindow(chatId: Int, offset: Int): Flow<List<MessageV2>>

    @Query(
        """SELECT CASE WHEN m.platform_type IS NULL THEN m.message_id WHEN m.linked_message_id > 0 THEN
               (SELECT p.message_id FROM messages_v2 p WHERE p.chat_id = m.chat_id AND p.platform_type IS NULL AND p.message_id = m.linked_message_id)
           ELSE (SELECT p.message_id FROM messages_v2 p WHERE p.chat_id = m.chat_id AND p.platform_type IS NULL
               AND (p.created_at, p.message_id) <= (m.created_at, m.message_id) ORDER BY p.created_at DESC, p.message_id DESC LIMIT 1)
           END FROM messages_v2 m WHERE m.chat_id = :chatId AND m.message_id = :messageId"""
    )
    suspend fun parentUserId(chatId: Int, messageId: Int): Int?

    @Query("SELECT message_id FROM messages_v2 WHERE chat_id = :chatId AND platform_type IS NULL AND message_id > :afterId ORDER BY message_id LIMIT 1 OFFSET :offset")
    suspend fun userAfter(chatId: Int, afterId: Int, offset: Int): Int?

    @Transaction
    suspend fun centeredWindowEnd(chatId: Int, messageId: Int, turns: Int): Int? {
        val parent = parentUserId(chatId, messageId) ?: return null
        val centered = userAfter(chatId, parent, turns / 2 - 1) ?: return null
        val firstPage = userAfter(chatId, 0, turns - 1) ?: return null
        val end = maxOf(centered, firstPage)
        return end.takeIf { userAfter(chatId, it, 0) != null }
    }

    @Transaction
    suspend fun newerWindowEnd(chatId: Int, end: Int, turns: Int): Int? {
        val next = userAfter(chatId, end, turns - 1) ?: return null
        return next.takeIf { userAfter(chatId, it, 0) != null }
    }

    @Query("SELECT message_id FROM messages_v2 WHERE chat_id=:chatId AND platform_type IS NULL AND message_id>=:first ORDER BY message_id LIMIT 1 OFFSET :overlap")
    suspend fun olderWindowEnd(chatId: Int, first: Int, overlap: Int): Int?

    @Query(
        """WITH page AS (
               SELECT message_id FROM messages_v2 WHERE chat_id = :chatId AND platform_type IS NULL
               AND message_id <= :end ORDER BY message_id DESC LIMIT :turns
           )
           SELECT m.* FROM messages_v2 m WHERE m.chat_id = :chatId AND (
               m.message_id IN (SELECT message_id FROM page)
               OR (m.platform_type IS NOT NULL AND m.linked_message_id IN (SELECT message_id FROM page))
               OR (m.platform_type IS NOT NULL AND m.linked_message_id <= 0 AND (
                   SELECT p.message_id FROM messages_v2 p WHERE p.chat_id = m.chat_id AND p.platform_type IS NULL
                   AND (p.created_at, p.message_id) <= (m.created_at, m.message_id) ORDER BY p.created_at DESC, p.message_id DESC LIMIT 1
               ) IN (SELECT message_id FROM page))
           ) ORDER BY m.created_at, m.message_id"""
    )
    fun rawObserveWindowThrough(chatId: Int, end: Int, turns: Int): Flow<List<MessageV2>>

    @Query("SELECT COUNT(*) FROM messages_v2 WHERE chat_id = :chatId AND platform_type IS NULL AND message_id <= :end")
    fun observeTurnCountThrough(chatId: Int, end: Int): Flow<Int>

    @Query("SELECT COUNT(*) FROM messages_v2 WHERE chat_id = :chatId AND platform_type IS NULL")
    fun observeTurnCount(chatId: Int): Flow<Int>

    @Query("SELECT COUNT(*) FROM messages_v2 WHERE chat_id = :chatId AND platform_type IS NOT NULL")
    fun observeReplyCount(chatId: Int): Flow<Int>

    @Query(
        "UPDATE messages_v2 SET is_favorite = :isFavorite WHERE message_id = :messageId AND platform_type IS NOT NULL " +
            "AND EXISTS(SELECT 1 FROM chats_v2 c WHERE c.chat_id = messages_v2.chat_id AND c.is_temporary = 0)"
    )
    suspend fun updateFavoriteIfPresent(messageId: Int, isFavorite: Boolean): Int

    suspend fun updateFavorite(messageId: Int, isFavorite: Boolean) {
        check(updateFavoriteIfPresent(messageId, isFavorite) == 1) { "The saved reply is unavailable." }
    }

    @Query(
        "SELECT * FROM messages_v2 " +
            "WHERE is_favorite = 1 AND platform_type IS NOT NULL " +
            "ORDER BY created_at DESC, message_id DESC"
    )
    fun rawObserveFavoriteAssistantMessages(): Flow<List<MessageV2>>

    /** Archived rows are compressed, so the caller still checks each reply for photos. */
    @Query(
        "SELECT message_id FROM messages_v2 WHERE is_favorite = 1 AND platform_type IS NOT NULL AND (" +
            "instr(timeline, '\"previewId\"') > 0 OR instr(revisions, '\"previewId\"') > 0 " +
            "OR instr(timeline, '@gpt-archive:') = 1 OR instr(revisions, '@gpt-archive:') = 1)"
    )
    suspend fun favoriteRepliesWithPhotos(): List<Int>

    fun searchFavoriteAssistantMessages(query: String): Flow<List<MessageV2>> = observeFavoriteAssistantMessages().map { messages ->
        messages.filter { message ->
            val complete = dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, message)
            complete.content.contains(query, ignoreCase = true) || complete.revisions.any { revision -> revision.content.contains(query, ignoreCase = true) }
        }
    }

    @Query("SELECT m.* FROM messages_v2 m JOIN chats_v2 c ON c.chat_id=m.chat_id WHERE c.is_archived=1")
    suspend fun rawArchivedSearchMessages(): List<MessageV2>

    @Query("SELECT * FROM messages_v2 WHERE combined_manifest IS NOT NULL")
    suspend fun rawDocumentSearchMessages(): List<MessageV2>

    @Transaction
    @Insert
    suspend fun addMessages(vararg messages: MessageV2)

    @Transaction
    @Insert
    suspend fun insertMessageList(messages: List<MessageV2>)

    @Update
    suspend fun editMessages(vararg message: MessageV2)

    @Delete
    suspend fun deleteMessages(vararg message: MessageV2)

    suspend fun comparisonHistory(chatId: Int): List<MessageV2> = rawComparisonHistory(chatId).map { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, it.decodedArchiveText()) }

    fun observeAttachments(): Flow<List<MessageV2>> = rawObserveAttachments().map { messages -> messages.map { it.decodedArchiveText() } }

    suspend fun message(id: Int): MessageV2? = rawMessage(id)?.let { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, it.decodedArchiveText()) }

    suspend fun loadMessages(chatInt: Int): List<MessageV2> = rawLoadMessages(chatInt).map { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.resolve(this, it.decodedArchiveText()) }

    suspend fun getMessageList(): List<MessageV2> = rawGetMessageList().map { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.portable(this, it.decodedArchiveText()) }

    fun observeMessages(chatId: Int): Flow<List<MessageV2>> = rawObserveMessages(chatId).map { messages -> messages.map { it.decodedArchiveText() } }

    fun observeWindow(chatId: Int, offset: Int): Flow<List<MessageV2>> = rawObserveWindow(chatId, offset).map { messages -> messages.map { it.decodedArchiveText() } }

    fun observeWindowThrough(chatId: Int, end: Int, turns: Int): Flow<List<MessageV2>> = rawObserveWindowThrough(chatId, end, turns).map { messages -> messages.map { it.decodedArchiveText() } }

    fun observeFavoriteAssistantMessages(): Flow<List<MessageV2>> = rawObserveFavoriteAssistantMessages().map { messages -> messages.map { it.decodedArchiveText() } }
}
