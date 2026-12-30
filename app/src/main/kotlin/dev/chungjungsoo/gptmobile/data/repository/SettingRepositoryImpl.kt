package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.ModelConstants
import dev.chungjungsoo.gptmobile.data.assist.migrateProcessingPermissions
import dev.chungjungsoo.gptmobile.data.assist.reconcileSelectedProfile
import dev.chungjungsoo.gptmobile.data.database.dao.ChatPlatformModelV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.PlatformV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.ProviderConnectionDao
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
import dev.chungjungsoo.gptmobile.data.datastore.SettingDataSource
import dev.chungjungsoo.gptmobile.data.datastore.SettingDataSourceImpl
import dev.chungjungsoo.gptmobile.data.dto.ConfigBackupDto
import dev.chungjungsoo.gptmobile.data.dto.Platform
import dev.chungjungsoo.gptmobile.data.dto.PlatformBackupDto
import dev.chungjungsoo.gptmobile.data.dto.ThemeBackupDto
import dev.chungjungsoo.gptmobile.data.dto.ThemeSetting
import dev.chungjungsoo.gptmobile.data.model.ApiType
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.FavoriteFolders
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
import dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.ollama.OllamaOptions
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.util.runSuspendCatching
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SettingRepositoryImpl @Inject constructor(
    private val settingDataSource: SettingDataSource,
    private val platformV2Dao: PlatformV2Dao,
    private val providerConnectionDao: ProviderConnectionDao,
    private val chatPlatformModelV2Dao: ChatPlatformModelV2Dao,
    private val secretVault: SecretVault,
    private val walletLocal: dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterWalletLocalStore? = null,
    private val providerActivation: dev.chungjungsoo.gptmobile.data.permissions.ProviderActivationStore? = null,
    private val personalToolConsent: dev.chungjungsoo.gptmobile.data.permissions.FreeModelToolConsentStore? = null,
    private val profileToolRegistry: dev.chungjungsoo.gptmobile.data.agent.tool.ProfileToolRegistry? = null
) : SettingRepository {

    private val jsonSerializer = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val walletFeatureMutation = kotlinx.coroutines.sync.Mutex()
    private val connectionMutation = kotlinx.coroutines.sync.Mutex()

    // High-performance thread-safe in-memory cache for resolved PlatformV2 list
    private val platformV2Cache = AtomicReference<List<PlatformV2>?>(null)

    override suspend fun providerActivationRequired(profile: PlatformV2): Boolean = providerActivation?.required(profile) ?: false

    override suspend fun acceptProviderActivation(profile: PlatformV2) {
        requireNotNull(providerActivation).accept(profile)
    }

    override suspend fun providerPermissionRevision(profile: PlatformV2): String =
        "${providerActivationRequired(profile)}:${personalToolConsent?.revision() ?: 0}"

    override fun invalidatePlatformCache() {
        platformV2Cache.set(null)
    }

    override suspend fun fetchPlatforms(): List<Platform> {
        val pref = settingDataSource.getPreferencesSnapshot()
        val dsImpl = settingDataSource as? SettingDataSourceImpl

        return ApiType.entries.map { apiType ->
            val status = if (dsImpl != null) {
                pref[dsImpl.apiStatusMap[apiType]!!]
            } else {
                settingDataSource.getStatus(apiType)
            }

            val rawUrl = if (dsImpl != null) {
                pref[dsImpl.apiUrlMap[apiType]!!]
            } else {
                settingDataSource.getAPIUrl(apiType)
            }

            val apiUrl = when (apiType) {
                ApiType.OPENAI -> rawUrl ?: ModelConstants.OPENAI_API_URL
                ApiType.ANTHROPIC -> rawUrl ?: ModelConstants.ANTHROPIC_API_URL
                ApiType.GOOGLE -> rawUrl ?: ModelConstants.GOOGLE_API_URL
                ApiType.GROQ -> rawUrl ?: ModelConstants.GROQ_API_URL
                ApiType.OLLAMA -> rawUrl ?: ""
            }

            val token = resolveLegacyToken(apiType)

            val model = if (dsImpl != null) {
                pref[dsImpl.apiModelMap[apiType]!!]
            } else {
                settingDataSource.getModel(apiType)
            }

            val temperature = if (dsImpl != null) {
                pref[dsImpl.apiTemperatureMap[apiType]!!]
            } else {
                settingDataSource.getTemperature(apiType)
            }

            val topP = if (dsImpl != null) {
                pref[dsImpl.apiTopPMap[apiType]!!]
            } else {
                settingDataSource.getTopP(apiType)
            }

            val rawPrompt = if (dsImpl != null) {
                pref[dsImpl.apiSystemPromptMap[apiType]!!]
            } else {
                settingDataSource.getSystemPrompt(apiType)
            }

            val systemPrompt = when (apiType) {
                ApiType.OPENAI -> rawPrompt ?: ModelConstants.OPENAI_PROMPT
                else -> rawPrompt ?: ModelConstants.DEFAULT_PROMPT
            }

            Platform(
                name = apiType,
                enabled = status == true,
                apiUrl = apiUrl,
                token = token,
                model = model,
                temperature = temperature,
                topP = topP,
                systemPrompt = systemPrompt
            )
        }
    }

    override suspend fun hasSavedPlatformV2(): Boolean = platformV2Dao.hasPlatforms()

    override suspend fun hasEnabledPlatformV2(): Boolean =
        platformV2Dao.enabledPlatformRoutes(dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog.CONNECTION_UID).any { route ->
            // A newly restored profile may not have passed the next startup's retirement sweep yet.
            val provider = FreeAiProvider.fromApiUrl(route.apiUrl)
            provider?.isRetired != true && (route.compatibleType != ClientType.FREE || provider != null)
        }

    override suspend fun fetchPlatformV2s(): List<PlatformV2> {
        val cached = platformV2Cache.get()
        if (cached != null) return cached

        val connections = providerConnectionDao.getConnections().associateBy { it.uid }
        val resolved = resolvePlatformBatch(platformV2Dao.getPlatforms(), connections)
        platformV2Cache.set(resolved)
        return resolved
    }

    override fun observePlatformV2s(): Flow<List<PlatformV2>> = combine(
        platformV2Dao.observePlatforms(),
        providerConnectionDao.observeConnections(),
        observeFeatureSettings().map { it.localModelsEnabled }.distinctUntilChanged()
    ) { platforms, connections, localEnabled ->
        // Filter only the live picker feed. Keep saved profiles intact for backup and re-enabling.
        val visible = if (localEnabled) platforms else platforms.filterNot { it.compatibleType == ClientType.LITERT_LM }
        resolvePlatformBatch(visible, connections.associateBy { it.uid })
    }

    override fun observePlatformV2ByUid(uid: String): Flow<PlatformV2?> = combine(
        platformV2Dao.observePlatformByUid(uid),
        providerConnectionDao.observeConnections()
    ) { platform, connections ->
        platform?.let { resolvePlatformToken(it, connections.associateBy(ProviderConnection::uid)) }
    }

    override fun observeThemes(): Flow<ThemeSetting> = settingDataSource.observeThemes()

    override suspend fun fetchThemes(): ThemeSetting = settingDataSource.getThemes()

    override suspend fun mutateThemes(transform: (ThemeSetting) -> ThemeSetting): ThemeSetting = settingDataSource.mutateThemes(transform)

    override suspend fun mutateFeatureSettings(transform: (AppFeatureSettings) -> AppFeatureSettings): AppFeatureSettings = walletFeatureMutation.withLock {
        // Reference repair needs the current saved inventory, not decrypted credentials or a stale UI cache.
        val profiles = platformV2Dao.getPlatforms()
        settingDataSource.mutateFeatureSettings { current ->
            val next = normalizeFeatureReferences(transform(normalizeFeatureReferences(current, profiles)), profiles)
            dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance(
                invalidateCatalogues = dev.chungjungsoo.gptmobile.data.readiness.CatalogueInvalidationPolicy.featuresChanged(current, next),
                reason = "FEATURE_AUTHORITY_CHANGED"
            )
            next
        }.also {
            walletLocal?.setEnabled(dev.chungjungsoo.gptmobile.data.model.SettingsHomeConfiguration.WALLET in it.settingsHome.selectedItems)
            dev.chungjungsoo.gptmobile.data.network.NetworkClient.configureDiagnostics(it.diagnosticsCollection, it.diagnosticNetworkHeaders)
        }
    }

    private suspend fun migrateAssistPermissions(settings: AppFeatureSettings): AppFeatureSettings {
        val selected = settings.localAssistPolicy.profileUid
        if (!settings.legacyLocalPickerPending &&
            settings.localAssistPolicy.permissionVersion >= 1 &&
            settings.settingsHome.schemaVersion >= 2 &&
            settings.llamaReasoningMigrationVersion >= 1 &&
            settings.githubCopilotDefaultsVersion >= dev.chungjungsoo.gptmobile.data.github.GitHubCopilotDefaults.VERSION &&
            (selected == null || platformV2Dao.getPlatformByUid(selected) != null)
        ) {
            return settings
        }
        val profiles = platformV2Dao.getPlatforms()
        return settingDataSource.mutateFeatureSettings { current ->
            normalizeFeatureReferences(current, profiles)
        }
    }

    private fun normalizeFeatureReferences(settings: AppFeatureSettings, profiles: List<PlatformV2>): AppFeatureSettings {
        val policy = settings.localAssistPolicy.reconcileSelectedProfile(profiles.mapTo(mutableSetOf()) { it.uid })
        val removed = settings.localAssistPolicy.profileUid != null && policy.profileUid == null
        return dev.chungjungsoo.gptmobile.data.github.GitHubCopilotDefaults.migrate(
            settings.copy(
                localModelsEnabled = settings.localModelsEnabled ||
                    (
                        settings.legacyLocalPickerPending &&
                            profiles.any { it.enabled && it.compatibleType == ClientType.LITERT_LM }
                        ),
                legacyLocalPickerPending = false,
                localAssist = settings.localAssist && !removed,
                localAssistPolicy = policy.migrateProcessingPermissions(profiles),
                settingsHome = settings.settingsHome.migrate(profiles.filter { it.enabled }.map { it.uid }),
                llamaReasoningModes = migratedLlamaReasoning(settings, profiles),
                llamaReasoningMigrationVersion = 1
            )
        )
    }

    private fun migratedLlamaReasoning(settings: AppFeatureSettings, profiles: List<PlatformV2>): Map<String, dev.chungjungsoo.gptmobile.data.context.ReasoningMode> =
        if (settings.llamaReasoningMigrationVersion >= 1) {
            settings.llamaReasoningModes
        } else {
            settings.llamaReasoningModes + profiles.filter { it.compatibleType == ClientType.LLAMA && it.uid !in settings.llamaReasoningModes }
                .associate { it.uid to dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy.preference(it.reasoning, null) }
        }

    override suspend fun getLocalRuntimeBackend(): LocalRuntimeBackend =
        settingDataSource.getLocalRuntimeBackend()

    override suspend fun updateLocalRuntimeBackend(backend: LocalRuntimeBackend) =
        settingDataSource.updateLocalRuntimeBackend(backend)

    override fun observeLocalRuntimeBackend(): Flow<LocalRuntimeBackend> =
        settingDataSource.observeLocalRuntimeBackend()

    override suspend fun getDebugMode(): Boolean = settingDataSource.getDebugMode()

    override suspend fun updateDebugMode(enabled: Boolean) {
        dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.update(enabled) {
            settingDataSource.updateDebugMode(enabled)
        }
    }

    override fun observeDebugMode(): Flow<Boolean> = settingDataSource.observeDebugMode()

    override suspend fun getFeatureSettings(): AppFeatureSettings = migrateAssistPermissions(settingDataSource.getFeatureSettings()).also { dev.chungjungsoo.gptmobile.data.network.NetworkClient.configureDiagnostics(it.diagnosticsCollection, it.diagnosticNetworkHeaders) }

    override suspend fun updateFeatureSettings(settings: AppFeatureSettings) = walletFeatureMutation.withLock {
        val previous = settingDataSource.getFeatureSettings()
        val normalized = normalizeFeatureReferences(settings, platformV2Dao.getPlatforms())
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance(
            invalidateCatalogues = dev.chungjungsoo.gptmobile.data.readiness.CatalogueInvalidationPolicy.featuresChanged(previous, normalized),
            reason = "FEATURE_AUTHORITY_CHANGED"
        )
        settingDataSource.updateFeatureSettings(normalized)
        walletLocal?.setEnabled(dev.chungjungsoo.gptmobile.data.model.SettingsHomeConfiguration.WALLET in normalized.settingsHome.selectedItems)
        dev.chungjungsoo.gptmobile.data.network.NetworkClient.configureDiagnostics(normalized.diagnosticsCollection, normalized.diagnosticNetworkHeaders)
    }

    override suspend fun updateResearchSettings(settings: dev.chungjungsoo.gptmobile.data.model.DeepResearchSettings) = settingDataSource.updateResearchSettings(settings)

    override fun observeFeatureSettings(): Flow<AppFeatureSettings> =
        settingDataSource.observeFeatureSettings().map { migrateAssistPermissions(it) }

    override suspend fun mutateFavoriteFolders(transform: (FavoriteFolders) -> FavoriteFolders) =
        settingDataSource.mutateFavoriteFolders(transform)

    override suspend fun getFavoriteGroups(): List<String> = settingDataSource.getFavoriteGroups()

    override suspend fun saveFavoriteGroups(groups: List<String>) = settingDataSource.saveFavoriteGroups(groups)

    override fun observeFavoriteGroups(): Flow<List<String>> = settingDataSource.observeFavoriteGroups()

    override suspend fun getFavoriteMessageGroups(): Map<Int, String> = settingDataSource.getFavoriteMessageGroups()

    override suspend fun saveFavoriteMessageGroups(messageGroups: Map<Int, String>) =
        settingDataSource.saveFavoriteMessageGroups(messageGroups)

    override fun observeFavoriteMessageGroups(): Flow<Map<Int, String>> =
        settingDataSource.observeFavoriteMessageGroups()

    /** Restart-safe migration: reparent profiles before removing old connections, then mark seeded. */
    override suspend fun ensureFreeModels() = connectionMutation.withLock {
        val catalog = dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog
        val settings = settingDataSource.getFeatureSettings()
        val enabled = platformV2Dao.enabledPlatforms()
        val byUid = if (settings.freeCatalogVersion < catalog.VERSION || enabled.any { it.providerConnectionUid != null }) {
            providerConnectionDao.getConnections().associateBy { it.uid }
        } else {
            emptyMap()
        }
        // Run independently of the version marker: restores must not revive retired routes.
        val connectionTokens = mutableMapOf<ProviderConnection, String>()
        enabled.forEach { stored ->
            val resolved = try {
                resolvePlatformToken(stored, byUid, connectionTokens)
            } catch (_: IllegalArgumentException) {
                platformV2Dao.editPlatform(stored.copy(enabled = false))
                return@forEach
            }
            if (FreeAiProvider.fromApiUrl(resolved.apiUrl)?.isRetired == true || providerActivation?.required(resolved) == true) {
                platformV2Dao.editPlatform(stored.copy(enabled = false))
            }
        }
        invalidatePlatformCache()
        if (settings.freeCatalogVersion >= catalog.VERSION) return@withLock
        val connections = byUid.values.filter { it.compatibleType == ClientType.FREE }
        val unified = ProviderConnection(uid = catalog.CONNECTION_UID, name = catalog.NAME, compatibleType = ClientType.FREE, apiUrl = FreeAiProvider.default.apiUrl)
        providerConnectionDao.upsert(unified)
        val profiles = platformV2Dao.getPlatforms()
        profiles.filter { it.compatibleType == ClientType.FREE }.forEach { profile ->
            val legacy = connections.firstOrNull { it.uid == profile.providerConnectionUid }
            val endpoint = if (legacy != null && legacy.uid != catalog.CONNECTION_UID) legacy.apiUrl else profile.apiUrl
            val provider = FreeAiProvider.fromApiUrl(endpoint) ?: return@forEach
            platformV2Dao.editPlatform(securePlatform(provider.applyTo(profile.copy(apiUrl = endpoint)).copy(providerConnectionUid = unified.uid, enabled = profile.enabled && !(settings.freeCatalogVersion < 2 && provider.isDemo && profile.uid == "builtin-free-porchlm"))))
        }
        // Re-read once after reparenting. Each seed has its own UID and provider.
        val current = if (settings.freeCatalogVersion < 2) platformV2Dao.getPlatforms() else emptyList()
        FreeAiProvider.active.filter { settings.freeCatalogVersion < 2 }.forEach { provider ->
            val uid = "builtin-free-${provider.name.lowercase()}"
            if (current.none { it.uid == uid || it.compatibleType == ClientType.FREE && FreeAiProvider.fromApiUrl(it.apiUrl) == provider }) {
                platformV2Dao.addPlatform(provider.applyTo(PlatformV2(uid = uid, name = provider.displayName, enabled = dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.forProvider(provider).enabledByDefault && provider.isAvailable, providerConnectionUid = unified.uid, timeout = 300)))
            }
        }
        connections.filter { it.uid != unified.uid }.forEach { connection ->
            // Unknown imported endpoints remain intact and reviewable rather than losing their children.
            if (providerConnectionDao.profileCount(connection.uid) == 0) providerConnectionDao.delete(connection)
        }
        settingDataSource.mutateFeatureSettings { it.copy(freeCatalogVersion = catalog.VERSION) }
        invalidatePlatformCache()
    }

    override suspend fun migrateToPlatformV2() {
        // Migration is one-way. Once V2 profiles exist, never replace them with
        // legacy DataStore state: doing so can destroy user-edited profiles,
        // credentials, tool bindings, and per-profile settings on a later startup.
        if (hasSavedPlatformV2()) {
            return
        }

        // A synthetic legacy endpoint is not a configured profile.
        val legacy = settingDataSource as? SettingDataSourceImpl
        val prefs = settingDataSource.getPreferencesSnapshot()
        val platforms = fetchPlatforms().filter { item ->
            val key = item.name
            legacy == null ||
                item.enabled ||
                !item.token.isNullOrBlank() ||
                prefs[legacy.apiStatusMap.getValue(key)] != null ||
                prefs[legacy.apiUrlMap.getValue(key)] != null ||
                prefs[legacy.apiModelMap.getValue(key)] != null ||
                prefs[legacy.apiTemperatureMap.getValue(key)] != null ||
                prefs[legacy.apiTopPMap.getValue(key)] != null ||
                prefs[legacy.apiSystemPromptMap.getValue(key)] != null
        }

        platforms.forEach { platform ->
            val isOllama = platform.name == ApiType.OLLAMA
            val defaultOllamaOptionsJson = if (isOllama) {
                jsonSerializer.encodeToString(OllamaOptions.createDefault())
            } else {
                null
            }
            val profileName = when (platform.name) {
                ApiType.OPENAI -> "OpenAI"
                ApiType.ANTHROPIC -> "Anthropic"
                ApiType.GOOGLE -> "Google"
                ApiType.GROQ -> "Groq"
                ApiType.OLLAMA -> "Ollama"
            }
            val clientType = when (platform.name) {
                ApiType.OPENAI -> ClientType.OPENAI
                ApiType.ANTHROPIC -> ClientType.ANTHROPIC
                ApiType.GOOGLE -> ClientType.GOOGLE
                ApiType.GROQ -> ClientType.GROQ
                ApiType.OLLAMA -> ClientType.OLLAMA
            }
            val connection = addProviderConnection(
                ProviderConnection(
                    name = "$profileName connection",
                    compatibleType = clientType,
                    apiUrl = ModelConstants.normalizeLegacyAPIUrl(platform.apiUrl)
                ),
                platform.token
            )

            addPlatformV2(
                PlatformV2(
                    name = profileName,
                    compatibleType = clientType,
                    enabled = platform.enabled,
                    model = platform.model ?: "",
                    temperature = if (isOllama) OllamaOptions.DEFAULT_TEMPERATURE else platform.temperature,
                    topP = if (isOllama) OllamaOptions.DEFAULT_TOP_P else platform.topP,
                    systemPrompt = platform.systemPrompt,
                    stream = true,
                    reasoning = false,
                    disableAllTools = false,
                    ollamaOptions = defaultOllamaOptionsJson,
                    providerConnectionUid = connection.uid
                )
            )
        }
        invalidatePlatformCache()
    }

    override suspend fun migrateSecrets(): List<SecretMigrationError> = buildList {
        platformV2Dao.platformsWithLegacyTokens().forEach { platform ->
            val plaintext = platform.token ?: return@forEach
            val source = "profile:${platform.uid}"
            try {
                val connectionUid = platform.providerConnectionUid
                if (platform.compatibleType == ClientType.FREE) {
                    platformV2Dao.editPlatform(securePlatform(platform))
                } else if (connectionUid != null) {
                    val connection = providerConnectionDao.getConnection(connectionUid)
                    if (connection != null) {
                        updateProviderConnection(connection, plaintext)
                        platformV2Dao.editPlatform(platform.copy(token = null, secretRef = null))
                    }
                } else {
                    val secretRef = platform.secretRef ?: migratedProfileSecretRef(platform)
                    storeVerified(secretRef, plaintext)
                    platformV2Dao.editPlatform(platform.copy(token = null, secretRef = secretRef))
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                add(SecretMigrationError(source, error.message ?: "Credential migration failed."))
            }
        }

        ApiType.entries.forEach { apiType ->
            val plaintext = settingDataSource.getToken(apiType) ?: return@forEach
            val source = "legacy:${apiType.name}"
            try {
                storeVerified(legacySecretRef(apiType), plaintext)
                settingDataSource.clearToken(apiType)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                add(SecretMigrationError(source, error.message ?: "Credential migration failed."))
            }
        }
        invalidatePlatformCache()
    }

    override suspend fun updatePlatforms(platforms: List<Platform>) {
        platforms.forEach { platform ->
            settingDataSource.updateStatus(platform.name, platform.enabled)
            settingDataSource.updateAPIUrl(platform.name, platform.apiUrl)

            platform.token?.let { token ->
                if (token.isBlank()) {
                    secretVault.delete(legacySecretRef(platform.name))
                    settingDataSource.clearToken(platform.name)
                } else {
                    storeVerified(legacySecretRef(platform.name), token)
                    settingDataSource.clearToken(platform.name)
                }
            }
            platform.model?.let { settingDataSource.updateModel(platform.name, it) }
            platform.temperature?.let { settingDataSource.updateTemperature(platform.name, it) }
            platform.topP?.let { settingDataSource.updateTopP(platform.name, it) }
            platform.systemPrompt?.let { settingDataSource.updateSystemPrompt(platform.name, it.trim()) }
        }
    }

    override suspend fun updateThemes(themeSetting: ThemeSetting) {
        settingDataSource.mutateThemes { themeSetting }
    }

    override suspend fun addPlatformV2(platform: PlatformV2) {
        platformV2Dao.addPlatform(securePlatform(platform.copy(enabled = platform.enabled && FreeAiProvider.fromApiUrl(platform.apiUrl)?.isRetired != true && !providerActivationRequired(platform))))
        settingDataSource.mutateFeatureSettings { current ->
            if (platform.uid in current.profileReasoningPreferences) {
                current
            } else {
                current.copy(
                    profileReasoningPreferences = current.profileReasoningPreferences + (
                        platform.uid to dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference(
                            if (platform.reasoning) dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO else dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF,
                            if (platform.reasoning) dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin.DEFAULT else dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin.USER
                        )
                        )
                )
            }
        }
        invalidatePlatformCache()
    }

    override suspend fun updatePlatformV2(platform: PlatformV2) {
        val previous = platform.id.takeIf { it > 0 }?.let { platformV2Dao.getPlatform(it) }
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance(
            invalidateCatalogues = dev.chungjungsoo.gptmobile.data.readiness.CatalogueInvalidationPolicy.profileChanged(previous, platform),
            reason = "PROFILE_AUTHORITY_CHANGED"
        )
        val previousSecretRef = previous?.secretRef ?: platform.secretRef
        if (!platform.enabled) providerActivation?.revoke(platform.uid)
        val securedPlatform = securePlatform(platform.copy(enabled = platform.enabled && FreeAiProvider.fromApiUrl(platform.apiUrl)?.isRetired != true && !providerActivationRequired(platform)))
        platformV2Dao.editPlatform(securedPlatform)
        if (platform.compatibleType == ClientType.LITERT_LM && (platform.enabled || previous?.enabled == true || previous?.model != platform.model)) {
            dev.chungjungsoo.gptmobile.data.localmodel.PendingLocalActivation.forget(platform.uid)
        }
        if (previous != null && previous.reasoning != platform.reasoning) {
            settingDataSource.mutateFeatureSettings { current ->
                val mode = dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy.preference(platform.reasoning, null)
                val preference = current.profileReasoningPreferences[platform.uid] ?: dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference()
                current.copy(
                    profileReasoningPreferences = current.profileReasoningPreferences + (platform.uid to preference.copy(mode = mode, origin = dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin.USER)),
                    llamaReasoningModes = if (platform.compatibleType == ClientType.LLAMA) current.llamaReasoningModes + (platform.uid to mode) else current.llamaReasoningModes
                )
            }
        }
        if ((securedPlatform.providerConnectionUid == null || securedPlatform.compatibleType == ClientType.FREE) &&
            previousSecretRef != securedPlatform.secretRef
        ) {
            previousSecretRef?.let { secretVault.delete(it) }
        }
        invalidatePlatformCache()
    }

    override suspend fun deletePlatformV2(platform: PlatformV2) {
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance()
        val persisted = platform.id.takeIf { it > 0 }?.let { platformV2Dao.getPlatform(it) }
        val secretRef = persisted?.secretRef ?: platform.secretRef
        val providerConnectionUid = persisted?.providerConnectionUid ?: platform.providerConnectionUid
        chatPlatformModelV2Dao.deleteByPlatformUid(platform.uid)
        if (platform.compatibleType == ClientType.LITERT_LM) dev.chungjungsoo.gptmobile.data.localmodel.PendingLocalActivation.forget(platform.uid)
        platformV2Dao.deletePlatform(platform)
        invalidatePlatformCache()
        mutateFeatureSettings { it.copy(profileReasoningPreferences = it.profileReasoningPreferences - platform.uid) }
        if (providerConnectionUid == null || platform.compatibleType == ClientType.FREE) {
            secretRef?.let { secretVault.delete(it) }
        }
        invalidatePlatformCache()
        profileToolRegistry?.forget(platform.uid)
    }

    override suspend fun getPlatformV2ById(id: Int): PlatformV2? {
        val cached = platformV2Cache.get()
        if (cached != null) {
            val hit = cached.firstOrNull { it.id == id }
            if (hit != null) return hit
        }
        return platformV2Dao.getPlatform(id)?.let { platform ->
            resolvePlatformToken(platform)
        }
    }

    override suspend fun fetchProviderConnections(): List<ProviderConnection> =
        providerConnectionDao.getConnections()

    override fun observeProviderConnections(): Flow<List<ProviderConnection>> =
        providerConnectionDao.observeConnections()

    override suspend fun getProviderConnection(uid: String): ProviderConnection? =
        providerConnectionDao.getConnection(uid)

    override suspend fun getProviderCredentials(uid: String): String? {
        val connection = providerConnectionDao.getConnection(uid)
            ?: throw ProviderReadinessException(ProviderReadinessFailure.PROVIDER_CONNECTION_MISSING)
        if (connection.compatibleType == ClientType.FREE) return null
        val reference = connection.secretRef?.takeIf { it.isNotBlank() } ?: return null
        return try {
            readSecret(reference) ?: throw ProviderReadinessException(ProviderReadinessFailure.CREDENTIAL_REFERENCE_MISSING)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: ProviderReadinessException) {
            throw failure
        } catch (failure: Exception) {
            throw ProviderReadinessException(ProviderReadinessFailure.CREDENTIAL_VAULT_UNAVAILABLE, failure)
        }
    }

    override suspend fun addProviderConnection(
        connection: ProviderConnection,
        credential: String?
    ): ProviderConnection {
        val canonical = if (connection.compatibleType == ClientType.FREE) connection.copy(uid = dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog.CONNECTION_UID, name = "Free Models", apiUrl = FreeAiProvider.default.apiUrl) else connection
        val secured = secureProviderConnection(canonical, credential)
        providerConnectionDao.upsert(secured)
        invalidatePlatformCache()
        return secured
    }

    override suspend fun updateProviderConnection(
        connection: ProviderConnection,
        credential: String?
    ): ProviderConnection = connectionMutation.withLock { updateConnection(connection, credential) }

    override suspend fun replaceProviderCredential(uid: String, expectedEndpoint: String, expectedCredentials: String, endpoint: String, credential: String?): ProviderConnection = connectionMutation.withLock {
        val current = checkNotNull(providerConnectionDao.getConnection(uid)) { "Connection unavailable" }
        check(current.apiUrl == expectedEndpoint && getProviderCredentials(uid).orEmpty() == expectedCredentials) { "Connection changed during validation" }
        updateConnection(current.copy(apiUrl = endpoint), credential)
    }

    private suspend fun updateConnection(connection: ProviderConnection, credential: String?): ProviderConnection {
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance()
        val existing = checkNotNull(providerConnectionDao.getConnection(connection.uid)) { "Connection unavailable" }
        val changedAccount = connection.apiUrl != existing.apiUrl || credential != null
        if (changedAccount) walletLocal?.invalidateConnection(connection.uid)
        // Write replacements under a fresh reference. A failed database commit must
        // leave the previous credential usable and must not delete its vault record.
        val replacementRef = credential?.takeIf { it.isNotBlank() }?.let { "connection_" + java.util.UUID.randomUUID().toString() }
        val base = connection.copy(
            secretRef = when {
                credential != null -> replacementRef
                else -> existing.secretRef
            },
            updatedAt = System.currentTimeMillis() / 1000
        )
        val secured = try {
            secureProviderConnection(base, credential).also { providerConnectionDao.upsert(it) }
        } catch (failure: Exception) {
            replacementRef?.takeIf { it != existing.secretRef }?.let { reference ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    // A cancelled database call can have committed before returning.
                    // Delete only when the persisted binding proves it was not adopted.
                    val current = runCatching { providerConnectionDao.getConnection(connection.uid) }
                    if (current.isSuccess && current.getOrNull()?.secretRef != reference) {
                        runCatching { secretVault.delete(reference) }
                    }
                }
            }
            throw failure
        }
        if (existing.secretRef != null && existing.secretRef != secured.secretRef) {
            // The new binding is already committed. Cleanup failure must not roll it back.
            runCatching { secretVault.delete(existing.secretRef) }
        }
        if (changedAccount) walletLocal?.invalidateConnection(connection.uid)
        invalidatePlatformCache()
        return secured
    }

    override suspend fun deleteProviderConnection(connection: ProviderConnection): Boolean = connectionMutation.withLock {
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance()
        val persisted = providerConnectionDao.getConnection(connection.uid) ?: return@withLock true
        walletLocal?.detach(connection.uid)?.let { secretVault.delete(it) }
        providerConnectionDao.deleteWithProfiles(persisted)
        try {
            invalidatePlatformCache()
            mutateFeatureSettings { it }
            persisted.secretRef?.let { secretVault.delete(it) }
        } finally {
            invalidatePlatformCache()
        }
        true
    }

    override suspend fun exportConfigurationJson(): String {
        val currentPlatforms = fetchPlatformV2s()
        val currentThemes = fetchThemes()
        val currentFavoriteGroups = getFavoriteGroups()
        val currentMessageGroups = getFavoriteMessageGroups()

        val backup = ConfigBackupDto(
            version = 1,
            exportedAt = System.currentTimeMillis(),
            theme = ThemeBackupDto(
                dynamicTheme = currentThemes.dynamicTheme == DynamicTheme.ON,
                themeMode = currentThemes.themeMode.ordinal,
                customPrimaryArgb = currentThemes.customPrimaryArgb,
                customPalette = currentThemes.customPalette,
                savedProfiles = currentThemes.savedProfiles,
                activeProfileId = currentThemes.activeProfileId,
                overlayMaterial = currentThemes.overlayMaterial,
                overlayBlur = currentThemes.overlayBlur, textScale = currentThemes.textScale, adaptiveAnswerText = currentThemes.adaptiveAnswerText, hapticsEnabled = currentThemes.hapticsEnabled, hapticStrength = currentThemes.hapticStrength, themeHistory = currentThemes.themeHistory
            ),
            platforms = currentPlatforms.map { p ->
                PlatformBackupDto(
                    name = p.name,
                    compatibleType = p.compatibleType.ordinal,
                    enabled = p.enabled,
                    apiUrl = p.apiUrl,
                    token = p.token ?: "",
                    model = p.model,
                    temperature = p.temperature,
                    topP = p.topP,
                    topK = p.topK,
                    maxTokens = p.maxTokens,
                    accelerator = p.accelerator,
                    systemPrompt = p.systemPrompt,
                    stream = p.stream,
                    reasoning = p.reasoning,
                    timeout = p.timeout,
                    harassmentSafetyThreshold = p.harassmentSafetyThreshold,
                    hateSpeechSafetyThreshold = p.hateSpeechSafetyThreshold,
                    sexuallyExplicitSafetyThreshold = p.sexuallyExplicitSafetyThreshold,
                    dangerousContentSafetyThreshold = p.dangerousContentSafetyThreshold,
                    openRouterRouting = p.openRouterRouting,
                    ollamaOptions = p.ollamaOptions
                )
            },
            favoriteGroups = currentFavoriteGroups,
            favoriteMessageGroups = currentMessageGroups
        )

        return jsonSerializer.encodeToString(backup)
    }

    override suspend fun importConfigurationJson(json: String): Result<Int> = runSuspendCatching {
        dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.advance()
        val backup = jsonSerializer.decodeFromString<ConfigBackupDto>(json)

        backup.theme?.let { themeDto ->
            val dynamicTheme = if (themeDto.dynamicTheme) DynamicTheme.ON else DynamicTheme.OFF
            val themeMode = ThemeMode.getByValue(themeDto.themeMode) ?: ThemeMode.SYSTEM
            updateThemes(ThemeSetting(dynamicTheme = dynamicTheme, themeMode = themeMode, customPrimaryArgb = themeDto.customPrimaryArgb, customPalette = themeDto.customPalette, savedProfiles = themeDto.savedProfiles, activeProfileId = themeDto.activeProfileId, overlayMaterial = themeDto.overlayMaterial, overlayBlur = themeDto.overlayBlur, textScale = themeDto.textScale, adaptiveAnswerText = themeDto.adaptiveAnswerText, hapticsEnabled = themeDto.hapticsEnabled, hapticStrength = themeDto.hapticStrength, themeHistory = themeDto.themeHistory))
        }

        if (backup.favoriteGroups.isNotEmpty()) {
            saveFavoriteGroups(backup.favoriteGroups)
        }
        if (backup.favoriteMessageGroups.isNotEmpty()) {
            saveFavoriteMessageGroups(backup.favoriteMessageGroups)
        }

        var importedCount = 0
        val existingPlatforms = platformV2Dao.getPlatforms()

        backup.platforms.forEach { pDto ->
            val clientType = ClientType.entries.getOrNull(pDto.compatibleType) ?: ClientType.OPENAI
            val existing = existingPlatforms.firstOrNull { it.name.equals(pDto.name, ignoreCase = true) }

            if (existing != null) {
                val updated = existing.copy(
                    compatibleType = clientType,
                    enabled = pDto.enabled,
                    apiUrl = pDto.apiUrl,
                    token = pDto.token.ifBlank { null },
                    model = pDto.model,
                    temperature = pDto.temperature,
                    topP = pDto.topP,
                    topK = pDto.topK,
                    maxTokens = pDto.maxTokens,
                    accelerator = pDto.accelerator,
                    systemPrompt = pDto.systemPrompt,
                    stream = pDto.stream,
                    reasoning = pDto.reasoning,
                    timeout = pDto.timeout,
                    harassmentSafetyThreshold = pDto.harassmentSafetyThreshold,
                    hateSpeechSafetyThreshold = pDto.hateSpeechSafetyThreshold,
                    sexuallyExplicitSafetyThreshold = pDto.sexuallyExplicitSafetyThreshold,
                    dangerousContentSafetyThreshold = pDto.dangerousContentSafetyThreshold,
                    openRouterRouting = pDto.openRouterRouting,
                    ollamaOptions = pDto.ollamaOptions
                )
                updatePlatformV2(updated)
            } else {
                val newPlatform = PlatformV2(
                    name = pDto.name,
                    compatibleType = clientType,
                    enabled = pDto.enabled,
                    apiUrl = pDto.apiUrl,
                    token = pDto.token.ifBlank { null },
                    model = pDto.model,
                    temperature = pDto.temperature,
                    topP = pDto.topP,
                    topK = pDto.topK,
                    maxTokens = pDto.maxTokens,
                    accelerator = pDto.accelerator,
                    systemPrompt = pDto.systemPrompt,
                    stream = pDto.stream,
                    reasoning = pDto.reasoning,
                    timeout = pDto.timeout,
                    harassmentSafetyThreshold = pDto.harassmentSafetyThreshold,
                    hateSpeechSafetyThreshold = pDto.hateSpeechSafetyThreshold,
                    sexuallyExplicitSafetyThreshold = pDto.sexuallyExplicitSafetyThreshold,
                    dangerousContentSafetyThreshold = pDto.dangerousContentSafetyThreshold,
                    openRouterRouting = pDto.openRouterRouting,
                    disableAllTools = false,
                    ollamaOptions = pDto.ollamaOptions
                )
                addPlatformV2(newPlatform)
            }
            importedCount++
        }

        invalidatePlatformCache()
        importedCount
    }

    private suspend fun securePlatform(platform: PlatformV2): PlatformV2 {
        if (platform.compatibleType == ClientType.FREE) {
            val connection = platform.providerConnectionUid?.let { providerConnectionDao.getConnection(it) }
            require(connection == null || connection.compatibleType == ClientType.FREE) { "Free profiles need a Free connection." }
            val resolved = platform.copy(apiUrl = if (connection?.uid == dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog.CONNECTION_UID) platform.apiUrl else connection?.apiUrl ?: platform.apiUrl)
            val owner = providerConnectionDao.getConnection(dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog.CONNECTION_UID)
                ?: addProviderConnection(ProviderConnection(name = "Free Models", compatibleType = ClientType.FREE, apiUrl = FreeAiProvider.default.apiUrl))
            val normalized = FreeAiProvider.requireFor(resolved).applyTo(resolved).copy(providerConnectionUid = owner.uid)
            if (!FreeAiProvider.requireFor(normalized).acceptsUserToken) return normalized
            val secret = normalized.token ?: return normalized
            if (secret.isBlank()) return normalized.copy(token = null, secretRef = null)
            val reference = normalized.secretRef ?: profileSecretRef(normalized.uid)
            storeVerified(reference, secret.trim())
            return normalized.copy(token = null, secretRef = reference)
        }
        if (platform.providerConnectionUid != null) {
            return platform.copy(token = null, secretRef = null)
        }

        val secret = platform.token
        if (secret == null) {
            return platform.copy(token = null)
        }

        val secretRef = platform.secretRef ?: profileSecretRef(platform.uid)
        storeVerified(secretRef, secret)
        return platform.copy(token = null, secretRef = secretRef)
    }

    // Each read or observer emission owns its own snapshot. Profiles sharing a
    // connection reuse a successful Keystore read only within that snapshot.
    private suspend fun resolvePlatformBatch(
        platforms: List<PlatformV2>,
        connections: Map<String, ProviderConnection>
    ): List<PlatformV2> {
        val connectionTokens = mutableMapOf<ProviderConnection, String>()
        return platforms.map { resolvePlatformToken(it, connections, connectionTokens) }
    }

    private suspend fun resolvePlatformToken(
        platform: PlatformV2,
        connections: Map<String, ProviderConnection>? = null,
        connectionTokens: MutableMap<ProviderConnection, String>? = null
    ): PlatformV2 {
        val connectionUid = platform.providerConnectionUid
        if (connectionUid != null) {
            val connection = connections?.get(connectionUid)
                ?: providerConnectionDao.getConnection(connectionUid)
            if (connection != null) {
                if (platform.compatibleType == ClientType.FREE) {
                    val resolved = platform.copy(apiUrl = if (connection.uid == dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog.CONNECTION_UID) platform.apiUrl else connection.apiUrl)
                    val normalized = FreeAiProvider.requireFor(resolved).applyTo(resolved)
                    return normalized.copy(token = normalized.token ?: normalized.secretRef?.let { readSecret(it) })
                }
                val token = connection.secretRef?.let { reference ->
                    connectionTokens?.get(connection) ?: readSecret(reference)?.also { connectionTokens?.put(connection, it) }
                }
                return platform.copy(apiUrl = connection.apiUrl, token = token, secretRef = connection.secretRef)
            }
        }

        if (platform.compatibleType == ClientType.FREE) {
            val normalized = FreeAiProvider.requireFor(platform).applyTo(platform)
            return normalized.copy(token = normalized.token ?: normalized.secretRef?.let { readSecret(it) })
        }
        if (platform.token != null) return platform
        val secretRef = platform.secretRef ?: return platform
        return platform.copy(token = readSecret(secretRef))
    }

    private suspend fun secureProviderConnection(
        connection: ProviderConnection,
        credential: String?
    ): ProviderConnection {
        if (connection.compatibleType == ClientType.FREE) {
            val provider = requireNotNull(FreeAiProvider.fromApiUrl(connection.apiUrl)) { "Choose a supported Free provider." }
            connection.secretRef?.let { secretVault.delete(it) }
            return if (connection.uid == dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog.CONNECTION_UID) connection.copy(name = "Free Models", apiUrl = FreeAiProvider.default.apiUrl, secretRef = null) else connection.copy(apiUrl = provider.apiUrl, secretRef = null)
        }
        if (credential == null) return connection

        if (credential.isBlank()) {
            connection.secretRef?.let { secretVault.delete(it) }
            return connection.copy(secretRef = null)
        }

        val secretRef = connection.secretRef ?: providerConnectionSecretRef(connection.uid)
        storeVerified(secretRef, credential)
        return connection.copy(secretRef = secretRef)
    }

    private suspend fun resolveLegacyToken(apiType: ApiType): String? = settingDataSource.getToken(apiType)
        ?: readSecret(legacySecretRef(apiType))

    private suspend fun readSecret(secretRef: String): String? {
        val bytes = secretVault.read(secretRef) ?: return null
        return try {
            bytes.decodeToString()
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun storeVerified(secretRef: String, secret: String) {
        val bytes = secret.encodeToByteArray()
        try {
            secretVault.put(secretRef, bytes)
            val verified = secretVault.read(secretRef)
            try {
                check(verified != null && verified.contentEquals(bytes)) { "Credential verification failed." }
            } finally {
                verified?.fill(0)
            }
        } finally {
            bytes.fill(0)
        }
    }

    private fun profileSecretRef(uid: String): String = "profile_$uid"

    private fun providerConnectionSecretRef(uid: String): String = "provider_connection_$uid"

    private fun migratedProfileSecretRef(platform: PlatformV2): String = platform.id.takeIf { it > 0 }?.let { "room_profile_$it" } ?: profileSecretRef(platform.uid)

    private fun legacySecretRef(apiType: ApiType): String = "legacy_${apiType.name.lowercase()}"
}
