package dev.chungjungsoo.gptmobile.data.network

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsTransportFailureTest {
    @Test fun terminalTransportFailuresRejectAnOtherwiseAllowedReplayHint() {
        val failures = listOf(
            javax.net.ssl.SSLProtocolException("private endpoint"),
            javax.net.ssl.SSLHandshakeException("private certificate").apply { initCause(java.security.cert.CertificateException()) },
            kotlinx.coroutines.CancellationException("private cancellation")
        )
        for (failure in failures) {
            val details = providerTransportFailureDetails(
                buildJsonObject { put("request_replay_allowed", true) }, failure, null,
                true, false, false, false, true, false,
                HttpAttemptEvidence(HttpAttemptPhase.REQUEST_BODY_COMPLETE, true, true, "TLSv1.3", "h2")
            )
            assertEquals(JsonPrimitive("UNKNOWN"), details["remote_acceptance"])
            assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
            // Only the interruption of an open connection lets the saved task go on. The request is never sent again.
            assertEquals(JsonPrimitive(failure is javax.net.ssl.SSLProtocolException), details["logical_continuation_allowed"])
            assertFalse(details.toString().contains("private"))
        }
    }

    @Test fun incompleteCauseChainsCannotPublishReplayPermission() {
        var hiddenTls: Throwable = javax.net.ssl.SSLProtocolException("private endpoint")
        repeat(16) { hiddenTls = java.io.IOException("connection reset", hiddenTls) }
        val cycle = java.io.IOException("connection reset")
        cycle.initCause(java.io.IOException("timeout", cycle))
        for (failure in listOf(hiddenTls, cycle)) {
            val details = providerTransportFailureDetails(
                null, failure, null, true, false, false, false, true, false
            )
            assertEquals(JsonPrimitive("UNKNOWN"), details["remote_acceptance"])
            assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
            assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
        }
    }

    @Test fun completeNonterminalFailuresRetainOwnedReplayPermission() {
        for (failure in listOf(java.net.UnknownHostException(), IllegalStateException())) {
            val details = providerTransportFailureDetails(
                null, failure, null, true, false, false, false, true, false
            )
            assertEquals(JsonPrimitive(true), details["request_replay_allowed"])
            assertEquals(JsonPrimitive("UNKNOWN"), details["remote_acceptance"])
        }
    }

    @Test fun unsentTlsPrecheckCannotBorrowEarlierTransportPhaseOrPeerLabels() {
        val details = providerTransportFailureDetails(
            buildJsonObject { put("dispatched", false) }, javax.net.ssl.SSLHandshakeException("precheck"), null,
            true, false, false, false, false, false,
            HttpAttemptEvidence(HttpAttemptPhase.RESPONSE_HEADERS, true, true, "private version", "private protocol")
        )
        assertEquals(JsonPrimitive("NO"), details["remote_acceptance"])
        assertFalse(details.containsKey("tls_last_observed_phase"))
        assertFalse(details.containsKey("tls_request_body_completed"))
        assertFalse(details.toString().contains("private"))
    }

    @Test fun postBodyProtocolFailureKeepsUnknownAcceptanceAndCannotAuthorizeReplay() {
        val details = providerTransportFailureDetails(
            null, javax.net.ssl.SSLProtocolException("private endpoint"), null,
            true, false, false, false, false, false,
            HttpAttemptEvidence(HttpAttemptPhase.REQUEST_BODY_COMPLETE, true, true, "TLSv1.3", "h2")
        )
        assertEquals(JsonPrimitive("PROTOCOL"), details["tls_failure_kind"])
        assertEquals(JsonPrimitive("REQUEST_BODY_COMPLETE"), details["tls_last_observed_phase"])
        assertEquals(JsonPrimitive(true), details["tls_request_body_completed"])
        assertEquals(JsonPrimitive("UNKNOWN"), details["remote_acceptance"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(true), details["logical_continuation_allowed"])
        assertFalse(details.toString().contains("private"))
    }

    @Test fun onlyAnOpenConnectionWithoutAnAnswerCountsAsInterrupted() {
        val error = javax.net.ssl.SSLProtocolException("private endpoint")
        val open = HttpAttemptEvidence(HttpAttemptPhase.REQUEST_BODY_COMPLETE, true, true, "TLSv1.3", "h2")
        assertTrue(interruptedSecureConnection(error, open, false))
        assertTrue(interruptedSecureConnection(error, open.copy(connectionReused = false), false))
        // An answer had started, the handshake was not finished, or nothing was observed.
        assertFalse(interruptedSecureConnection(error, open, true))
        assertFalse(interruptedSecureConnection(error, open.copy(responseHeadersObserved = true), false))
        assertFalse(interruptedSecureConnection(error, open.copy(phase = HttpAttemptPhase.TLS_HANDSHAKE), false))
        assertFalse(interruptedSecureConnection(error, open.copy(tlsVersion = null), false))
        assertFalse(interruptedSecureConnection(error, null, false))
        // A certificate that cannot be verified stays final, also inside a protocol error.
        val certificate = javax.net.ssl.SSLProtocolException("private endpoint").apply { initCause(java.security.cert.CertificateException("private")) }
        assertFalse(interruptedSecureConnection(certificate, open, false))
        assertFalse(interruptedSecureConnection(javax.net.ssl.SSLHandshakeException("private"), open, false))
    }
}
