package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ProviderFailureFallbackTest {
    @Test fun untypedTerminalFailureRecordsTheBoundaryWithoutInventingDispatchOrReplay() {
        val original = ProviderEvent.Failed("The selected model did not finish.")
        val failure = original.withObservedInvocationFailure()
        assertEquals(original.message, failure.message)
        assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
        assertNull(failure.invocationId)
        assertFalse(failure.transportComplete)
        val details = requireNotNull(failure.failureDetails)
        assertEquals(JsonPrimitive("model_invocation"), details["failed_stage"])
        assertEquals(JsonPrimitive("UNKNOWN"), details["failure_origin"])
        assertEquals(JsonPrimitive("ABSENT"), details["provider_error_code_state"])
        for (key in listOf("retryable", "request_replay_allowed", "logical_continuation_allowed")) {
            assertEquals(JsonPrimitive(false), details[key])
        }
        for (key in listOf("dispatched", "remote_acceptance", "http_status", "requires_reconciliation")) {
            assertFalse(key in details)
        }
        assertNull(original.errorCode)
        assertNull(original.failureDetails)
        assertSame(failure, failure.withObservedInvocationFailure())
    }

    @Test fun originalInvocationIdentitySurvivesTheFallback() {
        val failure = ProviderEvent.Failed(
            "The provider did not finish.",
            failureDetails = JsonObject(emptyMap()),
            invocationId = "the-original-invocation"
        ).withObservedInvocationFailure()
        assertEquals("the-original-invocation", failure.invocationId)
        assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
        assertNull(failure.taskOutcome)
        assertFalse(failure.transportComplete)
        assertFalse(requireNotNull(failure.failureDetails).containsKey("generation_completed"))
    }

    @Test fun typedProducerFailureAndItsRecoveryEvidenceAreNotReplaced() {
        val details = buildJsonObject {
            put("failed_stage", "connection_preflight")
            put("dispatched", false)
            put("remote_acceptance", "NO")
            put("requires_reconciliation", false)
        }
        for (original in listOf(
            ProviderEvent.Failed("Unavailable", errorCode = "GATEWAY_CAPABILITY_UNAVAILABLE", failureDetails = details),
            ProviderEvent.Failed("A legacy producer retained its facts", failureDetails = details),
            ProviderEvent.Failed("A typed provider failure", errorCode = "NETWORK_TIMEOUT"),
            ProviderEvent.Failed("A completed transport retains its declared outcome", transportComplete = true),
            ProviderEvent.Failed("A partial producer result retains its outcome", taskOutcome = "PARTIAL")
        )) {
            assertSame(original, original.withObservedInvocationFailure())
        }
    }
}
