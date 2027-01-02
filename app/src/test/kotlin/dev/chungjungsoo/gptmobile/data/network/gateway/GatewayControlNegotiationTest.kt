package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.mockk.every
import io.mockk.mockk
import java.net.SocketTimeoutException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayControlNegotiationTest {
    @Test
    fun performanceRetentionRechecksTheConversationOwnerForEachDispatch() = kotlinx.coroutines.test.runTest {
        val api = Fake(
            GatewayCapabilities(
                contracts = mapOf("exclusiveTools" to listOf(GATEWAY_EXCLUSIVE_TOOLS_CONTRACT)),
                features = mapOf(
                    "conversation_sync_v1" to JsonPrimitive(true),
                    "web_filters_v1" to JsonPrimitive(true),
                    "web_performance_v1" to JsonPrimitive(true)
                )
            )
        )
        val negotiation = GatewayControlNegotiation(api, diagnostic = {})
        val request = ProviderRequestConfig(
            "https://search-learning.example/v1", null, providerType = "LLAMA", profileUid = "profile",
            queueScope = "turn", queuePersistent = true, gatewayConversationKey = "conversation",
            requireGatewayConversation = true, gatewayExclusiveLevel = "pro",
            onGatewayCommandPrepared = {}, onGatewayCommandDispatching = {}
        )
        var retain = true
        val owner = dev.chungjungsoo.gptmobile.data.research.SearchPerformanceRetention { retain }
        for (allowed in listOf(true, false)) {
            retain = allowed
            val selected = kotlinx.coroutines.withContext(GatewayExclusiveTurn("pro") + owner) { negotiation.prepare(request) }
            assertEquals(JsonPrimitive(allowed), selected.gatewayWebFilters?.get("retainPerformance"))
        }
        val unknown = kotlinx.coroutines.withContext(GatewayExclusiveTurn("pro")) { negotiation.prepare(request) }
        assertEquals(JsonPrimitive(false), unknown.gatewayWebFilters?.get("retainPerformance"))
    }

    @Test
    fun ultraNeedsAnExplicitCapabilityAndFallsBackBeforeCreatingTheCommand() = kotlinx.coroutines.test.runTest {
        val payload = """{"model":"selected","messages":[{"role":"user","content":"hello"}]}"""
        val levels = listOf("instant", "medium", "high", "extra_high", "pro", "ultra")
        for (flag in listOf(null, JsonPrimitive("true"), JsonPrimitive(false), JsonPrimitive(true))) {
            val features = mapOf("conversation_sync_v1" to JsonPrimitive(true)) +
                if (flag == null) emptyMap() else mapOf(GATEWAY_WEB_ULTRA to flag, "exclusive_fast_v1" to flag)
            val api = Fake(GatewayCapabilities(contracts = mapOf("exclusiveTools" to listOf(GATEWAY_EXCLUSIVE_TOOLS_CONTRACT)), features = features))
            val negotiation = GatewayControlNegotiation(api, diagnostic = {})
            for (level in levels) {
                val request = ProviderRequestConfig(
                    "https://ultra-web.example/v1", null, providerType = "LLAMA", profileUid = "profile",
                    queueScope = "turn", queuePersistent = true, gatewayConversationKey = "conversation",
                    requireGatewayConversation = true, gatewayExclusiveLevel = level,
                    onGatewayCommandPrepared = {}, onGatewayCommandDispatching = {}
                )
                val selected = kotlinx.coroutines.withContext(GatewayExclusiveTurn(level)) { negotiation.prepare(request) }
                val body = Json.parseToJsonElement(gatewayConversationRequest(payload, selected).payload).jsonObject
                val actual = body["gateway"]?.jsonObject?.get("exclusive_execution")?.jsonObject?.get("level")
                val expected = if (level == "ultra" && flag != JsonPrimitive(true)) "pro" else level
                assertEquals(JsonPrimitive(expected), actual)
                if (level == "medium") {
                    val fast = request.copy(requestedIntelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.FAST)
                    val negotiated = kotlinx.coroutines.withContext(GatewayExclusiveTurn(level)) { negotiation.prepare(fast) }
                    assertEquals(if (flag == JsonPrimitive(true)) "fast" else "medium", negotiated.gatewayExclusiveLevel)
                }
            }
        }
    }

    @Test
    fun filteredTurnBindsSearchOptionsOnlyToVerifiedExclusiveText() = kotlinx.coroutines.test.runTest {
        val capabilities = GatewayCapabilities(
            contracts = mapOf("exclusiveTools" to listOf(GATEWAY_EXCLUSIVE_TOOLS_CONTRACT)),
            features = mapOf(
                "conversation_sync_v1" to JsonPrimitive(true),
                "web_filters_v1" to JsonPrimitive(true)
            ),
            webFilterRoutes = Json.parseToJsonElement("""[{"safeSearch":["STRICT"]}]""")
        )
        val api = Fake(capabilities)
        val negotiation = GatewayControlNegotiation(api, diagnostic = {})
        val request = ProviderRequestConfig(
            "https://web-filter-gateway.example/v1", null, providerType = "LLAMA", profileUid = "profile",
            queueScope = "turn", queuePersistent = true, gatewayConversationKey = "conversation",
            requireGatewayConversation = true, gatewayExclusiveLevel = "medium",
            onGatewayCommandPrepared = {}, onGatewayCommandDispatching = {}
        )
        val filters = GatewayWebFilters(safeSearch = "STRICT", queryOverride = "approved", forceSearch = true)
        val turn = GatewayExclusiveTurn("medium", webFilters = filters)
        val selected = kotlinx.coroutines.withContext(turn) { negotiation.prepare(request) }
        val payload = """{"model":"selected","messages":[{"role":"user","content":"User prompt"}]}"""
        val body = Json.parseToJsonElement(gatewayConversationRequest(payload, selected).payload).jsonObject
        val intent = body.getValue("gateway").jsonObject.getValue("exclusive_execution").jsonObject
        assertEquals(JsonPrimitive("approved"), intent.getValue("webFilters").jsonObject["queryOverride"])
        assertTrue(api.configurations.all { it.gatewayWebFilters == null })
        val stale = GatewayExclusiveTurn("high", webFilters = filters)
        val error = runCatching { kotlinx.coroutines.withContext(stale) { negotiation.prepare(request) } }.exceptionOrNull()
        assertTrue(error is GatewayCapabilityDiscoveryException)
    }

    @Test
    fun gatewayPhotosRequireFreshVisionContractWithoutMarketplaceOrDowngrade() = kotlinx.coroutines.test.runTest {
        val request = ProviderRequestConfig(
            "https://photo-gateway.example/v1", null, providerType = "LLAMA", profileUid = "photo",
            queueScope = "turn", queuePersistent = true, gatewayConversationKey = "photos",
            requireGatewayConversation = true, gatewayExclusiveLevel = "medium",
            onGatewayCommandPrepared = {}, onGatewayCommandDispatching = {}
        )
        val contracts = mapOf("exclusiveTools" to listOf(GATEWAY_EXCLUSIVE_TOOLS_CONTRACT))
        val old = GatewayCapabilities(
            contracts = contracts,
            features = mapOf("conversation_sync_v1" to JsonPrimitive(true))
        )
        val api = Fake(old)
        val negotiation = GatewayControlNegotiation(api, diagnostic = {})
        val grant = Json.parseToJsonElement("""{"artnap":{"tools":["list_museums"]}}""").jsonObject
        val turn = GatewayExclusiveTurn(
            "medium",
            marketplace = grant,
            marketplaceCallLimit = 2,
            photoCount = 1,
            webFilters = GatewayWebFilters(safeSearch = "STRICT")
        )
        suspend fun prepare() = kotlinx.coroutines.withContext(turn) { negotiation.prepare(request) }
        assertTrue(runCatching { prepare() }.exceptionOrNull() is GatewayCapabilityDiscoveryException)
        api.capability = old.copy(contracts = contracts + ("exclusiveVision" to listOf(GATEWAY_EXCLUSIVE_VISION_CONTRACT)))
        val selected = prepare()
        assertEquals(1, selected.gatewayPhotoCount)
        assertNull(selected.gatewayWebFilters)
        assertNull(selected.gatewayMarketplace)
        assertNull(selected.gatewayMarketplaceCallLimit)
        val body = """{"model":"selected","messages":[{"role":"user","content":[{"type":"text","text":"describe"},{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,/9j/2Q=="}}]}]}"""
        assertThrows(GatewayTurnRejected::class.java) {
            gatewayConversationRequest(body, selected.copy(gatewayWebFilters = JsonObject(emptyMap())))
        }
        val accepted = gatewayConversationRequest(body, selected)
        val output = Json.parseToJsonElement(accepted.payload).jsonObject
        assertEquals(Json.parseToJsonElement(body).jsonObject["messages"], output["messages"])
        assertEquals(Json.parseToJsonElement("""{"version":4,"level":"medium"}"""), output["gateway"]?.jsonObject?.get("exclusive_execution"))
        val missing = """{"model":"selected","messages":[{"role":"user","content":"describe"}]}"""
        val stale = body.dropLast(2) + """,{"role":"user","content":"next"}]}"""
        val text = """{"type":"text","text":"describe"}"""
        val hiddenImage = body.replace(text, """{"type":"input_image","image_url":"https://example.org/old.jpg"}""")
        val hiddenField = body.replace(text, """{"type":"text","text":"describe","image_url":"https://example.org/old.jpg"}""")
        val foreignDetail = body.replace("{\"url\":", """{"detail":{"url":"https://example.org/old.jpg"},"url":""")
        val truncated = body.replace("/9j/2Q==", "/9j/2Q=")
        val remote = body.replace("data:image/jpeg;base64,/9j/2Q==", "https://example.org/photo")
        for (invalid in listOf(missing, stale, remote, hiddenImage, hiddenField, foreignDetail, truncated)) {
            assertThrows(GatewayTurnRejected::class.java) { gatewayConversationRequest(invalid, selected) }
        }
        assertThrows(GatewayTurnRejected::class.java) { gatewayConversationRequest(body, selected.copy(gatewayPhotoCount = 2)) }
        assertThrows(GatewayTurnRejected::class.java) { gatewayConversationRequest(body, selected.copy(gatewayPhotoCount = 0)) }
        val textOnly = """{"model":"selected","messages":[{"role":"user","content":[{"type":"text","text":"Read this text"}]}]}"""
        val normalTurn = gatewayConversationRequest(textOnly, selected.copy(gatewayPhotoCount = 0))
        val messages = Json.parseToJsonElement(normalTurn.payload).jsonObject["messages"]
        assertEquals(Json.parseToJsonElement("""[{"role":"user","content":"Read this text"}]"""), messages)
        api.capability = old
        assertTrue(runCatching { prepare() }.exceptionOrNull() is GatewayCapabilityDiscoveryException)
        val staleRequest = selected.copy(gatewayMarketplace = grant, gatewayMarketplaceCallLimit = 2)
        assertTrue(runCatching { kotlinx.coroutines.withContext(turn) { negotiation.prepare(staleRequest) } }.exceptionOrNull() is GatewayCapabilityDiscoveryException)
        assertTrue(api.configurations.all { it.gatewayPhotoCount == 0 && it.gatewayMarketplace == null && it.gatewayMarketplaceCallLimit == null })
    }

    @Test
    fun verifiedExclusiveTurnCarriesPluginGrantsToTheChatRequestOnly() = kotlinx.coroutines.test.runTest {
        val capabilities = GatewayCapabilities(
            gatewayVersion = "18.1.8",
            contracts = mapOf("exclusiveTools" to listOf(GATEWAY_EXCLUSIVE_TOOLS_CONTRACT)),
            features = mapOf("conversation_sync_v1" to JsonPrimitive(true))
        )
        val api = Fake(capabilities)
        val negotiation = GatewayControlNegotiation(api, diagnostic = {})
        val request = ProviderRequestConfig(
            "https://paired-catalog.example/v1", null, providerType = "LLAMA", profileUid = "profile",
            queueScope = "turn", queuePersistent = true, gatewayConversationKey = "conversation",
            requireGatewayConversation = true, gatewayExclusiveLevel = "medium",
            onGatewayCommandPrepared = {}, onGatewayCommandDispatching = {}
        )
        val grant = Json.parseToJsonElement("""{"artnap":{"tools":["list_museums"]}}""").jsonObject
        val payload = """{"model":"selected","messages":[{"role":"user","content":"hello"}]}"""
        val turn = GatewayExclusiveTurn("medium", marketplace = grant, marketplaceCallLimit = 2)
        val selected = kotlinx.coroutines.withContext(turn) { negotiation.prepare(request) }
        val metadata = Json.parseToJsonElement(gatewayConversationRequest(payload, selected).payload).jsonObject.getValue("gateway").jsonObject
        val intent = metadata.getValue("exclusive_execution").jsonObject
        assertEquals(grant, intent["marketplace"])
        assertEquals(JsonPrimitive(2), intent["max_calls"])
        assertTrue(api.configurations.isNotEmpty())
        assertTrue(api.configurations.all { it.gatewayMarketplace == null && it.gatewayMarketplaceCallLimit == null })
        assertNull(negotiation.prepare(request).gatewayMarketplace)
        val ordinary = request.copy(requireGatewayConversation = false, gatewayExclusiveLevel = null)
        assertNull(kotlinx.coroutines.withContext(turn) { negotiation.prepare(ordinary) }.gatewayMarketplace)
    }

    @Test fun transientCapabilityFailureRechecksTheSameRoute() = kotlinx.coroutines.test.runTest {
        val calls = mutableListOf<Pair<ProviderRequestConfig, Boolean>>()
        val api = object : GatewayAPI by Fake() {
            override suspend fun getCapabilities(config: ProviderRequestConfig, forceRefresh: Boolean): GatewayCapabilities {
                calls += config to forceRefresh
                if (calls.size == 1) {
                    throw GatewayCapabilityDiscoveryException(
                        "Capability timeout",
                        java.net.SocketTimeoutException("timeout")
                    )
                }
                return GatewayCapabilities(gatewayVersion = "20.0.0")
            }
        }
        val config = ProviderRequestConfig("https://retry-capability.example/v1", "selected-account", providerType = "LLAMA")
        GatewayControlNegotiation(api).prepare(config)
        assertEquals(2, calls.size)
        assertEquals(calls[0].first, calls[1].first)
        assertTrue(calls[1].second)
    }

    @Test
    fun privateAddressBindsInferenceAndControlToTheSamePc() {
        val fragment = "endpoint=https%3A%2F%2F192.168.1.20%3A8091&installation_id=pc-one&fingerprint=${"a".repeat(64)}&code=${"b".repeat(43)}&expires=1200&gateway_port=8090"
        val address = "http://192.168.1.20:8090/v1"
        assertEquals(address, privateGatewayAddress("$address#$fragment", 1000)?.profileEndpoint)
        assertNull(privateGatewayAddress(address, 1000))
        assertThrows(IllegalArgumentException::class.java) { privateGatewayAddress("http://192.168.1.21:8090/v1#$fragment", 1000) }
        assertThrows(IllegalArgumentException::class.java) { privateGatewayAddress("$address#$fragment", 1200) }
    }

    @Test fun directRoutePreparationDoesNotClaimTransmissionAcceptanceOrEffectiveSettings() = runBlocking {
        val records = mutableListOf<String>()
        val config = ProviderRequestConfig("https://direct-controls-fixture.invalid/v1", null, providerType = "LLAMA", extraHeaders = mapOf("X-Gateway-Allow-Local-Tools" to "false", "X-Gateway-Cache-Reuse" to "1024"))
        val prepared = GatewayControlNegotiation(Fake(), diagnostic = { records += it }).prepare(config)
        assertEquals(mapOf("X-Gateway-Allow-Local-Tools" to "false"), prepared.extraHeaders)
        val evidence = records.single()
        assertTrue(evidence.contains("contract=UNSUPPORTED_GATEWAY_CONTRACT"))
        assertTrue(evidence.contains("preparedForDispatch=[X-Gateway-Allow-Local-Tools]"))
        assertTrue(evidence.contains("transmitted=Not measured"))
        assertTrue(evidence.contains("serverAdvertised=[]"))
        assertTrue(evidence.contains("serverAcknowledged=Not measured"))
        assertTrue(evidence.contains("clientAllowed=[X-Gateway-Allow-Local-Tools, X-Gateway-Cache-Reuse]"))
        assertTrue(evidence.contains("effective=Not measured"))
        assertFalse(evidence.contains(" · accepted="))
    }

    @Test fun advertisedGatewayControlsStillNeedPerRequestConfirmation() = runBlocking {
        val records = mutableListOf<String>()
        val header = "X-Gateway-Cache-Reuse"
        val capability = GatewayCapabilities(gatewayVersion = "15.0.0", acceptedRequestHeaders = listOf(header))
        val config = ProviderRequestConfig("https://advertised-controls-fixture.invalid/v1", null, providerType = "LLAMA", extraHeaders = mapOf(header to "1024"))
        assertEquals(config.extraHeaders, GatewayControlNegotiation(Fake(capability), diagnostic = { records += it }).prepare(config).extraHeaders)
        assertTrue(records.single().contains("contract=GATEWAY_CONTRACT"))
        assertTrue(records.single().contains("serverAdvertised=[$header]"))
        assertTrue(records.single().contains("serverAcknowledged=Not measured"))
    }

    @Test fun missingIsolationRetainsItsSpecificBoundaryReason() = runBlocking {
        val config = ProviderRequestConfig("https://unconfirmed-isolation.example/v1", null, providerType = "LLAMA", extraHeaders = mapOf("X-Gateway-Allow-Local-Tools" to "false"))
        val dispatch = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet())
        kotlinx.coroutines.withContext(dispatch) {
            val failure = runCatching { GatewayControlNegotiation(Fake(GatewayCapabilities(gatewayVersion = "15.0.0"))).prepare(config) }.exceptionOrNull() as GatewayCapabilityDiscoveryException
            assertEquals("GATEWAY_ISOLATION_UNAVAILABLE", failure.code)
        }
        assertEquals(dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.GATEWAY_ISOLATION_UNAVAILABLE, dispatch.preflightRejection?.reason)
        assertEquals("connection_preflight", dispatch.preflightRejection?.failedStage)
        assertTrue(dispatch.provenEntirelyUnsent())
    }

    @Test fun failedControlDiscoveryIsCachedPerIdentityAndMarksOnlyTheCurrentPreflightUnsent() = runBlocking {
        var now = 0L
        val failure = GatewayCapabilityDiscoveryException("GATEWAY_CAPABILITY_UNAVAILABLE: selected connection is unavailable")
        val api = Fake().apply { this.failure = failure }
        val negotiation = GatewayControlNegotiation(api) { now }
        val config = ProviderRequestConfig("https://failed-negotiation.example/v1", "selected-account", providerType = "LLAMA")
        val dispatch = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet(), "run", "invocation")
        kotlinx.coroutines.withContext(dispatch) {
            repeat(3) { assertProbeFailure(failure, runCatching { negotiation.prepare(config) }.exceptionOrNull()) }
        }
        assertEquals(1, api.probes)
        assertTrue(dispatch.provenEntirelyUnsent())
        assertEquals(dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.GATEWAY_CAPABILITY_UNAVAILABLE, dispatch.preflightRejection?.reason)
        now = 15_000
        assertProbeFailure(failure, runCatching { negotiation.prepare(config) }.exceptionOrNull())
        assertEquals(2, api.probes)
        assertProbeFailure(failure, runCatching { negotiation.prepare(config.copy(token = "different-account")) }.exceptionOrNull())
        assertEquals(3, api.probes)
    }

    @Test fun explicitSuccessfulRecheckSupersedesCachedTimeoutWithoutWaitingForItsTtl() = runBlocking {
        for (separateClient in listOf(false, true)) {
            val config = ProviderRequestConfig("https://rechecked-capability-$separateClient.invalid/v1", "selected-account", providerType = "LLAMA")
            val instance = "9".repeat(32)
            GatewayClientDiagnostics.observeInstance(config, instance)
            var reachable = false
            var requests = 0
            HttpClient(
                MockEngine { request ->
                    requests++
                    assertEquals("GET", request.method.value)
                    assertEquals("/v1/gateway/capabilities", request.url.encodedPath)
                    assertEquals("Bearer selected-account", request.headers["Authorization"])
                    if (!reachable) throw SocketTimeoutException("connect timed out")
                    respond("""{"gatewayVersion":"20.0.0","instanceId":"$instance"}""")
                }
            ).use { http ->
                val network = mockk<NetworkClient>()
                every { network() } returns http
                every { network.gatewayReadClient() } returns http
                val inferenceApi = GatewayAPIImpl(network)
                val explicitApi = if (separateClient) GatewayAPIImpl(network) else inferenceApi
                val negotiation = GatewayControlNegotiation(inferenceApi, diagnostic = {}, now = { 0L })
                // The first preparation probes and rechecks once, each with one fresh
                // connection. The second reuses that failure without another request.
                repeat(2) { assertTrue(runCatching { negotiation.prepare(config) }.exceptionOrNull() is GatewayCapabilityDiscoveryException) }
                assertEquals(4, requests)
                reachable = true
                assertEquals(instance, explicitApi.getCapabilities(config, forceRefresh = true)?.instanceId)
                repeat(3) { assertEquals(config, negotiation.prepare(config)) }
                // A distinct client revalidates its own stale API cache once. Neither
                // case waits out the old failure or opens an inference request.
                assertEquals(5, requests)
            }
        }
    }

    @Test fun explicitRecheckOfAnotherAccountCannotInvalidateTheSelectedRoutesFailure() = runBlocking {
        val config = ProviderRequestConfig("https://account-scoped-capability.invalid/v1", "selected-account", providerType = "LLAMA")
        var requests = 0
        HttpClient(
            MockEngine { request ->
                requests++
                if (request.headers["Authorization"] == "Bearer selected-account") throw SocketTimeoutException("connect timed out")
                assertEquals("Bearer another-account", request.headers["Authorization"])
                respond("""{"gatewayVersion":"20.0.0"}""")
            }
        ).use { http ->
            val network = mockk<NetworkClient>()
            every { network() } returns http
            every { network.gatewayReadClient() } returns http
            val api = GatewayAPIImpl(network)
            val negotiation = GatewayControlNegotiation(api, diagnostic = {}, now = { 0L })
            val failure = runCatching { negotiation.prepare(config) }.exceptionOrNull()
            assertTrue(failure is GatewayCapabilityDiscoveryException)
            val probe = (failure as GatewayCapabilityDiscoveryException).cause as GatewayCapabilityDiscoveryException
            // Settle the negotiation's cache at the completed read revision.
            assertProbeFailure(probe, runCatching { negotiation.prepare(config) }.exceptionOrNull())
            assertEquals(4, requests)
            api.getCapabilities(config.copy(token = "another-account"), forceRefresh = true)
            assertProbeFailure(probe, runCatching { negotiation.prepare(config) }.exceptionOrNull())
            assertEquals(5, requests)
        }
    }

    @Test fun refreshedSameInstanceCannotRetainWithdrawnIsolationControls() = runBlocking {
        val header = "X-Gateway-Allow-Local-Tools"
        val config = ProviderRequestConfig("https://withdrawn-capability.invalid/v1", "selected-account", providerType = "LLAMA", extraHeaders = mapOf(header to "false"))
        val instance = "8".repeat(32)
        GatewayClientDiagnostics.observeInstance(config, instance)
        var isolationAvailable = true
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                val headers = if (isolationAvailable) "\"$header\"" else ""
                respond("""{"gatewayVersion":"20.0.0","instanceId":"$instance","accepted_request_headers":[$headers]}""")
            }
        ).use { http ->
            val network = mockk<NetworkClient>()
            every { network() } returns http
            every { network.gatewayReadClient() } returns http
            val api = GatewayAPIImpl(network)
            val negotiation = GatewayControlNegotiation(api, diagnostic = {}, now = { 0L })
            repeat(2) { assertEquals(config, negotiation.prepare(config)) }
            isolationAvailable = false
            api.getCapabilities(config, forceRefresh = true)
            val failure = runCatching { negotiation.prepare(config) }.exceptionOrNull() as GatewayCapabilityDiscoveryException
            assertEquals("GATEWAY_ISOLATION_UNAVAILABLE", failure.code)
            assertEquals(2, requests)
        }
    }

    @Test fun failedRecheckCannotReuseEarlierSuccessfulNegotiation() = runBlocking {
        val config = ProviderRequestConfig("https://failed-recheck-capability.invalid/v1", "selected-account", providerType = "LLAMA")
        var reachable = true
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                if (!reachable) throw SocketTimeoutException("connect timed out")
                respond("""{"gatewayVersion":"20.0.0"}""")
            }
        ).use { http ->
            val network = mockk<NetworkClient>()
            every { network() } returns http
            every { network.gatewayReadClient() } returns http
            val api = GatewayAPIImpl(network)
            val negotiation = GatewayControlNegotiation(api, diagnostic = {}, now = { 0L })
            repeat(2) { assertEquals(config, negotiation.prepare(config)) }
            reachable = false
            val refreshedFailure = runCatching { api.getCapabilities(config, forceRefresh = true) }.exceptionOrNull()
            assertTrue(refreshedFailure is GatewayCapabilityDiscoveryException)
            assertProbeFailure(refreshedFailure as GatewayCapabilityDiscoveryException, runCatching { negotiation.prepare(config) }.exceptionOrNull())
            assertEquals(3, requests)
        }
    }

    @Test fun cancelledRecheckDoesNotPublishANewCapabilityObservation() = runBlocking {
        val config = ProviderRequestConfig("https://cancelled-recheck-capability.invalid/v1", "selected-account", providerType = "LLAMA")
        var cancelled = false
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                if (cancelled) throw CancellationException("check cancelled")
                respond("""{"gatewayVersion":"20.0.0"}""")
            }
        ).use { http ->
            val network = mockk<NetworkClient>()
            every { network() } returns http
            every { network.gatewayReadClient() } returns http
            val api = GatewayAPIImpl(network)
            val negotiation = GatewayControlNegotiation(api, diagnostic = {}, now = { 0L })
            repeat(2) { assertEquals(config, negotiation.prepare(config)) }
            val route = GatewayClientDiagnostics.routeIdentity(config)
            val revision = GatewayCapabilityReadRevisions.current(route)
            cancelled = true
            assertTrue(runCatching { api.getCapabilities(config, forceRefresh = true) }.exceptionOrNull() is CancellationException)
            assertEquals(revision, GatewayCapabilityReadRevisions.current(route))
            assertEquals(config, negotiation.prepare(config))
            assertEquals(2, requests)
        }
    }

    @Test fun canonicalPayloadAndNegotiatedRetentionAgreeForVisibleAndPrivateTurns() = runBlocking {
        val header = "X-Gateway-Conversation-Retention"
        val capability = GatewayCapabilities(
            gatewayVersion = "15.0.0",
            acceptedRequestHeaders = listOf(header, "X-Gateway-Profile-ID", "X-Gateway-Request-Role", "X-Gateway-Delegated-Worker"),
            features = mapOf("conversation_sync_v1" to JsonPrimitive(true))
        )
        val saved = ProviderRequestConfig(
            "https://canonical-retention.example/v1",
            null,
            providerType = "LLAMA",
            profileUid = "saved-profile",
            queuePersistent = true,
            gatewayConversationKey = "saved-conversation"
        )
        val cases = listOf(
            saved to true,
            saved.copy(requestRole = "synthesis") to true,
            saved.copy(extraHeaders = mapOf("X-Gateway-Request-Role" to "primary", "X-Gateway-Delegated-Worker" to "true")) to true,
            saved.copy(maximizeReasoning = true, extraHeaders = mapOf("X-Gateway-Request-Role" to "github-primary", "X-Gateway-Delegated-Worker" to "true")) to true,
            saved.copy(extraHeaders = mapOf("X-Gateway-Request-Role" to "github-primary", "X-Gateway-Delegated-Worker" to "true")) to false,
            saved.copy(requestRole = "synthesis", extraHeaders = mapOf("X-Gateway-Request-Role" to "synthesis", "X-Gateway-Delegated-Worker" to "true")) to true,
            saved.copy(queuePersistent = false) to false,
            saved.copy(gatewayConversationKey = null) to false,
            saved.copy(requestRole = "github-review") to false,
            saved.copy(extraHeaders = mapOf("X-Gateway-Request-Role" to "reviewer")) to false,
            saved.copy(extraHeaders = mapOf("X-Gateway-Delegated-Worker" to "true")) to false
        )
        for ((request, retained) in cases) {
            val prepared = GatewayControlNegotiation(Fake(capability)).prepare(request)
            assertEquals(if (retained) "full" else "none", prepared.extraHeaders[header])
            val payload = gatewayConversationPayload("""{"model":"selected","messages":[]}""", prepared)
            assertEquals(JsonPrimitive(retained), Json.parseToJsonElement(payload).jsonObject.getValue("gateway").jsonObject["store_conversation"])
        }
        val withoutDisplayHeaders = capability.copy(acceptedRequestHeaders = listOf(header))
        val prepared = GatewayControlNegotiation(Fake(withoutDisplayHeaders)).prepare(saved)
        assertEquals("full", prepared.extraHeaders[header])
        assertEquals(JsonPrimitive(true), Json.parseToJsonElement(gatewayConversationPayload("{}", prepared)).jsonObject.getValue("gateway").jsonObject["store_conversation"])
    }

    @Test fun onlyPersistentPrimaryRequestsCanNegotiateFullConversationRetention() = runBlocking {
        val header = "X-Gateway-Conversation-Retention"
        val api = Fake(GatewayCapabilities(gatewayVersion = "15.0.0", acceptedRequestHeaders = listOf(header, "X-Gateway-Profile-ID")))
        val negotiation = GatewayControlNegotiation(api)
        val config = ProviderRequestConfig("https://retention-negotiation.example/v1", "selected-account", profileUid = "saved-profile", queuePersistent = true, extraHeaders = mapOf("X-Gateway-Cache-Reuse" to "1024"))
        assertEquals("full", negotiation.prepare(config).extraHeaders[header])
        for (request in listOf(
            config.copy(queuePersistent = false),
            config.copy(requestRole = "delegate"),
            config.copy(profileUid = null),
            config.copy(profileUid = "unsafe profile"),
            config.copy(extraHeaders = config.extraHeaders + ("X-Gateway-Delegated-Worker" to "true")),
            config.copy(extraHeaders = config.extraHeaders + ("X-Gateway-Request-Role" to "reviewer"))
        )) {
            val permitted = api.capability!!.copy(acceptedRequestHeaders = listOf(header, "X-Gateway-Profile-ID", "X-Gateway-Delegated-Worker", "X-Gateway-Request-Role"))
            assertEquals("none", GatewayControlNegotiation(Fake(permitted)).prepare(request.copy(extraHeaders = request.extraHeaders + (header.lowercase() to "full"))).extraHeaders[header])
        }
    }

    @Test fun retentionHeadersCannotTriggerDiscoveryOrReachAnUnnegotiatedRoute() = runBlocking {
        val header = "X-Gateway-Conversation-Retention"
        val api = Fake()
        val direct = ProviderRequestConfig("https://direct-retention.example/v1", null, profileUid = "saved", queuePersistent = true)
        assertEquals(direct, GatewayControlNegotiation(api).prepare(direct.copy(extraHeaders = mapOf(header to "full"))))
        assertEquals(0, api.probes)
        val old = Fake(GatewayCapabilities(gatewayVersion = "15.0.0", acceptedRequestHeaders = listOf("X-Gateway-Profile-ID")))
        val request = direct.copy(apiUrl = "https://old-retention.example/v1", extraHeaders = mapOf("X-Gateway-Cache-Reuse" to "1024", header to "full"))
        assertEquals(mapOf("X-Gateway-Profile-ID" to "saved"), GatewayControlNegotiation(old).prepare(request).extraHeaders)
    }

    @Test fun fullServerRouteFixturesNegotiateTheSelectedConnectionWithoutLosingIsolation() = runBlocking {
        for ((index, name) in listOf("gateway-v15-capabilities-legacy-mixed.json", "gateway-v15-capabilities-full.json").withIndex()) {
            val fixture = requireNotNull(javaClass.classLoader?.getResourceAsStream(name)).bufferedReader().use { it.readText() }
            val endpoint = "https://full-route-capabilities-$index.example/v1"
            val isolation = mapOf("X-Gateway-Allow-Local-Tools" to "false", "X-Gateway-Delegated-Worker" to "true", "X-Gateway-Request-Role" to "reviewer")
            val config = ProviderRequestConfig(endpoint, "selected-account", profileUid = "selected-profile", lockedApiUrl = endpoint, lockedModel = "selected-model", extraHeaders = isolation + mapOf("X-Gateway-Unknown" to "true", "X-Api-Key" to "selected-key"))
            var calls = 0
            HttpClient(
                MockEngine { request ->
                    calls++
                    assertEquals("GET", request.method.value)
                    assertEquals("/v1/gateway/capabilities", request.url.encodedPath)
                    assertEquals("Bearer selected-account", request.headers["Authorization"])
                    assertEquals("selected-key", request.headers["X-Api-Key"])
                    respond(fixture)
                }
            ).use { http ->
                val network = mockk<NetworkClient>()
                every { network() } returns http
                every { network.gatewayReadClient() } returns http
                val prepared = GatewayControlNegotiation(GatewayAPIImpl(network)).prepare(config)
                assertEquals(
                    config.copy(
                        extraHeaders = isolation + ("X-Api-Key" to "selected-key") +
                            if (name == "gateway-v15-capabilities-full.json") mapOf("X-Gateway-Profile-ID" to "selected-profile", "X-Gateway-Conversation-Retention" to "none") else emptyMap(),
                        gatewayConversationSync = name == "gateway-v15-capabilities-full.json"
                    ),
                    prepared
                )
                assertEquals(1, calls)
            }
        }
    }

    @Test fun schemaFailureFromTheRealDecoderCannotBecomeDirectInference() = runBlocking {
        val fixture = requireNotNull(javaClass.classLoader?.getResourceAsStream("gateway-v15-capabilities-full.json")).bufferedReader().use { it.readText() }
        val malformed = JsonObject(Json.parseToJsonElement(fixture).jsonObject + ("contractVersion" to JsonPrimitive("private payload"))).toString()
        val config = ProviderRequestConfig("https://schema-negotiation.example/v1", "selected-account", extraHeaders = mapOf("X-Gateway-Allow-Local-Tools" to "false", "X-Gateway-Delegated-Worker" to "true"))
        var calls = 0
        HttpClient(
            MockEngine { request ->
                calls++
                assertEquals("GET", request.method.value)
                assertEquals("/v1/gateway/capabilities", request.url.encodedPath)
                respond(malformed)
            }
        ).use { http ->
            val network = mockk<NetworkClient>()
            every { network() } returns http
            every { network.gatewayReadClient() } returns http
            val failure = runCatching { GatewayControlNegotiation(GatewayAPIImpl(network)).prepare(config) }.exceptionOrNull()
            assertTrue(failure is GatewayCapabilityDiscoveryException)
            assertEquals("EXPECTED_INTEGER", (failure as GatewayCapabilityDiscoveryException).decodeReason)
            assertEquals("$.contractVersion", failure.fieldPath)
            val probe = failure.cause as GatewayCapabilityDiscoveryException
            assertEquals(failure.decodeReason, probe.decodeReason)
            assertEquals(failure.fieldPath, probe.fieldPath)
            assertEquals(null, probe.cause)
            assertEquals(1, calls)
        }
    }

    private fun assertProbeFailure(expected: GatewayCapabilityDiscoveryException, actual: Throwable?) {
        val rejection = actual as GatewayCapabilityDiscoveryException
        assertSame(expected, rejection.cause)
        assertEquals(expected.code, rejection.code)
        assertEquals(expected.httpStatus, rejection.httpStatus)
        assertEquals(expected.message, rejection.message)
    }

    private class Fake(var capability: GatewayCapabilities? = null) : GatewayAPI {
        var probes = 0
        val configurations = mutableListOf<ProviderRequestConfig>()
        var discoveredInstance: String? = null
        var failure: Exception? = null
        override suspend fun getCapabilities(config: ProviderRequestConfig, forceRefresh: Boolean): GatewayCapabilities? {
            probes++
            configurations += config
            discoveredInstance?.let { GatewayClientDiagnostics.observeInstance(config, it) }
            failure?.let { throw it }
            return capability
        }
        override fun resumeEvents(jobId: String, afterSequence: Int, timeoutSeconds: Int, config: ProviderRequestConfig, expectedGeneration: String?) = emptyFlow<GatewayProgress>()
        override suspend fun getJobResult(jobId: String, config: ProviderRequestConfig): GatewayJobResult? = null
        override suspend fun cancelJob(jobId: String, config: ProviderRequestConfig): GatewayCancelResult? = null
    }

    @Test fun hostedDirectRoutesWithoutGatewayControlsDoNotRequireGatewaySoftware() = runBlocking {
        val api = Fake().apply { failure = GatewayCapabilityDiscoveryException("Direct inference has no gateway service") }
        val negotiation = GatewayControlNegotiation(api)
        for (provider in listOf("CUSTOM", "OPENAI")) {
            val config = ProviderRequestConfig("https://${provider.lowercase()}.headerless-direct.example/v1", "selected-account", providerType = provider, extraHeaders = mapOf("X-Client" to "app"))
            assertEquals(config, negotiation.prepare(config))
        }
        assertEquals(0, api.probes)
    }

    @Test fun coldLocalRoutesDiscoverHistoryEvenWithoutDiagnosticHeaders() = runBlocking {
        for (provider in listOf("LLAMA", "OLLAMA")) {
            val api = Fake(GatewayCapabilities(gatewayVersion = "15.0.0", features = mapOf("conversation_sync_v1" to JsonPrimitive(true))))
            val config = ProviderRequestConfig("http://cold-${provider.lowercase()}.local:8090/v1", null, providerType = provider, queuePersistent = true, gatewayConversationKey = "conversation")
            val prepared = GatewayControlNegotiation(api).prepare(config)
            assertTrue(prepared.gatewayConversationSync)
            assertEquals(1, api.probes)
            val privatePrepared = prepared.copy(queuePersistent = false, gatewayConversationKey = null)
            val payload = Json.parseToJsonElement(gatewayConversationPayload("{\"model\":\"selected\"}", privatePrepared)).jsonObject
            assertEquals(JsonPrimitive(false), payload.getValue("gateway").jsonObject["store_conversation"])
        }
    }

    @Test fun localRouteWithDefinitivelyUnsupportedHistoryStillUsesDirectInference() = runBlocking {
        val api = Fake()
        val config = ProviderRequestConfig("http://direct-ollama.local:11434/v1", null, providerType = "OLLAMA")
        assertEquals(config, GatewayControlNegotiation(api).prepare(config))
        assertEquals(1, api.probes)
    }

    @Test fun inconclusiveColdLocalProbeCannotSendAnUnmarkedTemporaryRequest() = runBlocking {
        val failure = GatewayCapabilityDiscoveryException("connection lost")
        val api = Fake().apply { this.failure = failure }
        val config = ProviderRequestConfig("http://private-ollama.local:8090/v1", null, providerType = "OLLAMA", queuePersistent = false)
        assertProbeFailure(failure, runCatching { GatewayControlNegotiation(api).prepare(config) }.exceptionOrNull())
        assertEquals(1, api.probes)
    }

    @Test fun unicodeDisplayLabelsAreCapturedOnlyAfterTheRealGatewayAcceptsTheirHeaders() = runBlocking {
        val fixture = requireNotNull(javaClass.classLoader?.getResourceAsStream("gateway-v15-capabilities-full.json")).bufferedReader().use { it.readText() }
        val accepted = listOf("X-Gateway-Profile-ID", "x-gateway-profile-name-base64")
        val payload = JsonObject(Json.parseToJsonElement(fixture).jsonObject + ("accepted_request_headers" to JsonArray(accepted.map(::JsonPrimitive)))).toString()
        val config = ProviderRequestConfig(
            "https://profile-label-negotiation.example/v1",
            "selected-account",
            profileUid = "selected-profile_2",
            profileName = " Local · 東京 🦙 ",
            extraHeaders = mapOf("X-Gateway-Cache-Reuse" to "1024", "x-gateway-profile-id" to "untrusted", "X-Gateway-Profile-Name-Base64" to "dW50cnVzdGVk")
        )
        var probes = 0
        HttpClient(
            MockEngine { request ->
                probes++
                assertEquals("GET", request.method.value)
                assertEquals("/v1/gateway/capabilities", request.url.encodedPath)
                assertEquals("Bearer selected-account", request.headers["Authorization"])
                assertEquals(null, request.headers["X-Gateway-Profile-ID"])
                assertEquals(null, request.headers["X-Gateway-Profile-Name-Base64"])
                respond(payload)
            }
        ).use { http ->
            val network = mockk<NetworkClient>()
            every { network() } returns http
            every { network.gatewayReadClient() } returns http
            val prepared = GatewayControlNegotiation(GatewayAPIImpl(network)).prepare(config)
            assertEquals("selected-profile_2", prepared.extraHeaders["X-Gateway-Profile-ID"])
            val encoded = requireNotNull(prepared.extraHeaders["X-Gateway-Profile-Name-Base64"])
            assertTrue(encoded.matches(Regex("[A-Za-z0-9_-]+")))
            assertEquals(config.profileName, Base64.getUrlDecoder().decode(encoded).toString(Charsets.UTF_8))
            assertEquals(2, prepared.extraHeaders.size)
            assertEquals(GatewayClientDiagnostics.routeIdentity(config), GatewayClientDiagnostics.routeIdentity(prepared))
            assertEquals(config.token, prepared.token)
            assertEquals(config.profileUid, prepared.profileUid)
            assertEquals(1, probes)
        }
    }

    @Test fun eachDisplayHeaderRequiresItsOwnAcceptanceAndDirectRoutesNeverReceiveThem() = runBlocking {
        val possibilities = listOf(null, emptyList(), listOf("X-Gateway-Profile-ID"), listOf("X-Gateway-Profile-Name-Base64"))
        for ((index, headers) in possibilities.withIndex()) {
            val api = Fake(headers?.let { GatewayCapabilities(gatewayVersion = "15.0.0", acceptedRequestHeaders = it) })
            val config = ProviderRequestConfig("https://profile-label-unaccepted-$index.example/v1", null, profileUid = "saved", profileName = "Saved profile", extraHeaders = mapOf("X-Gateway-Cache-Reuse" to "1024"))
            val prepared = GatewayControlNegotiation(api).prepare(config)
            assertEquals(headers.orEmpty().toSet(), prepared.extraHeaders.keys)
            assertEquals(1, api.probes)
        }
    }

    @Test fun displayMetadataBoundsUseUtf8BytesAndUnsafeIdentifiersCannotBecomeHeaders() = runBlocking {
        val accepted = listOf("X-Gateway-Profile-ID", "X-Gateway-Profile-Name-Base64")
        val instance = "9".repeat(32)
        val api = Fake(GatewayCapabilities(gatewayVersion = "15.0.0", instanceId = instance, acceptedRequestHeaders = accepted))
        val negotiation = GatewayControlNegotiation(api)
        val config = ProviderRequestConfig("https://profile-label-bounds.example/v1", null, profileUid = "p".repeat(160), profileName = "é".repeat(512), extraHeaders = mapOf("X-Gateway-Cache-Reuse" to "1024"))
        GatewayClientDiagnostics.observeInstance(config, instance)
        val prepared = negotiation.prepare(config)
        assertEquals(config.profileUid, prepared.extraHeaders[accepted[0]])
        val bytes = Base64.getUrlDecoder().decode(prepared.extraHeaders[accepted[1]])
        assertEquals(1024, bytes.size)
        assertEquals(config.profileName, bytes.toString(Charsets.UTF_8))
        for (uid in listOf("", "p".repeat(161), "unsafe\r\nX-Injected: yes", "東京", "with space")) {
            val bounded = negotiation.prepare(config.copy(profileUid = uid, profileName = "é".repeat(513)))
            assertTrue(bounded.extraHeaders.isEmpty())
        }
        for (name in listOf(" ", "\uD800", "a".repeat(1025), "name\nsecond line", "name\u0085")) {
            assertEquals(setOf(accepted[0]), negotiation.prepare(config.copy(profileName = name)).extraHeaders.keys)
        }
        assertEquals(1, api.probes)
    }

    @Test fun capturedDisplayMetadataDoesNotReenableDiagnosticsOrChangeCapabilityIdentity() = runBlocking {
        val enabled = LocalDiagnosticsPolicy.enabled
        try {
            LocalDiagnosticsPolicy.setEnabled(true)
            val headers = listOf("X-Gateway-Profile-ID", "X-Gateway-Profile-Name-Base64", GatewayClientDiagnostics.CLIENT_HEADER, "traceparent")
            val api = Fake(GatewayCapabilities(gatewayVersion = "15.0.0", acceptedRequestHeaders = headers))
            val negotiation = GatewayControlNegotiation(api)
            val captured = GatewayClientDiagnostics.withHeaders(ProviderRequestConfig("https://profile-label-diagnostics.example/v1", "account", profileUid = "first", profileName = "First", providerType = "LLAMA"), "model")
            GatewayClientDiagnostics.observeInstance(captured, "8".repeat(32))
            LocalDiagnosticsPolicy.setEnabled(false)
            val first = negotiation.prepare(captured)
            val renamed = negotiation.prepare(captured.copy(profileUid = "second", profileName = "Renamed 東京"))
            assertEquals(setOf(headers[0], headers[1]), first.extraHeaders.keys)
            assertEquals(setOf(headers[0], headers[1]), renamed.extraHeaders.keys)
            assertEquals("second", renamed.extraHeaders[headers[0]])
            assertEquals("Renamed 東京", Base64.getUrlDecoder().decode(renamed.extraHeaders[headers[1]]).toString(Charsets.UTF_8))
            assertEquals(GatewayClientDiagnostics.routeIdentity(first), GatewayClientDiagnostics.routeIdentity(renamed))
            assertFalse(api.configurations.single().extraHeaders.keys.any { it.startsWith("X-Gateway-", true) || it.equals("traceparent", true) || it.equals("X-Request-ID", true) })
            assertEquals(1, api.probes)
        } finally {
            LocalDiagnosticsPolicy.setEnabled(enabled)
        }
    }

    @Test fun knownGatewaysWithoutControlsStillVerifyTheirSelectedRoute() = runBlocking {
        for (provider in listOf("LLAMA", "OLLAMA", "CUSTOM", "OPENAI")) {
            val instance = "a".repeat(32)
            val api = Fake(GatewayCapabilities(gatewayVersion = "15.0.0", instanceId = instance))
            val negotiation = GatewayControlNegotiation(api)
            val endpoint = "https://${provider.lowercase()}.headerless-gateway.example/v1"
            val config = ProviderRequestConfig(endpoint, "selected-account", providerType = provider, profileUid = "selected-profile", lockedApiUrl = endpoint, lockedModel = "selected-model", extraHeaders = mapOf("X-Client" to "app"))
            GatewayClientDiagnostics.observe(config, 200) { if (it == "X-Gateway-Instance-ID") instance else null }
            repeat(2) { assertEquals(config, negotiation.prepare(config)) }
            assertEquals(1, api.probes)
            assertEquals(listOf(config), api.configurations)
        }
    }

    @Test fun knownGatewayWithoutControlsCannotBecomeDirectWhenCapabilitiesDisappear() = runBlocking {
        val api = Fake()
        val config = ProviderRequestConfig("https://headerless-missing-capabilities.example/v1", null, providerType = "OLLAMA")
        GatewayClientDiagnostics.observeInstance(config, "b".repeat(32))
        val failure = runCatching { GatewayControlNegotiation(api).prepare(config) }.exceptionOrNull()
        assertTrue(failure is GatewayCapabilityDiscoveryException)
        assertTrue(failure?.message.orEmpty().startsWith("GATEWAY_CAPABILITY_UNAVAILABLE:"))
        assertEquals(1, api.probes)
        assertEquals(listOf(config), api.configurations)
    }

    @Test fun knownGatewayWithoutControlsPreservesDiscoveryFailures() = runBlocking {
        val failure = GatewayCapabilityDiscoveryException("GATEWAY_CAPABILITY_UNAVAILABLE: The gateway is unreachable")
        val api = Fake().apply { this.failure = failure }
        val config = ProviderRequestConfig("https://headerless-discovery-failure.example/v1", null, providerType = "OLLAMA")
        GatewayClientDiagnostics.observeInstance(config, "c".repeat(32))
        assertProbeFailure(failure, runCatching { GatewayControlNegotiation(api).prepare(config) }.exceptionOrNull())
        assertEquals(1, api.probes)
    }

    @Test fun knownGatewayWithoutControlsRefreshesCapabilitiesAfterAnObservedRestart() = runBlocking {
        val instance = "d".repeat(32)
        val api = Fake(GatewayCapabilities(gatewayVersion = "15.0.0", instanceId = instance))
        val negotiation = GatewayControlNegotiation(api)
        val config = ProviderRequestConfig("https://headerless-restart.example/v1", null, providerType = "OLLAMA")
        GatewayClientDiagnostics.observeInstance(config, instance)
        assertEquals(config, negotiation.prepare(config))
        GatewayClientDiagnostics.observeInstance(config, "e".repeat(32))
        api.capability = null
        assertTrue(runCatching { negotiation.prepare(config) }.exceptionOrNull() is GatewayCapabilityDiscoveryException)
        assertEquals(2, api.probes)
    }

    @Test fun observedGatewayIdentityDoesNotApplyToAnotherRouteOrAccount() = runBlocking {
        val config = ProviderRequestConfig("https://headerless-identity.example/v1", "gateway-account", providerType = "OLLAMA", extraHeaders = mapOf("X-Api-Key" to "gateway-key"))
        GatewayClientDiagnostics.observeInstance(config, "f".repeat(32))
        val api = Fake()
        val negotiation = GatewayControlNegotiation(api)
        val directRoutes = listOf(config.copy(apiUrl = "https://another-headerless-identity.example/v1"), config.copy(token = "direct-account"), config.copy(extraHeaders = mapOf("X-Api-Key" to "direct-key")))
        val scopedHeaders = setOf("x-gateway-installation-id", "x-gateway-principal-id", "x-gateway-conversation-retention")
        for (direct in directRoutes) {
            assertEquals("unobserved", GatewayClientDiagnostics.runtimeEpoch(direct))
            val prepared = negotiation.prepare(direct)
            assertEquals(direct, prepared)
            assertEquals("unobserved", GatewayClientDiagnostics.runtimeEpoch(prepared))
            assertTrue(prepared.extraHeaders.keys.none { it.lowercase() in scopedHeaders })
        }
        assertEquals(3, api.probes)
        assertEquals(directRoutes, api.configurations)
    }

    @Test fun gatewayIdentifiedByUnsupportedCapabilityResponseCannotBecomeDirect() = runBlocking {
        val api = Fake().apply { discoveredInstance = "1".repeat(32) }
        val config = ProviderRequestConfig("https://first-gateway-capability-missing.example/v1", null, extraHeaders = mapOf("X-Gateway-Cache-Reuse" to "1024"))
        val failure = runCatching { GatewayControlNegotiation(api).prepare(config) }.exceptionOrNull()
        assertTrue(failure is GatewayCapabilityDiscoveryException)
        assertTrue(failure?.message.orEmpty().startsWith("GATEWAY_CAPABILITY_UNAVAILABLE:"))
        assertEquals(1, api.probes)
    }

    @Test fun gatewayIdentifiedDuringDiagnosticOnlyDiscoveryPreservesFailure() = runBlocking {
        val enabled = LocalDiagnosticsPolicy.enabled
        LocalDiagnosticsPolicy.setEnabled(true)
        try {
            val failure = GatewayCapabilityDiscoveryException("GATEWAY_CAPABILITY_UNAVAILABLE: The gateway rejected discovery")
            val api = Fake().apply {
                discoveredInstance = "2".repeat(32)
                this.failure = failure
            }
            val config = GatewayClientDiagnostics.withHeaders(ProviderRequestConfig("https://first-gateway-discovery-failure.example/v1", null, providerType = "LLAMA"), "selected-model")
            assertProbeFailure(failure, runCatching { GatewayControlNegotiation(api).prepare(config) }.exceptionOrNull())
            assertEquals(1, api.probes)
        } finally {
            LocalDiagnosticsPolicy.setEnabled(enabled)
        }
    }

    @Test fun inferenceEndpointNeverReceivesUnnegotiatedGatewaySettings() = runBlocking {
        val api = Fake()
        val negotiation = GatewayControlNegotiation(api)
        val config = ProviderRequestConfig("http://192.168.1.2:8080/v1", "secret", extraHeaders = mapOf("X-Gateway-Cache-Reuse" to "1024", "X-Client" to "app"))
        repeat(3) { assertEquals(mapOf("X-Client" to "app"), negotiation.prepare(config).extraHeaders) }
        assertEquals(1, api.probes)
        negotiation.prepare(config.copy(token = "different-account"))
        assertEquals(2, api.probes)
    }

    @Test fun advertisedControlNamesDoNotImplyEffectiveSettings() = runBlocking {
        val negotiation = GatewayControlNegotiation(Fake(GatewayCapabilities(gatewayVersion = "15.0.0", acceptedRequestHeaders = listOf("X-Gateway-Cache-Reuse"))))
        val config = ProviderRequestConfig("http://192.168.1.2:8090/v1", null, extraHeaders = mapOf("X-Gateway-Cache-Reuse" to "1024", "X-Gateway-Unknown" to "true"))
        assertEquals(mapOf("X-Gateway-Cache-Reuse" to "1024"), negotiation.prepare(config).extraHeaders)
    }

    @Test fun profilesOnOneAuthenticatedGatewayShareCapabilityProbeUntilAnObservedRestart() = runBlocking {
        val api = Fake(GatewayCapabilities(gatewayVersion = "15.0.0", instanceId = "c".repeat(32), acceptedRequestHeaders = listOf("X-Gateway-Cache-Reuse")))
        val negotiation = GatewayControlNegotiation(api)
        val first = ProviderRequestConfig("http://cache-reuse.example:8090/v1", "same-account", profileUid = "first", extraHeaders = mapOf("X-Gateway-Cache-Reuse" to "1024"))
        val second = first.copy(profileUid = "second")
        repeat(2) { negotiation.prepare(first) }
        val initialProbes = api.probes
        repeat(3) {
            assertEquals(first.extraHeaders, negotiation.prepare(first).extraHeaders)
            assertEquals(second.extraHeaders, negotiation.prepare(second).extraHeaders)
        }
        assertEquals(initialProbes, api.probes)
        GatewayClientDiagnostics.observeInstance(second, "d".repeat(32))
        api.capability = api.capability?.copy(instanceId = "d".repeat(32))
        negotiation.prepare(first)
        assertEquals(initialProbes + 1, api.probes)
        negotiation.prepare(first.copy(extraHeaders = first.extraHeaders + ("X-Api-Key" to "different")))
        assertEquals(initialProbes + 2, api.probes)
    }

    @Test fun initialDiscoveryFailureStopsBeforeRemovingRequestedIsolation() = runBlocking {
        val api = Fake().apply { failure = GatewayCapabilityDiscoveryException("GATEWAY_CAPABILITY_UNAVAILABLE") }
        val negotiation = GatewayControlNegotiation(api)
        val config = ProviderRequestConfig("https://initial-capability-failure.example/v1", null, extraHeaders = mapOf("X-Gateway-Delegated-Worker" to "true", "X-Gateway-Allow-Local-Tools" to "false"))
        assertTrue(runCatching { negotiation.prepare(config) }.exceptionOrNull() is GatewayCapabilityDiscoveryException)
        assertEquals(1, api.probes)
    }

    @Test fun definiteDirectRouteKeepsIsolationButNeverReceivesOptionalGatewayControls() = runBlocking {
        val negotiation = GatewayControlNegotiation(Fake())
        val isolation = mapOf("X-Gateway-Delegated-Worker" to "true", "X-Gateway-Allow-Local-Tools" to "false", "X-Gateway-Request-Role" to "reviewer")
        val config = ProviderRequestConfig("https://direct-isolation.example/v1", null, extraHeaders = isolation + ("X-Gateway-Cache-Reuse" to "1024"))
        assertEquals(isolation, negotiation.prepare(config).extraHeaders)
    }

    @Test fun aKnownGatewayCannotLoseRequiredControlsAfterAnObservedRestart() = runBlocking {
        val header = "X-Gateway-Allow-Local-Tools"
        val api = Fake(GatewayCapabilities(gatewayVersion = "15.0.0", instanceId = "5".repeat(32), acceptedRequestHeaders = listOf(header)))
        val negotiation = GatewayControlNegotiation(api)
        val config = ProviderRequestConfig("https://restart-controls.example/v1", null, extraHeaders = mapOf(header to "false"))
        assertEquals(config.extraHeaders, negotiation.prepare(config).extraHeaders)
        GatewayClientDiagnostics.observeInstance(config, "6".repeat(32))
        api.capability = GatewayCapabilities(gatewayVersion = "15.0.0", instanceId = "6".repeat(32))
        assertTrue(runCatching { negotiation.prepare(config) }.exceptionOrNull() is GatewayCapabilityDiscoveryException)
        GatewayClientDiagnostics.observeInstance(config, "7".repeat(32))
        api.capability = null
        assertTrue(runCatching { negotiation.prepare(config) }.exceptionOrNull() is GatewayCapabilityDiscoveryException)
    }
}
