package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
import dev.chungjungsoo.gptmobile.data.dto.Platform
import dev.chungjungsoo.gptmobile.data.dto.ThemeSetting
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycle
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import dev.chungjungsoo.gptmobile.data.model.FavoriteFolders
import dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface SettingRepository {
    fun invalidatePlatformCache() {}
    suspend fun providerActivationRequired(profile: PlatformV2): Boolean = false
    suspend fun acceptProviderActivation(profile: PlatformV2) = Unit
    suspend fun providerPermissionRevision(profile: PlatformV2): String = "legacy"

    suspend fun fetchPlatforms(): List<Platform>
    suspend fun fetchPlatformV2s(): List<PlatformV2>
    suspend fun hasSavedPlatformV2(): Boolean = fetchPlatformV2s().isNotEmpty()

    /** Initial navigation only. Dispatch still resolves credentials and verifies provider permissions. */
    suspend fun hasEnabledPlatformV2(): Boolean = fetchPlatformV2s().any { it.enabled }

    fun observePlatformV2s(): Flow<List<PlatformV2>>
    fun observePlatformV2ByUid(uid: String): Flow<PlatformV2?>
    fun observeThemes(): Flow<ThemeSetting> = kotlinx.coroutines.flow.flow { emit(fetchThemes()) }
    suspend fun fetchThemes(): ThemeSetting
    suspend fun getLocalRuntimeBackend(): LocalRuntimeBackend
    suspend fun updateLocalRuntimeBackend(backend: LocalRuntimeBackend)
    fun observeLocalRuntimeBackend(): Flow<LocalRuntimeBackend> = flowOf(LocalRuntimeBackend.DEFAULT)
    suspend fun getDebugMode(): Boolean
    suspend fun updateDebugMode(enabled: Boolean)
    fun observeDebugMode(): Flow<Boolean>
    suspend fun getFeatureSettings(): AppFeatureSettings = AppFeatureSettings()
    suspend fun updateFeatureSettings(settings: AppFeatureSettings) = Unit
    suspend fun mutateFeatureSettings(transform: (AppFeatureSettings) -> AppFeatureSettings): AppFeatureSettings {
        val updated = transform(getFeatureSettings())
        updateFeatureSettings(updated)
        return updated
    }
    suspend fun updateResearchSettings(settings: dev.chungjungsoo.gptmobile.data.model.DeepResearchSettings) {
        mutateFeatureSettings { current ->
            current.copy(delegation = current.delegation.copy(deepResearch = settings.migrated()))
        }
    }
    fun observeFeatureSettings(): Flow<AppFeatureSettings> = flowOf(AppFeatureSettings())
    suspend fun ensureConversationIdentity(chatId: Int, preferredIdentity: String? = null): String =
        mutateFeatureSettings { ConversationCombinedLifecycle.ensureIdentity(it, chatId, preferredIdentity) }.conversationIdentities.getValue(chatId)
    suspend fun saveCombinedSettings(chatId: Int, settings: ConversationCombinedSettings, expectedRevision: Long): ConversationCombinedSettings =
        mutateFeatureSettings { ConversationCombinedLifecycle.save(it, chatId, settings, expectedRevision) }.conversationCombined.getValue(chatId)
    suspend fun copyConversationCombinedSettings(sourceId: Int, targetId: Int) {
        mutateFeatureSettings { current ->
            val copied = ConversationCombinedLifecycle.copy(current, sourceId, targetId)
            copied.copy(
                conversationGitHub = copied.conversationGitHub + listOfNotNull(current.conversationGitHub[sourceId]?.let { targetId to it }).toMap(),
                conversationGateway = copied.conversationGateway + listOfNotNull(current.conversationGateway[sourceId]?.let { targetId to it }).toMap()
            )
        }
    }
    suspend fun adoptConversationCombinedSettings(sourceId: Int, targetId: Int, expectedIdentity: String) {
        mutateFeatureSettings { ConversationCombinedLifecycle.adopt(it, sourceId, targetId, expectedIdentity) }
    }
    suspend fun prepareConversationCombinedDeletion(chatId: Int) {
        mutateFeatureSettings { ConversationCombinedLifecycle.prepareDeletion(it, chatId) }
    }
    suspend fun deleteConversationCombinedSettings(chatId: Int) {
        mutateFeatureSettings { current ->
            val deleted = ConversationCombinedLifecycle.delete(current, chatId)
            if (chatId in deleted.conversationIdentities) deleted else deleted.retainChatPreferences { it != chatId }
        }
    }
    suspend fun recoverConversationCombinedDeletions(existingChatIds: Set<Int>) {
        mutateFeatureSettings {
            ConversationCombinedLifecycle.recoverDeletions(it, existingChatIds).retainChatPreferences(existingChatIds::contains)
        }
    }
    suspend fun ensureFreeModels() {}
    suspend fun migrateToPlatformV2()
    suspend fun migrateSecrets(): List<SecretMigrationError>
    suspend fun updatePlatforms(platforms: List<Platform>)
    suspend fun updateThemes(themeSetting: ThemeSetting)
    suspend fun mutateThemes(transform: (ThemeSetting) -> ThemeSetting): ThemeSetting {
        val updated = transform(fetchThemes())
        updateThemes(updated)
        return updated
    }

    // Favorite Groups & Message Groups persistence
    suspend fun mutateFavoriteFolders(transform: (FavoriteFolders) -> FavoriteFolders) {
        val next = transform(FavoriteFolders.fromStored(getFavoriteGroups(), getFavoriteMessageGroups()))
        saveFavoriteGroups(next.storedGroups())
        saveFavoriteMessageGroups(next.assignments)
    }
    suspend fun getFavoriteGroups(): List<String>
    suspend fun saveFavoriteGroups(groups: List<String>)
    fun observeFavoriteGroups(): Flow<List<String>>
    suspend fun getFavoriteMessageGroups(): Map<Int, String>
    suspend fun saveFavoriteMessageGroups(messageGroups: Map<Int, String>)
    fun observeFavoriteMessageGroups(): Flow<Map<Int, String>>

    // PlatformV2 CRUD operations
    suspend fun addPlatformV2(platform: PlatformV2)
    suspend fun updatePlatformV2(platform: PlatformV2)
    suspend fun deletePlatformV2(platform: PlatformV2)
    suspend fun getPlatformV2ById(id: Int): PlatformV2?

    // Reusable provider connections. Credentials remain in SecretVault.
    suspend fun fetchProviderConnections(): List<ProviderConnection>
    fun observeProviderConnections(): Flow<List<ProviderConnection>>
    suspend fun getProviderConnection(uid: String): ProviderConnection?
    suspend fun getProviderCredentials(uid: String): String? = null
    suspend fun addProviderConnection(connection: ProviderConnection, credential: String? = null): ProviderConnection
    suspend fun updateProviderConnection(connection: ProviderConnection, credential: String? = null): ProviderConnection
    suspend fun replaceProviderCredential(uid: String, expectedEndpoint: String, expectedCredentials: String, endpoint: String, credential: String?): ProviderConnection = error("Atomic credential replacement unavailable")
    suspend fun deleteProviderConnection(connection: ProviderConnection): Boolean

    // Backup & Restore
    suspend fun exportConfigurationJson(): String
    suspend fun importConfigurationJson(json: String): Result<Int>
}

data class SecretMigrationError(val source: String, val message: String)

/** Remove only preferences with a deleted local owner. Unbound remote work remains independently owned. */
internal fun AppFeatureSettings.retainChatPreferences(keep: (Int) -> Boolean): AppFeatureSettings = copy(
    conversationGitHub = conversationGitHub.filterKeys(keep),
    githubDecisionPreferences = githubDecisionPreferences.filterKeys(keep),
    githubCopilotConversations = githubCopilotConversations.filterKeys(keep),
    conversationGateway = conversationGateway.filterKeys(keep),
    gatewayExclusiveChats = gatewayExclusiveChats.filterKeys(keep),
    gatewayEngineeringJobs = gatewayEngineeringJobs.filter { it.localChatId?.let(keep) != false },
    conversationResearch = conversationResearch.filterKeys(keep),
    researchChatIds = researchChatIds.filterTo(mutableSetOf(), keep),
    conversationReasoning = conversationReasoning.filterKeys(keep),
    conversationDelegation = conversationDelegation.filterKeys(keep),
    multiChatWorkspaces = multiChatWorkspaces.filterKeys(keep).mapValues { (_, children) -> children.filter(keep) }
)
