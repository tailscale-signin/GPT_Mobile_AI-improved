package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.database.dao.ChatPlatformModelV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.EnabledPlatformRoute
import dev.chungjungsoo.gptmobile.data.database.dao.PlatformV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.ProviderConnectionDao
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
import dev.chungjungsoo.gptmobile.data.datastore.SettingDataSource
import dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog
import dev.chungjungsoo.gptmobile.data.model.ApiType
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
import dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.permissions.ProviderActivationStore
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVaultException
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingRepositorySecretMigrationTest {
    @Test fun migratedStartupChecksOnlyNavigationMetadataAndDoesNotResolveCredentials() = runBlocking {
        val enabled = PlatformV2(id = 1, name = "Saved", secretRef = "provider-key")
        val rows = FakePlatformV2Dao(mutableListOf(enabled.copy(enabled = false)))
        val profiles = object : PlatformV2Dao by rows {
            override suspend fun getPlatforms(): List<PlatformV2> = error("Unexpected full profile read")
        }
        val vault = object : SecretVault by FakeSecretVault() {
            override suspend fun read(secretRef: String): ByteArray? = error("Unexpected credential lookup")
        }
        val repository = SettingRepositoryImpl(FakeSettingDataSource(), profiles, FakeProviderConnectionDao(), FakeChatPlatformModelV2Dao(), vault)
        repository.migrateToPlatformV2()
        assertTrue(repository.migrateSecrets().isEmpty())
        assertTrue(repository.hasSavedPlatformV2())
        assertFalse(repository.hasEnabledPlatformV2())
        rows.editPlatform(enabled.copy(compatibleType = ClientType.FREE, apiUrl = FreeAiProvider.PORCHLM.apiUrl))
        assertFalse(repository.hasEnabledPlatformV2())
        rows.editPlatform(enabled.copy(apiUrl = FreeAiProvider.OPENCODE.apiUrl))
        assertFalse(repository.hasEnabledPlatformV2())
        rows.editPlatform(enabled.copy(compatibleType = ClientType.FREE, apiUrl = FreeAiProvider.KILO.apiUrl))
        assertTrue(repository.hasEnabledPlatformV2())
        rows.editPlatform(enabled)
        assertTrue(repository.hasEnabledPlatformV2())
        val full = SettingRepositoryImpl(FakeSettingDataSource(), rows, FakeProviderConnectionDao(), FakeChatPlatformModelV2Dao(), vault)
        assertEquals("Unexpected credential lookup", runCatching { full.fetchPlatformV2s() }.exceptionOrNull()?.message)
    }

    @Test fun currentSettingsSkipFullInventoryButStillRevokeDeletedAssistProfile() = runBlocking {
        val helper = PlatformV2(id = 1, uid = "helper", name = "Helper")
        val rows = FakePlatformV2Dao(mutableListOf(helper))
        var fullReads = 0
        val profiles = object : PlatformV2Dao by rows {
            override suspend fun getPlatforms(): List<PlatformV2> = rows.getPlatforms().also { fullReads++ }
        }
        val source = FakeSettingDataSource()
        val repository = SettingRepositoryImpl(source, profiles, FakeProviderConnectionDao(), FakeChatPlatformModelV2Dao(), FakeSecretVault())
        val migrated = repository.getFeatureSettings()
        fullReads = 0
        assertEquals(migrated, repository.getFeatureSettings())
        source.updateFeatureSettings(migrated.copy(localAssist = true, localAssistPolicy = migrated.localAssistPolicy.copy(profileUid = helper.uid)))
        assertEquals(helper.uid, repository.getFeatureSettings().localAssistPolicy.profileUid)
        assertEquals(0, fullReads)
        rows.deletePlatformRow(helper)
        val repaired = repository.getFeatureSettings()
        assertFalse(repaired.localAssist)
        assertNull(repaired.localAssistPolicy.profileUid)
        assertEquals(1, fullReads)
    }

    @Test fun currentCatalogChecksEveryEnabledConnectionAgainstRetirementWithOneInventoryRead() = runBlocking {
        val connection = ProviderConnection(uid = "legacy", name = "Legacy", compatibleType = ClientType.OPENAI, apiUrl = FreeAiProvider.PORCHLM.apiUrl)
        val rows = FakeProviderConnectionDao(listOf(connection))
        var reads = 0
        val connections = object : ProviderConnectionDao by rows {
            override suspend fun getConnections(): List<ProviderConnection> = rows.getConnections().also { reads++ }
            override suspend fun getConnection(uid: String): ProviderConnection? = error("Unexpected per-profile query")
        }
        val profiles = FakePlatformV2Dao((1..16).map { PlatformV2(id = it, name = "Restored $it", providerConnectionUid = connection.uid) }.toMutableList())
        val source = FakeSettingDataSource()
        source.updateFeatureSettings(source.getFeatureSettings().copy(freeCatalogVersion = FreeModelCatalog.VERSION))
        val repository = SettingRepositoryImpl(source, profiles, connections, FakeChatPlatformModelV2Dao(), FakeSecretVault())
        repository.ensureFreeModels()
        assertEquals(1, reads)
        assertTrue(profiles.platforms.none { it.enabled })
    }

    @Test fun sharedConnectionReadsOncePerSweepAndStillChecksEveryProfileAndLaterCredentialChange() = runBlocking {
        val shared = ProviderConnection(name = "Shared", compatibleType = ClientType.OPENAI, apiUrl = FreeAiProvider.LLM7.apiUrl, secretRef = "shared")
        val other = shared.copy(uid = "other", secretRef = "other")
        val profiles = FakePlatformV2Dao(
            (1..16).map { PlatformV2(id = it, uid = "p$it", name = "Restored $it", providerConnectionUid = if (it == 16) other.uid else shared.uid) }.toMutableList()
        )
        val source = FakeSettingDataSource()
        source.updateFeatureSettings(source.getFeatureSettings().copy(freeCatalogVersion = FreeModelCatalog.VERSION))
        var revision = 1
        val reads = mutableListOf<String>()
        val vault = object : SecretVault by FakeSecretVault() {
            override suspend fun read(secretRef: String): ByteArray {
                reads += secretRef
                return "$secretRef-$revision".encodeToByteArray()
            }
        }
        val checked = mutableMapOf<String, String?>()
        val activation = mockk<ProviderActivationStore>()
        coEvery { activation.required(any()) } answers {
            val profile = firstArg<PlatformV2>()
            checked[profile.uid] = profile.token
            profile.uid == "p1"
        }
        val repository = SettingRepositoryImpl(source, profiles, FakeProviderConnectionDao(listOf(shared, other)), FakeChatPlatformModelV2Dao(), vault, providerActivation = activation)
        repository.ensureFreeModels()
        assertEquals(listOf("shared", "other"), reads)
        assertEquals(16, checked.size)
        assertEquals("shared-1", checked["p1"])
        assertEquals("other-1", checked["p16"])
        assertEquals(listOf("p1"), profiles.platforms.filterNot { it.enabled }.map { it.uid })
        revision++
        repository.ensureFreeModels()
        assertEquals("shared-2", checked["p2"])
        assertEquals(4, reads.size)
        val observer = repository.observePlatformV2s()
        assertEquals("shared-2", observer.first().first().token)
        revision++
        assertEquals("shared-3", observer.first().first().token)
        assertEquals("other-3", repository.fetchPlatformV2s().last().token)
        assertEquals(10, reads.size)
    }

    @Test fun malformedReferencesRemainQuarantinedAndVaultFailuresAreNeverReusedAsSuccess() = runBlocking {
        val shared = ProviderConnection(name = "Shared", compatibleType = ClientType.OPENAI, secretRef = "shared")
        val profiles = FakePlatformV2Dao(
            (1..3).map { PlatformV2(id = it, name = "Restored $it", providerConnectionUid = shared.uid) }.toMutableList()
        )
        val source = FakeSettingDataSource()
        source.updateFeatureSettings(source.getFeatureSettings().copy(freeCatalogVersion = FreeModelCatalog.VERSION))
        var malformed = false
        val vault = object : SecretVault by FakeSecretVault() {
            override suspend fun read(secretRef: String): ByteArray? {
                require(!malformed) { "Invalid credential reference" }
                throw SecretVaultException("Unavailable vault")
            }
        }
        val repository = SettingRepositoryImpl(source, profiles, FakeProviderConnectionDao(listOf(shared)), FakeChatPlatformModelV2Dao(), vault)
        assertTrue(runCatching { repository.ensureFreeModels() }.exceptionOrNull() is SecretVaultException)
        assertTrue(profiles.platforms.all { it.enabled })
        malformed = true
        repository.ensureFreeModels()
        assertTrue(profiles.platforms.none { it.enabled })
    }

    @Test fun cleanInstallSeedsOneProviderAndRestartPreservesUserRemoval() = runBlocking {
        val profiles = FakePlatformV2Dao()
        val connections = FakeProviderConnectionDao()
        val settings = FakeSettingDataSource()
        val repository = SettingRepositoryImpl(settings, profiles, connections, FakeChatPlatformModelV2Dao(), FakeSecretVault())
        repository.ensureFreeModels()
        assertEquals(FreeAiProvider.active.size, profiles.platforms.size)
        assertTrue(profiles.platforms.all { it.enabled == dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.forProvider(FreeAiProvider.requireFor(it)).enabledByDefault && it.compatibleType == ClientType.FREE && it.name == FreeAiProvider.requireFor(it).displayName })
        assertEquals(1, connections.getConnections().size)
        assertEquals("Free Models", connections.getConnections().single().name)
        val removed = profiles.platforms.first()
        profiles.deletePlatformRow(removed)
        repository.ensureFreeModels()
        assertEquals(FreeAiProvider.active.size - 1, profiles.platforms.size)
        assertEquals(1, connections.getConnections().size)
    }

    @Test
    fun `Free umbrella settings preserve service endpoints and never retain credentials`() = runBlocking {
        val profiles = FakePlatformV2Dao(mutableListOf())
        val repository = SettingRepositoryImpl(FakeSettingDataSource(), profiles, FakeProviderConnectionDao(), FakeChatPlatformModelV2Dao(), FakeSecretVault())
        val connection = repository.addProviderConnection(
            dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection(name = "Free", compatibleType = ClientType.FREE, apiUrl = FreeAiProvider.KILO.apiUrl),
            "must-not-be-stored"
        )
        assertNull(connection.secretRef)
        val profile = FreeAiProvider.KILO.applyTo(platform(1, "free", "ignored", null)).copy(providerConnectionUid = connection.uid)
        repository.addPlatformV2(profile)
        assertEquals(FreeAiProvider.KILO.model, repository.getPlatformV2ById(1)?.model)
        repository.updateProviderConnection(connection.copy(apiUrl = FreeAiProvider.OVHCLOUD.apiUrl), "ignored")
        val restored = repository.getPlatformV2ById(1)!!
        assertEquals(FreeAiProvider.KILO.model, restored.model)
        assertEquals(FreeAiProvider.KILO.apiUrl, restored.apiUrl)
        assertEquals(profile.uid, restored.uid)
        assertNull(restored.token)
        assertNull(repository.getProviderCredentials(connection.uid))
    }

    @Test fun llm7TokenSurvivesSecureStorageNormalizationAndProviderSwitching() = runBlocking {
        val profiles = FakePlatformV2Dao(mutableListOf())
        val vault = FakeSecretVault()
        val repository = SettingRepositoryImpl(FakeSettingDataSource(), profiles, FakeProviderConnectionDao(), FakeChatPlatformModelV2Dao(), vault)
        val provider = FreeAiProvider.LLM7
        val profile = provider.applyTo(platform(1, "llm7-profile", "synthetic-free-token", null).copy(apiUrl = provider.apiUrl))
        assertEquals("synthetic-free-token", profile.token)
        repository.addPlatformV2(profile)
        val stored = profiles.getPlatform(1)!!
        assertNull(stored.token)
        assertEquals("synthetic-free-token", vault.read(stored.secretRef!!)!!.decodeToString())
        val resolved = repository.getPlatformV2ById(1)!!
        assertEquals("synthetic-free-token", resolved.token)
        repository.updatePlatformV2(resolved.copy(name = "Renamed"))
        assertEquals("synthetic-free-token", repository.getPlatformV2ById(1)!!.token)
        repository.updatePlatformV2(FreeAiProvider.KILO.applyTo(resolved))
        assertNull(repository.getPlatformV2ById(1)!!.token)
        assertNull(vault.read(stored.secretRef!!))
    }

    @Test
    fun `provider key editor reads the shared pool and rejects missing secrets`() = runBlocking {
        val vault = FakeSecretVault()
        val connections = FakeProviderConnectionDao()
        val repository = SettingRepositoryImpl(FakeSettingDataSource(), FakePlatformV2Dao(mutableListOf()), connections, FakeChatPlatformModelV2Dao(), vault)
        val connection = repository.addProviderConnection(dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection(name = "Provider", compatibleType = ClientType.OPENAI), "key-one\nkey-two")
        assertEquals("key-one\nkey-two", repository.getProviderCredentials(connection.uid))
        vault.delete(connection.secretRef!!)
        assertTrue(runCatching { repository.getProviderCredentials(connection.uid) }.isFailure)
    }

    @Test
    fun `missing connection and missing vault record have distinct readiness reasons`() = runBlocking {
        val vault = FakeSecretVault()
        val connections = FakeProviderConnectionDao()
        val repository = SettingRepositoryImpl(FakeSettingDataSource(), FakePlatformV2Dao(), connections, FakeChatPlatformModelV2Dao(), vault)
        val missing = runCatching { repository.getProviderCredentials("absent") }.exceptionOrNull() as ProviderReadinessException
        assertEquals(ProviderReadinessFailure.PROVIDER_CONNECTION_MISSING, missing.reason)
        val connection = repository.addProviderConnection(
            dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection(name = "Router", compatibleType = ClientType.OPENROUTER),
            "synthetic-key"
        )
        vault.delete(requireNotNull(connection.secretRef))
        val lost = runCatching { repository.getProviderCredentials(connection.uid) }.exceptionOrNull() as ProviderReadinessException
        assertEquals(ProviderReadinessFailure.CREDENTIAL_REFERENCE_MISSING, lost.reason)
    }

    @Test
    fun `failed credential replacement keeps the original binding and secret`() = runBlocking {
        val vault = FakeSecretVault()
        val connections = FakeProviderConnectionDao()
        val failingDao = object : dev.chungjungsoo.gptmobile.data.database.dao.ProviderConnectionDao by connections {
            var fail = false
            override suspend fun upsert(connection: dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection) {
                if (fail) error("Database unavailable")
                connections.upsert(connection)
            }
        }
        val repository = SettingRepositoryImpl(FakeSettingDataSource(), FakePlatformV2Dao(), failingDao, FakeChatPlatformModelV2Dao(), vault)
        val connection = repository.addProviderConnection(
            dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection(name = "Router", compatibleType = ClientType.OPENROUTER),
            "original-key"
        )
        failingDao.fail = true
        assertTrue(runCatching { repository.updateProviderConnection(connection, "replacement-key") }.isFailure)
        assertEquals(connection, connections.getConnection(connection.uid))
        assertEquals("original-key", repository.getProviderCredentials(connection.uid))
        assertEquals(setOf(connection.secretRef), vault.values.keys)
    }

    @Test
    fun `migrateSecrets moves legacy tokens to secret vault and clears legacy storage`() = runBlocking {
        val platformDao = FakePlatformV2Dao(
            mutableListOf(
                platform(id = 1, uid = "p1", token = "legacy-token-1", secretRef = null),
                platform(id = 2, uid = "p2", token = "legacy-token-2", secretRef = "existing-ref")
            )
        )
        val secretVault = FakeSecretVault()
        val settingDataSource = FakeSettingDataSource(
            tokens = mutableMapOf(
                ApiType.OPENAI to "legacy-openai-token",
                ApiType.ANTHROPIC to "legacy-claude-token"
            )
        )
        val repository = SettingRepositoryImpl(
            settingDataSource = settingDataSource,
            platformV2Dao = platformDao,
            providerConnectionDao = FakeProviderConnectionDao(),
            chatPlatformModelV2Dao = FakeChatPlatformModelV2Dao(),
            secretVault = secretVault
        )

        val errors = repository.migrateSecrets()

        assertTrue(errors.isEmpty())

        val p1 = platformDao.getPlatform(1)
        val p2 = platformDao.getPlatform(2)

        assertNull(p1?.token)
        assertTrue(p1?.secretRef?.isNotBlank() == true)
        assertEquals("legacy-token-1", secretVault.read(p1!!.secretRef!!)?.decodeToString())

        assertNull(p2?.token)
        assertEquals("legacy-token-2", secretVault.read("existing-ref")?.decodeToString())
        assertEquals("existing-ref", p2?.secretRef)

        assertNull(settingDataSource.getToken(ApiType.OPENAI))
        assertNull(settingDataSource.getToken(ApiType.ANTHROPIC))
        assertEquals("legacy-openai-token", secretVault.read("legacy_openai")?.decodeToString())
        assertEquals("legacy-claude-token", secretVault.read("legacy_anthropic")?.decodeToString())
    }

    @Test
    fun `migrateSecrets keeps legacy token when database update fails`() = runBlocking {
        val platformDao = FakePlatformV2Dao(
            mutableListOf(
                platform(id = 1, uid = "p1", token = "legacy-token-1", secretRef = null)
            )
        ).apply { failEdits = true }
        val secretVault = FakeSecretVault()
        val settingDataSource = FakeSettingDataSource()
        val repository = SettingRepositoryImpl(
            settingDataSource = settingDataSource,
            platformV2Dao = platformDao,
            providerConnectionDao = FakeProviderConnectionDao(),
            chatPlatformModelV2Dao = FakeChatPlatformModelV2Dao(),
            secretVault = secretVault
        )

        val errors = repository.migrateSecrets()

        assertEquals(1, errors.size)
        assertEquals("profile:p1", errors.first().source)

        val p1 = platformDao.getPlatform(1)
        assertEquals("legacy-token-1", p1?.token)
        assertNull(p1?.secretRef)
        // A failed database edit keeps both the plaintext reference and its verified vault copy for retry.
        assertEquals("legacy-token-1", secretVault.read("room_profile_1")?.decodeToString())
    }

    @Test
    fun `migrateToPlatformV2 is idempotent when profiles already exist`() = runBlocking {
        val platformDao = FakePlatformV2Dao(
            mutableListOf(
                platform(id = 1, uid = "p1", token = "", secretRef = "existing-ref")
            )
        )
        val secretVault = FakeSecretVault()
        val settingDataSource = FakeSettingDataSource()
        val repository = SettingRepositoryImpl(
            settingDataSource = settingDataSource,
            platformV2Dao = platformDao,
            providerConnectionDao = FakeProviderConnectionDao(),
            chatPlatformModelV2Dao = FakeChatPlatformModelV2Dao(),
            secretVault = secretVault
        )

        repository.migrateToPlatformV2()

        assertEquals(1, platformDao.platforms.size)
        assertEquals("p1", platformDao.platforms.first().uid)
    }

    private fun platform(
        id: Int,
        uid: String,
        token: String,
        secretRef: String?
    ): PlatformV2 = PlatformV2(
        id = id,
        uid = uid,
        name = "Test Platform",
        compatibleType = ClientType.OPENAI,
        apiUrl = "https://api.openai.com/v1/",
        model = "gpt-4o",
        token = token,
        secretRef = secretRef
    )
}

