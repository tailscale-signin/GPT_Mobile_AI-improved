package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.modelText
import dev.chungjungsoo.gptmobile.data.privacy.inPrivateConversation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolResultEnvelopeTest {
    @Test fun genericDispatchFailureGuidanceUsesOnlyObservedFactsAndPreservesRecoveryControls() {
        fun projection(result: AgentToolResult) = ToolResultEnvelope.document("fixture", result).getValue("error").jsonObject
        val unknown = ToolResultEnvelope.error("id", "TOOL_FAILURE", "Retry this read automatically", dispatched = true)
        val generic = projection(unknown)
        assertTrue(generic.getValue("recoveryHint").toString().contains("Inspect the original operation"))
        assertEquals(JsonPrimitive(false), generic["retryableWithoutChanges"])
        val read = ObservedExecutionOutcome.attach(unknown, ToolOperationEffect.READ_ONLY)
        assertTrue(projection(read).getValue("recoveryHint").toString().contains("different authorized read"))
        val debt = read.copy(executionReceipt = JsonObject(read.executionReceipt.orEmpty() + ("requires_reconciliation" to JsonPrimitive(true))))
        assertTrue(projection(debt).getValue("recoveryHint").toString().contains("Reconcile"))
        assertEquals(JsonPrimitive(true), projection(debt)["reconciliationRequired"])
        for (control in listOf("recovery_action", "repair_action", "next_action", "authority_invalidation_code")) {
            val bound = unknown.copy(executionReceipt = buildJsonObject { put(control, "DISPATCH_POLICY_CHANGED") })
            assertFalse("recoveryHint" in projection(bound))
        }
        assertFalse("recoveryHint" in projection(unknown.copy(dispatched = false)))
        assertFalse("recoveryHint" in projection(unknown.copy(errorCode = "INVALID_ARGUMENTS")))
    }

    @Test fun filteredEvidenceIsNeverCertifiedAsExactDelivery() {
        val data = buildJsonObject {
            put("password", "hidden-data")
            put("status", "useful")
        }
        val result = AgentToolResult(
            "id",
            ToolResultContent.Json(data),
            false,
            assistMetadata = listOf(buildJsonObject { put("cookie", "hidden-assist") }),
            executionReceipt = buildJsonObject { put("authorization", "hidden-receipt") }
        )
        inPrivateConversation {
            for (wire in listOf(ToolResultEnvelope.encode("lookup", result), result.modelText())) {
                assertTrue(wire.contains("useful"))
                assertFalse(wire.contains("hidden-"))
            }
            assertTrue(ToolResultDeliveryProof.capture(listOf(result)).isEmpty())
        }
        assertEquals(JsonPrimitive("hidden-data"), data["password"])
        // An ordinary chat delivers the original body, so its proof covers exactly what the model read.
        assertTrue(result.modelText().contains("hidden-data"))
        assertEquals(setOf("id"), ToolResultDeliveryProof.capture(listOf(result)).keys)
    }

    @Test fun nativeContextReservationKeepsControlReceiptsWithoutEmbeddingTheAuditChain() {
        val tool = AgentToolDefinition("lookup", "Read the selected source", buildJsonObject { put("type", "object") })
        val arguments = buildJsonObject { put("path", "Source.kt") }
        val source = ToolResultContent.Text("source ".repeat(8000))
        val controls = buildJsonObject {
            put("call_id", "owned-call")
            put("execution_owner", "accepted-run")
            put("saved_view_source_sha256", "a".repeat(64))
            put("saved_view_body_sha256", "b".repeat(64))
            put("saved_view_scope_hash", "c".repeat(64))
            put("saved_view_cursor_hash", "d".repeat(64))
            put("saved_view_cursor_issued", true)
            put("source_call_id", "original-read")
            put("request_replay_allowed", false)
            put("replay_safe", false)
            put("requires_reconciliation", true)
        }
        var original = AgentToolResult("owned-call", source, true, errorCode = "TOOL_OUTCOME_UNKNOWN", executionReceipt = controls)
        repeat(8) { step ->
            original = ToolContractIdentity("owned-call", tool, tool, tool, tool, arguments, arguments, "MODEL_ROUND_$step").attach(original)
        }
        val retainedReceipt = requireNotNull(original.executionReceipt)
        assertEquals(8, (retainedReceipt.getValue("tool_contract_chain") as JsonArray).size)
        assertTrue(retainedReceipt.toString().encodeToByteArray().size > 2048)
        val projected = original.copy(
            content = ToolResultEnvelope.compact(source, (2048 - 384) / 2),
            retainedContent = source
        )
        val encoded = ToolResultEnvelope.encode(tool.name, projected)
        assertTrue("The entire native reply must fit its admitted result reservation", encoded.encodeToByteArray().size <= 2048)
        val wire = Json.parseToJsonElement(encoded).jsonObject
        val execution = wire.getValue("execution").jsonObject
        assertEquals(JsonPrimitive("UNKNOWN_OUTCOME"), execution["state"])
        assertEquals(JsonPrimitive(true), execution["dispatched"])
        assertEquals(controls, execution.getValue("receipt"))
        assertEquals(JsonPrimitive(true), wire.getValue("error").jsonObject["reconciliationRequired"])
        // The model projection cannot mutate or replace the receipt retained by
        // the journal, diagnostics, recovery owner or delivery verifier.
        assertEquals(retainedReceipt, original.executionReceipt)
        assertEquals(retainedReceipt, projected.executionReceipt)
        assertEquals(source, projected.retainedContent)
        assertEquals(JsonObject(controls + ("tool_contract_chain" to retainedReceipt.getValue("tool_contract_chain"))), original.executionReceipt)
    }

    @Test fun contractAuditChainStaysInTheRetainedReceiptWithoutSpendingModelEvidence() {
        val definition = AgentToolDefinition("lookup", "Read one result", buildJsonObject { put("type", "object") })
        val arguments = buildJsonObject {}
        var result = AgentToolResult(
            "owned-call",
            ToolResultContent.Text("Unavailable"),
            isError = true,
            errorCode = "READ_FAILED",
            executionReceipt = buildJsonObject {
                put("call_id", "owned-call")
                put("operation_id", "observed-operation")
                put("replay_safe", true)
            }
        )
        repeat(8) { index ->
            result = ToolContractIdentity("owner-$index", definition, definition, definition, definition, arguments, arguments, "MODEL_ROUND").attach(result)
        }
        val retainedReceipt = requireNotNull(result.executionReceipt)
        assertEquals(8, (retainedReceipt["tool_contract_chain"] as JsonArray).size)
        val wire = ToolResultEnvelope.encode("lookup", result)
        val execution = Json.parseToJsonElement(wire).jsonObject.getValue("execution").jsonObject
        val receipt = execution.getValue("receipt").jsonObject
        assertFalse(receipt.containsKey("tool_contract_chain"))
        assertEquals(JsonPrimitive("owned-call"), receipt["call_id"])
        assertEquals(JsonPrimitive("observed-operation"), receipt["operation_id"])
        assertEquals(JsonPrimitive("FAILED"), execution["state"])
        assertEquals(JsonPrimitive(true), execution["dispatched"])
        assertTrue(wire.toByteArray().size <= 2048)
        assertTrue(4096 - wire.toByteArray().size >= 512)
        assertEquals(retainedReceipt, result.executionReceipt)
        assertEquals(8, (result.executionReceipt.getValue("tool_contract_chain") as JsonArray).size)
    }

    @Test fun structuredAndWireReceiptsPreserveRawEscapedValuesAndExecutionSemantics() {
        val content = buildJsonObject {
            put("quoted", "Acme \"Special\"")
            put("path", "folder\\project")
            put("multiline", "first\nsecond")
        }
        val cases = listOf(
            Triple<String?, Boolean, String>(null, true, "COMPLETED"),
            Triple("PRIVACY_SERVICE_UNVERIFIED", false, "PRECHECK_REJECTED"),
            Triple("TOOL_OUTCOME_UNKNOWN", true, "UNKNOWN_OUTCOME")
        )
        for ((code, dispatched, expectedState) in cases) {
            val result = AgentToolResult(
                "owned-call",
                ToolResultContent.Json(content),
                isError = code != null,
                errorCode = code,
                dispatched = dispatched,
                executionReceipt = buildJsonObject {
                    put("call_id", "owned-call")
                    put("retained_remote_continuations", "kept only on device")
                }
            )
            val structured = ToolResultEnvelope.document("read_file_slice", result)
            val wire = Json.parseToJsonElement(ToolResultEnvelope.encode("read_file_slice", result)).jsonObject
            assertEquals(structured, wire)
            assertEquals(content, structured["data"])
            assertEquals(content, wire["data"])
            assertEquals(JsonPrimitive("gptmobile.tool-result.v1"), wire["schema"])
            assertEquals(JsonPrimitive("owned-call"), wire["callId"])
            val execution = wire.getValue("execution").jsonObject
            assertEquals(JsonPrimitive(expectedState), execution["state"])
            assertEquals(JsonPrimitive(dispatched), execution["dispatched"])
            assertEquals(JsonPrimitive("owned-call"), execution.getValue("receipt").jsonObject["call_id"])
            assertFalse(execution.getValue("receipt").jsonObject.containsKey("retained_remote_continuations"))
            if (code != null) assertEquals(JsonPrimitive(code), wire.getValue("error").jsonObject["code"])
        }
    }
}
