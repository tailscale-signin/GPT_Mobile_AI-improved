package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.ConnectionHealth
import dev.chungjungsoo.gptmobile.data.network.LocalServiceUnavailableException
import dev.chungjungsoo.gptmobile.data.network.ProviderInvocationIdentity
import io.ktor.client.network.sockets.ConnectTimeoutException
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayCapabilityFailureEvidenceTest {
    @Test fun onlyServiceUnavailableHttpRejectionCanWait() {
        assertTrue(GatewayCapabilityFailureEvidence.eligibleForWait(GatewayCapabilityDiscoveryException("busy", httpStatus = 503)))
        assertFalse(GatewayCapabilityFailureEvidence.eligibleForWait(GatewayCapabilityDiscoveryException("denied", httpStatus = 403)))
        assertFalse(GatewayCapabilityFailureEvidence.eligibleForWait(GatewayCapabilityDiscoveryException("invalid", decodeReason = "MALFORMED_JSON")))
        assertFalse(GatewayCapabilityFailureEvidence.eligibleForWait(GatewayCapabilityDiscoveryException("isolation", code = "GATEWAY_ISOLATION_UNAVAILABLE", httpStatus = 503)))
    }

    @Test fun nestedConnectTimeoutRetainsItsTypedCauseWithoutConnectionDetails() {
        val error = GatewayCapabilityDiscoveryException("PRIVATE_ENDPOINT", ConnectTimeoutException("PRIVATE_HOST", SocketTimeoutException("PRIVATE_SECRET")))
        val details = GatewayCapabilityFailureEvidence.failureDetails(error, partialOutput = false)
        assertEquals(JsonPrimitive("CONNECT_TIMEOUT"), details[GatewayCapabilityFailureEvidence.KIND])
        assertEquals(JsonPrimitive("connection_preflight"), details["failed_stage"])
        assertFalse("attempt_dispatch_state" in details)
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
        assertFalse("dispatched" in details)
        assertFalse("remote_acceptance" in details)
        assertFalse(details.toString().contains("PRIVATE_"))
    }

    @Test fun localPreflightFailureRetainsItsTransportCategoryWithoutDisclosingTheEndpoint() {
        for ((health, kind) in listOf(
            ConnectionHealth.DNS_RECOVERY to "DNS",
            ConnectionHealth.CONNECT_TIMEOUT to "CONNECT_TIMEOUT",
            ConnectionHealth.TLS_FAILED to "TLS",
            ConnectionHealth.REQUEST_TIMEOUT to "TIMEOUT",
            ConnectionHealth.ROUTE_UNAVAILABLE to "CONNECTION",
            ConnectionHealth.UNKNOWN to "CONNECTION"
        )) {
            val local = LocalServiceUnavailableException(health, "PRIVATE_ENDPOINT", 9000)
            val failure = GatewayCapabilityDiscoveryException("PRIVATE_MESSAGE", local)
            val details = GatewayCapabilityFailureEvidence.failureDetails(failure, partialOutput = true)
            assertEquals(JsonPrimitive(kind), details[GatewayCapabilityFailureEvidence.KIND])
            assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
            assertFalse(details.toString().contains("PRIVATE"))
            assertFalse("http_status" in details)
        }
        val nested = LocalServiceUnavailableException(ConnectionHealth.ROUTE_UNAVAILABLE, "PRIVATE", 0, cause = UnknownHostException())
        val result = GatewayCapabilityFailureEvidence.failureDetails(GatewayCapabilityDiscoveryException("PRIVATE", nested), false)
        assertEquals(JsonPrimitive("DNS"), result[GatewayCapabilityFailureEvidence.KIND])
    }

    @Test fun knownTransportTypesRemainDistinctAndProseDoesNotBecomeEvidence() {
        val cases = listOf(
            SocketTimeoutException("PRIVATE") to "TIMEOUT",
            UnknownHostException("PRIVATE") to "DNS",
            SSLHandshakeException("PRIVATE") to "TLS",
            ConnectException("PRIVATE") to "CONNECTION",
            EOFException("PRIVATE") to "CONNECTION_CLOSED",
            IllegalStateException("timeout DNS PRIVATE_URL") to "UNKNOWN"
        )
        for ((cause, kind) in cases) {
            val details = GatewayCapabilityFailureEvidence.failureDetails(GatewayCapabilityDiscoveryException("PRIVATE", cause), partialOutput = true)
            assertEquals(JsonPrimitive(kind), details[GatewayCapabilityFailureEvidence.KIND])
            assertEquals(JsonPrimitive(true), details["partial_output_preserved"])
            assertFalse(details.toString().contains("PRIVATE"))
        }
    }

    @Test fun decodeEvidenceKeepsOnlyClosedReasonsAndNeverFieldPaths() {
        for (reason in GatewayCapabilityFailureEvidence.decodeReasons) {
            val error = GatewayCapabilityDiscoveryException("PRIVATE_BODY", decodeReason = reason, fieldPath = "PRIVATE_PATH")
            val details = GatewayCapabilityFailureEvidence.failureDetails(error, partialOutput = false)
            assertEquals(JsonPrimitive("DECODE_REJECTED"), details[GatewayCapabilityFailureEvidence.KIND])
            assertEquals(JsonPrimitive(reason), details[GatewayCapabilityFailureEvidence.DECODE_REASON])
            assertFalse(details.toString().contains("PRIVATE"))
        }
        val unknown = GatewayCapabilityFailureEvidence.failureDetails(GatewayCapabilityDiscoveryException("PRIVATE", decodeReason = "PRIVATE_REASON", fieldPath = "PRIVATE_PATH"), false)
        assertEquals(JsonPrimitive("UNKNOWN"), unknown[GatewayCapabilityFailureEvidence.KIND])
        assertFalse(GatewayCapabilityFailureEvidence.DECODE_REASON in unknown)
    }

    @Test fun observedHttpRejectionAndIsolationFailureUseTheirOwnCodes() {
        val denied = GatewayCapabilityFailureEvidence.failureDetails(GatewayCapabilityDiscoveryException("PRIVATE", httpStatus = 403), false)
        assertEquals(JsonPrimitive("HTTP_REJECTED"), denied[GatewayCapabilityFailureEvidence.KIND])
        assertEquals(JsonPrimitive(403), denied["http_status"])
        val isolation = GatewayCapabilityFailureEvidence.failureDetails(GatewayCapabilityDiscoveryException("PRIVATE", code = "GATEWAY_ISOLATION_UNAVAILABLE"), false)
        assertEquals(JsonPrimitive("ISOLATION_UNVERIFIED"), isolation[GatewayCapabilityFailureEvidence.KIND])
        assertTrue(GatewayCapabilityFailureEvidence.retained("GATEWAY_ISOLATION_UNAVAILABLE", isolation).isNotEmpty())
        assertTrue(GatewayCapabilityFailureEvidence.retained("GATEWAY_CAPABILITY_UNAVAILABLE", isolation).isEmpty())
        assertTrue(GatewayCapabilityFailureEvidence.retained("GATEWAY_OUTCOME_UNKNOWN", denied).isEmpty())
    }

    @Test fun preparedIdentityAllowsOnlyOptionalDestinationLocality() {
        val legacy = ProviderInvocationIdentity.onDevice("profile", "model", "primary")
        fun retained(identity: JsonObject): Boolean {
            val failure = GatewayCapabilityDiscoveryException("unavailable", requestedIdentity = identity)
            val details = GatewayCapabilityFailureEvidence.failureDetails(failure, partialOutput = false)
            return GatewayCapabilityFailureEvidence.retained(failure.code, details)[GatewayCapabilityFailureEvidence.REQUESTED] == identity
        }
        assertTrue(retained(legacy))
        for (locality in listOf("ON_DEVICE", "PRIVATE_NETWORK", "EXTERNAL")) {
            assertTrue(retained(JsonObject(legacy + ("destination" to JsonPrimitive(locality)))))
        }
        for (invalid in listOf(JsonNull, JsonPrimitive(1), JsonPrimitive(false), JsonPrimitive("https://private.example"))) {
            assertFalse(retained(JsonObject(legacy + ("destination" to invalid))))
        }
        assertFalse(retained(JsonObject(legacy + ("endpoint" to JsonPrimitive("https://private.example")))))
    }

    @Test fun malformedOrUnboundDiagnosticFieldsAreNotRetained() {
        val code = "GATEWAY_CAPABILITY_UNAVAILABLE"
        val valid = mapOf(GatewayCapabilityFailureEvidence.KIND to JsonPrimitive("DECODE_REJECTED"), GatewayCapabilityFailureEvidence.DECODE_REASON to JsonPrimitive("EXPECTED_BOOLEAN"))
        assertEquals(valid, GatewayCapabilityFailureEvidence.retained(code, JsonObject(valid)))
        for (invalid in listOf(JsonNull, JsonPrimitive(1), JsonPrimitive(false), JsonPrimitive("PRIVATE"))) {
            assertTrue(GatewayCapabilityFailureEvidence.retained(code, JsonObject(valid + (GatewayCapabilityFailureEvidence.KIND to invalid))).isEmpty())
            assertTrue(GatewayCapabilityFailureEvidence.retained(code, JsonObject(valid + (GatewayCapabilityFailureEvidence.DECODE_REASON to invalid))).isEmpty())
        }
        assertTrue(GatewayCapabilityFailureEvidence.retained(code, JsonObject(valid - GatewayCapabilityFailureEvidence.KIND)).isEmpty())
        assertTrue(GatewayCapabilityFailureEvidence.retained(code, JsonObject(valid + (GatewayCapabilityFailureEvidence.KIND to JsonPrimitive("TIMEOUT")))).isEmpty())
    }
}
