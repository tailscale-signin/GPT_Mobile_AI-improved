package dev.chungjungsoo.gptmobile.data.privacy

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.util.AttachmentPayloadCache
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Deletes dependent records before their run IDs disappear; only removes unreferenced app-owned files. */
@Singleton
class ConversationDeletion @Inject constructor(private val database: ChatDatabaseV2, @ApplicationContext private val context: Context, private val vault: dev.chungjungsoo.gptmobile.data.security.SecretVault? = null, private val semantic: dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemory? = null, private val facts: dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository? = null, private val amazonMedia: dev.chungjungsoo.gptmobile.data.amazon.AmazonProductMediaCache? = null, private val researchSessions: dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore? = null, private val delegationActivity: dev.chungjungsoo.gptmobile.data.delegation.DelegationActivityStore? = null, private val settings: dev.chungjungsoo.gptmobile.data.repository.SettingRepository? = null, private val combinedBudgetStore: dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore? = null, private val gatewayDownloads: dev.chungjungsoo.gptmobile.data.github.GatewayOutputDownloadStore? = null, private val retrieval: dev.chungjungsoo.gptmobile.data.retrieval.RetrievalRunStore? = null) {
    private val pending by lazy { PendingMediaDeletion(context.noBackupFilesDir) }

    private suspend fun clearDeletedMedia() = pending.drain(
        stillExists = { database.chatRoomDao().getChatRoom(it) != null },
        erase = { id ->
            val highlights = dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore.deleteChat(context.noBackupFilesDir, id)
            val photos = dev.chungjungsoo.gptmobile.data.photos.SavedPhotos.deleteChat(context.noBackupFilesDir, id)
            val images = dev.chungjungsoo.gptmobile.studio.StudioLibrary.erase(context, id)
            val meshes = dev.chungjungsoo.gptmobile.studio.mesh.MeshLibrary.erase(context, id)
            dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureStorage.deleteChat(context, id)
            highlights && photos && images && meshes
        }
    )

    suspend fun recoverMediaDeletion() = withContext(Dispatchers.IO) {
        dev.chungjungsoo.gptmobile.data.repository.CombinedSettingsSaveJournal.withExclusiveMutation { clearDeletedMedia() }
    }

