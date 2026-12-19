package dev.chungjungsoo.gptmobile.data.agent.provider

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ChatOutputLimitEvidenceTest {
    @Test
    fun terminalLengthStopRetainsStreamPhaseAndPartialAnswerWithoutGrantingReplay() {
        val details = requireNotNull(chatStreamFailureDetails(null, false, "OUTPUT_LIMIT", true, "length"))

        assertEquals(JsonPrimitive("response_stream"), details["failed_stage"])
        assertEquals(JsonPrimitive("AFTER_VISIBLE_OUTPUT"), details["failure_boundary"])
        assertEquals(JsonPrimitive("PARTIAL_TEXT_EMITTED"), details["stream_answer_state"])
        assertFalse("request_replay_allowed" in details)
        assertFalse("logical_continuation_allowed" in details)
        assertFalse("retryable" in details)
        assertFalse("dispatched" in details)
    }

    @Test
    fun terminalLengthStopWithoutVisibleTextDoesNotCertifyAnAnswer() {
        val details = requireNotNull(chatStreamFailureDetails(null, false, "OUTPUT_LIMIT", false, "length"))

        assertEquals(JsonPrimitive("response_stream"), details["failed_stage"])
        assertEquals(JsonPrimitive("BEFORE_VISIBLE_OUTPUT"), details["failure_boundary"])
        assertEquals(JsonPrimitive("NO_TEXT_EMITTED"), details["stream_answer_state"])
    }

    @Test
    fun interruptedOrErroredStreamDoesNotAcquireCompletedLimitEvidence() {
        assertNull(chatStreamFailureDetails(null, false, null, true, "length"))
        assertNull(chatStreamFailureDetails(null, false, "NETWORK_DISCONNECTED", true, "length"))
        assertNull(chatStreamFailureDetails(null, true, "OUTPUT_LIMIT", true, "length"))
        assertNull(chatStreamFailureDetails(null, false, "OUTPUT_LIMIT", true, null))
        assertNull(chatStreamFailureDetails(null, false, "OUTPUT_LIMIT", true, "stop"))
    }

    @Test
    fun existingTypedCauseAndRecoveryRestrictionRemainAuthoritative() {
        val source = buildJsonObject {
            put("failed_stage", "tool_reconciliation")
            put("requires_reconciliation", true)
            put("request_replay_allowed", false)
            put("logical_continuation_allowed", false)
        }

        assertSame(source, chatStreamFailureDetails(source, false, "OUTPUT_LIMIT", true, "length"))
    }

    @Test
    fun observedStreamErrorStillRetainsItsPartialAnswerRestrictions() {
        val source = buildJsonObject {
            put("provider_error_origin", "OPENAI_COMPAT_STREAM_ERROR_VALUE")
            put("failed_stage", "response_stream")
        }
        val details = requireNotNull(chatStreamFailureDetails(source, true, "OUTPUT_LIMIT", true, "length"))

        assertEquals(source["provider_error_origin"], details["provider_error_origin"])
        assertEquals(JsonPrimitive("PARTIAL_TEXT_EMITTED"), details["stream_answer_state"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
    }
}
