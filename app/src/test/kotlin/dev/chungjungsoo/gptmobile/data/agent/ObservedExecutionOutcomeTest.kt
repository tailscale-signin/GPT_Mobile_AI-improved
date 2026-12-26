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
    @Test fun onlyTheBoundPendingChoiceCanPauseTheWorkerAndJournal() {
        val payload = buildJsonObject {
            put("status", "GITHUB_CHOICE_PENDING")
            put("choice_prompt_id", "a".repeat(64))
        }
        val call = ProviderEvent.ToolCall("choice", "github_decide", JsonObject(emptyMap()))
        val result = AgentToolResult(call.callId, ToolResultContent.Json(payload), true, dispatched = false, errorCode = "GITHUB_CHOICE_PENDING")
        assertTrue(ToolFailureMetadata.waitingForUserChoice(call, result))
        assertFalse(ToolFailureMetadata.waitingForUserChoice(call.copy(name = "github_ci"), result))
        assertFalse(ToolFailureMetadata.waitingForUserChoice(call.copy(callId = "other"), result))
        assertFalse(ToolFailureMetadata.waitingForUserChoice(call, result.copy(dispatched = true)))
        assertFalse(ToolFailureMetadata.waitingForUserChoice(call, result.copy(content = ToolResultContent.Text("wait"))))
    }

    @Test fun pendingAndLocalSuccessCannotHideContradictoryRemoteReconciliationDebt() {
        val payload = buildJsonObject {
            put("status", "GITHUB_CHOICE_PENDING")
            put("choice_prompt_id", "a".repeat(64))
        }
        for (tool in listOf("github_decide", "discover_available_tools")) {
            val waiting = tool == "github_decide"
            val receipt = buildJsonObject {
                put("tool", tool)
                put("dispatched", false)
                put("requires_reconciliation", true)
                put("reconciliation_original_code", "DISPATCH_OUTCOME_UNKNOWN")
            }
            val result = AgentToolResult("c", ToolResultContent.Json(payload), waiting, dispatched = false, errorCode = if (waiting) "GITHUB_CHOICE_PENDING" else null, executionReceipt = receipt)
            assertFalse(ToolFailureMetadata.waitingForUserChoice(result, tool))
            assertFalse(ToolFailureMetadata.localOperationCompleted(result, tool))
            assertTrue(ToolFailureMetadata.completionMetadata(result, tool).isEmpty())
            val outcome = ObservedExecutionOutcome.tool(result, ToolOperationEffect.UNKNOWN)
            assertEquals(ObservedExecutionOutcome.Recovery.RECONCILE, outcome.recovery)
            assertEquals(ObservedExecutionOutcome.Dispatch.NOT_DISPATCHED, outcome.dispatch)
            assertEquals("DISPATCH_OUTCOME_UNKNOWN", outcome.originalCode)
            assertNull(outcome.localOperationCompletion)
            assertNull(outcome.remoteDispatch)
            assertEquals(ObservedExecutionOutcome.Completion.UNKNOWN, outcome.completion)
            val historical = result.copy(executionReceipt = JsonObject(receipt - "requires_reconciliation"))
            assertFalse(ToolFailureMetadata.localOperationCompleted(historical, tool))
            assertEquals(ObservedExecutionOutcome.Recovery.RECONCILE, ObservedExecutionOutcome.tool(historical, ToolOperationEffect.UNKNOWN).recovery)
        }
    }

    @Test fun arbitraryUndispatchedSuccessAndUnboundPendingCodeDoNotBecomeLocalCompletion() {
        val result = AgentToolResult("c", ToolResultContent.Text("saved"), false, dispatched = false)
        val observed = ObservedExecutionOutcome.tool(result, ToolOperationEffect.UNKNOWN)
        assertEquals(ObservedExecutionOutcome.Dispatch.UNKNOWN, observed.dispatch)
        assertNull(observed.localOperationCompletion)
        val pending = result.copy(isError = true, errorCode = "GITHUB_CHOICE_PENDING")
        assertFalse(ToolFailureMetadata.waitingForUserChoice(pending, "github_decide"))
        assertEquals("PRECHECK_REJECTED", ToolResultEnvelope.executionState(pending))
    }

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
