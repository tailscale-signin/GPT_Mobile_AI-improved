package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ReadUrlFailureReceiptTest {
    @Test fun documentGuidanceUsesOnlyTypedEvidenceAndPreservesPrivacy() {
        assertEquals(DocumentReadProblem.ACCESS, DocumentReadProblem.classify(SecurityException("private")))
        assertEquals(DocumentReadProblem.UNSUPPORTED, DocumentReadProblem.classify(UnsupportedOperationException()))
        assertEquals(DocumentReadProblem.INVALID_FILE, DocumentReadProblem.classify(Exception(java.io.EOFException())))
        assertEquals(DocumentReadProblem.EXTRACTION, DocumentReadProblem.classify(Exception("password protected")))
        for (problem in DocumentReadProblem.entries) {
            assertEquals(problem, DocumentReadProblem.classify(DocumentReadException(problem)))
            assertFalse(problem.guidance.contains("private"))
        }
    }

    @Test fun expiredPageIsNeitherARequestNorARetryAndSlowSpeculationYieldsToTheAnswer() {
        val receipt = readUrlFailureReceipt("late", false, false, "READ_DEADLINE")
        assertEquals(JsonPrimitive(false), receipt["requestSent"])
        assertEquals(JsonPrimitive(false), receipt["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), receipt["retryable"])
        assertEquals(true, receipt.suppressedPage("late", "READ_DEADLINE"))
        assertFalse(receipt.suppressedPage("other", "READ_DEADLINE"))
        assertFalse(readUrlFailureReceipt("late", true, true, "READ_DEADLINE").suppressedPage("late", "READ_DEADLINE"))
        assertFalse(readUrlFailureReceipt("late", false, null, "READ_DEADLINE").suppressedPage("late", "READ_DEADLINE"))
        assertFalse(ReadUrlDeadline.admits(0, 1, explicit = true))
        assertFalse(ReadUrlDeadline.admits(39, 1, explicit = false))
        assertFalse(ReadUrlDeadline.admits(199, 2000, explicit = false))
        assertEquals(true, ReadUrlDeadline.admits(200, 2000, explicit = false))
        assertEquals(true, ReadUrlDeadline.admits(250, Long.MAX_VALUE, explicit = false))
        assertEquals(true, ReadUrlDeadline.admits(1, 2000, explicit = true))
    }

    @Test fun deferredCapacityAndConnectivityNeverInventAResponseBody() {
        for (code in listOf("JAVA_HEAP_PRESSURE", "DNS_RECOVERY")) {
            val receipt = readUrlFailureReceipt("deferred", false, false, code)
            assertEquals(JsonPrimitive("PRECHECK_REJECTED"), receipt["state"])
            assertEquals(JsonPrimitive("PRECHECK"), receipt["phase"])
            assertEquals(JsonPrimitive(false), receipt["requestSent"])
            assertEquals(JsonPrimitive(false), receipt["bodyReceived"])
            assertEquals(JsonPrimitive(true), receipt["retryable"])
            assertFalse(receipt.containsKey("httpStatus"))
        }
    }

    @Test fun timedOutReadRetainsUnknownTransmissionAndPermitsBoundedRecovery() {
        val receipt = readUrlFailureReceipt("timeout", true, null, "TIMEOUT")
        assertEquals(JsonPrimitive("timeout"), receipt["callId"])
        assertEquals(JsonPrimitive("read_url"), receipt["provider"])
        assertEquals(JsonPrimitive("RETRIEVAL"), receipt["phase"])
        assertEquals(JsonPrimitive("FAILED"), receipt["state"])
        assertEquals(JsonPrimitive("UNKNOWN_OUTCOME"), receipt["transport_state"])
        assertEquals(JsonPrimitive("NOT_APPLICABLE_READ_ONLY"), receipt["mutation_state"])
        assertEquals(JsonNull, receipt["requestSent"])
        assertEquals(JsonPrimitive(false), receipt["bodyReceived"])
        assertEquals(JsonPrimitive(true), receipt["retryable"])
        assertFalse(receipt.containsKey("httpStatus"))
    }

    @Test fun networkPrechecksKeepTheirRetryPolicyWithoutClaimingDispatch() {
        for (code in listOf("DNS_FAILED", "CONNECTION_FAILED")) {
            val receipt = readUrlFailureReceipt("network", false, false, code)
            assertEquals(JsonPrimitive("PRECHECK_REJECTED"), receipt["state"])
            assertEquals(JsonPrimitive(false), receipt["requestSent"])
            assertEquals(JsonPrimitive(false), receipt["bodyReceived"])
            assertEquals(JsonPrimitive(true), receipt["retryable"])
        }
    }

    @Test fun observedHttpFailureRetainsStatusWithoutInventingBodyOrRetryingMissingSources() {
        for ((status, code) in listOf(404 to "SOURCE_UNAVAILABLE", 503 to "SOURCE_SERVER_ERROR")) {
            val receipt = readUrlFailureReceipt("http", true, true, code, status)
            assertEquals(JsonPrimitive("FAILED"), receipt["state"])
            assertEquals(JsonPrimitive(status), receipt["httpStatus"])
            assertEquals(JsonPrimitive(true), receipt["requestSent"])
            assertEquals(JsonPrimitive(false), receipt["bodyReceived"])
            assertEquals(JsonPrimitive(status == 503), receipt["retryable"])
        }
    }

    @Test fun observedStatusDeterminesCauseWithoutExceptionText() {
        val cases = mapOf(
            401 to "SOURCE_ACCESS_BLOCKED",
            403 to "SOURCE_ACCESS_BLOCKED",
            402 to "SOURCE_PAYMENT_REQUIRED",
            404 to "SOURCE_UNAVAILABLE",
            405 to "SOURCE_UNAVAILABLE",
            410 to "SOURCE_UNAVAILABLE",
            429 to "RATE_LIMITED",
            500 to "SOURCE_SERVER_ERROR",
            503 to "SOURCE_SERVER_ERROR",
            418 to "SOURCE_HTTP_ERROR"
        )
        for ((status, expected) in cases) assertEquals(expected, readUrlObservedStatusCode(status))
        assertEquals(null, readUrlObservedStatusCode(null))
    }

    @Test fun accessRefusalsDisallowReplayOnTheFirstResponse() {
        for (status in listOf(401, 403)) {
            val receipt = readUrlFailureReceipt("denied", true, true, "SOURCE_ACCESS_BLOCKED", status)
            assertEquals(JsonPrimitive(status), receipt["httpStatus"])
            assertEquals(JsonPrimitive(false), receipt["retryable"])
            assertEquals(JsonPrimitive(false), receipt["request_replay_allowed"])
        }
    }

    @Test fun paymentRefusalDisallowsReplayOnTheFirstResponse() {
        val receipt = readUrlFailureReceipt("paid", true, true, "SOURCE_PAYMENT_REQUIRED", 402)
        assertEquals(JsonPrimitive(402), receipt["httpStatus"])
        assertEquals(JsonPrimitive(false), receipt["retryable"])
        assertEquals(JsonPrimitive(false), receipt["request_replay_allowed"])
        assertEquals(JsonPrimitive("USE_RETAINED_EVIDENCE_OR_ANOTHER_AUTHORIZED_SOURCE"), receipt["recovery_action"])
        assertFalse(receipt.containsKey("requires_reconciliation"))
    }

    @Test fun localExtractionCooldownCannotBeMistakenForAnotherDownload() {
        val observed = readUrlDocumentFailure("first", cached = false, receivedBytes = true)
        val local = readUrlDocumentFailure("retry", cached = true)
        assertEquals(JsonPrimitive(true), observed["requestSent"])
        assertEquals(JsonPrimitive(false), local["requestSent"])
        assertEquals(JsonPrimitive(false), observed["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), local["request_replay_allowed"])
        assertEquals(JsonPrimitive(true), observed["bodyReceived"])
        assertEquals(JsonPrimitive(false), local["bodyReceived"])
        assertEquals(JsonPrimitive("DOCUMENT_EXTRACTION_FAILED"), observed["reader_refusal"])
        assertEquals(JsonPrimitive("DOCUMENT_EXTRACTION_COOLDOWN"), local["reader_refusal"])
        assertFalse(observed.suppressedPage("first", "READER_FAILED"))
        assertEquals(true, local.suppressedPage("retry", "READER_FAILED"))
        assertFalse(local.suppressedPage("other", "READER_FAILED"))
        assertFalse(local.suppressedPage("retry", "SOURCE_UNAVAILABLE"))
        assertFalse(kotlinx.serialization.json.JsonObject(local + ("requestSent" to JsonPrimitive(true))).suppressedPage("retry", "READER_FAILED"))
    }

    @Test fun invalidArgumentsRemainNonretryable() {
        val receipt = readUrlFailureReceipt("invalid", false, false, "INVALID_ARGUMENTS")
        assertEquals(JsonPrimitive(false), receipt["bodyReceived"])
        assertEquals(JsonPrimitive(false), receipt["retryable"])
        assertEquals(JsonPrimitive("PRECHECK_REJECTED"), receipt["state"])
    }

    @Test fun explicitBodyObservationsRemainDistinctFromReaderFailurePolicy() {
        for (code in listOf(null, "PARSE_FAILED")) {
            val receipt = searchOperationReceipt("observed", "provider", "PARSING", true, true, code, 200)
            assertEquals(JsonPrimitive(true), receipt["bodyReceived"])
            assertEquals(JsonPrimitive(true), receipt["requestSent"])
            assertEquals(JsonPrimitive(if (code == null) "COMPLETED" else "FAILED"), receipt["state"])
            assertEquals(JsonPrimitive(200), receipt["httpStatus"])
        }
    }
}
