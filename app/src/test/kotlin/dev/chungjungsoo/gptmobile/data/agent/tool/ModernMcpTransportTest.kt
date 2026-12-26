package dev.chungjungsoo.gptmobile.data.agent.tool

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModernMcpTransportTest {
    @org.junit.Before fun resetEndpointHealth() = dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()

    @org.junit.After fun clearEndpointHealth() = dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()

    private fun obj(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun rpcError(request: HttpRequestData, error: String) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", obj((request.body as TextContent).text).getValue("id"))
        put("error", obj(error))
    }.toString()
    private val config = McpConnectionConfig("modern", "https://example.com/mcp", false, "Bearer secret")

    @Test fun modernUnknownMethodAndMissingRouteHaveDistinctRepairRulesAndRemainPaused() = runBlocking {
        for ((body, rule) in listOf(
            """{"code":-32601,"message":"private server detail"}""" to "DISCOVERY_METHOD_SUPPORTED_REQUIRED",
            "<html>private missing route</html>" to "ENDPOINT_ROUTE_REQUIRED"
        )) {
            val methods = mutableListOf<String>()
            HttpClient(
                MockEngine { request ->
                    methods += Json.parseToJsonElement((request.body as TextContent).text).jsonObject.getValue("method").jsonPrimitive.content
                    respond(if (body.startsWith("{")) rpcError(request, body) else body, HttpStatusCode.NotFound)
                }
            ).use { client ->
                val manager = McpClientManager(client, modern = ModernMcpTransport(client))
                try {
                    val failure = runCatching { manager.listTools(config, awaitCompletion = true) }.exceptionOrNull()
                    assertTrue(failure is McpProtocolConfigurationException)
                    failure as McpProtocolConfigurationException
                    assertEquals(404, failure.httpStatus)
                    assertEquals(rule, failure.validationRule)
                    assertEquals(if (rule == "ENDPOINT_ROUTE_REQUIRED") "endpoint" else "server_discover", failure.validationField)
                    assertFalse(failure.message.orEmpty().contains("private"))
                    assertTrue(runCatching { manager.listTools(config, awaitCompletion = true) }.isFailure)
                    assertEquals(listOf("server/discover"), methods)
                    assertEquals(false, manager.healthSnapshot(config.connectionUid).failureRetryable)
                    assertEquals(rule, manager.healthSnapshot(config.connectionUid).lastValidationRule)
                    assertTrue(runCatching { manager.listTools(config, forceRefresh = true, awaitCompletion = true) }.isFailure)
                    assertEquals(listOf("server/discover", "server/discover"), methods)
                } finally {
                    manager.closeAll()
                }
            }
        }
    }

    @Test fun modernRequestsCarryMetadataAndMirroredHeadersAndDecodeRequestScopedSse() = runBlocking {
        val methods = mutableListOf<String>()
        val engine = MockEngine { request ->
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            val method = body.getValue("method").jsonPrimitive.content
            methods += method
            assertEquals(method, request.headers["Mcp-Method"])
            assertEquals(ModernMcpTransport.VERSION, request.headers["MCP-Protocol-Version"])
            assertEquals(ModernMcpTransport.VERSION, body.getValue("params").jsonObject.getValue("_meta").jsonObject.getValue("io.modelcontextprotocol/protocolVersion").jsonPrimitive.content)
            val result = when (method) {
                "server/discover" -> obj("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                "tools/list" -> obj("""{"resultType":"complete","tools":[{"name":"echo","description":"Echo","inputSchema":{"type":"object","properties":{"region":{"type":"string","x-mcp-header":"Region"}}}}]}""")
                else -> {
                    assertEquals("=?base64?5p2x5Lqs?=", request.headers["Mcp-Param-Region"])
                    assertEquals("echo", request.headers["Mcp-Name"])
                    obj("""{"resultType":"complete","content":[{"type":"text","text":"complete"}]}""")
                }
            }
            val reply = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", body.getValue("id"))
                put("result", result)
            }.toString()
            if (method == "tools/call") {
                respond(": keep alive\n\ndata: $reply\n\n", headers = headersOf("Content-Type", "text/event-stream"))
            } else {
                respond(reply, headers = headersOf("Content-Type", "application/json"))
            }
        }
        HttpClient(engine).use { client ->
            val modern = ModernMcpTransport(client)
            val manager = McpClientManager(client, modern = modern)
            assertEquals(listOf("echo"), manager.listTools(config).map { it.name })
            manager.callTool(config, "echo", obj("""{"region":"東京"}"""))
            assertEquals(listOf("server/discover", "tools/list", "tools/call"), methods)
            manager.closeAll()
        }
    }

    @Test fun argumentConsentIsRecheckedAfterModernDiscoveryBeforeToolsCall() = runBlocking {
        val methods = mutableListOf<String>()
        var allowed = true
        HttpClient(
            MockEngine { request ->
                val body = obj((request.body as TextContent).text)
                val method = body.getValue("method").jsonPrimitive.content
                methods += method
                val result = when (method) {
                    "server/discover" -> obj("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                    "tools/list" -> {
                        allowed = false
                        obj("""{"resultType":"complete","tools":[{"name":"issue_write","inputSchema":{"type":"object"}}]}""")
                    }
                    else -> error("Revoked consent must prevent tools/call")
                }
                respond(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", body.getValue("id"))
                        put("result", result)
                    }.toString(),
                    headers = headersOf("Content-Type", "application/json")
                )
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            try {
                val tool = McpAgentTool(
                    definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("issue_write", "Test", obj("""{"type":"object"}""")),
                    authType = dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType.NONE,
                    config = { _, _ -> config },
                    remoteToolName = "issue_write",
                    clientManager = manager,
                    argumentAdmission = { if (!allowed) throw McpLocalToolRejection("GITHUB_COPILOT_DISABLED", "Consent revoked.", "arguments") }
                )
                val result = tool.execute("revoked", JsonObject(emptyMap()))
                assertEquals("GITHUB_COPILOT_DISABLED", result.errorCode)
                assertFalse(result.dispatched)
                assertEquals(listOf("server/discover", "tools/list"), methods)
                assertTrue(manager.healthSnapshot(config.connectionUid).toolsReady)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun consentRevokedDuringElicitationBlocksContinuationWithoutClaimingTheOriginalWasUnsent() = runBlocking {
        val methods = mutableListOf<String>()
        val allowed = java.util.concurrent.atomic.AtomicBoolean(true)
        val interactions = McpInteractions()
        HttpClient(
            MockEngine { request ->
                val body = obj((request.body as TextContent).text)
                val method = body.getValue("method").jsonPrimitive.content
                methods += method
                val result = when (method) {
                    "server/discover" -> obj("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                    "tools/list" -> obj("""{"resultType":"complete","tools":[{"name":"issue_write","inputSchema":{"type":"object"}}]}""")
                    "tools/call" -> obj("""{"resultType":"input_required","requestState":{"operation":"existing"},"inputRequests":{"choice":{"method":"elicitation/create","params":{"message":"Continue?","requestedSchema":{"type":"object","properties":{"answer":{"type":"string"}}}}}}}""")
                    else -> error("Unexpected method: $method")
                }
                respond(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", body.getValue("id"))
                        put("result", result)
                    }.toString(),
                    headers = headersOf("Content-Type", "application/json")
                )
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client, interactions))
            try {
                val tool = McpAgentTool(
                    definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("issue_write", "Test", obj("""{"type":"object"}""")),
                    authType = dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType.NONE,
                    config = { _, _ -> config },
                    remoteToolName = "issue_write",
                    clientManager = manager,
                    argumentAdmission = { if (!allowed.get()) throw McpLocalToolRejection("GITHUB_COPILOT_DISABLED", "Consent revoked.", "arguments") }
                )
                val running = async { tool.execute("original", JsonObject(emptyMap())) }
                val input = withTimeout(5000) { interactions.pending.first { it.isNotEmpty() }.single() }
                allowed.set(false)
                interactions.respond(input.id, buildJsonObject { put("answer", "yes") })
                val result = withTimeout(5000) { running.await() }
                assertEquals("DISPATCH_OUTCOME_UNKNOWN", result.errorCode)
                assertTrue(result.dispatched)
                assertEquals(kotlinx.serialization.json.JsonPrimitive("GITHUB_COPILOT_DISABLED"), result.executionReceipt?.get("cause_code"))
                assertEquals(1, methods.count { it == "tools/call" })
                assertTrue(interactions.pending.value.isEmpty())
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun legacySessionErrorSelectsOneInitializationWithoutRepeatingModernDiscovery() = runBlocking {
        val methods = mutableListOf<String>()
        HttpClient(
            MockEngine { request ->
                if (request.method.value == "GET") return@MockEngine respond("", HttpStatusCode.MethodNotAllowed)
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val method = body.getValue("method").jsonPrimitive.content
                methods += method
                when (method) {
                    "server/discover" -> respond(rpcError(request, """{"code":-32000,"message":"Session required"}"""), HttpStatusCode.BadRequest, headersOf("Content-Type", "application/json"))
                    "notifications/initialized" -> respond("", HttpStatusCode.Accepted)
                    else -> {
                        val result = when (method) {
                            "initialize" -> obj("""{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"legacy","version":"1"}}""")
                            "tools/list" -> obj("""{"tools":[{"name":"echo","description":"Echo","inputSchema":{"type":"object"}}]}""")
                            else -> error("Unexpected method $method")
                        }
                        respond(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("id", body.getValue("id"))
                                put("result", result)
                            }.toString(),
                            headers = headersOf("Content-Type", "application/json")
                        )
                    }
                }
            }
        ) { install(SSE) }.use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            try {
                assertEquals(listOf("echo"), manager.listTools(config).map { it.name })
                assertEquals(listOf("echo"), manager.listTools(config).map { it.name })
                assertEquals(listOf("server/discover", "initialize", "notifications/initialized", "tools/list"), methods)
                assertEquals(0, manager.healthSnapshot(config.connectionUid).consecutiveFailures)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun legacyAdvertisedVersionsFallBackAndCacheTheDecision() = runBlocking {
        var requests = 0
        HttpClient(
            MockEngine { request ->
                requests++
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val reply = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", body.getValue("id"))
                    put("result", obj("""{"resultType":"complete","supportedVersions":["2024-11-05","2025-03-26"]}"""))
                }
                respond(reply.toString(), headers = headersOf("Content-Type", "application/json"))
            }
        ).use { client ->
            val transport = ModernMcpTransport(client)
            assertFalse(transport.supports(config))
            assertFalse(transport.supports(config))
            assertEquals(1, requests)
        }
    }

    @Test fun unsupportedDiscoveryIsCachedAcrossTurnsAndExplicitRefreshReprobes() = runBlocking {
        var requests = 0
        var now = 1_000L
        HttpClient(
            MockEngine { request ->
                requests++
                respond(rpcError(request, """{"code":-32601,"message":"Method not found"}"""), HttpStatusCode.BadRequest, headersOf("Content-Type", "application/json"))
            }
        ).use { client ->
            val transport = ModernMcpTransport(client, nowMs = { now })
            assertFalse(transport.supports(config))
            now += 90_000
            assertFalse(transport.supports(config))
            assertEquals(1, requests)
            assertFalse(transport.supports(config, refresh = true))
            assertEquals(2, requests)
        }
    }

    @Test fun missingDiscoveryVersionsPauseUntilExplicitReconnectOrConfigurationChange() = runBlocking {
        val methods = mutableListOf<String>()
        var now = 1_000L
        HttpClient(
            MockEngine { request ->
                if (request.method.value == "GET") return@MockEngine respond("", HttpStatusCode.MethodNotAllowed)
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val method = body.getValue("method").jsonPrimitive.content
                methods += method
                if (method == "notifications/initialized") {
                    respond("", HttpStatusCode.Accepted)
                } else {
                    val result = when (method) {
                        "server/discover" -> obj("""{"resultType":"complete"}""")
                        "initialize" -> obj("""{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"legacy-bridge","version":"1"}}""")
                        "tools/list" -> obj("""{"tools":[{"name":"echo","inputSchema":{"type":"object"}}]}""")
                        else -> error("Unexpected MCP method: $method")
                    }
                    val reply = buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", body.getValue("id"))
                        put("result", result)
                    }
                    respond(reply.toString(), headers = headersOf("Content-Type", "application/json"))
                }
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client), nowMs = { now })
            try {
                repeat(6) {
                    assertTrue(runCatching { manager.listTools(config) }.exceptionOrNull() is McpProtocolConfigurationException)
                    now += 600_000
                    dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
                }
                assertEquals(listOf("server/discover"), methods)
                assertEquals(1, manager.healthSnapshot(config.connectionUid).consecutiveFailures)
                assertEquals(Long.MAX_VALUE, manager.healthSnapshot(config.connectionUid).nextRetryAtMs)
                assertTrue(manager.listTools(config, passiveBackoff = true).isEmpty())
                assertTrue(runCatching { manager.listTools(config, forceRefresh = true) }.isFailure)
                assertEquals(2, methods.size)
                val changed = McpConnectionConfig(config.connectionUid, config.endpointUrl, false, "Bearer changed")
                assertTrue(runCatching { manager.listTools(changed) }.isFailure)
                assertEquals(3, methods.size)
                assertTrue(methods.all { it == "server/discover" })
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun incompatibleVersionsRemainAnError() = runBlocking {
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val reply = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", body.getValue("id"))
                    put("result", obj("""{"resultType":"complete","supportedVersions":["2099-01-01"]}"""))
                }
                respond(reply.toString(), headers = headersOf("Content-Type", "application/json"))
            }
        ).use { client ->
            assertTrue(runCatching { ModernMcpTransport(client).supports(config) }.isFailure)
        }
    }

    @Test fun discoveryMethodNotFoundFallsBackOnlyWithLegacyHttpStatuses() = runBlocking {
        for (status in listOf(HttpStatusCode.OK, HttpStatusCode.BadRequest)) {
            var requests = 0
            HttpClient(
                MockEngine { request ->
                    requests++
                    respond(
                        rpcError(request, """{"code":-32601,"message":"Method not found"}"""),
                        status,
                        headers = headersOf("Content-Type", "application/json")
                    )
                }
            ).use { client ->
                val transport = ModernMcpTransport(client)
                assertFalse(transport.supports(config))
                assertFalse(transport.supports(config))
                assertEquals(1, requests)
            }
        }
    }

    @Test fun authenticationErrorsNeverTriggerMethodNotFoundFallback() = runBlocking {
        for (status in listOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden)) {
            HttpClient(
                MockEngine {
                    respond(
                        """{"error":{"code":-32601,"message":"Access denied"}}""",
                        status,
                        headers = headersOf("Content-Type", "application/json")
                    )
                }
            ).use { client ->
                assertTrue(runCatching { ModernMcpTransport(client).supports(config) }.exceptionOrNull() is ModernMcpError)
            }
        }
    }

    @Test fun nonModernBadRequestFallsBackButModernValidationErrorsNeverDowngrade() = runBlocking {
        HttpClient(MockEngine { respond("legacy session missing", HttpStatusCode.BadRequest) }).use { client ->
            assertFalse(ModernMcpTransport(client).supports(config))
        }
        for (code in listOf(-32020, -32021, -32600, -32602, -32700)) {
            HttpClient(MockEngine { request -> respond(rpcError(request, """{"code":$code,"message":"Invalid request"}"""), HttpStatusCode.BadRequest) }).use { client ->
                assertTrue(runCatching { ModernMcpTransport(client).supports(config) }.exceptionOrNull() is McpProtocolConfigurationException)
            }
        }
        HttpClient(MockEngine { respond("""{"error":{"code":-32601,"message":"Method not found"}}""", HttpStatusCode.NotFound) }).use { client ->
            assertTrue(runCatching { ModernMcpTransport(client).supports(config) }.exceptionOrNull() is McpProtocolConfigurationException)
        }
    }

    @Test fun versionNegotiationUsesAdvertisedAlternativesAndRejectsMalformedErrors() = runBlocking {
        for ((data, accepted) in listOf(
            """{"supported":["2025-06-18"],"requested":"2026-07-28"}""" to true,
            """{"supported":[],"requested":"2026-07-28"}""" to false,
            """{"supported":["2026-07-28"],"requested":"2026-07-28"}""" to false,
            """{"supported":["2099-01-01"],"requested":"2026-07-28"}""" to false,
            """{"supported":["2025-06-18"],"requested":"different"}""" to false,
            """{"supported":["2025-06-18"]}""" to false
        )) {
            HttpClient(MockEngine { request -> respond(rpcError(request, """{"code":-32022,"message":"UnsupportedProtocolVersion","data":$data}"""), HttpStatusCode.BadRequest) }).use { client ->
                val result = runCatching { ModernMcpTransport(client).supports(config) }
                if (accepted) assertEquals(false, result.getOrThrow()) else assertTrue(result.exceptionOrNull() is McpProtocolConfigurationException)
            }
        }
    }

    @Test fun negotiationFailuresPreserveOnlyTheObservedStatusAndSafeValidationRule() = runBlocking {
        data class Rejection(val status: HttpStatusCode, val body: String, val rule: String, val field: String)
        val cases = listOf(
            Rejection(HttpStatusCode.OK, """{"capabilities":{}}""", "PROTOCOL_VERSIONS_ARRAY_REQUIRED", "supportedVersions"),
            Rejection(HttpStatusCode.OK, """{"supportedVersions":[]}""", "PROTOCOL_VERSIONS_NONEMPTY_REQUIRED", "supportedVersions"),
            Rejection(HttpStatusCode.OK, """{"supportedVersions":["private-token"]}""", "PROTOCOL_VERSION_FORMAT_REQUIRED", "supportedVersions"),
            Rejection(HttpStatusCode.OK, """{"supportedVersions":["2099-01-01"]}""", "SUPPORTED_PROTOCOL_REQUIRED", "supportedVersions"),
            Rejection(HttpStatusCode.OK, """{"supportedVersions":["2026-07-28"]}""", "CAPABILITIES_OBJECT_REQUIRED", "capabilities"),
            Rejection(HttpStatusCode.OK, """{"supportedVersions":["2026-07-28"],"capabilities":[]}""", "CAPABILITIES_OBJECT_REQUIRED", "capabilities"),
            Rejection(HttpStatusCode.OK, """{"supportedVersions":["2026-07-28"],"capabilities":{},"resultType":"input_required"}""", "DISCOVERY_COMPLETE_REQUIRED", "resultType"),
            Rejection(HttpStatusCode.BadRequest, """{"code":-32022,"message":"private-token","data":{"requested":"private-version","supported":["2025-06-18"]}}""", "REQUESTED_PROTOCOL_MATCH_REQUIRED", "error.data.requested"),
            Rejection(HttpStatusCode.BadRequest, """{"code":-32022,"message":"private-token","data":{"requested":"2026-07-28","supported":[]}}""", "PROTOCOL_VERSIONS_NONEMPTY_REQUIRED", "error.data.supported"),
            Rejection(HttpStatusCode.BadRequest, """{"code":-32602,"message":"private-token","data":{"private-field":"private-value"}}""", "REQUEST_PARAMETERS_ACCEPTANCE_REQUIRED", "params")
        )
        for (case in cases) {
            HttpClient(
                MockEngine { request ->
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    respond(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", body.getValue("id"))
                            put(if (case.status == HttpStatusCode.OK) "result" else "error", obj(case.body))
                        }.toString(),
                        case.status,
                        headersOf("Content-Type", "application/json")
                    )
                }
            ).use { client ->
                val failure = runCatching { ModernMcpTransport(client).supports(config) }.exceptionOrNull()
                assertTrue(failure is McpProtocolConfigurationException)
                failure as McpProtocolConfigurationException
                assertEquals(case.status.value, failure.httpStatus)
                assertEquals(case.rule, failure.validationRule)
                assertEquals(case.field, failure.validationField)
                assertFalse(failure.message.orEmpty().contains("private"))
                assertEquals(null, failure.cause)
                val presented = mcpFailurePresentation(failure, McpConnectionHealth())
                assertEquals(case.status.value, presented.httpStatus)
                assertEquals("CONFIRMED", presented.dispatchEvidence)
                assertEquals(false, presented.retryable)
            }
        }
    }

    @Test fun mismatchedDiscoveryErrorCannotSelectALegacyProtocol() = runBlocking {
        HttpClient(MockEngine { respond("""{"id":"different","error":{"code":-32000,"message":"Session missing"}}""", HttpStatusCode.BadRequest) }).use { client ->
            val failure = runCatching { ModernMcpTransport(client).supports(config) }.exceptionOrNull()
            assertTrue(failure is McpProtocolConfigurationException)
            assertTrue(failure?.message.orEmpty().contains("MCP_RESPONSE_ID_MISMATCH"))
        }
    }

    @Test fun changedGoogleCredentialReprobesDiscoveryAndIsForwarded() = runBlocking {
        val credentials = mutableListOf<String?>()
        HttpClient(
            MockEngine { request ->
                credentials += request.headers["X-Goog-Api-Key"]
                respond("legacy session missing", HttpStatusCode.BadRequest)
            }
        ).use { client ->
            val transport = ModernMcpTransport(client)
            assertFalse(transport.supports(McpConnectionConfig("google", config.endpointUrl, false, googleApiKey = "first")))
            assertFalse(transport.supports(McpConnectionConfig("google", config.endpointUrl, false, googleApiKey = "second")))
            assertEquals(listOf("first", "second"), credentials)
        }
    }

    @Test fun manualChecksAllowColdStartsWithoutExtendingAutomaticDiscovery() = runBlocking {
        val observed = mutableListOf<Long?>()
        val engine = MockEngine { request ->
            observed += request.getCapabilityOrNull(io.ktor.client.plugins.HttpTimeoutCapability)?.requestTimeoutMillis
            respond(rpcError(request, """{"code":-32601,"message":"Method not found"}"""), HttpStatusCode.OK)
        }
        HttpClient(engine) { install(io.ktor.client.plugins.HttpTimeout) }.use { client ->
            val transport = ModernMcpTransport(client)
            listOf(
                McpDiscoveryTrigger.USER_RECONNECT,
                McpDiscoveryTrigger.EXPLICIT_UNSPECIFIED,
                McpDiscoveryTrigger.AUTOMATIC_RESOLUTION,
                McpDiscoveryTrigger.AUTOMATIC_HEALTH,
                McpDiscoveryTrigger.AUDIT_REFRESH
            ).forEach { trigger ->
                kotlinx.coroutines.withContext(McpDiscoveryContext(trigger)) {
                    assertFalse(transport.supports(config, refresh = true))
                }
            }
        }
        assertEquals(listOf(15_000L, 15_000L, 5_000L, 5_000L, 5_000L), observed)
    }

    @Test fun localDiscoveryTransportFailureNeverClaimsLegacySupport() = runBlocking {
        var requests = 0
        val localConfig = McpConnectionConfig("local-modern", "http://127.0.0.1:8101/mcp", true)
        HttpClient(
            MockEngine {
                requests++
                error("local discovery unavailable")
            }
        ).use { client ->
            val modern = ModernMcpTransport(client)
            assertTrue(runCatching { modern.supports(localConfig) }.isFailure)
            assertTrue(runCatching { modern.supports(localConfig) }.isFailure)
            assertEquals(1, requests)
            assertTrue(runCatching { modern.supports(localConfig, refresh = true) }.isFailure)
            assertEquals(2, requests)
        }

        HttpClient(MockEngine { error("remote discovery unavailable") }).use { client ->
            assertTrue(runCatching { ModernMcpTransport(client).supports(config) }.isFailure)
        }
    }

    @Test fun rejectedLegacyInitializationIsNotRepeatedUnchanged() = runBlocking {
        val methods = mutableListOf<String>()
        HttpClient(
            MockEngine { request ->
                if (request.method.value == "GET") return@MockEngine respond("", HttpStatusCode.MethodNotAllowed)
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                methods += body.getValue("method").jsonPrimitive.content
                assertEquals(config.authorizationHeader, request.headers["Authorization"])
                val reply = if (methods.last() == "server/discover") {
                    rpcError(request, """{"code":-32000,"message":"Session required"}""")
                } else {
                    """{"jsonrpc":"2.0","id":null,"error":{"code":-32000,"message":"Malformed endpoint request"}}"""
                }
                respond(reply, HttpStatusCode.BadRequest, headersOf("Content-Type", "application/json"))
            }
        ) { install(SSE) }.use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            try {
                repeat(6) {
                    val failure = runCatching { manager.listTools(config) }.exceptionOrNull()
                    assertTrue(failure is McpProtocolConfigurationException)
                    assertTrue(failure?.message.orEmpty().contains("MCP_INITIALIZATION_SCHEMA_INVALID"))
                }
                assertEquals(listOf("server/discover", "initialize"), methods)
                assertEquals(1, manager.healthSnapshot(config.connectionUid).consecutiveFailures)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun identicalToolsOnAdjacentPagesKeepOneDeclarationAndConflictingSchemasFail() = runBlocking {
        for (conflicting in listOf(false, true)) {
            val methods = mutableListOf<String>()
            HttpClient(
                MockEngine { request ->
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    val method = body.getValue("method").jsonPrimitive.content
                    methods += method
                    val declaration = """{"name":"read","inputSchema":{"type":"object"}}"""
                    val finalDeclaration = if (conflicting) """{"name":"read","inputSchema":{"type":"object","additionalProperties":false}}""" else declaration
                    val result = when {
                        method == "server/discover" -> obj("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                        (body["params"] as? JsonObject)?.get("cursor") == JsonPrimitive("page2") -> obj("""{"tools":[$finalDeclaration]}""")
                        else -> obj("""{"tools":[$declaration],"nextCursor":"page2"}""")
                    }
                    respond(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", body.getValue("id"))
                            put("result", result)
                        }.toString(),
                        headers = headersOf("Content-Type", "application/json")
                    )
                }
            ).use { client ->
                val manager = McpClientManager(client, modern = ModernMcpTransport(client))
                try {
                    val listed = runCatching { manager.listTools(config, awaitCompletion = true) }
                    if (conflicting) {
                        assertTrue(listed.exceptionOrNull() is McpProtocolConfigurationException)
                        assertFalse(manager.catalogueAvailability(config).executionAvailable)
                    } else {
                        assertEquals(listOf("read"), listed.getOrThrow().map { it.name })
                    }
                    assertEquals(listOf("server/discover", "tools/list", "tools/list"), methods)
                } finally {
                    manager.closeAll()
                }
            }
        }
    }

    @Test fun malformedCataloguesNeverPublishReadinessOrRepeatDiscovery() = runBlocking {
        for (catalogue in listOf(
            """{}""",
            """{"tools":{}}""",
            """{"tools":[null]}""",
            """{"tools":[{"name":"read"}]}""",
            """{"tools":[{"name":"read","inputSchema":{"type":"object"}},{"name":"read","inputSchema":{"type":"object"}}]}""",
            """{"tools":[],"nextCursor":5}"""
        )) {
            val methods = mutableListOf<String>()
            HttpClient(
                MockEngine { request ->
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    val method = body.getValue("method").jsonPrimitive.content
                    methods += method
                    val result = if (method == "server/discover") obj("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""") else obj(catalogue)
                    respond(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", body.getValue("id"))
                            put("result", result)
                        }.toString(),
                        headers = headersOf("Content-Type", "application/json")
                    )
                }
            ).use { client ->
                val manager = McpClientManager(client, modern = ModernMcpTransport(client))
                try {
                    repeat(2) { assertTrue(runCatching { manager.listTools(config) }.exceptionOrNull() is McpProtocolConfigurationException) }
                    assertEquals(listOf("server/discover", "tools/list"), methods)
                    assertFalse(manager.catalogueAvailability(config).executionAvailable)
                    assertEquals(null, manager.healthSnapshot(config.connectionUid).availableToolCount)
                } finally {
                    manager.closeAll()
                }
            }
        }
    }

    @Test fun catalogHttp400And404AllowChangedSavedRevisionsForInteractiveAndPassiveDiscovery() = runBlocking {
        val cases = listOf(HttpStatusCode.BadRequest, HttpStatusCode.NotFound).flatMap { status -> listOf(false, true).map { status to it } }
        for ((status, passive) in cases) {
            val methods = mutableListOf<String>()
            var repaired = false
            HttpClient(
                MockEngine { request ->
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    val method = body.getValue("method").jsonPrimitive.content
                    methods += method
                    when (method) {
                        "server/discover" -> respond(
                            buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("id", body.getValue("id"))
                                put("result", obj("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}"""))
                            }.toString(),
                            headers = headersOf("Content-Type", "application/json")
                        )
                        "tools/list" -> if (repaired) {
                            respond(
                                buildJsonObject {
                                    put("jsonrpc", "2.0")
                                    put("id", body.getValue("id"))
                                    put("result", obj("""{"tools":[{"name":"echo","inputSchema":{"type":"object"}}]}"""))
                                }.toString(),
                                headers = headersOf("Content-Type", "application/json")
                            )
                        } else if (status == HttpStatusCode.BadRequest) {
                            respond(
                                rpcError(request, """{"code":-32602,"message":"private server detail"}"""),
                                status,
                                headersOf("Content-Type", "application/json")
                            )
                        } else {
                            respond("<html>private missing route</html>", status, headersOf("Content-Type", "text/html"))
                        }
                        else -> error("Unexpected method $method")
                    }
                }
            ).use { client ->
                val manager = McpClientManager(client, modern = ModernMcpTransport(client))
                val firstRevision = McpConnectionConfig(
                    "catalog-${status.value}",
                    config.endpointUrl,
                    false,
                    config.authorizationHeader,
                    configurationRevision = "a".repeat(64)
                )
                try {
                    val failure = runCatching { manager.listTools(firstRevision, awaitCompletion = true) }.exceptionOrNull()
                    assertTrue(failure is McpProtocolConfigurationException)
                    failure as McpProtocolConfigurationException
                    assertEquals("MCP_CATALOG_CONFIGURATION", failure.diagnosticCode)
                    assertEquals(status.value, failure.httpStatus)
                    assertEquals(if (status == HttpStatusCode.NotFound) "CATALOG_ROUTE_REQUIRED" else "CATALOG_REQUEST_ACCEPTANCE_REQUIRED", failure.validationRule)
                    assertFalse(failure.message.orEmpty().contains("private"))
                    assertEquals(false, manager.healthSnapshot(firstRevision.connectionUid).failureRetryable)
                    assertEquals("catalogue", manager.healthSnapshot(firstRevision.connectionUid).failedStage)
                    assertEquals("PROTOCOL_CONFIGURATION", mcpFailurePresentation(failure, manager.healthSnapshot(firstRevision.connectionUid)).outcome)

                    val firstMethods = methods.toList()
                    if (!passive) dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
                    repeat(3) {
                        if (passive) {
                            assertTrue(manager.listTools(firstRevision, passiveBackoff = true).isEmpty())
                        } else {
                            assertTrue(runCatching { manager.listTools(firstRevision, awaitCompletion = true) }.exceptionOrNull() is McpProtocolConfigurationException)
                        }
                    }
                    assertEquals(firstMethods, methods)

                    repaired = true
                    val repairedRevision = McpConnectionConfig(
                        firstRevision.connectionUid,
                        firstRevision.endpointUrl,
                        firstRevision.allowCleartext,
                        firstRevision.authorizationHeader,
                        configurationRevision = "b".repeat(64)
                    )
                    assertEquals(listOf("echo"), manager.listTools(repairedRevision, awaitCompletion = !passive, passiveBackoff = passive).map { it.name })
                    assertEquals(2, methods.count { it == "server/discover" })
                    assertEquals(2, methods.count { it == "tools/list" })
                    assertEquals(McpConnectionHealthState.CONNECTED, manager.healthSnapshot(repairedRevision.connectionUid).state)
                } finally {
                    manager.closeAll()
                }
            }
        }
    }

    @Test fun invalidToolArgumentsNeverSelectHandshakeFallbackOrRepeatTheCall() = runBlocking {
        val methods = mutableListOf<String>()
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val method = body.getValue("method").jsonPrimitive.content
                methods += method
                if (method == "tools/call") {
                    respond(rpcError(request, """{"code":-32602,"message":"Invalid params"}"""), HttpStatusCode.BadRequest, headersOf("Content-Type", "application/json"))
                } else {
                    val result = if (method == "server/discover") obj("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""") else obj("""{"tools":[{"name":"write","inputSchema":{"type":"object"}}]}""")
                    respond(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", body.getValue("id"))
                            put("result", result)
                        }.toString(),
                        headers = headersOf("Content-Type", "application/json")
                    )
                }
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            try {
                assertTrue(runCatching { manager.callTool(config, "write", JsonObject(emptyMap())) }.exceptionOrNull() is ModernMcpError)
                assertEquals(listOf("server/discover", "tools/list", "tools/call"), methods)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun invalidMirroringIsRejectedAndNullValuesAreOmitted() {
        for (schema in listOf(
            """{"properties":{"x":{"type":"string","x-mcp-header":"bad\r\nheader"}}}""",
            """{"properties":{"x":{"type":"number","x-mcp-header":"X"}}}""",
            """{"items":{"type":"string","x-mcp-header":"X"}}""",
            """{"properties":{"x":{"type":"string","x-mcp-header":"X"},"y":{"type":"string","x-mcp-header":"x"}}}"""
        )) {
            assertTrue(runCatching { ModernMcpTransport.mirroredHeaders(obj(schema), null) }.isFailure)
        }
        val schema = obj("""{"properties":{"x":{"type":"string","x-mcp-header":"X"}}}""")
        assertTrue(ModernMcpTransport.mirroredHeaders(schema, obj("""{"x":null}""")).isEmpty())
        assertEquals("=?base64?IGEg?=", ModernMcpTransport.headerValue(" a "))
        assertTrue(ModernMcpTransport.headerValue("=?base64?literal?=").startsWith("=?base64?PT"))
    }

    @Test fun ambiguousWriteFailureIsNotReplayed() = runBlocking {
        var calls = 0
        val engine = MockEngine { request ->
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            val result = when (body.getValue("method").jsonPrimitive.content) {
                "server/discover" -> obj("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                "tools/list" -> obj("""{"tools":[{"name":"write","inputSchema":{"type":"object","properties":{}}}]}""")
                else -> {
                    calls++
                    return@MockEngine respond("outcome unknown", HttpStatusCode.InternalServerError)
                }
            }
            respond(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", body.getValue("id"))
                    put("result", result)
                }.toString(),
                headers = headersOf("Content-Type", "application/json")
            )
        }
        HttpClient(engine).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            assertTrue(runCatching { manager.callTool(config, "write", JsonObject(emptyMap())) }.isFailure)
            assertEquals(1, calls)
        }
    }

    @Test fun malformedJsonAndSseEnvelopesCannotEstablishDiscovery() = runBlocking {
        for (sse in listOf(false, true)) {
            for ((payload, rule) in listOf(
                """{"result":{}}""" to "JSON_RPC_VERSION_REQUIRED",
                """{"jsonrpc":2.0,"result":{}}""" to "JSON_RPC_VERSION_REQUIRED",
                """{"jsonrpc":"2.0","result":{},"error":{}}""" to "RESPONSE_RESULT_OR_ERROR_REQUIRED",
                """{"jsonrpc":"2.0","error":{"code":"-32601","message":"unknown method"}}""" to "ERROR_OBJECT_REQUIRED"
            )) {
                HttpClient(
                    MockEngine { request ->
                        val frame = JsonObject(obj(payload) + ("id" to obj((request.body as TextContent).text).getValue("id")))
                        respond(if (sse) "data: $frame\n\n" else frame.toString(), headers = headersOf("Content-Type", if (sse) "text/event-stream" else "application/json"))
                    }
                ).use { client ->
                    val failure = runCatching { ModernMcpTransport(client).supports(config) }.exceptionOrNull() as? McpProtocolConfigurationException
                    assertEquals(rule, failure?.validationRule)
                    assertEquals(200, failure?.httpStatus)
                }
            }
        }
    }
}
