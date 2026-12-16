package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpCatalogueExecutionSafetyTest {
    @org.junit.Before fun resetEndpointHealth() = LocalServiceHealth.networkChanged()

    @org.junit.After fun clearEndpointHealth() = LocalServiceHealth.networkChanged()

    @Test fun aToolRemovedAfterReconnectCannotExecuteFromTheOldSchema() = runBlocking {
        var toolName = "old_write"
        var calls = 0
        var discoveries = 0
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = when (body.getValue("method").jsonPrimitive.content) {
                    "server/discover" -> """{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}"""
                    "tools/list" -> {
                        discoveries++
                        """{"tools":[{"name":"$toolName","inputSchema":{"type":"object"}}]}"""
                    }
                    else -> {
                        calls++
                        """{"content":[]}"""
                    }
                }
                respond(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", body.getValue("id"))
                        put("result", Json.parseToJsonElement(result))
                    }.toString(),
                    headers = headersOf("Content-Type", "application/json")
                )
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            val config = McpConnectionConfig("catalogue-safety", "https://catalogue.example/mcp", false)
            try {
                assertEquals(listOf("old_write"), manager.listTools(config, awaitCompletion = true).map { it.name })
                assertTrue(manager.catalogueAvailability(config).executionAvailable)
                manager.close(config.connectionUid)
                assertTrue(manager.catalogueAvailability(config).schemaKnown)
                assertFalse(manager.catalogueAvailability(config).executionAvailable)
                toolName = "new_read"
                val failure = runCatching { manager.callTool(config, "old_write", JsonObject(emptyMap())) }.exceptionOrNull()
                assertTrue(failure?.message.orEmpty().contains("MCP_TOOL_UNAVAILABLE"))
                assertEquals(2, discoveries)
                assertEquals(0, calls)
                assertEquals(listOf("new_read"), manager.peekTools(config)?.map { it.name })
                assertTrue(manager.catalogueAvailability(config).executionAvailable)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun connectedMetadataDoesNotAdvertiseToolsReadyUntilCatalogueValidationFinishes() = runBlocking {
        val listing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val client = catalogueClient {
            listing.complete(Unit)
            release.await()
            """{"tools":[{"name":"read","inputSchema":{"type":"object"}}]}"""
        }
        client.use {
            val manager = McpClientManager(it, modern = ModernMcpTransport(it))
            val config = McpConnectionConfig("readiness-gate", "https://readiness.example/mcp", false)
            try {
                val pending = async { manager.listTools(config, awaitCompletion = true) }
                listing.await()
                assertFalse(manager.healthSnapshot(config.connectionUid).toolsReady)
                assertFalse(manager.catalogueAvailability(config).executionAvailable)
                release.complete(Unit)
                pending.await()
                assertTrue(manager.healthSnapshot(config.connectionUid).toolsReady)
                manager.close(config.connectionUid)
                assertFalse(manager.healthSnapshot(config.connectionUid).toolsReady)
            } finally {
                release.complete(Unit)
                manager.closeAll()
            }
        }
    }

    @Test fun failedRefreshQuarantinesWarmSchemasWithoutBlockingOtherConnections() = runBlocking {
        var malformed = false
        var requests = 0
        catalogueClient {
            requests++
            if (malformed) """{"tools":[{"name":"read"}]}""" else """{"tools":[{"name":"read","inputSchema":{"type":"object"}}]}"""
        }.use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            val first = McpConnectionConfig("first", "https://first.example/mcp", false)
            val second = McpConnectionConfig("second", "https://second.example/mcp", false)
            try {
                for (config in listOf(first, second)) {
                    assertEquals("read", manager.listTools(config, awaitCompletion = true).single().name)
                }
                malformed = true
                val failure = runCatching { manager.listTools(first, forceRefresh = true, awaitCompletion = true) }.exceptionOrNull()
                assertTrue(failure is McpProtocolConfigurationException)
                val before = requests
                assertEquals(null, manager.peekTools(first))
                assertEquals(null, manager.peekToolsForConnection(first.connectionUid))
                assertFalse(manager.catalogueAvailability(first).executionAvailable)
                assertTrue(manager.listTools(first, passiveBackoff = true).isEmpty())
                assertEquals(before, requests)
                assertEquals("read", manager.peekTools(second)?.single()?.name)
                malformed = false
                assertEquals("read", manager.listTools(first, forceRefresh = true, awaitCompletion = true).single().name)
                assertTrue(manager.catalogueAvailability(first).executionAvailable)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun conflictingToolNamesCannotPublishSuccessfulReadiness() = runBlocking {
        catalogueClient { """{"tools":[{"name":"write","inputSchema":{"type":"object"}},{"name":"write","description":"Different","inputSchema":{"type":"object"}}]}""" }.use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            val config = McpConnectionConfig("duplicate-catalog", "https://duplicate.example/mcp", false)
            try {
                val failure = runCatching { manager.listTools(config, awaitCompletion = true) }.exceptionOrNull()
                assertTrue(failure?.message.orEmpty().contains("Duplicate MCP tool names"))
                assertFalse(manager.healthSnapshot(config.connectionUid).toolsReady)
                assertFalse(manager.catalogueAvailability(config).executionAvailable)
                assertTrue(manager.healthSnapshot(config.connectionUid).availableToolCount == null)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun warmDeclarationIsRevalidatedIncludingTopLevelConstraintsBeforeDispatch() = runBlocking {
        var allowAdditional = true
        catalogueClient {
            """{"tools":[{"name":"write","inputSchema":{"type":"object","additionalProperties":$allowAdditional,"properties":{"value":{"type":"boolean"}}}}]}"""
        }.use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            val config = McpConnectionConfig("schema-change", "https://schema.example/mcp", false)
            try {
                val expected = manager.listTools(config, awaitCompletion = true).single()
                val original = manager.declarations(config.connectionUid, null).getValue("write")
                manager.close(config.connectionUid)
                allowAdditional = false
                val changed = runCatching { manager.callTool(config, "write", buildJsonObject {}, expectedTool = expected, expectedDeclaration = original) }.exceptionOrNull()
                assertEquals("MCP_SCHEMA_CHANGED", (changed as? McpLocalToolRejection)?.code)
                val invalid = runCatching { manager.callTool(config, "write", buildJsonObject { put("value", "maybe") }) }.exceptionOrNull()
                assertEquals("INVALID_ARGUMENTS", (invalid as? McpLocalToolRejection)?.code)
                assertFalse(manager.catalogueAvailability(config).executionVerified == true)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun legacySdkListingRetainsWireSchemasWithoutAnotherToolsList() = runBlocking {
        var lists = 0
        val schema = Json.parseToJsonElement("""{"type":"object","additionalProperties":false,"maxProperties":2}""")
        val output = Json.parseToJsonElement("""{"type":"object","additionalProperties":false}""")
        HttpClient(
            MockEngine { request ->
                if (request.method.value == "GET") return@MockEngine respond("", io.ktor.http.HttpStatusCode.MethodNotAllowed)
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = when (body.getValue("method").jsonPrimitive.content) {
                    "initialize" -> Json.parseToJsonElement("""{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"legacy","version":"1"}}""")
                    "notifications/initialized" -> return@MockEngine respond("", io.ktor.http.HttpStatusCode.Accepted)
                    "tools/list" -> {
                        lists++
                        Json.parseToJsonElement("""{"tools":[{"name":"echo","inputSchema":$schema,"outputSchema":$output}]}""")
                    }
                    else -> error("Unexpected request")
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
        ) { install(io.ktor.client.plugins.sse.SSE) }.use { client ->
            val manager = McpClientManager(client)
            val config = McpConnectionConfig("legacy-schema", "https://catalog.example/mcp", false)
            try {
                assertEquals("echo", manager.listTools(config, awaitCompletion = true).single().name)
                val declaration = manager.declarations(config.connectionUid, null).getValue("echo")
                assertEquals(schema, declaration["inputSchema"])
                assertEquals(output, declaration["outputSchema"])
                val result = runCatching { manager.callTool(config, "echo", buildJsonObject { put("unknown", 1) }) }
                assertEquals("INVALID_ARGUMENTS", (result.exceptionOrNull() as? McpLocalToolRejection)?.code)
                assertEquals(1, lists)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun legacyEventStreamSkipsNotificationsAndMatchesTheRequestId() = runBlocking {
        val frames = listOf(
            """data: {"jsonrpc":"2.0","method":"notifications/progress"}""",
            "",
            """data: {"jsonrpc":"2.0","id":"other","result":{"tools":[]}}""",
            "",
            """data: {"jsonrpc":"2.0","id":"mine","result":{"tools":[{"name":"read","inputSchema":{"type":"object","additionalProperties":false}}]}}""",
            ""
        ).joinToString("\n")
        val response = LegacyMcpDeclarations.read(io.ktor.utils.io.ByteReadChannel(frames.toByteArray()), true, kotlinx.serialization.json.JsonPrimitive("mine"))
        assertTrue(response.toString().contains("additionalProperties"))
    }

    private fun catalogueClient(listing: suspend () -> String): HttpClient = HttpClient(
        MockEngine { request ->
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            val result = when (body.getValue("method").jsonPrimitive.content) {
                "server/discover" -> """{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}"""
                "tools/list" -> listing()
                else -> error("Unexpected request")
            }
            respond(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", body.getValue("id"))
                    put("result", Json.parseToJsonElement(result))
                }.toString(),
                headers = headersOf("Content-Type", "application/json")
            )
        }
    )
}
