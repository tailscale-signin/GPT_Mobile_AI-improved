package dev.chungjungsoo.gptmobile.data.agent.tool

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.sse.SSE
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpCatalogInvalidationTest {
    private val empty = JsonObject(emptyMap())
    private val notification = """{"jsonrpc":"2.0","method":"notifications/tools/list_changed"}"""

    private fun config(uid: String, revision: String = "a".repeat(64)) = McpConnectionConfig(uid, "https://$uid.example/mcp", false, configurationRevision = revision)

    private fun tools(name: String, modern: Boolean = true) = Json.parseToJsonElement(
        """{${if (modern) "\"resultType\":\"complete\"," else ""}"tools":[{"name":"$name","inputSchema":{"type":"object","properties":{}}}]}"""
    ).jsonObject

    private fun reply(request: JsonObject, result: JsonObject) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", request.getValue("id"))
        put("result", result)
    }.toString()

    @Test fun modernNotificationExpiresOnlyItsConnectionAndPreservesExecutionResult() = runBlocking {
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
        val listings = ConcurrentHashMap<String, Int>()
        var changed = false
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val uid = request.url.host.substringBefore('.')
                when (body["method"]) {
                    JsonPrimitive("server/discover") -> respond(reply(body, Json.parseToJsonElement("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{"listChanged":true}}}""").jsonObject), headers = headersOf("Content-Type", "application/json"))
                    JsonPrimitive("tools/list") -> {
                        listings.merge(uid, 1, Int::plus)
                        respond(reply(body, tools(if (changed && uid == "first") "new_read" else "read")), headers = headersOf("Content-Type", "application/json"))
                    }
                    else -> {
                        changed = true
                        val result = Json.parseToJsonElement("""{"resultType":"complete","content":[{"type":"text","text":"complete"}]}""").jsonObject
                        respond("data: $notification\n\ndata: ${reply(body, result)}\n\n", headers = headersOf("Content-Type", "text/event-stream"))
                    }
                }
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            try {
                val first = config("first")
                val second = config("second")
                manager.listTools(first, awaitCompletion = true)
                manager.listTools(second, awaitCompletion = true)
                assertTrue(manager.callTool(first, "read", empty).isError != true)
                assertNull(manager.peekTools(first))
                assertNotNull(manager.peekTools(second))
                assertEquals(listOf("new_read"), manager.listTools(first, awaitCompletion = true).map { it.name })
                manager.listTools(second, awaitCompletion = true)
                assertEquals(2, listings["first"])
                assertEquals(1, listings["second"])
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun notificationDuringDiscoveryRejectsItsGenerationWithoutOpeningFailureCircuit() = runBlocking {
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
        var notify = true
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                if (body["method"] == JsonPrimitive("server/discover")) {
                    respond(reply(body, Json.parseToJsonElement("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""").jsonObject), headers = headersOf("Content-Type", "application/json"))
                } else {
                    respond((if (notify) "data: $notification\n\n" else "") + "data: ${reply(body, tools("read"))}\n\n", headers = headersOf("Content-Type", "text/event-stream"))
                }
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            try {
                val config = config("changing")
                assertTrue(runCatching { manager.listTools(config, awaitCompletion = true) }.exceptionOrNull() is McpCatalogInvalidatedException)
                assertNull(manager.peekTools(config))
                assertEquals(0, manager.healthSnapshot(config.connectionUid).consecutiveFailures)
                assertNull(manager.healthSnapshot(config.connectionUid).nextRetryAtMs)
                notify = false
                assertEquals(listOf("read"), manager.listTools(config, awaitCompletion = true).map { it.name })
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun obsoleteConfigurationCannotInvalidateTheNewConnection() = runBlocking {
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = if (body["method"] == JsonPrimitive("server/discover")) Json.parseToJsonElement("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""").jsonObject else tools("read")
                respond(reply(body, result), headers = headersOf("Content-Type", "application/json"))
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            try {
                val original = config("same")
                val replacement = config("same", "b".repeat(64))
                manager.listTools(original, awaitCompletion = true)
                manager.listTools(replacement, awaitCompletion = true)
                manager.toolsChanged(original)
                assertNotNull(manager.peekTools(replacement))
                assertTrue(manager.catalogueAvailability(replacement).executionAvailable)
                manager.toolsChanged(replacement)
                assertNull(manager.peekTools(replacement))
                assertFalse(manager.catalogueAvailability(replacement).executionAvailable)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun legacySdkListChangedNotificationExpiresTheCachedFullGeneration() = runBlocking {
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
        var listings = 0
        HttpClient(
            MockEngine { request ->
                if (request.method != HttpMethod.Post) return@MockEngine respond("", HttpStatusCode.MethodNotAllowed)
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                when (body["method"]) {
                    JsonPrimitive("notifications/initialized") -> respond("", HttpStatusCode.Accepted)
                    JsonPrimitive("initialize") -> respond(reply(body, Json.parseToJsonElement("""{"protocolVersion":"2025-06-18","capabilities":{"tools":{"listChanged":true}},"serverInfo":{"name":"fixture","version":"1"}}""").jsonObject), headers = headersOf("Content-Type", "application/json"))
                    JsonPrimitive("tools/list") -> {
                        listings++
                        respond(reply(body, tools("read", modern = false)), headers = headersOf("Content-Type", "application/json"))
                    }
                    else -> respond("data: $notification\n\ndata: ${reply(body, Json.parseToJsonElement("""{"content":[{"type":"text","text":"complete"}]}""").jsonObject)}\n\n", headers = headersOf("Content-Type", "text/event-stream"))
                }
            }
        ) { install(SSE) }.use { client ->
            val manager = McpClientManager(client)
            try {
                val config = config("legacy")
                assertEquals(listOf("read"), manager.listTools(config, awaitCompletion = true).map { it.name })
                manager.callTool(config, "read", empty)
                withTimeout(2_000) { while (manager.peekTools(config) != null) yield() }
                assertEquals(listOf("read"), manager.listTools(config, awaitCompletion = true).map { it.name })
                assertEquals(2, listings)
                assertEquals(0, manager.healthSnapshot(config.connectionUid).consecutiveFailures)
            } finally {
                manager.closeAll()
            }
        }
    }
}
