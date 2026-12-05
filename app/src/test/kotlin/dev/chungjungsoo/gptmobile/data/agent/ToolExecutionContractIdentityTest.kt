package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolExecutionContractIdentityTest {
    private val schema = Json.parseToJsonElement("""{"type":"object","properties":{"page":{"type":"integer"}},"required":["page"]}""").jsonObject

    @Test fun schemaReplacementWhilePreparedCannotReachTheExecutor() = runBlocking {
        var currentDefinition = AgentToolDefinition("read_page", "Read", schema)
        var executions = 0
        val backend = object : AgentTool {
            override val definition get() = currentDefinition
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Text("read"), false)
            }
        }
        val bounded = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2)).bind(backend) as PreparableAgentTool
        val prepared = bounded.prepareExecution("call", Json.parseToJsonElement("""{"page":1}""").jsonObject)
        currentDefinition = currentDefinition.copy(inputSchema = Json.parseToJsonElement("""{"type":"object","required":["page","required_now"]}""").jsonObject)
        val result = prepared()
        assertEquals(0, executions)
        assertEquals("TOOL_CONTRACT_CHANGED", result.errorCode)
        assertFalse(result.dispatched)
    }

    @Test fun normalizedExecutionRetainsTheActualAdvertisedSchemaAndArgumentsDigest() = runBlocking {
        val selected = AgentToolDefinition("read_page", "Read", schema, normalizeMcpScalars = true)
        val advertised = selected.copy(description = "The exact selected round")
        var executed: JsonObject? = null
        val backend = object : AgentTool {
            override val definition = selected
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executed = arguments
                return AgentToolResult(callId, ToolResultContent.Text("read"), false)
            }
        }
        val bounded = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2)).bind(backend)
        val providerCall = ProviderWireEvidence.capture(ProviderEvent.ToolCall("call", "read_page", Json.parseToJsonElement("""{"page":"2"}""").jsonObject), advertised.inputSchema)
        val result = withContext(ToolContractRound(listOf(advertised)) + ToolContractInvocation("call", "read_page", providerCall.contractWireIdentity())) {
            bounded.execute("call", providerCall.arguments)
        }
        assertFalse(result.isError)
        assertEquals(JsonPrimitive(2), executed?.get("page"))
        val identity = (result.executionReceipt?.get("tool_contract_chain") as JsonArray).last().jsonObject
        assertEquals(JsonPrimitive("PROVIDER_WIRE"), identity["presentation"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(advertised.inputSchema)), identity["advertised_schema_sha256"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(requireNotNull(executed))), identity["normalized_arguments_sha256"])
        assertTrue(identity["submitted_arguments_sha256"] != identity["normalized_arguments_sha256"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(providerCall.arguments)), identity["provider_arguments_sha256"])
    }
}
