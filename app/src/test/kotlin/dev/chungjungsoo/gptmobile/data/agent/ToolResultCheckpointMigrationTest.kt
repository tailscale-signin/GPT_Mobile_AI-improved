package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventResultType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolResultCheckpointMigrationTest {
    @Test fun boundWaitingCheckpointReadsNewAndLegacyStatesButRejectsForeignCallIdentity() {
        val payload = buildJsonObject {
            put("status", "GITHUB_CHOICE_PENDING")
            put("choice_prompt_id", "a".repeat(64))
        }
        val pending = AgentToolResult("original", ToolResultContent.Json(payload), true, dispatched = false, errorCode = "GITHUB_CHOICE_PENDING")
        val recorded = requireNotNull(ToolFailureMetadata.receipt(pending, "github_decide").executionReceipt)
        for (state in listOf("WAITING_FOR_USER", "PRECHECK_REJECTED")) {
            val receipt = JsonObject(recorded + mapOf("run_id" to JsonPrimitive("run"), "event_id" to JsonPrimitive("event"), "execution_state" to JsonPrimitive(state)))
            val waiting = event(receipt).copy(toolName = "github_decide", modelToolName = "github_decide", result = ToolResultCheckpoint.encode(payload.toString(), "JSON", "Saved question", executionReceipt = receipt), status = ToolEventStatus.WAITING_FOR_USER)
            assertTrue(ToolResultCheckpoint.waitingForUserChoice(waiting))
            assertFalse(waiting.isToolFailure())
            assertFalse(ToolResultCheckpoint.waitingForUserChoice(waiting.copy(callId = "foreign")))
        }
    }

    private fun receipt() = buildJsonObject {
        put("schema", "github.dispatch.v1")
        put("call_id", "original")
        put("phase", "PREFLIGHT_REJECTED")
        put("dispatched", false)
        put("requires_reconciliation", false)
        put("error_code", "AUTH_REQUIRED")
        put("idempotency_key", "original-key")
        put("payload_hash", "a".repeat(64))
        put("service_identity", "accepted-service")
        put("account_identity", "accepted-account")
        put("idempotency_window_end", 1234)
    }
    private fun event(receipt: JsonObject) = ToolEvent("event", "run", 0, "original", "connection", "native", "github_write", "github_write", "{}", ToolResultCheckpoint.encode("rejected", "TEXT", "rejected", executionReceipt = receipt), ToolEventResultType.CHECKPOINT, ToolEventStatus.FAILED, true)

    @Test fun onlyBoundOriginalPrecheckProvesNoEffectAndOriginalReplayBindingsSurvive() {
        val receipt = receipt()
        val event = event(receipt)
        assertTrue(ToolResultCheckpoint.confirmsNoEffect(event))
        assertEquals(receipt, ToolResultCheckpoint.execution(event))
        assertFalse(ToolResultCheckpoint.confirmsNoEffect(event(JsonObject(receipt - "call_id"))))
        assertFalse(ToolResultCheckpoint.confirmsNoEffect(event(JsonObject(receipt + ("call_id" to JsonPrimitive("foreign"))))))
    }

    @Test fun laterPrecheckNeverDischargesAnEarlierUnknownWrite() {
        val event = event(JsonObject(receipt() + ("reconciliation_original_code" to JsonPrimitive("DISPATCH_OUTCOME_UNKNOWN"))))
        assertFalse(ToolResultCheckpoint.confirmsNoEffect(event))
        assertEquals(JsonPrimitive("original-key"), ToolResultCheckpoint.execution(event)?.get("idempotency_key"))
    }

    @Test fun futureOutcomeProjectionIsRetainedButNeverAuthorizesReplay() {
        val future = buildJsonObject {
            put("schema", "gptmobile.observed-outcome.v2")
            put("version", 2)
            put("dispatch", "NOT_DISPATCHED")
            put("execution_authority", true)
        }
        val receipt = JsonObject(receipt() + (ObservedExecutionOutcome.FIELD to future))
        val event = event(receipt)
        assertFalse(ToolResultCheckpoint.confirmsNoEffect(event))
        assertEquals(receipt, ToolResultCheckpoint.execution(event))
    }
}
