package dev.chungjungsoo.gptmobile.data.privacy

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Deletes dependent records before their run IDs disappear; only removes unreferenced app-owned files. */
@Singleton
class ConversationDeletion @Inject constructor(private val database: ChatDatabaseV2, @ApplicationContext private val context: Context, private val vault: dev.chungjungsoo.gptmobile.data.security.SecretVault? = null, private val semantic: dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemory? = null, private val facts: dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository? = null, private val amazonMedia: dev.chungjungsoo.gptmobile.data.amazon.AmazonProductMediaCache? = null, private val researchSessions: dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore? = null, private val delegationActivity: dev.chungjungsoo.gptmobile.data.delegation.DelegationActivityStore? = null, private val settings: dev.chungjungsoo.gptmobile.data.repository.SettingRepository? = null, private val combinedBudgetStore: dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore? = null, private val gatewayDownloads: dev.chungjungsoo.gptmobile.data.github.GatewayOutputDownloadStore? = null, private val retrieval: dev.chungjungsoo.gptmobile.data.retrieval.RetrievalRunStore? = null) {
    suspend fun delete(rooms: List<ChatRoomV2>): ConversationDeletionReceipt = withContext(Dispatchers.IO) {
        dev.chungjungsoo.gptmobile.data.repository.CombinedSettingsSaveJournal.withExclusiveMutation {
            val files = mutableSetOf<String>()
            var deletedConversations = 0
            var removedFiles = 0
            var sharedFiles = 0
            var externalFiles = 0
            var failedFiles = 0
            rooms.forEach {
                if (!dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore.deleteChat(context.noBackupFilesDir, it.id)) failedFiles++
                dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureStorage.deleteChat(context, it.id)
                settings?.prepareConversationCombinedDeletion(it.id)
                combinedBudgetStore?.deleteConversation(it.id)
                retrieval?.deleteChat(it.id)
            }
            rooms.filter { it.isTemporary }.forEach { facts?.forgetChat(it.id, preventFutureCapture = true) }
            // Remove derived document vectors before Room cascades erase their identities.
            rooms.forEach { room -> database.knowledgeDao().chatDocuments(room.id).forEach { document -> semantic?.removeDocument(document.id) } }
            database.withTransaction {
                val db = database.openHelper.writableDatabase
                rooms.forEach { room ->
                    val current = database.chatRoomDao().getChatRoomsByIds(listOf(room.id)).firstOrNull() ?: return@forEach
                    val attachments = database.messageDao().loadMessages(room.id).flatMap { it.attachments } +
                        runCatching { Json.decodeFromString<List<ChatAttachment>>(current.draftAttachments) }.getOrDefault(emptyList())
                    attachments.forEach {
                        files += it.localFilePath
                        files += it.preparedFilePath
                    }
                    db.execSQL("DELETE FROM tool_approvals WHERE runId IN (SELECT run_id FROM agent_runs WHERE chat_id = ?)", arrayOf(room.id))
                    // Preserve a daily cost total without conversation, profile, timing or model attribution.
                    db.execSQL(ConversationInvocationDeletionSql.anonymizePaid, arrayOf(room.id, room.id))
                    db.execSQL(ConversationInvocationDeletionSql.deleteRemaining, arrayOf(room.id, room.id))
                    database.chatRoomDao().deleteChatRooms(current)
                    deletedConversations++
                }
            }
            rooms.forEach {
                gatewayDownloads?.deleteChat(it.id)
                settings?.deleteConversationCombinedSettings(it.id)
                amazonMedia?.clearConversation(it.id)
                researchSessions?.deleteChat(it.id)
                delegationActivity?.deleteChat(it.id)
            }
            val references = vault?.references().orEmpty()
            rooms.forEach { room -> references.filter { it.startsWith("workspace-memory-${room.id}-") || it.startsWith("retrieval-budget-${room.id}-") || it.startsWith("retrieval-evidence-${room.id}-") }.forEach { vault?.delete(it) } }
            val db = database.openHelper.readableDatabase
            files.filter(String::isNotBlank).forEach { path ->
                val file = runCatching { File(path).canonicalFile }.getOrNull()
                if (file == null) {
                    failedFiles++
                    return@forEach
                }
                val owned = listOfNotNull(context.filesDir, context.cacheDir, context.getExternalFilesDir(null)).any { file.toPath().startsWith(it.canonicalFile.toPath()) }
                if (owned) {
                    // JSON string matching also covers a file reused by a branch or an unsent prompt.
                    val escaped = Json.encodeToString(kotlinx.serialization.serializer<String>(), path)
                    val referenced = listOf("messages_v2" to "attachments", "chats_v2" to "draft_attachments", "pending_prompts" to "payload").any { (table, column) ->
                        db.query("SELECT 1 FROM $table WHERE instr($column, ?) > 0 LIMIT 1", arrayOf(escaped)).use { it.moveToFirst() }
                    }
                    if (referenced) {
                        sharedFiles++
                    } else if (file.exists()) {
                        if (file.delete()) removedFiles++ else failedFiles++
                    }
                } else {
                    externalFiles++
                }
            }
            ConversationDeletionReceipt(
                deletedConversations,
                removedFiles,
                sharedFiles,
                externalFiles,
                failedFiles,
                localCleanupObserved = true
            )
        }
    }
}
