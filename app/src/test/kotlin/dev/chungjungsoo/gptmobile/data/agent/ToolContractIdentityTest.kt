package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolContractIdentityTest {
    private val original = AgentToolDefinition("read", "Read one page", json("""{"type":"object","properties":{"page":{"type":"integer"}},"required":["page"]}"""))
    private val arguments = json("""{"page":2}""")

    @Test fun receiptBindsRawAndNormalizedArgumentsWithoutPublishingValues() {
        val submitted = json("""{"page":"2","secret":"private-argument-value"}""")
        val identity = ToolContractIdentity("call", original, original, original, original, submitted, arguments, "MODEL_ROUND")
        val result = identity.attach(AgentToolResult("call", ToolResultContent.Text("done"), false))
        val row = (result.executionReceipt?.get("tool_contract_chain") as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive(true), row["normalization_applied"])
        assertNotEquals(row["submitted_arguments_sha256"], row["normalized_arguments_sha256"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(arguments)), row["normalized_arguments_sha256"])
        assertFalse(result.executionReceipt.toString().contains("private-argument-value"))
        assertEquals(JsonPrimitive(false), row["authority_granted_by_identity"])
    }

    @Test fun changedExecutorContractIsBlockedBeforeDispatch() {
        val identity = ToolContractIdentity("call", original, original, original, original, arguments, arguments, "MODEL_ROUND")
        assertTrue(identity.changed(original.copy(inputSchema = json("""{"type":"object","required":["page","new_field"]}"""))))
        assertTrue(identity.changed(original.copy(name = "write")))
        assertTrue(identity.changed(original.copy(contractVersion = AgentContractVersion(2))))
        assertFalse(identity.rejection().dispatched)
        assertEquals("TOOL_CONTRACT_CHANGED", identity.rejection().errorCode)
        assertFalse(identity.changed(original.copy(description = "A clearer explanation")))
    }

    @Test fun projectedPresentationRetainsTheUnderlyingSelectedContract() {
        val wire = JsonObject(original.inputSchema + ("description" to JsonPrimitive("Only page 2 is selected")))
        val projected = original.copy(inputSchema = wire, schemaProjection = AgentToolSchemaProjection(original.inputSchema, wire))
        val identity = ToolContractIdentity("call", original, projected, projected, original, arguments, arguments, "MODEL_ROUND")
        val row = (identity.attach(AgentToolResult("call", ToolResultContent.Text("ok"), false)).executionReceipt?.get("tool_contract_chain") as JsonArray).single().jsonObject
        assertEquals(row["selected_contract_sha256"], row["executor_contract_sha256"])
        assertNotEquals(row["selected_schema_sha256"], row["round_projection_schema_sha256"])
        assertNull(row["advertised_schema_sha256"])
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(wire)), row["validation_schema_sha256"])
    }

    @Test fun restoredQueueCannotInventAnOriginalModelPresentation() {
        val round = ToolContractRound(listOf(original), restored = true)
        assertNull(round.definition("read"))
        val identity = ToolContractIdentity("call", original, round.definition("read"), original, original, arguments, arguments, "RESTORED_QUEUE_ORIGINAL_PRESENTATION_UNOBSERVED")
        val row = (identity.attach(AgentToolResult("call", ToolResultContent.Text("ok"), false)).executionReceipt?.get("tool_contract_chain") as JsonArray).single().jsonObject
        assertNull(row["advertised_schema_sha256"])
    }

    @Test fun automaticCallsHaveProjectionButNoInventedProviderObservation() {
        val round = ToolContractRound(listOf(original))
        assertEquals("HOST_AUTOMATION_OR_UNOBSERVED", ToolContractIdentity.presentation(round, null))
        val identity = ToolContractIdentity("auto", original, round.definition("read"), original, original, arguments, arguments, ToolContractIdentity.presentation(round, null))
        val row = (identity.attach(AgentToolResult("auto", ToolResultContent.Text("ok"), false)).executionReceipt?.get("tool_contract_chain") as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive(ToolContractFingerprint.exact(original.inputSchema)), row["round_projection_schema_sha256"])
        assertNull(row["advertised_schema_sha256"])
    }

    @Test fun canonicalIdentityIgnoresObjectOrderButRetainsExactDocumentation() {
        assertEquals(ToolContractFingerprint.exact(json("""{"a":1,"b":2}""")), ToolContractFingerprint.exact(json("""{"b":2,"a":1}""")))
        val documented = JsonObject(original.inputSchema + ("description" to JsonPrimitive("changed")))
        assertEquals(ToolContractFingerprint.schema(original.inputSchema), ToolContractFingerprint.schema(documented))
        assertNotEquals(ToolContractFingerprint.exact(original.inputSchema), ToolContractFingerprint.exact(documented))
    }

    @Test fun innerExecutorIdentityAndExistingReceiptArePreserved() {
        val inner = buildJsonObject {
            put("schema", "inner")
            put("call_id", "call")
        }
        val result = AgentToolResult(
            "call",
            ToolResultContent.Text("ok"),
            false,
            executionReceipt = buildJsonObject {
                put("operation_id", "operation_confirmed")
                put("tool_contract_chain", JsonArray(listOf(inner)))
            }
        )
        val identity = ToolContractIdentity("call", original, original, original, original, arguments, arguments, "MODEL_ROUND")
        val receipt = identity.attach(result).executionReceipt!!
        assertEquals(JsonPrimitive("operation_confirmed"), receipt["operation_id"])
        assertEquals(inner, (receipt["tool_contract_chain"] as JsonArray).first())
        assertEquals(2, (receipt["tool_contract_chain"] as JsonArray).size)
    }

    private fun json(value: String): JsonObject = Json.parseToJsonElement(value).jsonObject
}
