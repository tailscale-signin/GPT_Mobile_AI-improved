package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpCatalogueDeadlineTest {
    @org.junit.Before fun reset() = LocalServiceHealth.networkChanged()

    @org.junit.After fun cleanup() = LocalServiceHealth.networkChanged()

    @Test fun sharedTaskDiscoveryKeepsTheOriginatingPhysicalAllowanceAndDoesNotChargeJoiners() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val joined = CompletableDeferred<McpDiscoverySource>()
        val requests = AtomicInteger()
        val originalBudget = dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudget(2, 10_000)
        val joiningBudget = dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudget(0, 10_000)
        val client = HttpClient(
            MockEngine { request ->
                requests.incrementAndGet()
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = if (body.getValue("method").jsonPrimitive.content == "server/discover") {
                    Json.parseToJsonElement("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                } else {
                    started.complete(Unit)
                    release.await()
                    Json.parseToJsonElement("""{"tools":[{"name":"read","inputSchema":{"type":"object"}}]}""")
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
        )
        val manager = McpClientManager(client, modern = ModernMcpTransport(client))
        val config = McpConnectionConfig("task-shared", "https://task-shared.example/mcp", false)
        try {
            val owner = async {
                withContext(dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetScope(originalBudget)) {
                    manager.listToolsWithReceipt(config, true, true, false)
                }
            }
            withTimeout(2000) { started.await() }
            val reader = async {
                withContext(dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetScope(joiningBudget) + McpDiscoveryContext(McpDiscoveryTrigger.AUTOMATIC_RESOLUTION, onSource = { joined.complete(it) })) {
                    manager.listToolsWithReceipt(config, true, true, false)
                }
            }
            assertEquals(McpDiscoverySource.SHARED, withTimeout(2000) { joined.await() })
            reader.cancelAndJoin()
            assertFalse(owner.isCompleted)
            assertEquals(0, joiningBudget.snapshot().used)
            release.complete(Unit)
            assertEquals(listOf("read"), owner.await().tools.map { it.name })
            assertEquals(2, requests.get())
            assertEquals(2, originalBudget.snapshot().used)
            val failure = withContext(dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetScope(originalBudget)) {
                runCatching { manager.listToolsWithReceipt(config, true, true, false) }.exceptionOrNull()
            }
            assertEquals("TOOL_METADATA_REQUEST_LIMIT", failure?.metadataBudgetFailure()?.code)
            assertEquals(2, requests.get())
            assertEquals(null, manager.healthSnapshot(config.connectionUid).lastErrorCode)
            assertEquals(listOf("read"), manager.listTools(config).map { it.name })
        } finally {
            release.complete(Unit)
            manager.closeAll()
            client.close()
        }
    }

    @Test fun originalTaskDeadlineCancelsItsProducerWithoutMarkingTheEndpointUnreachable() = runBlocking {
        val stopped = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val budget = dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudget(4, 10_000)
        val client = HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                if (body.getValue("method").jsonPrimitive.content == "server/discover") {
                    respond(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", body.getValue("id"))
                            put("result", Json.parseToJsonElement("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}"""))
                        }.toString(),
                        headers = headersOf("Content-Type", "application/json")
                    )
                } else {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        stopped.complete(Unit)
                    }
                }
            }
        )
        val manager = McpClientManager(client, modern = ModernMcpTransport(client), catalogueTimeoutMs = 5000)
        val config = McpConnectionConfig("task-deadline", "https://task-deadline.example/mcp", false)
        try {
            budget.narrowDeadline(500)
            val owner = async {
                withContext(dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetScope(budget)) {
                    runCatching { manager.listToolsWithReceipt(config, true, true, false) }.exceptionOrNull()
                }
            }
            withTimeout(2000) { started.await() }
            assertEquals("TOOL_METADATA_DEADLINE_REACHED", withTimeout(2000) { owner.await() }?.metadataBudgetFailure()?.code)
            withTimeout(2000) { stopped.await() }
            withTimeout(2000) { while (manager.catalogueAvailability(config).refreshing) delay(10) }
            assertEquals(null, manager.healthSnapshot(config.connectionUid).lastErrorCode)
            assertFalse(manager.catalogueAvailability(config).executionAvailable)
            assertEquals(2, budget.snapshot().used)
        } finally {
            manager.closeAll()
            client.close()
        }
    }

    @Test fun auditOwnsItsProducerAndSharedCallerDoesNotMarkAnotherDispatch() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val shared = CompletableDeferred<McpDiscoverySource>()
        val client = HttpClient(MockEngine { error("No network request expected") })
        val manager = McpClientManager(client)
        val config = McpConnectionConfig("audit-owner", "https://audit-owner.example/mcp", false)
        try {
            val owner = async {
                withContext(
                    McpDiscoveryContext(McpDiscoveryTrigger.AUDIT_REFRESH, beforeOwnedDispatch = {
                        started.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            stopped.complete(Unit)
                        }
                    })
                ) { manager.listToolsWithReceipt(config, forceRefresh = true, awaitCompletion = true, passiveBackoff = false) }
            }
            withTimeout(2000) { started.await() }
            val reader = async {
                withContext(McpDiscoveryContext(McpDiscoveryTrigger.AUDIT_REFRESH, beforeOwnedDispatch = { error("Shared reads cannot dispatch") }, onSource = { shared.complete(it) })) {
                    manager.listToolsWithReceipt(config, forceRefresh = true, awaitCompletion = true, passiveBackoff = false)
                }
            }
            assertEquals(McpDiscoverySource.SHARED, withTimeout(2000) { shared.await() })
            reader.cancelAndJoin()
            assertFalse(stopped.isCompleted)
            owner.cancelAndJoin()
            withTimeout(2000) { stopped.await() }
        } finally {
            manager.closeAll()
            client.close()
        }
    }

    @Test fun independentDiscoveryIsConcurrentAndInteractiveTimeoutRetainsSingleFlightProducer() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val client = HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val method = body.getValue("method").jsonPrimitive.content
                val result = if (method == "server/discover") {
                    Json.parseToJsonElement("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                } else {
                    calls.getOrPut(request.url.host) { AtomicInteger() }.incrementAndGet()
                    release.await()
                    Json.parseToJsonElement("""{"tools":[{"name":"read","inputSchema":{"type":"object"}}]}""")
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
        )
        val manager = McpClientManager(client, modern = ModernMcpTransport(client))
        val configs = (1..3).map { McpConnectionConfig("c$it", "https://catalogue$it.example/mcp", false, "Bearer same-scope") }
        try {
            assertTrue(configs.all { manager.catalogueDiscovery(it.connectionUid).state == ToolCatalogDiscoveryState.NOT_DISCOVERED })
            val start = System.nanoTime()
            val jobs = configs.map { async { manager.listTools(it) } }
            withTimeout(1500) { while (calls.size < 3) delay(10) }
            assertTrue(jobs.awaitAll().all { it.isEmpty() })
            assertTrue((System.nanoTime() - start) / 1_000_000 < 3500)
            assertTrue(configs.all { manager.catalogueAvailability(it).refreshing })
            val pending = configs.associate { it.connectionUid to manager.catalogueDiscovery(it.connectionUid) }
            assertTrue(pending.values.all { it.state == ToolCatalogDiscoveryState.PENDING && it.knownSchemaCount == null })
            release.complete(Unit)
            withTimeout(2000) { while (configs.any { manager.peekTools(it) == null }) delay(10) }
            configs.forEach { config ->
                assertEquals(listOf("read"), manager.listTools(config).map { it.name })
                assertEquals(listOf("read"), manager.peekToolsForConnection(config.connectionUid, config.endpointUrl, config.allowCleartext)?.map { it.name })
                assertTrue(manager.catalogueAvailability(config).schemaKnown)
                val completed = manager.catalogueDiscovery(config.connectionUid)
                assertEquals(ToolCatalogDiscoveryState.READY, completed.state)
                assertEquals(1, completed.knownSchemaCount)
                assertFalse(pending.getValue(config.connectionUid).revision == completed.revision)
            }
            assertTrue(calls.values.all { it.get() == 1 })
        } finally {
            release.complete(Unit)
            manager.closeAll()
            client.close()
        }
    }

    @Test fun totalDiscoveryDeadlineCancelsProducerAndRecordsExplicitHealthWithoutInventingSchema() = runBlocking {
        val canceled = CompletableDeferred<Unit>()
        val client = HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                if (body.getValue("method").jsonPrimitive.content == "server/discover") {
                    respond(
                        buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", body.getValue("id"))
                            put("result", Json.parseToJsonElement("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}"""))
                        }.toString(),
                        headers = headersOf("Content-Type", "application/json")
                    )
                } else {
                    try {
                        delay(30_000)
                    } finally {
                        canceled.complete(Unit)
                    }
                    error("Discovery deadline must cancel this page")
                }
            }
        )
        val manager = McpClientManager(client, modern = ModernMcpTransport(client), catalogueTimeoutMs = 8000L)
        val config = McpConnectionConfig("deadline", "https://deadline.example/mcp", false)
        try {
            assertTrue(manager.listTools(config).isEmpty())
            withTimeout(9000) { canceled.await() }
            withTimeout(1000) { while (manager.catalogueAvailability(config).refreshing) delay(10) }
            assertFalse(manager.catalogueAvailability(config).schemaKnown)
            assertFalse(manager.catalogueAvailability(config).executionAvailable)
            assertTrue(manager.healthSnapshot(config.connectionUid).lastError.orEmpty().contains("8000"))
            val failed = manager.catalogueDiscovery(config.connectionUid)
            assertTrue(failed.state in setOf(ToolCatalogDiscoveryState.FAILED, ToolCatalogDiscoveryState.RECOVERY_BACKOFF))
            assertEquals("MCP_CATALOG_TIMEOUT", failed.errorCode)
            assertEquals(null, failed.knownSchemaCount)
        } finally {
            manager.closeAll()
            client.close()
        }
    }

    @Test fun healthCheckWaitsForSlowCatalogueInsteadOfReportingZeroTools() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val client = HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = if (body.getValue("method").jsonPrimitive.content == "server/discover") {
                    Json.parseToJsonElement("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                } else {
                    release.await()
                    Json.parseToJsonElement("""{"tools":[{"name":"read","inputSchema":{"type":"object"}}]}""")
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
        )
        val manager = McpClientManager(client, modern = ModernMcpTransport(client))
        val config = McpConnectionConfig("health-slow", "https://health-slow.example/mcp", false)
        try {
            val health = async { manager.listTools(config, awaitCompletion = true) }
            // The interactive deadline expires while discovery is still running.
            assertTrue(manager.listTools(config).isEmpty())
            assertFalse(health.isCompleted)
            release.complete(Unit)
            assertEquals(listOf("read"), withTimeout(2000) { health.await() }.map { it.name })
            assertTrue(manager.catalogueAvailability(config).executionAvailable)
        } finally {
            release.complete(Unit)
            manager.closeAll()
            client.close()
        }
    }

    @Test fun healthCheckDeadlineIsAReportedFailureAndDoesNotCancelCaller() = runBlocking {
        val client = HttpClient(
            MockEngine {
                delay(30_000)
                error("Must time out")
            }
        )
        val manager = McpClientManager(client, modern = ModernMcpTransport(client), catalogueTimeoutMs = 100L)
        val config = McpConnectionConfig("health-timeout", "https://health-timeout.example/mcp", false)
        try {
            val failure = runCatching { manager.listTools(config, awaitCompletion = true) }.exceptionOrNull()
            assertTrue(failure is McpCatalogueTimeoutException)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            assertFalse(manager.catalogueAvailability(config).executionAvailable)
        } finally {
            manager.closeAll()
            client.close()
        }
    }

    @Test fun lastKnownCatalogueRemainsAvailableDuringTransientNetworkRecovery() = runBlocking {
        val client = HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = if (body.getValue("method").jsonPrimitive.content == "server/discover") {
                    Json.parseToJsonElement("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                } else {
                    Json.parseToJsonElement("""{"tools":[{"name":"read","inputSchema":{"type":"object"}}]}""")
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
        )
        val manager = McpClientManager(client, modern = ModernMcpTransport(client))
        val config = McpConnectionConfig("offline-catalogue", "https://offline.example/mcp", false)
        try {
            assertEquals(listOf("read"), manager.listTools(config).map { it.name })
            LocalServiceHealth.networkChanged()
            manager.resetHealth(config.connectionUid) // RECOVERING: a fresh handshake is pending.
            assertEquals(
                listOf("read"),
                manager.peekToolsForConnection(config.connectionUid, config.endpointUrl, config.allowCleartext)?.map { it.name }
            )
        } finally {
            manager.closeAll()
            client.close()
        }
    }

    @Test fun changingNetworkEpochInvalidatesExecutionWithoutLosingKnownSchemas() = runBlocking {
        val client = HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = if (body.getValue("method").jsonPrimitive.content == "server/discover") {
                    Json.parseToJsonElement("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                } else {
                    Json.parseToJsonElement("""{"tools":[{"name":"read","inputSchema":{"type":"object"}}]}""")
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
        )
        val manager = McpClientManager(client, modern = ModernMcpTransport(client))
        val config = McpConnectionConfig("network-epoch", "https://network-epoch.example/mcp", false)
        try {
            manager.listTools(config, awaitCompletion = true)
            assertTrue(manager.catalogueAvailability(config).executionAvailable)
            LocalServiceHealth.networkChanged()
            assertFalse(manager.catalogueAvailability(config).executionAvailable)
            assertFalse(manager.catalogueAvailability(config).connectionHealthy)
            assertEquals(ToolCatalogDiscoveryState.STALE, manager.catalogueDiscovery(config.connectionUid).state)
            manager.listTools(config, awaitCompletion = true)
            assertTrue(manager.catalogueAvailability(config).executionAvailable)
        } finally {
            manager.closeAll()
            client.close()
        }
    }

    @Test fun staleHeartbeatRequiresFreshCatalogBeforeClaimingExecutionAvailable() = runBlocking {
        var now = 1000L
        var catalogs = 0
        val client = HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = if (body.getValue("method").jsonPrimitive.content == "server/discover") {
                    Json.parseToJsonElement("""{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""")
                } else {
                    catalogs++
                    Json.parseToJsonElement("""{"tools":[{"name":"read","inputSchema":{"type":"object"}}]}""")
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
        )
        val manager = McpClientManager(client, nowMs = { now }, modern = ModernMcpTransport(client, nowMs = { now }))
        val config = McpConnectionConfig("heartbeat", "https://heartbeat.example/mcp", false)
        try {
            manager.listTools(config, awaitCompletion = true)
            assertTrue(manager.catalogueAvailability(config).executionAvailable)
            now += 60_001
            assertTrue(manager.catalogueAvailability(config).schemaKnown)
            assertFalse(manager.catalogueAvailability(config).executionAvailable)
            manager.listTools(config, awaitCompletion = true)
            assertEquals(2, catalogs)
            assertTrue(manager.catalogueAvailability(config).executionAvailable)
        } finally {
            manager.closeAll()
            client.close()
        }
    }
}