private class FakeSecretVault(
    val values: MutableMap<String, ByteArray> = mutableMapOf(),
    private val readOverride: ByteArray? = null
) : SecretVault {
    override suspend fun put(secretRef: String, secret: ByteArray) {
        values[secretRef] = secret.copyOf()
    }

    override suspend fun read(secretRef: String): ByteArray? =
        readOverride?.copyOf() ?: values[secretRef]?.copyOf()

    override suspend fun delete(secretRef: String) {
        values.remove(secretRef)?.fill(0)
    }
}

private class FakePlatformV2Dao(
    val platforms: MutableList<PlatformV2> = mutableListOf()
) : PlatformV2Dao {
    var failEdits = false

    override suspend fun hasPlatforms(): Boolean = platforms.isNotEmpty()
    override suspend fun enabledPlatforms(): List<PlatformV2> = platforms.filter { it.enabled }
    override suspend fun enabledPlatformRoutes(freeConnectionUid: String): List<EnabledPlatformRoute> =
        enabledPlatforms().map { EnabledPlatformRoute(it.compatibleType, it.apiUrl) }
    override suspend fun platformsWithLegacyTokens(): List<PlatformV2> = platforms.filter { it.token != null }
    override suspend fun getPlatforms(): List<PlatformV2> = platforms.toList()

    override fun observePlatforms(): Flow<List<PlatformV2>> = flowOf(platforms.toList())

    override suspend fun getPlatform(id: Int): PlatformV2? = platforms.firstOrNull { it.id == id }

    override suspend fun getPlatformByUid(uid: String): PlatformV2? = platforms.firstOrNull { it.uid == uid }

    override fun observePlatformByUid(uid: String): Flow<PlatformV2?> = flowOf(platforms.firstOrNull { it.uid == uid })

    override suspend fun addPlatform(platform: PlatformV2): Long {
        val persisted = if (platform.id == 0) platform.copy(id = (platforms.maxOfOrNull { it.id } ?: 0) + 1) else platform
        platforms += persisted
        return persisted.id.toLong()
    }

    override suspend fun updateFavorite(platformId: Int, isFavorite: Boolean) {
        val index = platforms.indexOfFirst { it.id == platformId }
        if (index >= 0) platforms[index] = platforms[index].copy(isFavorite = isFavorite)
    }

    override suspend fun updateLabels(platformId: Int, labels: String?) {
        val index = platforms.indexOfFirst { it.id == platformId }
        if (index >= 0) platforms[index] = platforms[index].copy(labels = labels)
    }

    override suspend fun editPlatform(platform: PlatformV2) {
        check(!failEdits) { "Database update failed." }
        val index = platforms.indexOfFirst { it.id == platform.id }
        if (index >= 0) platforms[index] = platform
    }

    override suspend fun deleteBindingsByProfileUid(profileUid: String) = Unit

    override suspend fun deletePlatformRow(platform: PlatformV2) {
        platforms.removeAll { it.id == platform.id }
    }
}