    suspend fun delete(rooms: List<ChatRoomV2>): ConversationDeletionReceipt = withContext(Dispatchers.IO) {
        dev.chungjungsoo.gptmobile.data.repository.CombinedSettingsSaveJournal.withExclusiveMutation {
            val selected = rooms.distinctBy { it.id }.filter { room ->
                !room.isTemporary || database.chatRoomDao().getChatRoom(room.id)?.isTemporary == true
            }
            val files = mutableSetOf<String>()
            var deletedConversations = 0
            var removedFiles = 0
            var sharedFiles = 0
            var externalFiles = 0
            var failedFiles = 0
            selected.forEach {
                settings?.prepareConversationCombinedDeletion(it.id)
                combinedBudgetStore?.deleteConversation(it.id)
                retrieval?.deleteChat(it.id)
            }
            selected.filter { it.isTemporary }.forEach { facts?.forgetChat(it.id, preventFutureCapture = true) }
            // Remove derived document vectors before Room cascades erase their identities.
            selected.forEach { room -> database.knowledgeDao().chatDocuments(room.id).forEach { document -> semantic?.removeDocument(document.id) } }
            database.withTransaction {
                val db = database.openHelper.writableDatabase
                selected.forEach { room ->
                    val current = database.chatRoomDao().getChatRoomsByIds(listOf(room.id)).firstOrNull() ?: return@forEach
                    // Re-check inside the deletion transaction. A stale exit callback may refer to a chat the user kept.
                    check(!room.isTemporary || current.isTemporary) { "Temporary chat status changed before cleanup." }
                    fun collectPaths(encoded: String, queued: Boolean = false) {
                        if (encoded.isBlank() || encoded == "[]") return
                        try {
                            val attachments = if (queued) {
                                attachmentJson.decodeFromString<QueuedAttachments>(encoded).attachments
                            } else {
                                attachmentJson.decodeFromString<List<AttachmentPaths>>(encoded)
                            }
                            for (attachment in attachments) {
                                files += attachment.localFilePath
                                files += attachment.preparedFilePath
                            }
                        } catch (_: IllegalArgumentException) {
                            // Malformed legacy metadata must not prevent erasing the conversation itself.
                            failedFiles++
                        }
                    }
                    collectPaths(current.draftAttachments)
                    db.query("SELECT attachments FROM messages_v2 WHERE chat_id = ? AND attachments <> '[]'", arrayOf(room.id)).use { rows ->
                        while (rows.moveToNext()) collectPaths(rows.getString(0).orEmpty())
                    }
                    db.query("SELECT payload FROM pending_prompts WHERE chatId = ?", arrayOf(room.id)).use { rows ->
                        while (rows.moveToNext()) collectPaths(rows.getString(0).orEmpty(), queued = true)
                    }
                    if (current.isTemporary) {
                        TemporaryConversationSql.gateway(backup = false).forEach { db.execSQL(it, arrayOf(room.id)) }
                    }
                    db.execSQL(TemporaryConversationSql.DELETE_RUN_WORKSPACE, arrayOf(room.id))
                    db.execSQL("DELETE FROM tool_approvals WHERE runId IN (SELECT run_id FROM agent_runs WHERE chat_id = ?)", arrayOf(room.id))
                    // Preserve a daily cost total without conversation, profile, timing or model attribution.
                    db.execSQL(ConversationInvocationDeletionSql.anonymizePaid, arrayOf(room.id, room.id))
                    db.execSQL(ConversationInvocationDeletionSql.deleteRemaining, arrayOf(room.id, room.id))
                    check(current.createdAt == room.createdAt) { "Conversation changed before cleanup." }
                    pending.prepare(current.id)
                    database.chatRoomDao().deleteChatRooms(current)
                    deletedConversations++
                }
            }
            failedFiles += clearDeletedMedia()
            selected.forEach {
                gatewayDownloads?.deleteChat(it.id)
                settings?.deleteConversationCombinedSettings(it.id)
                amazonMedia?.clearConversation(it.id)
                researchSessions?.deleteChat(it.id)
                delegationActivity?.deleteChat(it.id)
            }
            val references = vault?.references().orEmpty()
            selected.forEach { room -> references.filter { it.startsWith("workspace-memory-${room.id}-") || it.startsWith("retrieval-budget-${room.id}-") || it.startsWith("retrieval-evidence-${room.id}-") }.forEach { vault?.delete(it) } }
            val cleanup = conversationAttachmentFiles(context, database)
            files.filter(String::isNotBlank).forEach { path ->
                AttachmentPayloadCache.remove(path)
                when (cleanup.remove(path)) {
                    ConversationAttachmentFiles.Removal.REMOVED -> removedFiles++
                    ConversationAttachmentFiles.Removal.SHARED -> sharedFiles++
                    ConversationAttachmentFiles.Removal.EXTERNAL -> externalFiles++
                    ConversationAttachmentFiles.Removal.FAILED -> failedFiles++
                    ConversationAttachmentFiles.Removal.ABSENT -> Unit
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

private val attachmentJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class AttachmentPaths(val localFilePath: String = "", val preparedFilePath: String = "")

@Serializable
private data class QueuedAttachments(val attachments: List<AttachmentPaths> = emptyList())

internal fun conversationAttachmentFiles(context: Context, database: ChatDatabaseV2): ConversationAttachmentFiles {
    val db = database.openHelper.readableDatabase
    return ConversationAttachmentFiles(listOfNotNull(context.filesDir, context.cacheDir, context.getExternalFilesDir(null))) { path ->
        val escaped = Json.encodeToString(kotlinx.serialization.serializer<String>(), path)
        listOf("messages_v2" to "attachments", "chats_v2" to "draft_attachments", "pending_prompts" to "payload").any { (table, column) ->
            db.query("SELECT 1 FROM $table WHERE instr($column, ?) > 0 LIMIT 1", arrayOf(escaped)).use { it.moveToFirst() }
        }
    }
}
