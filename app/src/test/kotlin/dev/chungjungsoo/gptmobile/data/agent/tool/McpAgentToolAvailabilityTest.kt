package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint
import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpAgentToolAvailabilityTest {
    @Test fun strictSearchRejectsForgedNativeSchemaBeforeConfiguration() = runBlocking {
        var configurations = 0
        HttpClient(MockEngine { error("Strict refusal cannot dispatch") }).use { client ->
            val manager = McpClientManager(client)
            try {
                val schema = Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string"}},"required":["query"],"x-gptmobile-safe-search-modes":["STRICT"],"x-gptmobile-safe-search-policy":"STRICT"}""").jsonObject
                val tool = McpAgentTool(
                    definition = AgentToolDefinition("mcp__fixture__web_search", "Search the web", schema),
                    authType = ToolConnectionAuthType.NONE,
                    config = { _, _ ->
                        configurations++
                        error("Unsupported filter must stop before configuration")
                    },
                    remoteToolName = "web_search",
                    clientManager = manager,
                    safeSearch = dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch.STRICT
                )
                val result = tool.execute("forged-filter", buildJsonObject { put("query", "reference") })
                assertEquals("SAFE_SEARCH_UNSUPPORTED", result.errorCode)
                assertFalse(result.dispatched)
                assertTrue(ToolResultEnvelope.isPrecheckRejection(result.errorCode))
                assertEquals(0, configurations)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun directSearchCannotWeakenStrictWithRequiredExtraArguments() = runBlocking {
        var admitted: JsonObject? = null
        HttpClient(MockEngine { error("Fixture stops after argument admission") }).use { client ->
            val manager = McpClientManager(client)
            try {
                val schema = Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string"},"country":{"type":"string"},"safesearch":{"type":"string","enum":["off","moderate","strict"]}},"required":["query","country"]}""").jsonObject
                val tool = McpAgentTool(
                    definition = AgentToolDefinition("mcp__fixture__brave_search", "Search the web", schema),
                    authType = ToolConnectionAuthType.NONE,
                    config = { _, _ -> error("Fixture stops before configuration") },
                    remoteToolName = "brave_search",
                    clientManager = manager,
                    safeSearch = dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch.STRICT,
                    argumentAdmission = {
                        admitted = it
                        throw McpLocalToolRejection("TOOL_AUTHORITY_CHANGED", "Fixture stops after observing filtered arguments")
                    }
                )
                tool.execute(
                    "direct-filter",
                    buildJsonObject {
                        put("query", "reference")
                        put("country", "CA")
                        put("safesearch", "off")
                    }
                )
                assertEquals(JsonPrimitive("strict"), admitted?.get("safesearch"))
                assertEquals(JsonPrimitive("CA"), admitted?.get("country"))
            } finally {
                manager.closeAll()
            }
        }
    }

    private val supported = buildJsonObject { put("type", "object") }
    private val unsupported = buildJsonObject {
        put("type", "object")
        put("unevaluatedProperties", false)
    }

    @Test fun searchSelectionRequiresBothCompleteContractsEvenWhenQueryAndLimitAreSupported() {
        val search = Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string"},"limit":{"type":"integer"}},"required":["query"]}""").jsonObject
        assertTrue(mcpContractSupported(search, null))
        assertTrue(mcpContractSupported(search, supported))
        assertFalse(mcpContractSupported(JsonObject(search + unsupported), null))
        assertFalse(mcpContractSupported(search, unsupported))
        assertFalse(mcpContractSupported(search, JsonPrimitive("malformed")))
    }

    @Test fun unsupportedInputAndOutputOnlyContractsNeverConfigureOrDispatch() = runBlocking {
        var requests = 0
        var configurations = 0
        var admissions = 0
        HttpClient(
            MockEngine {
                requests++
                error("Unavailable contracts cannot reach HTTP")
            }
        ).use { client ->
            val manager = McpClientManager(client)
            try {
                for (outputOnly in listOf(false, true)) {
                    val entry = ProfileToolEntry(
                        name = "create_ticket",
                        alias = "mcp__fixture__create_ticket",
                        description = "Complete retained declaration",
                        family = "fixture",
                        input = if (outputOnly) supported else unsupported,
                        output = if (outputOnly) unsupported else null,
                        permission = "confirmation",
                        assigned = true
                    ).compileAdmission()
                    assertNotNull(entry.unavailableReason)
                    assertEquals(if (outputOnly) supported else unsupported, entry.input)
                    assertEquals(if (outputOnly) unsupported else null, entry.output)
                    val selected = buildJsonObject {
                        put("schema", "gptmobile.selected-tool-contract.v1")
                        put("entry_sha256", entry.recordDigest)
                        put("input_schema_sha256", ToolContractFingerprint.exact(entry.input))
                    }
                    var observed: AgentToolResult? = null
                    val tool = McpAgentTool(
                        definition = AgentToolDefinition(entry.alias, entry.description, entry.input),
                        authType = ToolConnectionAuthType.NONE,
                        config = { _, _ ->
                            configurations++
                            McpConnectionConfig("fixture", "https://fixture.example/mcp", false)
                        },
                        remoteToolName = entry.name,
                        clientManager = manager,
                        connectionUid = "fixture",
                        argumentAdmission = { admissions++ },
                        catalogUnavailableReason = entry.unavailableReason,
                        selectedContract = selected,
                        onResult = { observed = it }
                    )
                    val result = tool.execute("unsupported-$outputOnly", JsonObject(emptyMap()))
                    assertEquals("unsupported-$outputOnly", result.callId)
                    assertEquals("UNSUPPORTED_TOOL_SCHEMA", result.errorCode)
                    assertTrue(ToolResultEnvelope.isPrecheckRejection(result.errorCode))
                    assertEquals(JsonPrimitive("CONTRACT"), ToolResultEnvelope.document(tool.definition.name, result).getValue("error").jsonObject["category"])
                    assertTrue(result.isError)
                    assertFalse(result.dispatched)
                    assertFalse(result.sharedResult)
                    assertEquals(JsonPrimitive("PRECHECK_REJECTED"), result.executionReceipt?.get("execution_state"))
                    assertEquals(JsonPrimitive("LOCAL_CATALOGUE_PRECHECK"), result.executionReceipt?.get("dispatch_evidence"))
                    assertEquals(JsonPrimitive("tool_precheck"), result.executionReceipt?.get("phase"))
                    assertEquals(JsonPrimitive(false), result.executionReceipt?.get("dispatched"))
                    assertEquals(JsonPrimitive(false), result.executionReceipt?.get("requires_reconciliation"))
                    assertEquals(JsonPrimitive(false), result.executionReceipt?.get("retryable"))
                    assertEquals(selected, result.executionReceipt?.get("selected_catalog_contract"))
                    assertEquals(result, observed)
                }
                assertEquals(0, requests)
                assertEquals(0, configurations)
                assertEquals(0, admissions)
            } finally {
                manager.closeAll()
            }
        }
    }

    @Test fun liveUnsupportedOutputIsRejectedBeforeWriteWithoutRetainedInventory() = runBlocking {
        val (result, writes) = executeLive(unsupported)
        assertEquals(0, writes)
        assertEquals("UNSUPPORTED_TOOL_SCHEMA", result.errorCode)
        assertTrue(ToolResultEnvelope.isPrecheckRejection(result.errorCode))
        assertEquals(JsonPrimitive("CONTRACT"), ToolResultEnvelope.document("mcp__fixture__create_ticket", result).getValue("error").jsonObject["category"])
        assertTrue(result.isError)
        assertFalse(result.dispatched)
        assertEquals(JsonPrimitive("LOCAL_CATALOGUE_PRECHECK"), result.executionReceipt?.get("dispatch_evidence"))
        assertEquals(JsonPrimitive("PRECHECK_REJECTED"), result.executionReceipt?.get("execution_state"))
        assertEquals(JsonPrimitive(false), result.executionReceipt?.get("requires_reconciliation"))
    }

    @Test fun admittedLocalOutputReferenceKeepsCompletedWriteSuccessful() = runBlocking {
        val schema = Json.parseToJsonElement("""{"type":"object","required":["ticket_id"],"properties":{"ticket_id":{"${'$'}ref":"#/${'$'}defs/TicketId"}},"${'$'}defs":{"TicketId":{"type":"string","minLength":1}}}""").jsonObject
        val (result, writes) = executeLive(schema)
        assertEquals(1, writes)
        assertFalse(result.isError)
        assertTrue(result.dispatched)
        assertEquals(JsonPrimitive("gptmobile.selected-tool-contract.v1"), result.executionReceipt?.get("selected_catalog_contract")?.jsonObject?.get("schema"))
    }

    @Test fun sameTransportFailureRequiresReconciliationOnlyAfterToolCallAdmission() = runBlocking {
        for (failureAt in listOf("tools/list", "tools/call")) {
            dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
            try {
                val (result, writes) = executeLive(supported, failureAt)
                val admitted = failureAt == "tools/call"
                assertEquals(if (admitted) 1 else 0, writes)
                assertEquals(admitted, result.dispatched)
                assertEquals(if (admitted) "DISPATCH_OUTCOME_UNKNOWN" else "MCP_CONNECTION_UNAVAILABLE", result.errorCode)
                assertEquals(JsonPrimitive(admitted), result.executionReceipt?.get("requires_reconciliation"))
                assertEquals(JsonPrimitive(false), result.executionReceipt?.get("retryable"))
                if (!admitted) assertFalse(result.content.toString().contains("private-endpoint"))
            } finally {
                dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
            }
        }
    }

    private suspend fun executeLive(output: JsonObject, failureAt: String? = null): Pair<AgentToolResult, Int> {
        var writes = 0
        val declaration = buildJsonObject {
            put("name", "create_ticket")
            put("inputSchema", supported)
            put("outputSchema", output)
        }
        HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val response = when (body["method"]) {
                    JsonPrimitive("server/discover") -> Json.parseToJsonElement("""{"resultType":"complete","supportedVersions":["2026-07-28"],"capabilities":{"tools":{}}}""").jsonObject
                    JsonPrimitive("tools/list") -> buildJsonObject {
                        if (failureAt == "tools/list") throw java.net.ConnectException("Connection refused private-endpoint")
                        put("resultType", "complete")
                        put("tools", JsonArray(listOf(declaration)))
                    }
                    JsonPrimitive("tools/call") -> {
                        writes++
                        if (failureAt == "tools/call") throw java.net.ConnectException("Connection refused private-endpoint")
                        Json.parseToJsonElement("""{"resultType":"complete","content":[],"structuredContent":{"ticket_id":"created-17"}}""").jsonObject
                    }
                    else -> error("Unexpected RPC method")
                }
                respond(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", body.getValue("id"))
                        put("result", response)
                    }.toString(),
                    headers = headersOf("Content-Type", "application/json")
                )
            }
        ).use { client ->
            val manager = McpClientManager(client, modern = ModernMcpTransport(client))
            try {
                val config = McpConnectionConfig("fixture", "https://fixture.example/mcp", false)
                val tool = McpAgentTool(
                    definition = AgentToolDefinition("mcp__fixture__create_ticket", "Write fixture", supported),
                    authType = ToolConnectionAuthType.NONE,
                    config = { _, _ -> config },
                    remoteToolName = "create_ticket",
                    clientManager = manager,
                    connectionUid = "fixture",
                    expectedDeclaration = declaration,
                    selectedContract = buildJsonObject { put("schema", "gptmobile.selected-tool-contract.v1") }
                )
                if (failureAt != null) return MeasuredAgentTool(tool).execute("transport", JsonObject(emptyMap())) to writes
                val result = tool.execute("live-contract", JsonObject(emptyMap()))
                assertEquals(0, manager.healthSnapshot("fixture").consecutiveFailures)
                assertEquals(listOf("create_ticket"), manager.peekTools(config).orEmpty().map { it.name })
                return result to writes
            } finally {
                manager.closeAll()
            }
        }
    }
}
