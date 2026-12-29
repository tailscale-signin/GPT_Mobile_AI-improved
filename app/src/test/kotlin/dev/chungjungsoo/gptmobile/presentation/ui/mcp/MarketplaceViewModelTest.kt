package dev.chungjungsoo.gptmobile.presentation.ui.mcp

import androidx.lifecycle.ViewModelStore
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.catalog.McpPresetCatalog
import dev.chungjungsoo.gptmobile.data.catalog.freeMcpPresets
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.marketplace.MarketplacePackageStore
import dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceRegistry
import dev.chungjungsoo.gptmobile.data.marketplace.NativePluginInstallation
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.PairedMarketplaceStatus
import dev.chungjungsoo.gptmobile.data.network.gateway.PairedMarketplaceSync
import dev.chungjungsoo.gptmobile.data.network.gateway.pairedProvider
import dev.chungjungsoo.gptmobile.data.permissions.ToolGrantRevocations
import dev.chungjungsoo.gptmobile.data.permissions.ToolTrustStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.presentation.ui.setting.FakeSecretVault
import dev.chungjungsoo.gptmobile.presentation.ui.setting.FakeToolConnectionDao
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionsViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MarketplaceViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = mockk<MarketplacePackageStore>()
    private val registry = mockk<NativeMarketplaceRegistry>(relaxed = true)
    private val connections = mockk<ToolConnectionRepository>(relaxed = true)
    private val viewModels = ViewModelStore()
    private val entry = GitHubMarketplaceCatalog.packages.first()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { registry.state } returns MutableStateFlow<Map<String, NativePluginInstallation>>(emptyMap())
        coEvery { connections.listConnections() } returns emptyList()
        coEvery { store.downloadedIds() } returns emptySet()
        coEvery { store.pendingRemovalIds() } returns emptySet()
        coEvery { store.beginRemoval(any()) } returns Unit
        coEvery { store.finishRemoval(any()) } returns Unit
        coEvery { store.download(any(), any()) } returns Unit
        coEvery { store.remove(any()) } returns Unit
    }

    @After
    fun tearDown() {
        viewModels.clear()
        Dispatchers.resetMain()
    }

    private fun model() = MarketplaceViewModel(store, registry, connections, ioDispatcher = dispatcher).also { viewModels.put("marketplace", it) }

    @Test
    fun savingEveryPublicPresetRetainsItsServiceAndRequestsSyncWithoutGrantingTools() = runTest(dispatcher) {
        val dao = FakeToolConnectionDao(connections = java.util.concurrent.ConcurrentHashMap())
        val vault = FakeSecretVault()
        val settings = mockk<SettingRepository>()
        every { settings.observeFeatureSettings() } returns MutableStateFlow(AppFeatureSettings())
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings()
        val paired = mockk<PairedMarketplaceSync>(relaxed = true)
        val model = ToolConnectionsViewModel(dao, vault, mockk(relaxed = true), mockk(relaxed = true), settings, paired = paired)
        viewModels.put("connections", model)
        val provider = ToolConnectionsViewModel.providers.single { it.type == ToolConnectionType.MCP }
        var completed = 0
        for (preset in freeMcpPresets) {
            model.saveConnection(
                existing = null,
                provider = provider,
                name = preset.name,
                alias = preset.alias,
                endpointUrl = preset.defaultEndpoint,
                authType = preset.suggestedAuthType,
                credential = "",
                oauthClientId = "",
                allowCleartext = false,
                clearCredential = false,
                marketplaceProviderId = preset.id,
                probeAfterSave = false,
                onSuccess = { completed++ }
            )
            runCurrent()
            val saved = dao.listConnections().single { it.marketplaceProviderId == preset.id }
            assertEquals("MARKETPLACE", saved.marketplaceOrigin)
            assertTrue(!saved.marketplaceInstallationId.isNullOrBlank())
            assertEquals("service:${preset.id}", ToolServiceCatalog.forConnection(saved).id)
            assertEquals(preset.id, pairedProvider(saved))
        }
        assertEquals(16, completed)
        assertTrue(dao.bindings.isEmpty())
        assertTrue(vault.values.isEmpty())
        verify(exactly = 16) { paired.requestSync() }
    }

    @Test
    fun installAndEnableWorksForAllTenPublicAdaptersAndInstallOnlyStaysOff() = runTest(dispatcher) {
        val model = model()
        val plugins = dev.chungjungsoo.gptmobile.data.marketplace.PublicCatalogAdapter.entries.map {
            requireNotNull(GitHubMarketplaceCatalog.find("optional-${it.provider}"))
        }
        assertEquals(10, plugins.size)
        model.download(plugins.first())
        runCurrent()
        coVerify(exactly = 0) { registry.setEnabled(any(), true) }
        plugins.forEach { plugin ->
            model.installAndEnable(plugin)
            runCurrent()
            coVerify(exactly = 1) { registry.setEnabled(plugin, true) }
            assertTrue(plugin.id in model.uiState.value.downloadedIds)
        }
        assertTrue(model.uiState.value.errors.isEmpty())
    }

    @Test
    fun nativeMutationsAndManualRetryRequestFreshGatewayState() = runTest(dispatcher) {
        val paired = mockk<PairedMarketplaceSync>(relaxed = true)
        val status = MutableStateFlow<PairedMarketplaceStatus?>(null)
        every { paired.status } returns status
        val plugin = requireNotNull(GitHubMarketplaceCatalog.find("optional-polyhaven"))
        val model = MarketplaceViewModel(store, registry, connections, ioDispatcher = dispatcher, paired = paired)
        viewModels.put("marketplace", model)
        runCurrent()
        verify(exactly = 1) { paired.requestSync() }
        model.download(plugin)
        runCurrent()
        model.setEnabled(plugin, true)
        runCurrent()
        model.setEnabled(plugin, false)
        runCurrent()
        model.remove(plugin)
        runCurrent()
        verify(exactly = 5) { paired.requestSync() }
        status.value = PairedMarketplaceStatus("Reconnect", canRetry = true)
        runCurrent()
        assertEquals(status.value, model.uiState.value.gatewaySync)
        model.retryGatewaySync()
        verify(exactly = 6) { paired.requestSync() }
    }

    @Test
    fun downloadInstallsNativeAdapterAndRemovalClearsRegistryAndPackage() = runTest(dispatcher) {
        val model = model()
        model.download(entry)
        runCurrent()
        coVerify(exactly = 1) { registry.install(entry) }
        model.remove(entry)
        runCurrent()
        coVerify(exactly = 1) { registry.uninstall(entry) }
        coVerify(exactly = 1) { store.remove(entry) }
        assertTrue(model.uiState.value.downloadedIds.isEmpty())
    }

    @Test
    fun uninstallRemovesOnlyConnectionsOwnedByMarketplaceProviderIdentity() = runTest(dispatcher) {
        val owned = ToolConnection(
            connectionUid = "owned", name = "Renamed provider", alias = "renamed_provider", type = ToolConnectionType.MCP,
            endpointUrl = "https://example.test/mcp", authType = "NONE", secretRef = null, oauthClientId = null,
            marketplaceOrigin = "MARKETPLACE", marketplaceProviderId = entry.id, marketplaceInstallationId = "install-1"
        )
        val manualWithSameAlias = owned.copy(
            connectionUid = "manual",
            marketplaceOrigin = "MANUAL",
            marketplaceProviderId = null,
            marketplaceInstallationId = null
        )
        coEvery { connections.listConnections() } returns listOf(owned, manualWithSameAlias)

        val model = model()
        model.remove(entry)
        runCurrent()

        coVerify(exactly = 1) { connections.deleteConnection("owned") }
        coVerify(exactly = 0) { connections.deleteConnection("manual") }
    }

    @Test
    fun removalDeniesImmediatelyAndAwaitsDurableRevocationBeforeDeletingConnections() = runTest(dispatcher) {
        val owned = ToolConnection(
            connectionUid = "owned", name = "Owned provider", alias = "owned_provider", type = ToolConnectionType.MCP,
            endpointUrl = "https://example.test/mcp", authType = "NONE", secretRef = null, oauthClientId = null,
            marketplaceOrigin = "MARKETPLACE", marketplaceProviderId = entry.id, marketplaceInstallationId = "install-1"
        )
        coEvery { connections.listConnections() } returns listOf(owned)
        coEvery { store.downloadedIds() } returns setOf(entry.id)
        val trust = mockk<ToolTrustStore>(relaxed = true)
        every { trust.denyConnection(any()) } answers { ToolGrantRevocations.Ticket("connection:${firstArg<String>()}", 1) }
        every { trust.revoke(entry.id, any(), release = false) } throws IOException("permission storage failed")
        val ioDispatcher = PausedDispatcher()
        val model = MarketplaceViewModel(store, registry, connections, toolTrust = trust, ioDispatcher = ioDispatcher)
        viewModels.put("marketplace", model)
        runCurrent()

        try {
            model.remove(entry)
            verify(exactly = 1) { trust.denyConnection(entry.id) }
            runCurrent()
            verify(exactly = 0) { trust.revoke(any(), any(), release = false) }
            coVerify(exactly = 1) { store.beginRemoval(entry) }
            coVerify(exactly = 0) { connections.deleteConnection(any()) }
            coVerify(exactly = 0) { store.remove(entry) }
            assertTrue(entry.id in model.uiState.value.removingIds)

            assertTrue(ioDispatcher.runNext())
            runCurrent()
            coVerify(exactly = 0) { connections.deleteConnection(any()) }
            coVerify(exactly = 0) { store.remove(entry) }
            coVerify(exactly = 0) { store.finishRemoval(entry) }
            assertEquals(setOf(entry.id), model.uiState.value.downloadedIds)
            assertTrue(entry.id in model.uiState.value.errors)
            assertTrue(model.uiState.value.removingIds.isEmpty())

            every { trust.revoke(entry.id, any(), release = false) } returns Unit
            model.remove(entry)
            runCurrent()
            assertTrue(ioDispatcher.runNext())
            runCurrent()
            // The package grant is removed, but its owned connection's grant is still queued.
            coVerify(exactly = 0) { connections.deleteConnection(any()) }
            coVerify(exactly = 0) { store.finishRemoval(entry) }
            assertTrue(entry.id in model.uiState.value.removingIds)
            assertTrue(ioDispatcher.runNext())
            runCurrent()
            coVerify(exactly = 1) { connections.deleteConnection("owned") }
            coVerify(exactly = 1) { store.finishRemoval(entry) }
            assertTrue(model.uiState.value.downloadedIds.isEmpty())
            assertTrue(model.uiState.value.errors.isEmpty())
        } finally {
            // A failing assertion must not strand a non-cancellable writer across fixtures.
            repeat(4) { if (ioDispatcher.runNext()) runCurrent() }
        }
    }

    @Test
    fun startupScanCannotOverwriteNewDownload() = runTest(dispatcher) {
        val scan = CompletableDeferred<Set<String>>()
        coEvery { store.downloadedIds() } coAnswers { scan.await() }
        val model = model()
        model.download(entry)
        runCurrent()
        coVerify(exactly = 0) { store.download(any(), any()) }
        scan.complete(emptySet())
        runCurrent()
        assertEquals(setOf(entry.id), model.uiState.value.downloadedIds)
        assertTrue(model.uiState.value.downloadingIds.isEmpty())
    }

    @Test
    fun rapidCancelBeforeStartReleasesDownloadForRetry() = runTest(dispatcher) {
        val model = model()
        model.download(entry)
        model.cancelDownload(entry.id)
        runCurrent()
        assertTrue(model.uiState.value.downloadingIds.isEmpty())
        coVerify(exactly = 0) { store.download(any(), any()) }
        model.download(entry)
        runCurrent()
        assertEquals(setOf(entry.id), model.uiState.value.downloadedIds)
    }

    @Test
    fun repeatedDownloadAndRemoveDoNotRaceActiveDownload() = runTest(dispatcher) {
        val completion = CompletableDeferred<Unit>()
        coEvery { store.download(entry, any()) } coAnswers { completion.await() }
        val model = model()
        model.download(entry)
        runCurrent()
        model.download(entry)
        model.remove(entry)
        runCurrent()
        coVerify(exactly = 1) { store.download(entry, any()) }
        coVerify(exactly = 0) { store.remove(entry) }
        completion.complete(Unit)
        runCurrent()
        assertEquals(setOf(entry.id), model.uiState.value.downloadedIds)
    }

    @Test
    fun cancelledActiveDownloadClearsBusyStateAndCanRetry() = runTest(dispatcher) {
        coEvery { store.download(entry, any()) } coAnswers { CompletableDeferred<Unit>().await() }
        val model = model()
        model.download(entry)
        runCurrent()
        model.cancelDownload(entry.id)
        runCurrent()
        assertTrue(model.uiState.value.downloadingIds.isEmpty())
        assertFalse(entry.id in model.uiState.value.downloadedIds)
        coEvery { store.download(entry, any()) } returns Unit
        model.download(entry)
        runCurrent()
        assertEquals(setOf(entry.id), model.uiState.value.downloadedIds)
        assertFalse(entry.id in model.uiState.value.errors)
    }

    @Test
    fun failedRemovalPreservesDownloadedStateAndCanRetry() = runTest(dispatcher) {
        coEvery { store.downloadedIds() } returns setOf(entry.id)
        coEvery { store.remove(entry) } throws IOException("disk failure")
        val model = model()
        model.remove(entry)
        runCurrent()
        assertEquals(setOf(entry.id), model.uiState.value.downloadedIds)
        assertTrue(model.uiState.value.removingIds.isEmpty())
        assertTrue(entry.id in model.uiState.value.errors)
        coEvery { store.remove(entry) } returns Unit
        model.remove(entry)
        runCurrent()
        assertTrue(model.uiState.value.downloadedIds.isEmpty())
        assertTrue(model.uiState.value.errors.isEmpty())
    }

    @Test
    fun failedDownloadDoesNotExposeExceptionOrPreventRetry() = runTest(dispatcher) {
        coEvery { store.download(entry, any()) } throws IOException("secret-example")
        val model = model()
        model.download(entry)
        runCurrent()
        assertFalse(entry.id in model.uiState.value.downloadedIds)
        assertFalse(model.uiState.value.errors.getValue(entry.id).contains("secret-example"))
        coEvery { store.download(entry, any()) } returns Unit
        model.download(entry)
        runCurrent()
        assertEquals(setOf(entry.id), model.uiState.value.downloadedIds)
    }

    @Test
    fun bothEnableEntryPointsUseTheRegistryAndFeatureGates() = runTest(dispatcher) {
        val settings = mockk<dev.chungjungsoo.gptmobile.data.repository.SettingRepository>(relaxed = true)
        coEvery { settings.getFeatureSettings() } returns dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings()
        var persisted = dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings()
        coEvery { settings.mutateFeatureSettings(any()) } coAnswers {
            persisted = firstArg<(dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings) -> dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings>()(persisted)
            persisted
        }
        val model = MarketplaceViewModel(store, registry, connections, settings = settings, ioDispatcher = dispatcher)
        viewModels.put("marketplace", model)
        model.setEnabled(entry, true)
        runCurrent()
        coVerify { registry.configuration(entry, false) }
        coVerify { registry.setEnabled(entry, true) }
        assertTrue(persisted.isToolPluginEnabled(entry.id))
        assertTrue(persisted.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog.forPackage(entry).id))
        coVerify(exactly = 1) { settings.mutateFeatureSettings(any()) }
    }

    @Test
    fun failedRegistryValidationCannotChangeFeatureGates() = runTest(dispatcher) {
        val settings = mockk<dev.chungjungsoo.gptmobile.data.repository.SettingRepository>(relaxed = true)
        coEvery { registry.configuration(entry, false) } throws IllegalStateException("missing key")
        val model = MarketplaceViewModel(store, registry, connections, settings = settings, ioDispatcher = dispatcher)
        viewModels.put("marketplace", model)
        model.setEnabled(entry, true)
        runCurrent()
        coVerify(exactly = 0) { settings.mutateFeatureSettings(any()) }
        assertTrue(model.uiState.value.changingIds.isEmpty())
    }

    @Test
    fun interruptedRemovalResumesBeforeRecoveringRegistration() = runTest(dispatcher) {
        coEvery { store.downloadedIds() } returns setOf(entry.id)
        coEvery { store.pendingRemovalIds() } returns setOf(entry.id)
        val model = model()
        runCurrent()
        coVerify(exactly = 0) { registry.install(entry) }
        coVerify { registry.uninstall(entry) }
        coVerify { store.finishRemoval(entry) }
        assertTrue(model.uiState.value.downloadedIds.isEmpty())
    }

    @Test
    fun explicitConnectionTestRunsDiscoveryWithoutCallingTools() = runTest(dispatcher) {
        val connection = ToolConnection(
            connectionUid = "conn-1",
            name = "Example",
            alias = "example",
            type = ToolConnectionType.MCP,
            endpointUrl = "https://example.com/mcp",
            authType = "NONE",
            secretRef = null,
            oauthClientId = null
        )
        val resolver = mockk<AgentToolResolver>()
        coEvery { connections.getConnection("conn-1") } returns connection
        coEvery { resolver.discoverMcpTools(connection, forceRefresh = true, awaitCompletion = true) } returns emptyList()
        val model = MarketplaceViewModel(store, registry, connections, agentToolResolver = resolver, ioDispatcher = dispatcher)
        viewModels.put("marketplace", model)

        model.testConnection("conn-1")
        runCurrent()

        val result = model.uiState.value.connectionTests.getValue("conn-1")
        assertTrue(result.connected)
        assertEquals(0, result.toolCount)
        assertTrue(result.message.contains("No tool was executed"))
        assertTrue(model.uiState.value.testingConnectionUids.isEmpty())
        coVerify(exactly = 1) { resolver.discoverMcpTools(connection, forceRefresh = true, awaitCompletion = true) }
    }

    @Test
    fun connectionTestDoesNotExposeServerErrorText() = runTest(dispatcher) {
        val connection = ToolConnection(
            connectionUid = "conn-1",
            name = "Example",
            alias = "example",
            type = ToolConnectionType.MCP,
            endpointUrl = "https://example.com/mcp",
            authType = "NONE",
            secretRef = null,
            oauthClientId = null
        )
        val resolver = mockk<AgentToolResolver>()
        coEvery { connections.getConnection("conn-1") } returns connection
        coEvery { resolver.discoverMcpTools(connection, forceRefresh = true, awaitCompletion = true) } throws IOException("server echoed bearer-secret-123")
        val model = MarketplaceViewModel(store, registry, connections, agentToolResolver = resolver, ioDispatcher = dispatcher)
        viewModels.put("marketplace", model)

        model.testConnection("conn-1")
        runCurrent()

        val result = model.uiState.value.connectionTests.getValue("conn-1")
        assertFalse(result.connected)
        assertFalse(result.message.contains("bearer-secret-123"))
        assertTrue(result.correlationId.isNotBlank())
    }

    @Test
    fun marketplaceConnectionLookupSurvivesRenameUsingPersistedIdentity() {
        val preset = requireNotNull(McpPresetCatalog.findById("airbnb-openbnb"))
        val renamed = ToolConnection(
            connectionUid = "conn-renamed", name = "Vacation Search", alias = "vacation_search", type = ToolConnectionType.MCP,
            endpointUrl = "https://mcp.openbnb.ai/mcp", authType = "OAUTH", secretRef = "vault-ref", oauthClientId = null,
            marketplaceOrigin = "MARKETPLACE", marketplaceProviderId = preset.id, marketplaceInstallationId = "install-1"
        )

        assertEquals(renamed, resolveMarketplaceConnections(preset, listOf(renamed)).single())

        val second = renamed.copy(connectionUid = "conn-second", name = "Vacation Search 2", marketplaceInstallationId = "install-2")
        assertEquals(
            listOf(renamed, second),
            resolveMarketplaceConnections(preset, listOf(second, renamed))
        )
    }

    @Test
    fun legacyMarketplaceLookupRequiresExactHistoricalProviderEndpoint() {
        val preset = requireNotNull(McpPresetCatalog.findById("airbnb-openbnb"))
        val legacy = ToolConnection(
            connectionUid = "legacy",
            name = "Airbnb",
            alias = preset.alias,
            type = ToolConnectionType.MCP,
            endpointUrl = "https://mcp.openbnb.ai/mcp",
            authType = "NONE",
            secretRef = null,
            oauthClientId = null
        )
        val unrelatedManual = legacy.copy(endpointUrl = "https://example.test/mcp")

        assertEquals(listOf(legacy), resolveMarketplaceConnections(preset, listOf(legacy)))
        assertTrue(resolveMarketplaceConnections(preset, listOf(unrelatedManual)).isEmpty())
    }

    private class PausedDispatcher : CoroutineDispatcher() {
        private val actions = ConcurrentLinkedQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            actions.add(block)
        }

        fun runNext(): Boolean = actions.poll()?.let {
            it.run()
            true
        } ?: false
    }
}
