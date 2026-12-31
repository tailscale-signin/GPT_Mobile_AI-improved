package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.catalog.freeMcpPresets
import dev.chungjungsoo.gptmobile.data.database.entity.AgentToolBinding
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.marketplace.NativePluginInstallation
import dev.chungjungsoo.gptmobile.data.marketplace.PublicCatalogAdapter
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairedMarketplaceSyncTest {
    private val owner = gatewayControlDigest("installation|paired:device")
    private val native = PublicCatalogAdapter.entries.associate { "optional-${it.provider}" to NativePluginInstallation() }
    private val mcp = freeMcpPresets.map { preset ->
        ToolConnection(
            connectionUid = "connection-${preset.id}",
            name = "Renamed connection",
            alias = preset.alias,
            type = ToolConnectionType.MCP,
            endpointUrl = preset.defaultEndpoint,
            authType = ToolConnectionAuthType.NONE,
            secretRef = null,
            oauthClientId = null,
            marketplaceOrigin = "MARKETPLACE",
            marketplaceProviderId = preset.id,
            marketplaceInstallationId = "install-${preset.id}"
        )
    }

    @Test
    fun allPublicProvidersInstallDisabledThenFollowExplicitChoicesWithoutProfileGrants() = runTest {
        val settings = AppFeatureSettings()
        assertTrue(pairedMarketplaceTargets(emptyMap(), emptyList(), settings).isEmpty())
        val added = pairedMarketplaceTargets(native, mcp, settings)
        assertEquals(26, added.size)
        assertEquals(10, added.count { !it.value })
        assertEquals(freeMcpPresets.map { "paired.${it.id}" }.toSet(), added.filterValues { it }.keys)
        val gateway = Pc(added.keys)
        assertTrue(reconcilePairedPlugins(added, owner, gateway::exchange))
        assertEquals(26, gateway.commands.count { it.action == "install" })
        assertEquals(16, gateway.commands.count { it.action == "enable" })
        assertTrue(gateway.commands.all { it.managedBy == owner && "https:" !in it.encode() && "Renamed" !in it.encode() })

        val active = pairedMarketplaceTargets(native.mapValues { it.value.copy(enabled = true) }, mcp, settings)
        assertTrue(reconcilePairedPlugins(active, owner, gateway::exchange))
        assertTrue(gateway.rows.values.all { it.state == "enabled" })
        val paused = active.mapValues { false }
        assertTrue(reconcilePairedPlugins(paused, owner, gateway::exchange))
        assertEquals(26, gateway.commands.count { it.action == "disable" })
        assertTrue(reconcilePairedPlugins(emptyMap(), owner, gateway::exchange))
        assertEquals(26, gateway.commands.count { it.action == "remove" })
        assertTrue(gateway.rows.values.all { it.state == "available" && it.managedBy == null })
        assertTrue(settings.profileBehavior.isEmpty())
        assertFalse(settings.isToolPluginEnabled(ToolPluginId.AMAZON_ACCESS))
        assertFalse(settings.isToolPluginEnabled(ToolPluginId.HEALTH_CONNECT))
    }

    @Test
    fun manualPrivateEditedAndAuthenticatedConnectionsNeverQualify() {
        val original = mcp.first()
        assertEquals(original.marketplaceProviderId, pairedProvider(original))
        listOf(
            original.copy(marketplaceOrigin = "MANUAL"),
            original.copy(type = ToolConnectionType.BRAVE),
            original.copy(endpointUrl = "https://internal.example/private"),
            original.copy(endpointUrl = "${original.endpointUrl}?key=secret"),
            original.copy(allowCleartext = true),
            original.copy(secretRef = "private"),
            original.copy(oauthClientId = "private"),
            original.copy(authType = ToolConnectionAuthType.BEARER),
            original.copy(marketplaceProviderId = "builtin-amazon"),
            original.copy(alias = "deep_research")
        ).forEach { assertNull(pairedProvider(it)) }
        assertTrue(pairedMarketplaceTargets(mapOf("optional-other" to NativePluginInstallation(enabled = true)), emptyList(), AppFeatureSettings()).isEmpty())
    }

    @Test
    fun providerPreferencesStayDistinctFromConnectionAndProfileGrants() {
        val first = mcp.first()
        val second = first.copy(connectionUid = "second")
        val id = "paired.${pairedProvider(first)}"
        val service = "service:${pairedProvider(first)}"
        fun active(features: AppFeatureSettings, profile: String? = null) =
            pairedMarketplaceTargets(emptyMap(), listOf(first, second), features, profile).getValue(id)
        val paused = AppFeatureSettings().withToolPluginEnabled(ToolPluginId.connection(first.connectionUid), false)
        assertTrue(active(paused))
        assertFalse(active(paused.withToolPluginEnabled(ToolPluginId.connection(second.connectionUid), false)))
        assertFalse(active(paused.copy(remoteMcpConnections = false)))
        assertFalse(active(paused.withToolPluginEnabled(service, false)))
        val denied = paused.withProfileToolPluginEnabled("chat", service, false)
        assertFalse(active(denied))
        assertFalse(active(denied, "chat"))
        assertFalse(active(denied, "other"))
    }

    @Test
    fun discoveryIsSeparateFromAnExactEnabledProfileToolBinding() {
        val connection = mcp.single { it.marketplaceProviderId == "meteostat" }
        val binding = AgentToolBinding(bindingUid = "grant", profileUid = "chat", connectionUid = connection.connectionUid, toolName = "find_stations")
        val input = """{"name":"find_stations","arguments":{},"expected":{}}"""
        fun allowed(
            value: String = input,
            saved: ToolConnection = connection,
            grants: List<AgentToolBinding> = listOf(binding),
            settings: AppFeatureSettings = AppFeatureSettings()
        ) = pairedMcpAllowed("chat", "meteostat", value, listOf(saved), grants, settings)

        assertTrue(allowed())
        assertTrue(allowed("""{"action":"discover","names":["find_stations"]}""", grants = emptyList()))
        assertFalse(allowed("""{"action":"discover","names":[],"arguments":{}}"""))
        assertFalse(allowed(grants = emptyList()))
        assertFalse(allowed(grants = listOf(binding.copy(profileUid = "other"))))
        assertFalse(allowed(grants = listOf(binding.copy(connectionUid = "another-connection"))))
        assertFalse(allowed(grants = listOf(binding.copy(toolName = "get_station"))))
        assertFalse(allowed(saved = connection.copy(authType = ToolConnectionAuthType.OAUTH)))
        assertFalse(allowed(settings = AppFeatureSettings().withProfileToolPluginEnabled("chat", "service:meteostat", false)))
        assertFalse(allowed(settings = AppFeatureSettings().withToolPluginEnabled(ToolPluginId.connection(connection.connectionUid), false)))
    }

    @Test
    fun reconnectReadsBackLostInstallAndUsesLatestLocalState() = runTest {
        val id = "paired.meteostat"
        val gateway = Pc(setOf(id))
        val active = mapOf(id to true)
        val interrupted = runCatching {
            reconcilePairedPlugins(active, owner) { request ->
                val catalog = gateway.exchange(request)
                if (request != null) throw IOException("Reply lost")
                catalog
            }
        }
        assertTrue(interrupted.exceptionOrNull() is IOException)
        assertEquals("disabled", gateway.rows.getValue(id).state)
        assertTrue(reconcilePairedPlugins(mapOf(id to false), owner, gateway::exchange))
        assertTrue(reconcilePairedPlugins(active, owner, gateway::exchange))
        assertEquals(listOf("install", "enable"), gateway.commands.map { it.action })
        assertEquals(3, gateway.reads)
    }

    @Test
    fun newGatewayLinksOnlyEligibleOffersAndReadsBackLostAcknowledgements() = runTest {
        val offer = "paired.meteostat"
        val fresh = "paired.artnap"
        val missingGrant = "paired.polyhaven"
        val desired = mapOf(offer to true, fresh to true, missingGrant to true)
        val gateway = Pc(desired.keys)
        for (id in listOf(offer, missingGrant)) {
            gateway.rows[id] = gateway.rows.getValue(id).copy(state = "enabled", canLink = true)
        }
        val interrupted = runCatching {
            reconcilePairedPlugins(desired, owner, setOf(offer, fresh)) { command ->
                val catalog = gateway.exchange(command)
                if (command != null) throw IOException("Reply lost")
                catalog
            }
        }
        assertTrue(interrupted.exceptionOrNull() is IOException)
        assertEquals(owner, gateway.rows.getValue(offer).managedBy)
        assertFalse(reconcilePairedPlugins(desired, owner, setOf(offer, fresh), gateway::exchange))
        assertTrue(gateway.rows.getValue(missingGrant).canLink)
        assertEquals(listOf(offer, fresh), gateway.commands.map { it.id })
        assertTrue(gateway.commands.all { it.action == "install_enable" && it.managedBy == owner })
        assertTrue(reconcilePairedPlugins(desired, owner, desired.keys, gateway::exchange))
        assertEquals(3, gateway.commands.size)
        assertTrue(gateway.rows.values.all { it.managedBy == owner && it.state == "enabled" })
    }

    @Test
    fun connectedManualChoicesAndProfileRestrictionsAreNotTransportFailures() = runTest {
        val id = "paired.polyhaven"
        val gateway = Pc(setOf(id))
        val desired = mapOf(id to true)
        val manual = gateway.rows.getValue(id).copy(state = "enabled")
        gateway.rows[id] = manual
        assertEquals(GatewaySyncResult.MANAGED_ELSEWHERE, reconcilePluginState(desired, owner, setOf(id), gateway::exchange))
        gateway.rows[id] = manual.copy(managedBy = "b".repeat(64))
        assertEquals(GatewaySyncResult.MANAGED_ELSEWHERE, reconcilePluginState(desired, owner, setOf(id), gateway::exchange))
        gateway.rows[id] = manual.copy(canLink = true)
        assertEquals(GatewaySyncResult.PROFILE_ACCESS, reconcilePluginState(desired, owner, emptySet(), gateway::exchange))
        assertEquals(GatewaySyncResult.PENDING, reconcilePluginState(desired + ("paired.artnap" to true), owner, emptySet(), gateway::exchange))
        assertTrue(gateway.commands.isEmpty())
        assertEquals(GatewaySyncResult.SYNCED, reconcilePluginState(desired, owner, setOf(id), gateway::exchange))
        assertEquals(listOf("install_enable"), gateway.commands.map { it.action })
    }

    @Test
    fun manualPcRemovalPersistsAcrossReconnectAndDoesNotBlockOtherInstalls() = runTest {
        val removed = "paired.meteostat"
        val fresh = "paired.artnap"
        val desired = mapOf(removed to true, fresh to true)
        val gateway = Pc(desired.keys)
        gateway.rows[removed] = gateway.rows.getValue(removed).copy(skipAutoInstall = true)
        repeat(2) {
            assertTrue(reconcilePairedPlugins(desired, owner, desired.keys, gateway::exchange))
            assertTrue(gateway.rows.getValue(removed).skipAutoInstall)
        }
        assertTrue(reconcilePairedPlugins(desired, owner, gateway::exchange))
        assertEquals(listOf(fresh), gateway.commands.map { it.id })
        gateway.rows[removed] = gateway.rows.getValue(removed).copy(skipAutoInstall = false, state = "enabled", canLink = true)
        assertTrue(reconcilePairedPlugins(desired, owner, desired.keys, gateway::exchange))
        assertEquals(listOf(fresh, removed), gateway.commands.map { it.id })
        assertEquals(owner, gateway.rows.getValue(removed).managedBy)
    }

    @Test
    fun aDesktopInstallBetweenReadAndWriteCannotBeClaimedWithoutProfileAccess() = runTest {
        val id = "paired.meteostat"
        val gateway = Pc(setOf(id))
        val interrupted = runCatching {
            reconcilePairedPlugins(mapOf(id to true), owner, emptySet()) { command ->
                if (command != null) {
                    assertEquals("install", command.action)
                    throw GatewayPluginFailure(409)
                }
                gateway.exchange(null)
            }
        }
        assertTrue(interrupted.exceptionOrNull() is GatewayPluginFailure)
        assertEquals(1, gateway.reads)
    }

    @Test
    fun newGatewayKeepsManualAndDisabledToolsOutsideAutomaticManagement() = runTest {
        val id = "paired.meteostat"
        val gateway = Pc(setOf(id))
        for (state in listOf("enabled", "disabled")) {
            gateway.rows[id] = gateway.rows.getValue(id).copy(state = state)
            assertFalse(reconcilePairedPlugins(mapOf(id to true), owner, setOf(id), gateway::exchange))
        }
        gateway.rows[id] = gateway.rows.getValue(id).copy(state = "enabled", canLink = true)
        assertFalse(reconcilePairedPlugins(mapOf(id to false), owner, setOf(id), gateway::exchange))
        assertFalse(reconcilePairedPlugins(mapOf(id to true), owner, gateway::exchange))
        assertTrue(gateway.commands.isEmpty())
    }

    @Test
    fun aManualInstallAnotherOwnerAndAnOlderGatewayRemainUntouched() = runTest {
        val id = "paired.meteostat"
        val gateway = Pc(setOf(id))
        for (manager in listOf(null, "b".repeat(64))) {
            gateway.rows[id] = gateway.rows.getValue(id).copy(state = "enabled", managedBy = manager)
            assertFalse(reconcilePairedPlugins(mapOf(id to false), owner, gateway::exchange))
            assertTrue(reconcilePairedPlugins(emptyMap(), owner, gateway::exchange))
        }
        assertFalse(reconcilePairedPlugins(mapOf("paired.artnap" to true), owner, gateway::exchange))
        assertTrue(gateway.commands.isEmpty())
    }

    @Test
    fun oneManualOrUnsupportedEntryDoesNotBlockOtherGrantedOperations() {
        val managed = GatewayPlugin("paired.artnap", "Art", "", "Public", "", "enabled", owner, listOf("list_museums"))
        val manual = managed.copy(id = "paired.meteostat", managedBy = null)
        val grants = Json.decodeFromString<JsonObject>(
            """{"artnap":{"tools":["list_museums","other"]},"meteostat":{"tools":["find_stations"]}}"""
        )
        val catalog = GatewayPluginCatalog(1, listOf(managed, manual), emptyList())
        assertEquals(Json.parseToJsonElement("""{"artnap":{"tools":["list_museums"]}}"""), catalog.confirmedSelection(owner, grants))
        assertNull(catalog.confirmedSelection("b".repeat(64), grants))
        assertNull(catalog.copy(plugins = listOf(managed.copy(state = "disabled"))).confirmedSelection(owner, grants))
    }

    @Test
    fun interruptedRemovalBlocksQueuedReadsAndSetupButKeepsOtherGrants() = runTest {
        val assets = GatewayPlugin("paired.polyhaven", "Assets", "", "Public", "", "enabled", owner, listOf("assets"))
        val materials = assets.copy(id = "paired.ambientcg")
        val art = assets.copy(id = "paired.artnap", reviewed = listOf("list_museums"))
        val grants = Json.decodeFromString<JsonObject>(
            """{"polyhaven":{"tools":["assets"]},"ambientcg":{"tools":["assets"],"dailyLimit":3},"artnap":{"tools":["list_museums"]}}"""
        )
        for (plugin in listOf(assets, assets.copy(state = "available", managedBy = null, reviewed = emptyList()))) {
            val catalog = GatewayPluginCatalog(1, listOf(plugin, materials, art), emptyList())
            val selected = catalog.resolvePairedSelection(owner, grants, true, { setOf("optional-polyhaven") }) {
                error("A pending removal should not trigger setup")
            }
            assertEquals(JsonObject(grants - "polyhaven"), selected)
        }
    }

    @Test
    fun removalDuringSetupOverridesAnEnabledPcReceipt() = runTest {
        val offer = GatewayPlugin("paired.polyhaven", "Assets", "", "Public", "", "enabled", canLink = true)
        val catalog = GatewayPluginCatalog(1, listOf(offer), emptyList())
        val grants = Json.decodeFromString<JsonObject>("""{"polyhaven":{"tools":["assets"]}}""")
        var removing = emptySet<String>()
        val selected = catalog.resolvePairedSelection(owner, grants, true, { removing }) {
            removing = setOf("optional-polyhaven")
            catalog.copy(plugins = listOf(offer.copy(canLink = false, managedBy = owner, reviewed = listOf("assets"))))
        }
        assertTrue(removing.isNotEmpty())
        assertNull(selected)
    }

    @Test
    fun immutableOrUnsupportedChatGrantsKeepOtherReadsWithoutAnotherSync() = runTest {
        val art = GatewayPlugin("paired.artnap", "Art", "", "Public", "", "enabled", owner, listOf("list_museums"))
        val weather = GatewayPlugin("paired.meteostat", "Weather", "", "Public", "", "enabled")
        val unrelated = weather.copy(id = "paired.polyhaven", state = "available")
        val grants = Json.decodeFromString<JsonObject>(
            """{"artnap":{"tools":["list_museums","unsupported"],"dailyLimit":4},"meteostat":{"tools":["find_stations"]}}"""
        )
        val expected = Json.parseToJsonElement("""{"artnap":{"tools":["list_museums"],"dailyLimit":4}}""")
        for (row in listOf(
            null,
            weather,
            weather.copy(state = "disabled"),
            weather.copy(managedBy = "b".repeat(64)),
            weather.copy(state = "disabled", managedBy = "b".repeat(64)),
            weather.copy(state = "available", skipAutoInstall = true),
            weather.copy(managedBy = owner, reviewed = listOf("other")),
            weather.copy(state = "disabled", managedBy = owner),
            weather.copy(state = "disabled", managedBy = owner, reviewed = listOf("other"))
        )) {
            val catalog = GatewayPluginCatalog(1, listOfNotNull(art, unrelated, row), emptyList())
            val selected = catalog.resolvePairedSelection(owner, grants, offersInstallAndEnable = true) {
                error("No setup or extra confirmation is possible for $row")
            }
            assertEquals(expected, selected)
        }
        val legacy = GatewayPluginCatalog(1, listOf(weather.copy(canLink = true)), emptyList())
        assertNull(legacy.resolvePairedSelection(owner, grants, offersInstallAndEnable = false) { error("Linking is unsupported") })
    }

    @Test
    fun mutableChatGrantsRefreshOnceAndUseOnlyTheNewOwnerReceipt() = runTest {
        val art = GatewayPlugin("paired.artnap", "Art", "", "Public", "", "enabled", owner, listOf("list_museums"))
        val weather = GatewayPlugin("paired.meteostat", "Weather", "", "Public", "", "enabled")
        val grants = Json.decodeFromString<JsonObject>(
            """{"artnap":{"tools":["list_museums"]},"meteostat":{"tools":["find_stations","unsupported"]}}"""
        )
        for (row in listOf(
            weather.copy(state = "available"),
            weather.copy(canLink = true),
            weather.copy(state = "disabled", managedBy = owner, reviewed = listOf("find_stations"))
        )) {
            val catalog = GatewayPluginCatalog(1, listOf(art, row), emptyList())
            var refreshes = 0
            val selected = catalog.resolvePairedSelection(owner, grants, offersInstallAndEnable = true) {
                refreshes++
                catalog.copy(plugins = listOf(art.copy(managedBy = null), weather.copy(managedBy = owner, reviewed = listOf("find_stations"))))
            }
            assertEquals(1, refreshes)
            assertEquals(Json.parseToJsonElement("""{"meteostat":{"tools":["find_stations"]}}"""), selected)
        }
    }

    @Test
    fun receiptMustConfirmManagerAndDisabledInstall() {
        val id = "paired.meteostat"
        val request = GatewayPluginRequest("install", id, managedBy = owner)
        assertTrue(request.encode().contains("\"managed_by\":\"$owner\""))
        fun reply(item: GatewayPlugin) = GatewayControlResponse(200, Json.encodeToString(GatewayPluginCatalog(1, listOf(item), emptyList())))
            .pluginResult(request, Json)
        val item = GatewayPlugin(id, id, "Weather", "Public", "example", "disabled", owner)
        assertTrue(runCatching { reply(item) }.isSuccess)
        assertTrue(runCatching { reply(item.copy(state = "enabled")) }.isFailure)
        assertTrue(runCatching { reply(item.copy(managedBy = null)) }.isFailure)
        assertTrue(runCatching { reply(item.copy(managedBy = "b".repeat(64))) }.isFailure)
        assertTrue(runCatching { GatewayPluginRequest("enable", "word-count", managedBy = owner).encode() }.isFailure)
        assertTrue(runCatching { GatewayPluginRequest("enable", id, managedBy = "untrusted").encode() }.isFailure)
    }

    private class Pc(ids: Set<String>) {
        var reads = 0
        val commands = mutableListOf<GatewayPluginRequest>()
        val rows = ids.associateWith { GatewayPlugin(it, it, "", "Public", "", "available") }.toMutableMap()

        suspend fun exchange(request: GatewayPluginRequest?): GatewayPluginCatalog {
            if (request == null) {
                reads++
            } else {
                commands += request
                val previous = rows.getValue(request.id)
                val state = when (request.action) {
                    "install", "disable" -> "disabled"
                    "enable", "install_enable" -> "enabled"
                    "remove" -> "available"
                    else -> error("Sync must never execute tools")
                }
                rows[previous.id] = previous.copy(state = state, canLink = false, managedBy = request.managedBy.takeUnless { state == "available" })
            }
            val body = Json.encodeToString(GatewayPluginCatalog(1, rows.values.toList(), emptyList()))
            return GatewayControlResponse(200, body).pluginResult(request, Json) as GatewayPluginCatalog
        }
    }
}