private class FakeChatPlatformModelV2Dao : ChatPlatformModelV2Dao {
    override suspend fun getByChatId(chatId: Int): List<ChatPlatformModelV2> = emptyList()
    override suspend fun getChatPlatformModels(): List<ChatPlatformModelV2> = emptyList()
    override suspend fun upsertAll(vararg models: ChatPlatformModelV2) = Unit
    override suspend fun upsertChatPlatformModel(model: ChatPlatformModelV2) = Unit
    override suspend fun deleteByChatId(chatId: Int) = Unit
    override suspend fun deleteByPlatformUid(platformUid: String) = Unit
}

private class FakeSettingDataSource(
    val tokens: MutableMap<ApiType, String> = mutableMapOf(),
    var localRuntimeBackend: LocalRuntimeBackend = LocalRuntimeBackend.QUALCOMM_QNN,
    var debugMode: Boolean = false,
    var favoriteGroups: List<String> = emptyList(),
    var favoriteMessageGroups: Map<Int, String> = emptyMap()
) : SettingDataSource {
    private var features = dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings()
    override suspend fun getFeatureSettings() = features
    override suspend fun updateFeatureSettings(settings: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings) {
        features = settings
    }
    override suspend fun getPreferencesSnapshot(): androidx.datastore.preferences.core.Preferences =
        androidx.datastore.preferences.core.emptyPreferences()

    override suspend fun updateDynamicTheme(theme: DynamicTheme) = Unit
    override suspend fun updateThemeMode(themeMode: ThemeMode) = Unit
    override suspend fun updateStatus(apiType: ApiType, status: Boolean) = Unit
    override suspend fun updateAPIUrl(apiType: ApiType, url: String) = Unit
    override suspend fun updateToken(apiType: ApiType, token: String) {
        tokens[apiType] = token
    }

    override suspend fun clearToken(apiType: ApiType) {
        tokens.remove(apiType)
    }

    override suspend fun updateModel(apiType: ApiType, model: String) = Unit
    override suspend fun updateTemperature(apiType: ApiType, temperature: Float) = Unit
    override suspend fun updateTopP(apiType: ApiType, topP: Float) = Unit
    override suspend fun updateSystemPrompt(apiType: ApiType, prompt: String) = Unit
    override suspend fun getDynamicTheme(): DynamicTheme? = null
    override suspend fun getThemeMode(): ThemeMode? = null
    override suspend fun getStatus(apiType: ApiType): Boolean? = false
    override suspend fun getAPIUrl(apiType: ApiType): String? = null
    override suspend fun getToken(apiType: ApiType): String? = tokens[apiType]
    override suspend fun getModel(apiType: ApiType): String? = null
    override suspend fun getTemperature(apiType: ApiType): Float? = null
    override suspend fun getTopP(apiType: ApiType): Float? = null
    override suspend fun getSystemPrompt(apiType: ApiType): String? = null
    override suspend fun getLocalRuntimeBackend(): LocalRuntimeBackend = localRuntimeBackend
    override suspend fun updateLocalRuntimeBackend(backend: LocalRuntimeBackend) {
        localRuntimeBackend = backend
    }
    override suspend fun updateDebugMode(enabled: Boolean) {
        debugMode = enabled
    }
    override suspend fun getDebugMode(): Boolean = debugMode
    override fun observeDebugMode(): Flow<Boolean> = flowOf(debugMode)

    override suspend fun getFavoriteGroups(): List<String> = favoriteGroups
    override suspend fun saveFavoriteGroups(groups: List<String>) {
        favoriteGroups = groups
    }
    override fun observeFavoriteGroups(): Flow<List<String>> = flowOf(favoriteGroups)

    override suspend fun getFavoriteMessageGroups(): Map<Int, String> = favoriteMessageGroups
    override suspend fun saveFavoriteMessageGroups(messageGroups: Map<Int, String>) {
        favoriteMessageGroups = messageGroups
    }
    override fun observeFavoriteMessageGroups(): Flow<Map<Int, String>> = flowOf(favoriteMessageGroups)
}
