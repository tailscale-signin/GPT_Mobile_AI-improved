package dev.chungjungsoo.gptmobile.data.agent.tool

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.sse.SSE
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpDispatchEpochTest {
    private val empty = JsonObject(emptyMap())
    private val notification = """{"jsonrpc":"2.0","method":"notifications/tools/list_changed"}"""

    private fun reply(request: JsonObject, result: JsonObject) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", request.getValue("id"))
        put("result", result)
    }.toString()

    private fun tools(modern: Boolean) = Json.parseToJsonElement(
        """{${if (modern) "\"resultType\":\"complete\"," else ""}"tools":[{"name":"write","inputSchema":{"type":"object","properties":{}}}]}"""
    ).jsonObject

    @Test fun modernInvalidationDuringAdmissionDoesNotDispatchTheCapturedContract() = invalidationDuringAdmission(modern = true)

    @Test fun legacyInvalidationDuringAdmissionDoesNotDispatchTheCapturedContract() = invalidationDuringAdmission(modern = false)

    private fun invalidationDuringAdmission(modern: Boolean) = runBlocking {
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
        var calls = 0
        var admissions = 0
        HttpClient(
            MockEngine { request ->
                if (request.method != HttpMethod.Post) return@MockEngine respond("", HttpStatusCode.MethodNotAllowed)
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = when (body["method"]) {
                    JsonPrimitive("notifications/initialized") -> return@MockEngine respond("", HttpStatusCode.Accepted)
                    JsonPrimitive("initialize") -> Json.parseToJsonElement("""{"protocolVersion":"2025-06-18","capabilities":{"tools":{"listChanged":true}},"serverInfo":{"name":"fixture","version":"1"}}""").jsonObject
                    JsonPrimitive("server/discover") -> Json.parseToJsonElement("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{"listChanged":true}}}""").jsonObject
                    JsonPrimitive("tools/list") -> tools(modern)
                    else -> {
                        calls++
                        Json.parseToJsonElement("""{${if (modern) "\"resultType\":\"complete\"," else ""}"content":[{"type":"text","text":"written"}]}""").jsonObject
                    }
                }
                respond(reply(body, result), headers = headersOf("Content-Type", "application/json"))
            }
        ) { install(SSE) }.use { client ->
            val manager = McpClientManager(client, modern = if (modern) ModernMcpTransport(client) else null)
            try {
                val config = McpConnectionConfig("dispatch", "https://dispatch.example/mcp", false, configurationRevision = "a".repeat(64))
                val selected = manager.listTools(config, awaitCompletion = true).single()
                val declaration = manager.declarations(config.connectionUid, config.configurationRevision).getValue("write")
                val failure = runCatching {
                    manager.callTool(
                        config,
                        "write",
                        empty,
                        beforeDispatch = {
                            admissions++
                            manager.toolsChanged(config)
                        },
                        expectedTool = selected,
                        expectedDeclaration = declaration
                    )
                }.exceptionOrNull()
                assertEquals("No request may use a contract invalidated during admission", 0, calls)
                assertTrue(failure is McpLocalToolRejection)
                assertEquals("MCP_SCHEMA_CHANGED", (failure as McpLocalToolRejection).code)
                assertEquals(1, admissions)
                assertFalse(manager.catalogueAvailability(config).executionAvailable)
                assertEquals(0, manager.healthSnapshot(config.connectionUid).consecutiveFailures)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun modernTransportFencesNotificationBeforeItsFirstDispatch() = runBlocking {
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
        var calls = 0
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                when (body["method"]) {
                    JsonPrimitive("server/discover") -> respond(reply(body, Json.parseToJsonElement("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{"listChanged":true}}}""").jsonObject), headers = headersOf("Content-Type", "application/json"))
                    JsonPrimitive("tools/list") -> respond(reply(body, tools(modern = true)), headers = headersOf("Content-Type", "application/json"))
                    JsonPrimitive("resources/read") -> {
                        val result = Json.parseToJsonElement("""{"resultType":"complete","contents":[]}""").jsonObject
                        respond("data: $notification\n\ndata: ${reply(body, result)}\n\n", headers = headersOf("Content-Type", "text/event-stream"))
                    }
                    else -> {
                        calls++
                        respond(reply(body, Json.parseToJsonElement("""{"resultType":"complete","content":[]}""").jsonObject), headers = headersOf("Content-Type", "application/json"))
                    }
                }
            }
        ).use { client ->
            val transport = ModernMcpTransport(client)
            try {
                val config = McpConnectionConfig("direct", "https://direct.example/mcp", false, configurationRevision = "a".repeat(64))
                assertTrue(transport.supports(config))
                transport.listTools(config)
                val failure = runCatching {
                    transport.callTool(config, "write", empty, beforeDispatch = { transport.readResource(config, "fixture://changed") })
                }.exceptionOrNull()
                assertEquals(0, calls)
                assertTrue(failure is McpLocalToolRejection)
                assertEquals("MCP_SCHEMA_CHANGED", (failure as McpLocalToolRejection).code)
            } finally {
                transport.closeAll()
            }
        }
    }

    @Test fun elapsedApprovalPreservesTheAdmittedContractAndContinuation() = runBlocking {
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
        var now = 1_000L
        var calls = 0
        var listings = 0
        var admissions = 0
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val result = when (body["method"]) {
                    JsonPrimitive("server/discover") -> Json.parseToJsonElement("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""").jsonObject
                    JsonPrimitive("tools/list") -> {
                        listings++
                        tools(modern = true)
                    }
                    else -> {
                        calls++
                        Json.parseToJsonElement(
                            if (calls == 1) """{"resultType":"input_required","requestState":"original-operation"}""" else """{"resultType":"complete","content":[]}"""
                        ).jsonObject
                    }
                }
                respond(reply(body, result), headers = headersOf("Content-Type", "application/json"))
            }
        ).use { client ->
            val manager = McpClientManager(client, nowMs = { now }, modern = ModernMcpTransport(client))
            try {
                val config = McpConnectionConfig("approval", "https://approval.example/mcp", false, configurationRevision = "a".repeat(64))
                manager.listTools(config, awaitCompletion = true)
                val result = manager.callTool(
                    config,
                    "write",
                    empty,
                    beforeDispatch = {
                        admissions++
                        now += 61_000
                    }
                )
                assertTrue(result.isError != true)
                assertEquals(2, calls)
                assertEquals(2, admissions)
                assertEquals("An existing operation must not silently acquire a replacement contract", 1, listings)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun notificationAfterOriginalDispatchBlocksContinuationWithReconciliationState() = runBlocking {
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
        var calls = 0
        var admissions = 0
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                when (body["method"]) {
                    JsonPrimitive("server/discover") -> respond(reply(body, Json.parseToJsonElement("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{"listChanged":true}}}""").jsonObject), headers = headersOf("Content-Type", "application/json"))
                    JsonPrimitive("tools/list") -> respond(reply(body, tools(modern = true)), headers = headersOf("Content-Type", "application/json"))
                    else -> {
                        calls++
                        val result = if (calls == 1) {
                            Json.parseToJsonElement("""{"resultType":"input_required","requestState":"original-operation"}""").jsonObject
                        } else {
                            Json.parseToJsonElement("""{"resultType":"complete","content":[{"type":"text","text":"written"}]}""").jsonObject
                        }
                        respond("data: $notification\n\ndata: ${reply(body, result)}\n\n", headers = headersOf("Content-Type", "text/event-stream"))
                    }
                }
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            try {
                val config = McpConnectionConfig("continuation", "https://continuation.example/mcp", false, configurationRevision = "a".repeat(64))
                manager.listTools(config, awaitCompletion = true)
                val failure = runCatching { manager.callTool(config, "write", empty, beforeDispatch = { admissions++ }) }.exceptionOrNull()
                assertEquals("The original operation must not be continued under a stale contract", 1, calls)
                assertTrue(failure is McpContinuationAdmissionRejected)
                assertEquals("MCP_SCHEMA_CHANGED", (failure as McpContinuationAdmissionRejected).code)
                assertEquals(1, admissions)
                assertEquals(0, manager.healthSnapshot(config.connectionUid).consecutiveFailures)
            } finally {
                manager.closeAll()
            }
        }
    }
}
