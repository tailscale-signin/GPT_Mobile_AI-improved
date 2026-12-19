package dev.chungjungsoo.gptmobile.data.network

import java.net.SocketTimeoutException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HttpBoundaryFailureEvidenceTest {
    @Test fun connectionTimeoutAndPostWriteTimeoutHaveDifferentObservedBoundaries() {
        val connecting = HttpAttemptEvidence(phase = HttpAttemptPhase.CONNECTING)
        val written = HttpAttemptEvidence(phase = HttpAttemptPhase.REQUEST_BODY_COMPLETE, requestBodyCompleted = true, requestBodyBytes = 8192)
        for (attempt in listOf(connecting, written)) {
            val details = providerTransportFailureDetails(null, SocketTimeoutException("private endpoint"), null, true, false, false, false, false, false, attempt)
            assertEquals(JsonPrimitive(attempt.phase.name), details["http_last_observed_phase"])
            assertEquals(JsonPrimitive(attempt.requestBodyCompleted), details["http_request_body_completed"])
            assertEquals(attempt.requestBodyBytes?.let(::JsonPrimitive), details["http_request_body_bytes"])
            assertEquals(JsonPrimitive("UNKNOWN"), details["remote_acceptance"])
            assertEquals(JsonPrimitive(false), details["generation_completed"])
            assertFalse(details.toString().contains("private"))
        }
    }

    @Test fun localRejectionCannotBorrowAnEarlierTransportSnapshot() {
        val earlier = HttpAttemptEvidence(phase = HttpAttemptPhase.RESPONSE_HEADERS, requestBodyCompleted = true, requestBodyBytes = 8192, responseHeadersObserved = true)
        val details = providerTransportFailureDetails(
            buildJsonObject { put("dispatched", false) }, SocketTimeoutException(),
            ProviderResponseTiming(httpStatus = 200, serverRequestId = "earlier"), true, false, false, false, false, false, earlier
        )
        assertEquals(JsonPrimitive("NO"), details["remote_acceptance"])
        assertFalse(details.keys.any { it.startsWith("http_") })
        assertFalse(details.containsKey("server_request_id"))
    }

    @Test fun responseBoundaryDoesNotInventAcceptanceWithoutAStatusOrGenerationCompletion() {
        val trace = HttpAttemptEvidenceCollector()
        trace.requestBodyCompleted(4096)
        trace.phase(HttpAttemptPhase.RESPONSE_HEADERS)
        val details = providerTransportFailureDetails(null, java.io.EOFException(), null, true, false, false, false, false, false, trace.snapshot())
        assertEquals(JsonPrimitive(true), details["http_response_headers_observed"])
        assertEquals(JsonPrimitive(4096L), details["http_request_body_bytes"])
        assertEquals(JsonPrimitive("UNKNOWN"), details["remote_acceptance"])
        assertEquals(JsonPrimitive(false), details["generation_completed"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
    }
}
