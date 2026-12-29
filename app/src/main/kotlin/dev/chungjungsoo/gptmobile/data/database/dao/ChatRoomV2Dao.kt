package dev.chungjungsoo.gptmobile.data.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import dev.chungjungsoo.gptmobile.data.database.RunPolicySnapshotCodec
import dev.chungjungsoo.gptmobile.data.database.RunPolicySnapshotException
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2

@Dao
interface ChatRoomV2Dao : RunPolicySnapshotAccess {

    @Query("SELECT DISTINCT chatId FROM workspace_records WHERE kind = 'batch_chat' AND chatId IS NOT NULL")
    fun observeBatchChatIds(): kotlinx.coroutines.flow.Flow<List<Int>>

    // Recovery needs membership across both active and archived rooms, never drafts or sort order.
    @Query("SELECT chat_id FROM chats_v2")
    suspend fun existingChatIds(): List<Int>

    // A draft may have been allocated over a stale preference ID by an older restore.
    // A transcript or any durable submission is evidence against releasing the pin.
    @Query(
        """SELECT chat_id FROM chats_v2
        WHERE chat_id IN (:ids) AND conversation_mode = 'STANDARD'
          AND parent_chat_id IS NULL AND branch_message_id IS NULL
          AND NOT EXISTS (SELECT 1 FROM messages_v2 WHERE chat_id = chats_v2.chat_id)
          AND NOT EXISTS (SELECT 1 FROM pending_prompts WHERE chatId = chats_v2.chat_id)
          AND NOT EXISTS (SELECT 1 FROM agent_runs WHERE chat_id = chats_v2.chat_id)
          AND NOT EXISTS (SELECT 1 FROM gateway_conversations WHERE localChatId = chats_v2.chat_id)
          AND NOT EXISTS (SELECT 1 FROM gateway_engineering_bindings WHERE chatId = chats_v2.chat_id)
          AND NOT EXISTS (SELECT 1 FROM gateway_submissions WHERE chatId = chats_v2.chat_id)"""
    )
    suspend fun unboundStandardDraftIds(ids: List<Int>): List<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM chats_v2 LIMIT 1)")
    suspend fun hasSavedChats(): Boolean

    @Query("SELECT * FROM chats_v2 WHERE is_archived = 0 ORDER BY is_favorite DESC, updated_at DESC LIMIT 200")
    fun observeNavigationChats(): kotlinx.coroutines.flow.Flow<List<ChatRoomV2>>

    @Query("SELECT * FROM chats_v2 WHERE is_archived = 0 ORDER BY is_favorite DESC, updated_at DESC")
    fun observeUnarchivedChats(): kotlinx.coroutines.flow.Flow<List<ChatRoomV2>>

    @Query(
        """SELECT * FROM chats_v2 WHERE is_archived = 0 AND (
            conversation_mode = 'GATEWAY'
            OR EXISTS (SELECT 1 FROM gateway_conversations WHERE localChatId = chats_v2.chat_id)
            OR EXISTS (SELECT 1 FROM gateway_engineering_bindings WHERE chatId = chats_v2.chat_id)
            OR EXISTS (SELECT 1 FROM gateway_submissions WHERE chatId = chats_v2.chat_id)
        ) ORDER BY is_favorite DESC, updated_at DESC"""
    )
    fun observeGatewayChats(): kotlinx.coroutines.flow.Flow<List<ChatRoomV2>>

    @Query("SELECT * FROM chats_v2 WHERE is_archived = 0 ORDER BY updated_at DESC")
    suspend fun getChatRooms(): List<ChatRoomV2>

    @Query("SELECT * FROM chats_v2 WHERE is_archived = 0 ORDER BY is_favorite DESC, updated_at DESC")
    suspend fun getChatRoomsWithFavorites(): List<ChatRoomV2>

    @Query("SELECT * FROM chats_v2 WHERE is_archived = 0 AND title LIKE '%' || :query || '%' ORDER BY updated_at DESC")
    suspend fun searchChatRoomsByTitle(query: String): List<ChatRoomV2>

    @Query("SELECT * FROM chats_v2 WHERE is_archived = 1 ORDER BY updated_at DESC")
    suspend fun getArchivedChatRooms(): List<ChatRoomV2>

    @Query("SELECT * FROM chats_v2 WHERE chat_id IN (:ids) ORDER BY updated_at DESC")
    suspend fun getChatRoomsByIds(ids: List<Int>): List<ChatRoomV2>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun rawAddChatRoom(chatRoom: ChatRoomV2): Long

    @Query("SELECT * FROM chats_v2 WHERE chat_id = :chatId")
    suspend fun getChatRoom(chatId: Int): ChatRoomV2?

    @Query("SELECT chat_id FROM chats_v2 WHERE privacy_mode_locked = 1")
    suspend fun privacyLockedChatIds(): List<Int>

    @Transaction
    suspend fun addChatRoom(chatRoom: ChatRoomV2): Long = rawAddChatRoom(retainPrivacy(chatRoom))

    /** A stale editor or imported snapshot cannot remove an existing conversation's lock. */
    private suspend fun retainPrivacy(chatRoom: ChatRoomV2): ChatRoomV2 {
        val current = if (chatRoom.id > 0) getChatRoom(chatRoom.id) else null
        return chatRoom.copy(
            privacyModeEnabled = chatRoom.privacyModeEnabled || current?.privacyModeEnabled == true,
            privacyModeLocked = chatRoom.privacyModeLocked || current?.privacyModeLocked == true
        )
    }

    @Query("UPDATE chats_v2 SET enabled_platform = :history, active_platform = :active, updated_at = :updatedAt WHERE chat_id = :chatId")
    suspend fun updatePlatforms(chatId: Int, history: List<String>, active: List<String>, updatedAt: Long)

    @Query("UPDATE chats_v2 SET enabled_platform = :profile, active_platform = :profile, conversation_mode = CASE WHEN conversation_mode = 'GATEWAY' THEN 'GATEWAY' ELSE 'STANDARD' END, combined_primary_uid = NULL, updated_at = :updatedAt WHERE chat_id = :chatId")
    suspend fun updateGitHubProfile(chatId: Int, profile: List<String>, updatedAt: Long)

    @Query("UPDATE chats_v2 SET conversation_mode = 'GATEWAY', combined_primary_uid = NULL WHERE chat_id = :chatId")
    suspend fun markGatewayChat(chatId: Int): Int

    @Query("UPDATE chats_v2 SET is_temporary = :enabled WHERE chat_id = :chatId")
    suspend fun rawUpdateTemporary(chatId: Int, enabled: Boolean)

    @Query("SELECT * FROM agent_runs WHERE chat_id = :chatId")
    suspend fun policyRunsForPrivacyChange(chatId: Int): List<AgentRun>

    @Transaction
    suspend fun updateTemporary(chatId: Int, enabled: Boolean) {
        if (enabled) {
            val runs = policyRunsForPrivacyChange(chatId).map { run ->
                try {
                    requireNotNull(hydratePolicyRun(run))
                } catch (_: RunPolicySnapshotException) {
                    // A damaged reference must not prevent privacy revocation. Keep its original
                    // bytes for an explicit recovery error, never replace it with today's policy.
                    run
                }
            }
            rawUpdateTemporary(chatId, true)
            runs.forEach { run ->
                rawUpsertPolicyRun(run)
                removePolicyRefs(run.runId)
            }
            removeUnusedPolicies(chatId)
            RunPolicySnapshotCodec.forgetChat(chatId)
        } else {
            rawUpdateTemporary(chatId, false)
        }
    }

    @Update
    suspend fun rawEditChatRoom(chatRoom: ChatRoomV2)

    @Transaction
    suspend fun editChatRoom(chatRoom: ChatRoomV2) = rawEditChatRoom(retainPrivacy(chatRoom))

    @Query("UPDATE chats_v2 SET is_favorite = :isFavorite WHERE chat_id = :chatId")
    suspend fun updateFavorite(chatId: Int, isFavorite: Boolean)

    @Query("UPDATE chats_v2 SET is_archived = :isArchived WHERE chat_id = :chatId")
    suspend fun updateArchived(chatId: Int, isArchived: Boolean)

    @Query("UPDATE chats_v2 SET draft_text = :draftText, draft_updated_at = :timestamp WHERE chat_id = :chatId")
    suspend fun updateDraft(chatId: Int, draftText: String?, timestamp: Long?)

    @Query("UPDATE chats_v2 SET draft_text = :text, draft_attachments = :attachments, draft_updated_at = :timestamp WHERE chat_id = :chatId")
    suspend fun saveComposerDraft(chatId: Int, text: String?, attachments: String, timestamp: Long?)

    @Query("SELECT chat_id FROM chats_v2 WHERE last_share_token = :token LIMIT 1")
    suspend fun findDeliveredShare(token: String): Int?

    @Query("UPDATE chats_v2 SET last_share_token = :token WHERE chat_id = :chatId")
    suspend fun markShareDelivered(chatId: Int, token: String)

    @Query("UPDATE chats_v2 SET title = :title, is_title_customized = :isCustomized WHERE chat_id = :chatId")
    suspend fun updateTitle(chatId: Int, title: String, isCustomized: Boolean)

    @Query("SELECT * FROM chats_v2 WHERE is_temporary = 1")
    suspend fun temporaryChats(): List<ChatRoomV2>

    @Delete
    suspend fun rawDeleteChatRooms(vararg chatRooms: ChatRoomV2)

    @Transaction
    suspend fun deleteChatRooms(vararg chatRooms: ChatRoomV2) {
        rawDeleteChatRooms(*chatRooms)
        chatRooms.forEach { RunPolicySnapshotCodec.forgetChat(it.id) }
    }
}
