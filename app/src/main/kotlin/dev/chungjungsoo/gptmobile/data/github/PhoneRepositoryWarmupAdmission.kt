package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository

internal object PhoneRepositoryWarmupAdmission {
    fun configured(context: GitHubConversationContext, profile: PlatformV2?, features: AppFeatureSettings): Boolean {
        if (!features.githubBlobCache || !context.prepareIndex || context.connectionUid !in features.githubPrepareIndex || profile?.uid != context.mainProfileUid || !profile.enabled) return false
        val preferences = features.githubProfileOverrides[profile.uid] ?: GitHubChatProfileOverride.newProfile
        return !profile.disableAllTools &&
            !profile.disableRemoteTools &&
            preferences.githubTools &&
            preferences.engineeringMemory != GitHubEngineeringMemoryMode.SESSION_ONLY &&
            features.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.GITHUB) &&
            features.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.connection(context.connectionUid))
    }

    suspend fun authority(
        context: GitHubConversationContext,
        chatId: Int,
        settings: SettingRepository,
        rooms: ChatRoomV2Dao,
        connections: ToolConnectionRepository,
        authentication: GitHubPublicAuthCoordinator
    ): String? {
        val features = settings.getFeatureSettings()
        if (!features.githubBlobCache || !context.prepareIndex || context.connectionUid !in features.githubPrepareIndex || chatId < 0) return null
        if (chatId > 0) {
            val room = rooms.getChatRoom(chatId) ?: return null
            if (room.isTemporary || room.isArchived || room.privacyModeEnabled || room.privacyModeLocked || context.mainProfileUid !in room.activePlatform) return null
            val bound = features.conversationGitHub[chatId] ?: return null
            if (!bound.prepareIndex || !bound.sameWorkspace(context) || bound.commitSha != context.commitSha) return null
        }
        val profile = settings.fetchPlatformV2s().singleOrNull { it.uid == context.mainProfileUid && it.enabled } ?: return null
        if (!configured(context, profile, features)) return null
        val connection = connections.getConnection(context.connectionUid)?.takeIf { it.type == "GITHUB" } ?: return null
        val host = GitHubApiOrigins.fromEndpoint(connection.endpointUrl).hostIdentity
        return if (connection.secretRef == null) {
            "anonymous:${context.connectionUid}:$host"
        } else {
            authentication.durableIdentity(context.connectionUid)
        }
    }
}
