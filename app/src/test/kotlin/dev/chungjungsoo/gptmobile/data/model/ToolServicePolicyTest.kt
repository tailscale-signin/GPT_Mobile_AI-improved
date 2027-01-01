package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.catalog.McpPresetCatalog
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.presentation.ui.setting.PluginPage
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolkitFilter
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolkitSort
import dev.chungjungsoo.gptmobile.presentation.ui.setting.pluginPage
import dev.chungjungsoo.gptmobile.presentation.ui.setting.sortedToolServices
import dev.chungjungsoo.gptmobile.presentation.ui.setting.toolServiceItems
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ultraTeamSummary
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolServicePolicyTest {
    @Test
    fun connectionManagementNeverFallsBackToAnUnrelatedProvider() {
        val github = connection("github", "GitHub", "https://api.github.com", ToolConnectionType.GITHUB)
        val airbnb = connection("bnb", "Airbnb", "https://mcp.openbnb.ai/mcp")
        val news = connection("headlines", "Google News", "https://example.org/news")
        val google = connection("places", "Google Maps", "https://mapstools.googleapis.com/mcp")
        val connections = listOf(github, airbnb, news, google)
        for ((plugin, expected) in listOf(ToolPluginId.GITHUB to github, ToolPluginId.AIRBNB to airbnb, ToolPluginId.NEWS to news, ToolPluginId.GOOGLE_PLACES to google)) {
            assertEquals(listOf(expected), ToolServiceCatalog.connectionsForPlugin(plugin, connections))
        }
        assertTrue(ToolServiceCatalog.connectionsForPlugin(ToolPluginId.AMAZON_SEARCH, connections).isEmpty())
        assertTrue(ToolServiceCatalog.connectionsForPlugin(ToolPluginId.NEWS, listOf(github)).isEmpty())
        assertTrue(ToolServiceCatalog.connectionsForPlugin("connection:deleted", connections).isEmpty())
    }

    @Test
    fun connectionManagementKeepsMultipleConnectionsAndExactRuntimeSelection() {
        val native = connection("native", "GitHub API", "https://api.github.com", ToolConnectionType.GITHUB)
        val remote = connection("remote", "GitHub MCP", "https://api.githubcopilot.com/mcp/")
        val connections = listOf(native, remote)
        assertEquals(connections, ToolServiceCatalog.connectionsForPlugin(ToolPluginId.GITHUB, connections))
        assertEquals(listOf(remote), ToolServiceCatalog.connectionsForPlugin(ToolPluginId.connection(remote.connectionUid), connections))
    }

    @Test
    fun gitMcpUsesGitHubControlsAndFreeSearchUsesWebSearchConnections() {
        val native = connection("native", "GitHub", "https://api.github.com", ToolConnectionType.GITHUB)
        val docs = connection("docs", "Public Docs", "https://private-host.example/mcp").copy(alias = "gitmcp_docs")
        val search = connection("search", "Private Search", "https://private-host.example/search/mcp").copy(alias = "free_search_mcp")
        assertEquals(listOf(native, docs), ToolServiceCatalog.connectionsForPlugin(ToolPluginId.GITHUB, listOf(native, docs, search)))
        assertEquals(listOf(search), ToolServiceCatalog.connectionsForPlugin(ToolPluginId.WEB_SEARCH, listOf(native, docs, search)))
        assertEquals(ToolPluginId.GITHUB, ToolServiceCatalog.forConnection(connection("public", "Public Docs", "https://gitmcp.io/docs")).id)
        assertFalse(ToolServiceCatalog.forConnection(connection("fake", "Public Docs", "https://gitmcp.io.evil.test/docs")).id == ToolPluginId.GITHUB)
    }

    @Test
    fun inAppAirbnbHasNoAccountOrConnectionSetupRequirement() {
        val service = toolServiceItems(emptyList(), emptyMap()).single { it.id == ToolPluginId.AIRBNB }
        assertTrue(service.integrated)
        assertTrue(service.hasPlugin)
        assertTrue(service.requiredFields(emptyMap()).isEmpty())
        val preset = requireNotNull(dev.chungjungsoo.gptmobile.data.catalog.McpPresetCatalog.findById("airbnb-native"))
        assertTrue(preset.isPreinstalled)
        assertEquals("builtin://airbnb", preset.commandOrUrl)
        assertEquals(null, preset.integratedTool)
    }

    @Test
    fun marketplaceHealthAndAmazonRequireExplicitGrantsEvenAfterRestore() {
        val optional = listOf(
            ToolPluginId.HEALTH_CONNECT,
            ToolPluginId.AMAZON_ACCESS,
            ToolPluginId.AMAZON_FREE,
            ToolPluginId.AMAZON_SEARCH,
            "service:jannafta-amazon",
            "service:serpapi-amazon",
            "service:bright-data-amazon"
        )
        for (initial in listOf(AppFeatureSettings(), Json.decodeFromString<AppFeatureSettings>("{}"))) {
            for (id in optional) {
                assertFalse(id, initial.isToolPluginEnabled(id))
                assertFalse(id, initial.isToolPluginSelected("work", id))
                assertFalse(id, initial.isToolPluginEnabledForProfile("work", id))
            }
            val global = initial.withAmazonEnabled(true).withToolPluginEnabled(ToolPluginId.HEALTH_CONNECT, true)
            assertTrue(global.isToolPluginEnabled(ToolPluginId.AMAZON_ACCESS))
            assertTrue(global.isToolPluginEnabled(ToolPluginId.AMAZON_FREE))
            assertFalse(global.isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH))
            assertTrue(global.isToolPluginEnabledForProfile("work", ToolPluginId.AMAZON_FREE))
            for (id in optional - setOf(ToolPluginId.AMAZON_FREE, ToolPluginId.AMAZON_ACCESS)) {
                assertFalse(id, global.isToolPluginEnabledForProfile("work", id))
            }
            val personal = global.withProfileToolPluginEnabled("personal", ToolPluginId.HEALTH_CONNECT, true)
                .withProfileToolPluginEnabled("personal", ToolPluginId.AMAZON_ACCESS, true)
            val paused = personal.withAmazonEnabled(false).withToolPluginEnabled(ToolPluginId.HEALTH_CONNECT, false)
            val restored = Json.decodeFromString<AppFeatureSettings>(Json.encodeToString(paused))
            for (id in optional) assertFalse(id, restored.isToolPluginEnabledForProfile("personal", id))
            val resumed = restored.withAmazonEnabled(true).withToolPluginEnabled(ToolPluginId.HEALTH_CONNECT, true)
            assertTrue(resumed.isToolPluginEnabledForProfile("personal", ToolPluginId.HEALTH_CONNECT))
            assertTrue(resumed.isToolPluginEnabledForProfile("personal", ToolPluginId.AMAZON_ACCESS))
            assertFalse(resumed.isToolPluginEnabledForProfile("personal", ToolPluginId.AMAZON_SEARCH))
            assertTrue(resumed.isToolPluginEnabledForProfile("work", ToolPluginId.AMAZON_ACCESS))
            assertTrue(resumed.isToolPluginEnabledForProfile("work", ToolPluginId.AMAZON_FREE))
            for (id in optional - setOf(ToolPluginId.AMAZON_ACCESS, ToolPluginId.AMAZON_FREE)) {
                assertFalse(id, resumed.isToolPluginEnabledForProfile("work", id))
            }
        }
    }

    @Test
    fun amazonGroupReflectsMatchingLegacyProvidersAndNeverGrantsAccessByItself() {
        val onlyGroup = AppFeatureSettings(toolPluginStates = mapOf(ToolPluginId.AMAZON_ACCESS to true))
        assertFalse(onlyGroup.isToolPluginEnabled(ToolPluginId.AMAZON_ACCESS))
        val old = Json.decodeFromString<AppFeatureSettings>(
            """{"toolPluginStates":{"amazon_search":true},"profileBehavior":{"paid":{"toolPluginStates":{"amazon_search":true}},"free":{"toolPluginStates":{"amazon_free":true}}}}"""
        )
        assertTrue(old.isToolPluginEnabled(ToolPluginId.AMAZON_ACCESS))
        assertTrue(old.isToolPluginEnabledForProfile("paid", ToolPluginId.AMAZON_ACCESS))
        assertFalse(old.isToolPluginEnabledForProfile("free", ToolPluginId.AMAZON_ACCESS))
        val resumed = old.withAmazonEnabled(false).withAmazonEnabled(true)
        assertFalse(resumed.isToolPluginEnabled(ToolPluginId.AMAZON_FREE))
        assertTrue(resumed.isToolPluginEnabledForProfile("paid", ToolPluginId.AMAZON_ACCESS))
        assertFalse(resumed.isToolPluginEnabledForProfile("free", ToolPluginId.AMAZON_ACCESS))
    }

    @Test
    fun nativeAmazonIsSeparateFromPaidServiceAndDefaultsOffForOldSettings() {
        val old = Json.decodeFromString<AppFeatureSettings>("{}")
        assertFalse(old.isToolPluginEnabled(ToolPluginId.AMAZON_FREE))
        assertFalse(old.isToolPluginSelected("one", ToolPluginId.AMAZON_FREE))
        val selected = old.withToolPluginEnabled(ToolPluginId.AMAZON_FREE, true)
            .withProfileToolPluginEnabled("one", ToolPluginId.AMAZON_FREE, true)
        assertTrue(selected.isToolPluginEnabledForProfile("one", ToolPluginId.AMAZON_FREE))
        assertTrue(selected.isToolPluginEnabledForProfile("two", ToolPluginId.AMAZON_FREE))
        assertFalse(selected.isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH))
        assertTrue(ToolServiceCatalog.integrated.any { it.id == ToolPluginId.AMAZON_FREE && it.usesNetwork })
    }

    @Test
    fun amazonRequiresBothGlobalActivationAndProfileOptIn() {
        val defaults = AppFeatureSettings()
        assertFalse(defaults.isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH))
        assertTrue(defaults.isToolPluginEnabled(ToolPluginId.CALCULATOR))
        val active = defaults.withToolPluginEnabled(ToolPluginId.AMAZON_SEARCH, true)
        assertFalse(active.isToolPluginEnabledForProfile("research", ToolPluginId.AMAZON_SEARCH))
        val chosen = active.withProfileToolPluginEnabled("research", ToolPluginId.AMAZON_SEARCH, true)
        assertTrue(chosen.isToolPluginEnabledForProfile("research", ToolPluginId.AMAZON_SEARCH))
        assertFalse(chosen.isToolPluginEnabledForProfile("writing", ToolPluginId.AMAZON_SEARCH))
        val stopped = chosen.withToolPluginEnabled(ToolPluginId.AMAZON_SEARCH, false)
        assertFalse(stopped.isToolPluginEnabledForProfile("research", ToolPluginId.AMAZON_SEARCH))
        assertTrue(stopped.withToolPluginEnabled(ToolPluginId.AMAZON_SEARCH, true).isToolPluginEnabledForProfile("research", ToolPluginId.AMAZON_SEARCH))
    }

    @Test
    fun nativePluginSwitchIsSharedAndKeepsExistingRestrictionsUntilChanged() {
        val id = ToolPluginId.nativeOperation("optional-openstreetmap", "geocode")
        val legacy = AppFeatureSettings(profileBehavior = mapOf("one" to ProfileBehaviorSettings(toolPluginStates = mapOf(id to false))))
        assertFalse(legacy.isToolPluginEnabledForProfile("one", id))
        assertFalse(legacy.isToolPluginEnabledForProfile("two", id))
        val enabled = legacy.withProfileToolPluginEnabled("two", id, true)
        assertTrue(enabled.isToolPluginEnabledForProfile("one", id))
        assertTrue(enabled.isToolPluginEnabledForProfile("new", id))
        assertFalse(enabled.withToolPluginEnabled(id, false).isToolPluginEnabledForProfile("new", id))
    }

    @Test
    fun profileChoicesSurviveSerializationAndDoNotChangeOtherProfiles() {
        val settings = AppFeatureSettings()
            .withProfileToolPluginEnabled("one", ToolPluginId.CALCULATOR, false)
            .withProfileToolPluginEnabled("one", "service:openstreetmap", false)
            .withProfileToolPluginEnabled("two", ToolPluginId.AMAZON_SEARCH, true)
        val restored = Json.decodeFromString<AppFeatureSettings>(Json.encodeToString(settings))
        assertFalse(restored.isToolPluginEnabledForProfile("one", ToolPluginId.CALCULATOR))
        assertFalse(restored.isToolPluginEnabledForProfile("two", ToolPluginId.CALCULATOR))
        assertFalse(restored.isToolPluginEnabledForProfile("one", "service:openstreetmap"))
        assertFalse(restored.isToolPluginEnabledForProfile("two", "service:openstreetmap"))
        assertFalse(restored.isToolPluginEnabledForProfile("two", ToolPluginId.AMAZON_SEARCH))
        assertFalse(Json.decodeFromString<AppFeatureSettings>("{}").isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH))
    }

    @Test
    fun knownProviderConnectionsShareAServiceWithoutLosingTheirIdentity() {
        val native = connection("native", "GitHub API", "https://api.github.com", ToolConnectionType.GITHUB)
        val remote = connection("remote", "GitHub Official", "https://api.githubcopilot.com/mcp/")
        assertEquals(ToolPluginId.GITHUB, ToolServiceCatalog.forConnection(native).id)
        assertEquals(ToolServiceCatalog.forConnection(native).id, ToolServiceCatalog.forConnection(remote).id)
        val nominatim = connection("geocoding", "Nominatim", "https://maps.example/geocode")
        val overpass = connection("restrooms", "OpenStreetMap Restrooms", "https://maps.example/restrooms")
        assertEquals("service:openstreetmap", ToolServiceCatalog.forConnection(nominatim).id)
        assertEquals(ToolServiceCatalog.forConnection(nominatim).id, ToolServiceCatalog.forConnection(overpass).id)
        assertFalse(nominatim.connectionUid == overpass.connectionUid)
        // Unrelated servers behind one private host must stay independently controllable.
        val first = connection("files", "File Service", "http://localhost:8102/mcp")
        val second = connection("memory", "Memory Service", "http://localhost:8103/mcp")
        assertFalse(ToolServiceCatalog.forConnection(first).id == ToolServiceCatalog.forConnection(second).id)
    }

    @Test
    fun marketplaceConnectionGroupingUsesStableProviderIdAfterDisplayEdits() {
        val savedFromMarketplace = connection("marketplace-install", "Renamed integration", "https://private-host.example/mcp")
            .copy(marketplaceOrigin = "MARKETPLACE", marketplaceProviderId = "searxng-mcp", marketplaceInstallationId = "install-1")
        val renamed = savedFromMarketplace.copy(name = "My research server", alias = "my_research", endpointUrl = "https://another-host.example/mcp")

        assertEquals("service:searxng-mcp", ToolServiceCatalog.forConnection(savedFromMarketplace).id)
        assertEquals(ToolServiceCatalog.forConnection(savedFromMarketplace).id, ToolServiceCatalog.forConnection(renamed).id)
        assertEquals("install-1", renamed.marketplaceInstallationId)
    }

    @Test
    fun savedGroupSwitchesRestrictProvidersWithoutAddingPluginEntries() {
        val saved = Json.decodeFromString<AppFeatureSettings>(
            """{"toolPluginStates":{"web_sources":false,"web_search":true,"amazon_access":false,"amazon_free":true}}"""
        )
        assertFalse(saved.isToolPluginEnabled(ToolPluginId.WEB_SEARCH))
        assertFalse(saved.isToolPluginEnabled(ToolPluginId.AMAZON_FREE))
        assertTrue(saved.withToolPluginEnabled(ToolPluginId.WEB_ACCESS, true).isToolPluginEnabled(ToolPluginId.WEB_SEARCH))
        assertTrue(saved.withAmazonEnabled(true).isToolPluginEnabled(ToolPluginId.AMAZON_FREE))
        assertTrue(ToolServiceCatalog.integrated.none { it.id == ToolPluginId.WEB_ACCESS || it.id == ToolPluginId.AMAZON_ACCESS })
    }

    @Test
    fun pauseAndRestorePreserveAllLegacyWebChoicesAndProfileRestrictions() {
        val members = listOf(ToolPluginId.WEB_SEARCH, ToolPluginId.READ_URL, ToolPluginId.CRAWLERS)
        for (global in 0..7) {
            for (profile in 0..7) {
                val original = members.foldIndexed(AppFeatureSettings()) { index, settings, id ->
                    settings.withToolPluginEnabled(id, global and (1 shl index) != 0)
                        .withProfileToolPluginEnabled("work", id, profile and (1 shl index) != 0)
                }
                val paused = original.withToolPluginEnabled(ToolPluginId.WEB_ACCESS, false)
                assertTrue(members.none { paused.isToolPluginEnabledForProfile("work", it) })
                assertTrue(paused.isToolPluginEnabledForProfile("work", ToolPluginId.CALCULATOR))
                val resumed = Json.decodeFromString<AppFeatureSettings>(Json.encodeToString(paused))
                    .withToolPluginEnabled(ToolPluginId.WEB_ACCESS, true)
                assertEquals(original.profileBehavior, resumed.profileBehavior)
                members.forEachIndexed { index, id ->
                    assertEquals(original.isToolPluginEnabled(id), resumed.isToolPluginEnabledForProfile("work", id))
                    assertEquals(resumed.isToolPluginEnabledForProfile("work", id), resumed.isToolPluginEnabledForProfile("other", id))
                }
            }
        }
    }

    @Test
    fun webPauseLeavesPrivateSearchAndDelegationAlone() {
        val paused = AppFeatureSettings().withToolPluginEnabled(ToolPluginId.WEB_ACCESS, false)
        val privateProviders = listOf("graphiti-memory", "mem0-hosted", "supermemory", "clawmem", "uteke", "pearls", "smart-connections-mcp", "cloudflare", "builtin-model-delegation")
        for (id in privateProviders) {
            val preset = requireNotNull(McpPresetCatalog.findById(id))
            val item = connection(id, "Renamed", "https://private.example/mcp").copy(
                marketplaceOrigin = "MARKETPLACE",
                marketplaceProviderId = id,
                approvedReadTools = "search"
            )
            assertFalse(id, ToolServiceCatalog.isSearchPreset(preset))
            assertFalse(id, ToolServiceCatalog.isWebConnection(item))
            assertTrue(id, paused.isToolPluginEnabled("service:$id"))
        }
        assertFalse(paused.isToolPluginEnabled("service:searxng-mcp"))
        assertTrue(ToolServiceCatalog.isWebConnection(connection("custom", "Reader", "https://public.example").copy(approvedReadTools = "crawl")))
    }

    @Test
    fun allSearchProvidersAndLegacyNamesHaveOneDestination() {
        val sources = listOf(
            connection("brave", "Desktop", "https://example.org", ToolConnectionType.BRAVE),
            connection("custom", "Custom", "https://sample.org").copy(approvedReadTools = "read_url"),
            connection("jan", "Shop", "https://shop.example").copy(marketplaceOrigin = "MARKETPLACE", marketplaceProviderId = "jannafta-amazon")
        )
        val services = toolServiceItems(sources, emptyMap())
        fun page(uid: String) = services.single { it.connections.any { c -> c.connectionUid == uid } }.pluginPage()
        assertEquals(PluginPage.SEARCH, page("brave"))
        assertEquals(PluginPage.SEARCH, page("custom"))
        assertEquals(PluginPage.AMAZON, page("jan"))
        for ((alias, destination) in listOf("Web Pages" to PluginPage.SEARCH, "Web Intelligence" to PluginPage.SEARCH, "Amazon Research Free" to PluginPage.AMAZON, "Amazon Search" to PluginPage.AMAZON)) {
            val results = sortedToolServices(services, alias, ToolkitFilter.ALL, ToolkitSort.NAME, { true }, { false })
            assertEquals(setOf(destination), results.map { it.pluginPage() }.toSet())
        }
        assertFalse(services.any { it.id == ToolPluginId.MODEL_DELEGATION })
    }

    @Test
    fun amazonControlSeparatesFreeLookupFromPermissionToSpend() {
        val first = AppFeatureSettings().withAmazonEnabled(true)
        assertTrue(first.isToolPluginEnabledForProfile("shop", ToolPluginId.AMAZON_FREE))
        val selected = first.withProfileToolPluginEnabled("shop", ToolPluginId.AMAZON_ACCESS, true)
        assertTrue(selected.isToolPluginEnabledForProfile("shop", ToolPluginId.AMAZON_FREE))
        val automatic = selected.withAmazonMethod(true)
        assertFalse(automatic.isToolPluginEnabledForProfile("shop", ToolPluginId.AMAZON_SEARCH))
        val paid = automatic.withProfileToolPluginEnabled("shop", ToolPluginId.AMAZON_SEARCH, true)
        assertTrue(paid.isToolPluginEnabledForProfile("shop", ToolPluginId.AMAZON_SEARCH))
        assertFalse(paid.withAmazonMethod(false).isToolPluginEnabledForProfile("shop", ToolPluginId.AMAZON_SEARCH))
        val paused = paid.withAmazonEnabled(false)
        val profilePaused = paid.withProfileToolPluginEnabled("shop", ToolPluginId.AMAZON_ACCESS, false)
        for (id in listOf(ToolPluginId.AMAZON_FREE, ToolPluginId.AMAZON_SEARCH)) {
            assertFalse(paused.isToolPluginEnabledForProfile("shop", id))
            assertFalse(profilePaused.isToolPluginEnabledForProfile("shop", id))
            assertTrue(paused.withAmazonEnabled(true).isToolPluginEnabledForProfile("shop", id))
            assertEquals(id == ToolPluginId.AMAZON_FREE, paid.isToolPluginEnabledForProfile("unrelated", id))
        }
    }

    @Test
    fun ultraSummaryReflectsLivePermissionsWithoutMutatingAssignments() {
        val team = AppFeatureSettings(delegation = ModelDelegationSettings(enabled = true))
        assertTrue(ultraTeamSummary(team).contains("participating AI profile"))
        val ready = team.copy(profileBehavior = mapOf("writer" to ProfileBehaviorSettings(delegationEnabled = true)))
        assertTrue(ultraTeamSummary(ready).contains("Local helpers only"))
        assertTrue(ultraTeamSummary(ready.copy(delegation = ready.delegation.withRemoteWorkersAllowed(true))).contains("Remote helpers permitted"))
        assertTrue(ultraTeamSummary(ready.withToolPluginEnabled(ToolPluginId.MODEL_DELEGATION, false)).contains("paused"))
    }

    private fun connection(uid: String, name: String, endpoint: String, type: String = ToolConnectionType.MCP) = ToolConnection(
        connectionUid = uid,
        name = name,
        alias = uid,
        type = type,
        endpointUrl = endpoint,
        authType = ToolConnectionAuthType.NONE,
        secretRef = null,
        oauthClientId = null
    )
}
