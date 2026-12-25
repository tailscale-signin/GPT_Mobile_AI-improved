package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.sse.SSE
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpOutputContractTest {
    @Test fun invalidSuccessfulOutputRetainsItsEvidenceAndReplacesPriorExecutionSuccess() = runBlocking {
        val invalid = """{"content":[{"type":"text","text":"Ticket created"}],"structuredContent":{"ticket_id":"created-17","unexpected":true},"_meta":{"receipt":"retained-17"}}"""
        withResults(listOf("""{"content":[],"structuredContent":{"ticket_id":"created-16"}}""", invalid)) { manager, config, methods ->
            assertFalse(manager.callTool(config, "create_ticket", JsonObject(emptyMap())).isError == true)
            assertEquals(true, manager.healthSnapshot(config.connectionUid).executionVerified)
            val failure = runCatching { manager.callTool(config, "create_ticket", JsonObject(emptyMap())) }.exceptionOrNull()
            assertTrue(failure is McpOutputContractRejected)
            assertFalse(failure is McpLocalToolRejection)
            val rejected = failure as McpOutputContractRejected
            val expected = Json.parseToJsonElement(invalid).jsonObject
            assertEquals(expected["structuredContent"], rejected.result.structuredContent)
            assertEquals(expected["_meta"], rejected.result.meta)
            assertEquals("Ticket created", (rejected.result.content.single() as io.modelcontextprotocol.kotlin.sdk.types.TextContent).text)
            assertEquals(false, manager.healthSnapshot(config.connectionUid).executionVerified)
            assertTrue(manager.catalogueAvailability(config).executionAvailable)
            assertNull(manager.healthSnapshot(config.connectionUid).nextRetryAtMs)
            assertEquals(2, methods.count { it == "tools/call" })
            assertEquals(1, methods.count { it == "tools/list" })
        }
    }

    @Test fun missingDeclaredStructuredOutputIsAPostDispatchFailure() = runBlocking {
        withResults(listOf("""{"content":[{"type":"text","text":"Ticket created"}]}""")) { manager, config, methods ->
            val failure = runCatching { manager.callTool(config, "create_ticket", JsonObject(emptyMap())) }.exceptionOrNull()
            assertTrue(failure is McpOutputContractRejected)
            assertNull((failure as McpOutputContractRejected).result.structuredContent)
            assertEquals(false, manager.catalogueAvailability(config).executionVerified)
            assertEquals(1, methods.count { it == "tools/call" })
        }
    }

    @Test fun serverErrorsDoNotNeedTheSuccessfulOutputShape() = runBlocking {
        withResults(listOf("""{"isError":true,"content":[{"type":"text","text":"Ticket creation was refused"}]}""")) { manager, config, methods ->
            val result = manager.callTool(config, "create_ticket", JsonObject(emptyMap()))
            assertEquals(true, result.isError)
            assertNull(result.structuredContent)
            assertEquals(false, manager.healthSnapshot(config.connectionUid).executionVerified)
            assertEquals(1, methods.count { it == "tools/call" })
        }
    }

    @Test fun toolsWithoutAnOutputContractCanReturnUnstructuredSuccess() = runBlocking {
        withResults(listOf("""{"content":[{"type":"text","text":"Ticket created"}]}"""), outputSchema = null) { manager, config, methods ->
            assertFalse(manager.callTool(config, "create_ticket", JsonObject(emptyMap())).isError == true)
            assertEquals(true, manager.healthSnapshot(config.connectionUid).executionVerified)
            assertEquals(1, methods.count { it == "tools/call" })
        }
    }

    @Test fun liveOutputRejectionPreservesTheOriginalReceiptWithoutGrantingReplay() = runBlocking {
        val original = """{"content":[{"type":"text","text":"Ticket created"}],"structuredContent":{"ticket_id":17},"_meta":{"receipt":"created-17"}}"""
        withResults(listOf(original)) { manager, config, methods ->
            // No wrapper schema is supplied: the manager owns the live contract.
            val tool = McpAgentTool(
                definition = AgentToolDefinition("mcp__fixture__create_ticket", "Fixture write", buildJsonObject { put("type", "object") }),
                authType = ToolConnectionAuthType.OAUTH,
                config = { refresh, _ ->
                    assertFalse("Output failure cannot replay a write through OAuth refresh", refresh)
                    config
                },
                remoteToolName = "create_ticket",
                clientManager = manager
            )
            val result = tool.execute("invalid-live-output", JsonObject(emptyMap()))
            assertTrue(result.isError)
            assertTrue(result.dispatched)
            assertEquals("DISPATCH_OUTCOME_UNKNOWN", result.errorCode)
            assertEquals(JsonPrimitive("MCP_OUTPUT_INVALID"), result.executionReceipt?.get("cause_code"))
            assertEquals(JsonPrimitive("UNKNOWN_OUTCOME"), result.executionReceipt?.get("execution_state"))
            assertEquals(JsonPrimitive(true), result.executionReceipt?.get("requires_reconciliation"))
            assertEquals(JsonPrimitive(false), result.executionReceipt?.get("retryable"))
            val retained = (result.retainedContent as ToolResultContent.Json).value.jsonObject
            val expected = Json.parseToJsonElement(original).jsonObject
            assertEquals(expected["content"], retained["content"])
            assertEquals(expected["structuredContent"], retained["structuredContent"])
            assertEquals(expected["_meta"], retained["_meta"])
            assertEquals(false, manager.healthSnapshot(config.connectionUid).executionVerified)
            assertEquals(1, methods.count { it == "tools/call" })
        }
    }

    @Test fun providerGatesRejectSubsequentOperationsWithoutInventingAnotherUncertainWrite() = runBlocking {
        for ((message, code) in listOf("quota exhausted" to "MCP_BACKOFF_ACTIVE", "invalid api key" to "AUTH_REQUIRED")) {
            withResults(listOf("""{"isError":true,"content":[{"type":"text","text":"$message"}]}""")) { manager, config, methods ->
                val tool = McpAgentTool(
                    definition = AgentToolDefinition("mcp__fixture__create_ticket", "Fixture write", buildJsonObject { put("type", "object") }),
                    authType = ToolConnectionAuthType.NONE,
                    config = { _, _ -> config },
                    remoteToolName = "create_ticket",
                    clientManager = manager
                )
                val first = tool.execute("first", JsonObject(emptyMap()))
                assertTrue(first.dispatched)
                assertEquals("DISPATCH_OUTCOME_UNKNOWN", first.errorCode)
                assertEquals(JsonPrimitive(true), first.executionReceipt?.get("requires_reconciliation"))
                repeat(2) { index ->
                    val blocked = tool.execute("other-$index", JsonObject(emptyMap()))
                    assertTrue(blocked.isError)
                    assertFalse(blocked.dispatched)
                    assertEquals(code, blocked.errorCode)
                    assertEquals(JsonPrimitive("LOCAL_CATALOGUE_PRECHECK"), blocked.executionReceipt?.get("dispatch_evidence"))
                    assertEquals(JsonPrimitive("PRECHECK_REJECTED"), blocked.executionReceipt?.get("execution_state"))
                    assertEquals(JsonPrimitive(false), blocked.executionReceipt?.get("requires_reconciliation"))
                    assertEquals(JsonPrimitive(false), blocked.executionReceipt?.get("retryable"))
                }
                assertEquals(1, methods.count { it == "tools/list" })
                assertEquals(1, methods.count { it == "tools/call" })
            }
        }
    }

    private suspend fun withResults(
        results: List<String>,
        outputSchema: String? = """{"type":"object","properties":{"ticket_id":{"type":"string"}},"required":["ticket_id"],"additionalProperties":false}""",
        verify: suspend (McpClientManager, McpConnectionConfig, List<String>) -> Unit
    ) {
        for (modern in listOf(false, true)) {
            LocalServiceHealth.networkChanged()
            val methods = mutableListOf<String>()
            var resultIndex = 0
            HttpClient(
                MockEngine { request ->
                    if (request.method.value == "GET") return@MockEngine respond("", HttpStatusCode.MethodNotAllowed)
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    val method = body.getValue("method").jsonPrimitive.content
                    methods += method
                    val result = when (method) {
                        "server/discover" -> """{"supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}"""
                        "initialize" -> """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"output-fixture","version":"1"}}"""
                        "notifications/initialized" -> return@MockEngine respond("", HttpStatusCode.Accepted)
                        "tools/list" -> """{"tools":[{"name":"create_ticket","inputSchema":{"type":"object"}${outputSchema?.let { ",\"outputSchema\":$it" }.orEmpty()}}]}"""
                        "tools/call" -> results[resultIndex++]
                        else -> error("Unexpected request: $method")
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
            ) { install(SSE) }.use { client ->
                val manager = McpClientManager(client, modern = if (modern) ModernMcpTransport(client) else null)
                val config = McpConnectionConfig("output-contract-$modern", "https://output.example/mcp", false)
                try {
                    verify(manager, config, methods)
                } finally {
                    manager.closeAll()
                    LocalServiceHealth.networkChanged()
                }
            }
        }
    }
}
