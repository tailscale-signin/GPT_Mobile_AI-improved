package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.catalog.freeMcpPresets
import dev.chungjungsoo.gptmobile.data.database.dao.AgentToolBindingWithConnection
import dev.chungjungsoo.gptmobile.data.database.entity.AgentToolBinding
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceRegistry
import dev.chungjungsoo.gptmobile.data.marketplace.NativePluginInstallation
import dev.chungjungsoo.gptmobile.data.marketplace.PublicCatalogAdapter
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.gateway.PairedMarketplaceSync
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairedGatewayToolsTest {
    private val profile = PlatformV2(uid = "p", name = "PC", apiUrl = "https://pc.example/v1", model = "local")
    private val settings = AppFeatureSettings()
    private val native = mapOf("optional-polyhaven" to NativePluginInstallation(enabled = true, dailyLimit = 7, maxResults = 3))
    private val preset = freeMcpPresets.single { it.id == "artnap" }
    private val connection = ToolConnection(
        connectionUid = "art",
        name = "My art connection",
        alias = preset.alias,
        type = ToolConnectionType.MCP,
        endpointUrl = preset.defaultEndpoint,
        authType = ToolConnectionAuthType.NONE,
        secretRef = null,
        oauthClientId = null,
        marketplaceOrigin = "MARKETPLACE",
        marketplaceProviderId = preset.id,
        marketplaceInstallationId = "install-art"
    )
    private val grant = AgentToolBinding("binding", profile.uid, connection.connectionUid, "list_museums")

    @Test
    fun queuedChatOverridesPreserveGrantsButProfileChangesBlockThem() = runBlocking {
        val saved = mockk<SettingRepository>()
        val registry = mockk<NativeMarketplaceRegistry>()
        val tools = mockk<ToolConnectionRepository>()
        val sync = mockk<PairedMarketplaceSync>()
        var current = profile
        coEvery { saved.fetchPlatformV2s() } answers { listOf(current) }
        coEvery { saved.getFeatureSettings() } returns settings
        coEvery { registry.load() } returns native
        coEvery { tools.listBindingsWithConnections(profile.uid) } returns emptyList()
        coEvery { sync.availableSelection(profile.uid, any()) } answers { secondArg() }
        val resolver = AgentToolResolver(
            toolConnectionRepository = tools,
            settingRepository = saved,
            secretVault = mockk(),
            networkClient = mockk(),
            mcpClientManager = mockk(),
            mcpOAuthCoordinator = mockk(),
            deviceLocationTool = mockk(),
            nativeMarketplaceRegistry = registry,
            pairedMarketplace = { sync }
        )
        val chat = ChatMcpToolConfig(reasoning = true)
        val selected = profile.copy(model = "other", reasoning = true)
        val expected = Json.parseToJsonElement("""{"polyhaven":{"tools":["assets"],"maxResults":3,"dailyLimit":7}}""")
        assertEquals(expected, resolver.pairedSelection(selected, chat))
        current = profile.copy(apiUrl = "https://another.example/v1")
        assertNull(resolver.pairedSelection(selected, chat))
        current = profile.copy(enabled = false)
        assertNull(resolver.pairedSelection(selected, chat))
        current = profile.copy(disableRemoteTools = true)
        assertNull(resolver.pairedSelection(selected, chat))
        coVerify(exactly = 1) { sync.availableSelection(profile.uid, any()) }

        current = profile
        coEvery { sync.availableSelection(profile.uid, any()) } answers {
            current = profile.copy(disableAllTools = true)
            secondArg()
        }
        assertNull(resolver.pairedSelection(selected, chat))
        coVerify(exactly = 2) { sync.availableSelection(profile.uid, any()) }
    }

    @Test
    fun rememberedRouteIsSpecificToTheProfileAndEndpoint() {
        val key = gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl)
        val saved = settings.copy(gatewayVerifiedConnections = mapOf(key to "owner"))
        assertFalse(profile.ownsMarketplaceRoute(settings))
        assertTrue(profile.ownsMarketplaceRoute(saved))
        assertTrue(profile.ownsMarketplaceRoute(settings.copy(gatewayExclusiveConnections = setOf(key))))
        assertFalse(profile.copy(uid = "other").ownsMarketplaceRoute(saved))
        assertFalse(profile.copy(apiUrl = "https://another.example/v1").ownsMarketplaceRoute(saved))
    }

    @Test
    fun nativeLimitsAndAllPermissionLayersApply() {
        fun select(
            platform: PlatformV2 = profile,
            features: AppFeatureSettings = settings,
            chat: ChatMcpToolConfig? = null,
            entries: Map<String, NativePluginInstallation> = native
        ) = gatewayMarketplaceSelection(platform, features, chat, entries, emptyList())
        assertEquals(Json.parseToJsonElement("""{"polyhaven":{"tools":["assets"],"maxResults":3,"dailyLimit":7}}"""), select())
        val all = PublicCatalogAdapter.entries.associate { "optional-${it.provider}" to NativePluginInstallation(enabled = true) }
        assertEquals(10, select(entries = all)?.size)
        assertEquals(2, select(chat = ChatMcpToolConfig(maxTools = 2), entries = all)?.size)
        assertNull(select(platform = profile.copy(disableRemoteTools = true)))
        assertNull(select(platform = profile.copy(disableAllTools = true)))
        assertNull(select(chat = ChatMcpToolConfig(maxToolCalls = 0)))
        assertNull(select(chat = ChatMcpToolConfig(disabledToolIds = setOf("assets"))))
        assertNull(select(features = settings.withProfileToolPluginEnabled("p", "optional-polyhaven", false)))
        assertNull(select(features = settings.withToolPluginEnabled(ToolPluginId.nativeOperation("optional-polyhaven", "assets"), false)))
        assertNull(select(entries = native.mapValues { it.value.copy(enabled = false) }))
        assertNull(select(entries = native.mapValues { it.value.copy(disabledOperations = setOf("assets")) }))
    }

    @Test
    fun onlyExactPreviouslyGrantedReadsAreIncludedWithoutCredentialsOrUrls() {
        val approved = connection.copy(approvedReadTools = "list_museums")
        fun select(
            saved: ToolConnection = approved,
            binding: AgentToolBinding = grant,
            features: AppFeatureSettings = settings,
            chat: ChatMcpToolConfig? = null
        ) = gatewayMarketplaceSelection(profile, features, chat, emptyMap(), listOf(AgentToolBindingWithConnection(binding, saved)))
        assertEquals(Json.parseToJsonElement("""{"artnap":{"tools":["list_museums"]}}"""), select())
        assertNull(select(saved = connection))
        assertNull(select(saved = approved.copy(secretRef = "secret")))
        assertNull(select(binding = grant.copy(profileUid = "not-p")))
        assertNull(select(binding = grant.copy(connectionUid = "unknown")))
        assertNull(select(binding = grant.copy(toolName = "other")))
        assertNull(select(features = settings.copy(remoteMcpConnections = false)))
        assertNull(select(features = settings.withToolPluginEnabled(ToolPluginId.connection("art"), false)))
        assertNull(select(chat = ChatMcpToolConfig(disabledToolIds = setOf("art"))))
    }
}
