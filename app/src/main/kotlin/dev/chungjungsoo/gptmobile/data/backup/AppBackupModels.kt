package dev.chungjungsoo.gptmobile.data.backup

import dev.chungjungsoo.gptmobile.data.database.entity.AgentToolBinding
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.dto.ThemeBackupDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class ToolConnectionWithCredential(
    val connection: ToolConnection,
    val credentialPlaintext: String? = null
)

@Serializable
data class UiPreferencesBackupDto(
    val themeMode: Int = 0,
    val customPrimaryArgb: Long? = null,
    val customPalette: dev.chungjungsoo.gptmobile.data.dto.CustomThemePalette? = null,
    val dynamicTheme: Boolean = false,
    // Kept for source compatibility. Legacy readers ignore this device-local choice before decoding it.
    @Transient
    val debugMode: Boolean = false,
    val localRuntimeBackend: String = "DEFAULT",
    val savedProfiles: List<dev.chungjungsoo.gptmobile.data.dto.SavedThemeProfile> = emptyList(),
    val activeProfileId: String? = null,
    val overlayMaterial: String = "glass",
    val overlayBlur: String = "auto",
    val textScale: Float = 1f,
    val adaptiveAnswerText: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val hapticStrength: Float = 0.5f,
    val themeHistory: List<dev.chungjungsoo.gptmobile.data.dto.ThemeSnapshot> = emptyList()
)

@Serializable
data class FavoriteItemBackupDto(
    val messageId: Int,
    val chatId: Int,
    val content: String,
    val platformType: String? = null,
    val isFavorite: Boolean = true,
    val createdAt: Long = 0L,
    val group: String? = null
)

@Serializable
data class FavoritesBackupPayload(
    val version: Int = 1,
    val exportedAt: Long = System.currentTimeMillis(),
    val favoriteIds: List<Int> = emptyList(),
    val favoriteGroups: List<String> = emptyList(),
    val messageGroups: Map<Int, String> = emptyMap(),
    val favoriteMessages: List<FavoriteItemBackupDto> = emptyList()
)

@Serializable
data class ConfigBackupPayload(
    val version: Int = 2,
    val exportedAt: Long = System.currentTimeMillis(),
    val theme: ThemeBackupDto? = null,
    val platforms: List<PlatformV2> = emptyList(),
    val toolConnections: List<ToolConnectionWithCredential> = emptyList(),
    val agentToolBindings: List<AgentToolBinding> = emptyList(),
    val favoriteGroups: List<String> = emptyList(),
    val messageGroups: Map<Int, String> = emptyMap(),
    val uiPreferences: UiPreferencesBackupDto? = null
)

@Serializable
data class DatabaseBackupPayload(
    val version: Int = 2,
    val exportedAt: Long = System.currentTimeMillis(),
    val chatRooms: List<ChatRoomV2> = emptyList(),
    val messages: List<MessageV2> = emptyList(),
    val chatPlatformModels: List<ChatPlatformModelV2> = emptyList(),
    val favoriteGroups: List<String> = emptyList(),
    val messageGroups: Map<Int, String> = emptyMap(),
    val marketplaceSearches: List<dev.chungjungsoo.gptmobile.data.universalmarketplace.MarketplaceSavedSearch> = emptyList(),
    val marketplaceBookmarks: List<dev.chungjungsoo.gptmobile.data.universalmarketplace.MarketplaceBookmark> = emptyList(),
    val conversationFolders: List<dev.chungjungsoo.gptmobile.data.chat.ConversationFolder> = emptyList(),
    val conversationFolderMembers: List<dev.chungjungsoo.gptmobile.data.chat.ConversationFolderMember> = emptyList(),
    val replyPublications: List<dev.chungjungsoo.gptmobile.data.chat.ReplyPublication> = emptyList()
)

@Serializable
data class GranularBackupOptions(
    val includeFavorites: Boolean = true,
    val includePlatforms: Boolean = true,
    val includeTools: Boolean = true,
    val includeUiPreferences: Boolean = true,
    val includeConversations: Boolean = false,
    val passphrase: String? = null
)
