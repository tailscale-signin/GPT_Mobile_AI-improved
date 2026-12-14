package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetScope
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.sse.SSE
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpSdkMetadataOwnerTest {
    @org.junit.Before fun reset() = LocalServiceHealth.networkChanged()

    @org.junit.After fun cleanup() = LocalServiceHealth.networkChanged()

    @Test fun realSdkChargesInitializationAndCataloguePagesWithoutRetainingTheirOwnerOnLaterCalls() = runBlocking {
        val budget = ToolMetadataBudget(12, 10_000)
        val observations = CopyOnWriteArrayList<Pair<String, Int>>()
        val json = Json { ignoreUnknownKeys = true }
        val http = HttpClient(
            MockEngine { request ->
                if (request.method != HttpMethod.Post) return@MockEngine respond("", HttpStatusCode.MethodNotAllowed)
                val body = json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val method = body.getValue("method").jsonPrimitive.content
                observations += method to budget.snapshot().used
                if (method == "notifications/initialized") return@MockEngine respond("", HttpStatusCode.Accepted)
                val result = when (method) {
                    "initialize" -> """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"fixture","version":"1"}}"""
                    "tools/list" -> if ((body["params"] as? JsonObject)?.get("cursor") == null) {
                        """{"tools":[{"name":"read","inputSchema":{"type":"object"}}],"nextCursor":"second"}"""
                    } else {
                        """{"tools":[{"name":"other","inputSchema":{"type":"object"}}]}"""
                    }
                    "tools/call" -> """{"content":[{"type":"text","text":"fixture"}]}"""
                    else -> error("Unexpected SDK method: $method")
                }
                respond(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", body.getValue("id"))
                        put("result", json.parseToJsonElement(result))
                    }.toString(),
                    headers = headersOf("Content-Type", "application/json")
                )
            }
        ) {
            install(ContentNegotiation) { json(json) }
            install(SSE)
        }
        val manager = McpClientManager(http)
        val config = McpConnectionConfig("sdk-owner", "https://sdk-owner.example/mcp", false)
        try {
            val tools = withTimeout(5000) {
                withContext(ToolMetadataBudgetScope(budget)) {
                    manager.listTools(config, awaitCompletion = true)
                }
            }
            assertEquals(listOf("read", "other"), tools.map { it.name })
            assertEquals(listOf("initialize", "notifications/initialized", "tools/list", "tools/list"), observations.map { it.first })
            assertTrue("Each SDK metadata POST reserves the originating owner", observations.zipWithNext().all { (before, after) -> after.second > before.second })
            assertTrue(observations.first().second > 0)
            while (budget.snapshot().used < budget.snapshot().limit) budget.reserveRequest()
            val exhausted = budget.snapshot().used

            // Exercise the SDK's retained request-builder callback itself. The
            // manager's ordinary execution admission is covered in its own suite.
            val sessions = McpClientManager::class.java.getDeclaredField("sessions").apply { isAccessible = true }.get(manager) as Map<*, *>
            val session = requireNotNull(sessions[config.connectionUid])
            val sdk = session.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(session) as Client
            val result = withTimeout(2000) {
                sdk.callTool(json.decodeFromString<CallToolRequest>("""{"method":"tools/call","params":{"name":"read","arguments":{}}}"""))
            }
            assertTrue(result.isError != true)
            assertEquals("tools/call", observations.last().first)
            assertEquals(exhausted, budget.snapshot().used)
            assertEquals(1, observations.count { it.first == "tools/call" })
        } finally {
            manager.closeAll()
            http.close()
        }
    }
}
