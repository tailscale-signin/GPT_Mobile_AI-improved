package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.net.ConnectException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileInventoryDiscoveryTest {
    @org.junit.Before fun resetEndpointHealth() = LocalServiceHealth.networkChanged()

    @org.junit.After fun clearEndpointHealth() = LocalServiceHealth.networkChanged()

    private val connection = ToolConnection("inventory", "Fixture", "fixture", ToolConnectionType.MCP, "https://fixture.example/mcp", ToolConnectionAuthType.NONE, null, null)

    @Test fun automaticInventoryKeepsConfigurationQuarantinedUntilRefreshOrSavedRevisionChanges() = runBlocking {
        val methods = mutableListOf<String>()
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val method = body.getValue("method").jsonPrimitive.content
                methods += method
                val repaired = request.url.encodedPath == "/repaired-mcp"
                val payload = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", body.getValue("id"))
                    if (!repaired) {
                        put("error", Json.parseToJsonElement("""{"code":-32601,"message":"Unsupported discovery method"}"""))
                    } else {
                        put(
                            "result",
                            Json.parseToJsonElement(
                                when (method) {
                                    "server/discover" -> """{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}"""
                                    "tools/list" -> """{"resultType":"complete","tools":[{"name":"echo","inputSchema":{"type":"object"}}]}"""
                                    else -> error("Unexpected discovery method")
                                }
                            )
                        )
                    }
                }
                respond(payload.toString(), if (repaired) HttpStatusCode.OK else HttpStatusCode.NotFound, headersOf("Content-Type", "application/json"))
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            var selected = source(connection)
            val resolver = resolver(manager) { selected }
            try {
                repeat(3) {
                    val state = resolver.profileInventory("profile", initialize = true).single()
                    assertTrue(state.refreshFailed)
                    assertTrue(state.blocked)
                }
                assertEquals(listOf("server/discover"), methods)
                assertTrue(resolver.profileInventory("profile", refresh = true).single().refreshFailed)
                assertEquals(listOf("server/discover", "server/discover"), methods)

                selected = source(connection.copy(endpointUrl = "https://fixture.example/repaired-mcp"))
                val repaired = resolver.profileInventory("profile", initialize = true).single()
                assertEquals(listOf("echo"), repaired.snapshot?.tools?.map { it.name })
                assertTrue(!repaired.refreshFailed && !repaired.blocked)
                assertEquals(listOf("server/discover", "server/discover", "server/discover", "tools/list"), methods)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun automaticInventoryDoesNotBypassConnectionRefusedBackoff() = runBlocking {
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                throw ConnectException("Connection refused")
            }
        ).use { client ->
            val manager = McpClientManager(client, nowMs = { 1_000L }, modern = ModernMcpTransport(client), retryJitterMs = { 0 })
            val resolver = resolver(manager) { source(connection) }
            try {
                assertTrue(resolver.profileInventory("profile", initialize = true).single().refreshFailed)
                val initial = requests
                assertTrue(initial > 0)
                repeat(3) { assertTrue(resolver.profileInventory("profile", initialize = true).single().refreshFailed) }
                assertEquals(initial, requests)
                assertTrue(resolver.profileInventory("profile", refresh = true).single().refreshFailed)
                assertTrue(requests > initial)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun sourceRepairRejectsChangedAuthorityBeforeDiscovery() = runBlocking {
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                error("Changed authority must not be contacted")
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            val previous = source(connection)
            val selected = source(connection.copy(endpointUrl = "https://replacement.example/mcp"))
            try {
                assertNull(resolver(manager) { selected }.repairProfileInventory(previous.key))
                assertEquals(0, requests)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun failedRefreshCannotPublishCachedInventoryAfterAuthorityChanges() = runBlocking {
        var selected = source(connection)
        var rejectRefresh = false
        HttpClient(
            MockEngine { request ->
                if (rejectRefresh) {
                    selected = source(connection.copy(endpointUrl = "https://replacement.example/mcp"))
                    throw ConnectException("Old authority was replaced during refresh")
                }
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = when (body.getValue("method").jsonPrimitive.content) {
                    "server/discover" -> """{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}"""
                    "tools/list" -> """{"resultType":"complete","tools":[{"name":"echo","inputSchema":{"type":"object"}}]}"""
                    else -> error("Unexpected metadata request")
                }
                respond(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", body.getValue("id"))
                        put("result", Json.parseToJsonElement(result))
                    }.toString(),
                    HttpStatusCode.OK,
                    headersOf("Content-Type", "application/json")
                )
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            val resolver = resolver(manager) { selected }
            try {
                assertEquals(listOf("echo"), resolver.profileInventory("profile", initialize = true).single().snapshot?.tools?.map { it.name })
                rejectRefresh = true
                assertTrue(resolver.profileInventory("profile", refresh = true).isEmpty())
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun sourceRepairReturnsCompleteInventoryWithoutCallingATool() = runBlocking {
        val methods = mutableListOf<String>()
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val method = body.getValue("method").jsonPrimitive.content
                methods += method
                val result = when (method) {
                    "server/discover" -> """{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}"""
                    "tools/list" -> """{"resultType":"complete","tools":[{"name":"echo","inputSchema":{"type":"object"}}]}"""
                    else -> error("Source repair must only discover definitions")
                }
                respond(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", body.getValue("id"))
                        put("result", Json.parseToJsonElement(result))
                    }.toString(),
                    HttpStatusCode.OK,
                    headersOf("Content-Type", "application/json")
                )
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            val selected = source(connection)
            try {
                val repaired = resolver(manager) { selected }.repairProfileInventory(selected.key)
                assertEquals(selected.key, repaired?.source?.key)
                assertEquals(listOf("echo"), repaired?.snapshot?.tools?.map { it.name })
                assertEquals(listOf("server/discover", "tools/list"), methods)
            } finally {
                manager.closeAll()
            }
        }
    }

    private fun source(connection: ToolConnection) = ProfileInventorySource(
        ProfileInventoryKey("profile", "mcp/" + connection.connectionUid, connection.endpointUrl.orEmpty()),
        connection.name,
        connection,
        setOf("echo"),
        GitHubChatProfileOverride.newProfile
    )

    private fun resolver(manager: McpClientManager, source: () -> ProfileInventorySource): AgentToolResolver {
        val intelligence = mockk<ProfileToolIntelligence>()
        val registry = mockk<ProfileToolRegistry>()
        val snapshots = mutableMapOf<ProfileInventoryKey, ProfileInventory>()
        every { intelligence.registry } returns registry
        coEvery { intelligence.sources("profile", any(), any()) } answers {
            val onlySource = arg<String?>(2)
            listOf(source()).filter { onlySource == null || it.key.source == onlySource }
        }
        coEvery { intelligence.current(any(), any()) } answers { arg<ProfileInventorySource>(0).key == source().key }
        coEvery { intelligence.reconcile(any(), any(), any(), any(), any(), any()) } coAnswers {
            ProfileInventory(arg<suspend () -> List<ProfileToolEntry>>(5)(), observedAt = 1).also { snapshots[arg<ProfileInventorySource>(0).key] = it }
        }
        coEvery { registry.read(any()) } answers { snapshots[arg(0)] }
        coEvery { registry.health(any()) } returns emptyMap()
        coEvery { registry.recentHistory(any(), any()) } returns emptyList()
        coEvery { registry.changes(any()) } returns null
        return AgentToolResolver(mockk(), mockk(), mockk(), mockk(), manager, mockk(), mockk(), profileIntelligence = intelligence)
    }
}
