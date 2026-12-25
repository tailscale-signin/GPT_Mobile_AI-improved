package dev.chungjungsoo.gptmobile.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStore
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.LocalModel
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.util.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * Backup payload data structure representing user chats, settings, models, tools, and favorites.
 */
@Serializable
data class UserBackupData(
    val version: Int = BACKUP_VERSION,
    val exportedAt: Long = System.currentTimeMillis(),
    val chatRooms: List<ChatRoomV2> = emptyList(),
    val marketplaceSearches: List<dev.chungjungsoo.gptmobile.data.universalmarketplace.MarketplaceSavedSearch> = emptyList(),
    val marketplaceBookmarks: List<dev.chungjungsoo.gptmobile.data.universalmarketplace.MarketplaceBookmark> = emptyList(),
    val conversationFolders: List<dev.chungjungsoo.gptmobile.data.chat.ConversationFolder> = emptyList(),
    val conversationFolderMembers: List<dev.chungjungsoo.gptmobile.data.chat.ConversationFolderMember> = emptyList(),
    val messages: List<MessageV2> = emptyList(),
    val platforms: List<PlatformV2> = emptyList(),
    val models: List<ChatPlatformModelV2> = emptyList(),
    val toolConnections: List<ToolConnection> = emptyList(),
    val localModels: List<LocalModel> = emptyList(),
    val favoriteGroups: List<String> = emptyList(),
    val messageGroups: Map<Int, String> = emptyMap(),
    val benchmarkResults: String? = null
) {
    companion object {
        const val BACKUP_VERSION = 3
    }
}

/**
 * Options for exporting user backups.
 */
data class BackupExportOptions(
    val includeChatHistory: Boolean = true,
    val includePlatforms: Boolean = true,
    val includeTokens: Boolean = false,
    val includeModels: Boolean = true,
    val includeTools: Boolean = true,
    val includeFavorites: Boolean = true,
    val passphrase: String? = null
)

/**
 * Result returned after performing a backup import.
 */
data class BackupImportResult(
    val chatRoomsImported: Int = 0,
    val messagesImported: Int = 0,
    val platformsImported: Int = 0,
    val modelsImported: Int = 0,
    val toolConnectionsImported: Int = 0,
    val localModelsImported: Int = 0
)

/**
 * Manages user-facing export and import of chats, platforms, models, and tools with encryption.
 */
