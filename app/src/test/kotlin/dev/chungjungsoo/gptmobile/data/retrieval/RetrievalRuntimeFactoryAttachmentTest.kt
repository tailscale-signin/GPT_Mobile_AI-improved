package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.github.GatewayKnownProfileStore
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAPI
import dev.chungjungsoo.gptmobile.data.pricing.ProviderPricingRepository
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Executes the production factory and wrapped source calls. Android/provider transports are boundaries. */
class RetrievalRuntimeFactoryAttachmentTest {
    @Before fun boundaryState() {
        mockkObject(PrivacyModeStore.Companion)
        every { PrivacyModeStore.active() } returns false
        mockkObject(GatewayChatProfilePolicy)
        every { GatewayChatProfilePolicy.configured(any()) } returns false
    }

    @After fun releaseBoundaryState() = unmockkAll()

    private class Vault : SecretVault {
        val bytes = linkedMapOf<String, ByteArray>()
        override suspend fun put(secretRef: String, secret: ByteArray) {
            bytes[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String) = bytes[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) {
            bytes.remove(secretRef)
        }
        override suspend fun references() = bytes.keys.toSet()
    }

    private class Fixture(type: ClientType = ClientType.OPENROUTER, grants: Map<String, Boolean> = emptyMap()) {
        var active = PlatformV2(uid = "selected-profile", name = "Fixture", compatibleType = type, model = "fixture-model", apiUrl = "https://fixture.invalid")
        var features = AppFeatureSettings(
            toolPluginStates = grants,
            pluginExecution = mapOf(ToolPluginId.READ_URL to PluginExecutionSettings(retrievalIntelligence = RetrievalIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT))))
        )
        var permission = "provider-grant-v1"
        var bound = true
        var acquisitionAllowed = true
        var acquisitions = 0
        var generations = 0
        val vault = Vault()
        val settings = mockk<SettingRepository>().also { source ->
            coEvery { source.getFeatureSettings() } answers { features }
            coEvery { source.fetchPlatformV2s() } answers { listOf(active) }
            coEvery { source.providerPermissionRevision(any()) } answers { permission }
        }
        var store = RetrievalRunStore(vault) { 1234L }
        fun factory() = RetrievalRuntimeFactory(settings, mockk<GatewayKnownProfileStore>(), mockk<ProviderPricingRepository>(), store, mockk<GatewayAPI>())
        fun tool(name: String = "read_url", connection: String? = null, identity: String? = null): ResolvedAgentTool {
            val source = object : AgentTool {
                override val definition = AgentToolDefinition(name, "Fixture acquisition", buildJsonObject {})
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    check(acquisitionAllowed) { "SOURCE_AUTHORITY_REVOKED" }
                    acquisitions++
                    return AgentToolResult(callId, ToolResultContent.Text("Captured source passage with an exact evidence statement."), false)
                }
            }
            return ResolvedAgentTool(source, connection, "Fixture", name, name, canReuseResult = { bound }, authorizationIdentity = identity)
        }
        suspend fun attach(
            tools: List<ResolvedAgentTool> = listOf(tool()),
            chat: JsonObject? = buildJsonObject {
                put("chatId", 71)
                put("allowAllByDefault", true)
            }
        ): List<ResolvedAgentTool> = factory().attach(
            tools, active, "persisted-turn-identity", 71, true, "Inspect this evidence", IntelligenceEffort.INSTANT, 2, null,
            generate = { _, _, _, _ ->
                generations++
                RetrievalModelOutput("{\"claims\":[]}", active.uid, active.model)
            },
            progress = {}, chatToolPolicy = chat
        )
        suspend fun execute(tool: ResolvedAgentTool): AgentToolResult = tool.tool.execute("call", buildJsonObject { put("url", "https://example.org/evidence") })
        suspend fun trial(): JsonObject = requireNotNull(execute(attach().single()).executionReceipt)["retrievalTrial"]!!.jsonObject
    }

    @Test fun originalSortedMapExpressionFailsWhileCompleteAuthorityAttachesEmptyOneAndManyMaps() = runBlocking {
        for (grants in listOf(emptyMap(), mapOf("web_search" to true), linkedMapOf("z" to false, "web_search" to true, "read_url" to true))) {
            try {
                Json.encodeToJsonElement(grants.toSortedMap())
                fail("The original concrete SortedMap expression must remain a failing control")
            } catch (_: SerializationException) {
                // The production factory must not use this concrete serializer inference.
            }
            for (type in ClientType.entries) {
                val fixture = Fixture(type, grants)
                val tools = fixture.attach(listOf(fixture.tool("web_search"), fixture.tool("read_url")))
                assertEquals(2, tools.size)
                assertTrue(tools.all { it.tool is RetrievalIntelligenceTool })
                tools.forEach { assertNotNull(fixture.execute(it).executionReceipt?.get("retrievalTrial")) }
                assertEquals(2, fixture.acquisitions)
            }
        }
    }

    @Test fun sortedPermissionIdentitySurvivesRestorationAndChangedGrantsCannotReuseEvidence() = runBlocking {
        val fixture = Fixture(ClientType.LITERT_LM, linkedMapOf("web_search" to true, "read_url" to true))
        val first = fixture.trial()
        assertEquals(1, fixture.generations)
        fixture.store = RetrievalRunStore(fixture.vault) { 1235L }
        fixture.active = Json.decodeFromString<PlatformV2>(Json.encodeToJsonElement(fixture.active).toString())
        fixture.features = fixture.features.copy(toolPluginStates = linkedMapOf("read_url" to true, "web_search" to true))
        val restored = fixture.trial()
        assertEquals(first["authorityIdentity"], restored["authorityIdentity"])
        assertEquals(1, fixture.generations)
        assertEquals(JsonPrimitive(1), restored["observedWorkerCacheHits"])
        fixture.permission = "provider-grant-v2"
        val changed = fixture.trial()
        assertNotEquals(first["authorityIdentity"], changed["authorityIdentity"])
        assertEquals(2, fixture.generations)
        fixture.features = fixture.features.copy(toolPluginStates = fixture.features.toolPluginStates + ("web_search" to false))
        assertNotEquals(changed["authorityIdentity"], fixture.trial()["authorityIdentity"])
        assertEquals(3, fixture.generations)
    }

    @Test fun unknownComparisonAuthorityDoesNotGrantHelpersOrBypassTheSourceGuard() = runBlocking {
        for (missing in listOf("provider", "conversation", "tool")) {
            val fixture = Fixture(ClientType.LITERT_LM)
            if (missing == "provider") fixture.permission = "legacy"
            val attached = fixture.attach(
                listOf(fixture.tool(connection = if (missing == "tool") "connection" else null)),
                chat = if (missing == "conversation") null else buildJsonObject { put("chatId", 71) }
            ).single()
            val result = fixture.execute(attached)
            assertEquals(JsonNull, result.executionReceipt!!["retrievalTrial"]!!.jsonObject["authorityIdentity"])
            assertEquals(0, fixture.generations)
            fixture.acquisitionAllowed = false
            try {
                fixture.execute(attached)
                fail("A comparison fallback must retain the source authorization guard")
            } catch (error: IllegalStateException) {
                assertEquals("SOURCE_AUTHORITY_REVOKED", error.message)
            }
            assertEquals(1, fixture.acquisitions)
        }
    }

    @Test fun liveProviderProfileAndToolRevocationStopOptionalExecution() = runBlocking {
        for (revoked in listOf("provider", "profile", "tool", "service", "all_tools")) {
            val fixture = Fixture(ClientType.LITERT_LM)
            val attached = fixture.attach().single()
            when (revoked) {
                "provider" -> fixture.permission = "revoked"
                "profile" -> fixture.active = fixture.active.copy(enabled = false)
                "tool" -> fixture.bound = false
                "all_tools" -> fixture.active = fixture.active.copy(disableAllTools = true)
                "service" -> fixture.features = fixture.features.copy(toolPluginStates = mapOf(ToolPluginId.READ_URL to false))
            }
            fixture.execute(attached)
            assertEquals(0, fixture.generations)
            assertTrue(fixture.vault.bytes.keys.none { it.startsWith("retrieval-evidence-") })
        }
    }

    @Test fun optionalSnapshotFailureRetainsAuthorizedAcquisitionButDisablesComparisonAndCache() = runBlocking {
        val fixture = Fixture(ClientType.LITERT_LM)
        val brokenComparisonMap = object : Map<String, Boolean> by emptyMap() {
            override val entries: Set<Map.Entry<String, Boolean>> get() = throw SerializationException("Fixture comparison snapshot failure")
        }
        fixture.features = fixture.features.copy(toolPluginStates = brokenComparisonMap)
        val result = fixture.execute(fixture.attach().single())
        assertEquals(1, fixture.acquisitions)
        assertEquals(1, fixture.generations)
        assertEquals(JsonNull, result.executionReceipt!!["retrievalTrial"]!!.jsonObject["authorityIdentity"])
        val receipt = result.executionReceipt!!["retrieval"]!!.jsonObject
        assertEquals(JsonPrimitive("COMPARISON_SNAPSHOT_UNAVAILABLE"), receipt["comparisonStatus"])
        assertEquals(JsonPrimitive(false), receipt["cacheReuseAvailable"])
        assertTrue(fixture.vault.bytes.keys.none { it.startsWith("retrieval-evidence-") })
    }

    @Test fun authorityReadFailureRemainsTypedBlockingAndCancellationPropagates() = runBlocking {
        val fixture = Fixture()
        coEvery { fixture.settings.providerPermissionRevision(any()) } throws IllegalStateException("Unavailable permission store")
        try {
            fixture.attach()
            fail("Security-critical authority read must block attachment")
        } catch (error: RetrievalAuthorityUnavailable) {
            assertEquals("PROVIDER_PERMISSION", error.stage)
        }
        assertEquals(0, fixture.acquisitions)
        coEvery { fixture.settings.providerPermissionRevision(any()) } throws CancellationException("Cancelled")
        try {
            fixture.attach()
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertFalse(fixture.acquisitions > 0)
        }
    }
}
