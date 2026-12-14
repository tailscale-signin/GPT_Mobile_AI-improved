package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ObservedExecutionOutcomeTest {
    @Test fun absentAndMalformedFactsNeverBecomeNoEffectProof() {
        val absent = ObservedExecutionOutcome.fromJson(null)
        assertFalse(absent.supported)
        assertEquals(ObservedExecutionOutcome.Dispatch.UNKNOWN, absent.dispatch)
        val malformed = ObservedExecutionOutcome.fromJson(
            buildJsonObject {
                put("schema", ObservedExecutionOutcome.SCHEMA)
                put("version", 1)
                put("dispatch", false)
                put("acceptance", "SUCCESS")
                put("effect", "read_only")
                put("calls_used", "0")
                put("calls_limit", -1)
            }
        )
        assertTrue(malformed.supported)
        assertEquals(ObservedExecutionOutcome.Dispatch.UNKNOWN, malformed.dispatch)
        assertEquals(ObservedExecutionOutcome.Acceptance.UNKNOWN, malformed.acceptance)
        assertEquals(ToolOperationEffect.UNKNOWN, malformed.effect)
        assertNull(malformed.callsUsed)
        assertNull(malformed.callsLimit)
    }

    @Test fun futureProjectionIsRetainedWithoutInterpretingAuthority() {
        val future = buildJsonObject {
            put("schema", "future.v2")
            put("version", 2)
            put("execution_authority", true)
            put("calls_used", 7)
        }
        assertEquals(future, ObservedExecutionOutcome.fromJson(future).toJson())
        val original = AgentToolResult("c", ToolResultContent.Text("saved"), false, executionReceipt = JsonObject(mapOf(ObservedExecutionOutcome.FIELD to future)))
        assertSame(original, ObservedExecutionOutcome.attach(original, ToolOperationEffect.READ_ONLY))
    }

    @Test fun toolSuccessDoesNotProveTaskCompletionRemoteAcceptanceOrAnswerDelivery() {
        val value = ObservedExecutionOutcome.tool(AgentToolResult("c", ToolResultContent.Text("saved"), false, executionReceipt = buildJsonObject { put("dispatched", true) }), ToolOperationEffect.READ_ONLY)
        assertEquals(ObservedExecutionOutcome.Dispatch.DISPATCHED, value.dispatch)
        assertEquals(ObservedExecutionOutcome.Acceptance.UNKNOWN, value.acceptance)
        assertEquals(ObservedExecutionOutcome.Completion.UNKNOWN, value.completion)
        assertEquals(ObservedExecutionOutcome.Delivery.UNKNOWN, value.delivery)
        assertEquals(JsonPrimitive(false), value.toJson()["execution_authority"])
        assertEquals(JsonPrimitive(false), value.toJson()["budget_authority"])
    }

    @Test fun refusalPreservesOriginalUnknownAndSeparateAttemptIdentity() {
        val original = "a".repeat(64)
        val current = "b".repeat(64)
        val result = AgentToolResult(
            "later",
            ToolResultContent.Text("inspect original"),
            true,
            dispatched = false,
            errorCode = "RECONCILIATION_REQUIRED",
            executionReceipt = buildJsonObject {
                put("dispatched", false)
                put("requires_reconciliation", true)
                put("reconciliation_original_code", "DISPATCH_OUTCOME_UNKNOWN")
            }
        )
        val recorded = ObservedExecutionOutcome.attach(ObservedExecutionOutcome.withLineage(result, "c".repeat(64), current, original, original), ToolOperationEffect.UNKNOWN)
        val value = ObservedExecutionOutcome.fromJson(recorded.executionReceipt?.get(ObservedExecutionOutcome.FIELD) as? JsonObject)
        assertEquals(ObservedExecutionOutcome.Dispatch.NOT_DISPATCHED, value.dispatch)
        assertEquals(ObservedExecutionOutcome.Recovery.RECONCILE, value.recovery)
        assertEquals("DISPATCH_OUTCOME_UNKNOWN", value.originalCode)
        assertEquals(original, value.originalAttemptHash)
        assertEquals(original, value.parentAttemptHash)
        assertEquals(current, value.attemptHash)
    }
}