class UserBackupManager(
    private val context: Context,
    private val database: ChatDatabaseV2,
    private val benchmarkStore: BenchmarkStore
) {
    /**
     * Exports backup data with AES-256-GCM encryption to the destination URI.
     */
    suspend fun exportBackup(
        destinationUri: Uri,
        options: BackupExportOptions = BackupExportOptions()
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val backupData = buildBackupData(options)
            context.contentResolver.openOutputStream(destinationUri)?.use { rawOutput ->
                AppBackupCrypto.encryptUserBackup(backupData, rawOutput, options.passphrase)
            } ?: throw IllegalStateException("Could not open output stream for URI: $destinationUri")
        }
    }

    /**
     * Decrypts and imports backup data from the source URI into the database.
     */
    suspend fun importBackup(
        sourceUri: Uri,
        clearExisting: Boolean = false,
        passphrase: String? = null
    ): Result<BackupImportResult> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val backupData = context.contentResolver.openInputStream(sourceUri)?.use { rawInput ->
                AppBackupCrypto.decryptUserBackup(rawInput, passphrase)
            } ?: throw IllegalStateException("Could not open input stream for URI: $sourceUri")

            restoreBackupData(backupData, clearExisting)
        }
    }

    private suspend fun buildBackupData(options: BackupExportOptions): UserBackupData {
        val chatRooms = if (options.includeChatHistory) {
            database.chatRoomDao().getChatRooms()
        } else {
            emptyList()
        }

        val messages = if (options.includeChatHistory) {
            database.messageDao().getMessageList()
        } else {
            emptyList()
        }

        val platforms = if (options.includePlatforms) {
            database.platformDao().getPlatforms().map { platform ->
                if (!options.includeTokens) {
                    platform.copy(token = null, secretRef = null)
                } else {
                    platform
                }
            }
        } else {
            emptyList()
        }

        val models = if (options.includeModels) {
            database.chatPlatformModelDao().getChatPlatformModels()
        } else {
            emptyList()
        }

        val toolConnections = if (options.includeTools) {
            database.toolConnectionDao().getAllConnections()
        } else {
            emptyList()
        }

        val localModels = if (options.includeModels) {
            database.localModelDao().getAll()
        } else {
            emptyList()
        }

        return UserBackupData(
            chatRooms = chatRooms,
            marketplaceSearches = if (options.includeTools) database.marketplaceSavesDao().searches() else emptyList(),
            marketplaceBookmarks = if (options.includeTools) database.marketplaceSavesDao().bookmarks() else emptyList(),
            conversationFolders = if (options.includeChatHistory) database.conversationFolderDao().folders() else emptyList(),
            conversationFolderMembers = if (options.includeChatHistory) database.conversationFolderDao().members().filter { member -> chatRooms.any { it.id == member.chatId } } else emptyList(),
            messages = messages,
            platforms = platforms,
            models = models,
            toolConnections = toolConnections,
            localModels = localModels,
            benchmarkResults = benchmarkStore.exportJson()
        )
    }

    private suspend fun restoreBackupData(
        data: UserBackupData,
        clearExisting: Boolean
    ): BackupImportResult {
        require(data.version in 1..UserBackupData.BACKUP_VERSION) { "This backup requires a newer app version." }
        data.benchmarkResults?.let(benchmarkStore::validateBackupJson)
        if (data.benchmarkResults != null) benchmarkStore.ensureBackupReplacementAllowed()
        val result = database.withTransaction {
            val protectedChatIds = if (clearExisting) database.chatRoomDao().privacyLockedChatIds().toSet() else emptySet()
            if (clearExisting) {
                database.clearAllTables()
            }

            data.platforms.forEach { platform ->
                database.platformDao().addPlatform(platform)
            }

            data.models.forEach { model ->
                database.chatPlatformModelDao().upsertChatPlatformModel(model)
            }

            data.localModels.forEach { localModel ->
                database.localModelDao().upsert(localModel)
            }

            data.chatRooms.forEach { room ->
                // Replacing history cannot revoke a permanent policy for the same conversation.
                // Keep the backup's masking history separate from that policy.
                database.chatRoomDao().addChatRoom(if (room.id in protectedChatIds) room.copy(privacyModeLocked = true) else room)
            }

            data.marketplaceSearches.forEach { database.marketplaceSavesDao().save(it) }
            data.marketplaceBookmarks.forEach { database.marketplaceSavesDao().save(it) }
            data.conversationFolders.forEach { database.conversationFolderDao().restoreFolder(it) }
            data.conversationFolderMembers.forEach { database.conversationFolderDao().move(it) }

            if (data.messages.isNotEmpty()) {
                database.messageDao().insertMessageList(data.messages.map { dev.chungjungsoo.gptmobile.data.agent.CombinedDocuments.inlinePortable(it) })
            }

            data.toolConnections.forEach { connection ->
                database.toolConnectionDao().upsertConnection(connection)
            }

            BackupImportResult(
                chatRoomsImported = data.chatRooms.size,
                messagesImported = data.messages.size,
                platformsImported = data.platforms.size,
                modelsImported = data.models.size,
                toolConnectionsImported = data.toolConnections.size,
                localModelsImported = data.localModels.size
            )
        }
        data.benchmarkResults?.let {
            benchmarkStore.validateBackupJson(it)
            benchmarkStore.importBackupJson(it)
        }
        return result
    }
}
