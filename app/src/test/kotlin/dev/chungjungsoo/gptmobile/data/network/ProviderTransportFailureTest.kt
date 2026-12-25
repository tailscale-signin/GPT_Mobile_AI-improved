package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityDiscoveryException
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityFailureEvidence
import java.io.EOFException
import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ProviderTransportFailureTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    @Test fun unknownAcceptedStreamFailureRetainsVisibleBoundaryAndNeverAuthorizesReplay() {
        for (visible in listOf(false, true)) {
            val details = providerTransportFailureDetails(
                buildJsonObject {
                    put("code", "PROVIDER_INVOCATION_FAILED")
                    put("failed_stage", "stage_not_recorded")
                },
                IllegalStateException("private exception text"),
                ProviderResponseTiming(httpStatus = 200), true, true, visible, false, true, false
            )
            assertEquals(JsonPrimitive("response_stream"), details["failed_stage"])
            assertEquals(JsonPrimitive(if (visible) "PARTIAL_TEXT_EMITTED" else "NO_TEXT_EMITTED"), details["stream_answer_state"])
            assertEquals(JsonPrimitive(if (visible) "AFTER_VISIBLE_OUTPUT" else "BEFORE_VISIBLE_OUTPUT"), details["failure_boundary"])
            assertEquals(JsonPrimitive("YES"), details["remote_acceptance"])
            assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
            assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
            assertFalse(details.toString().contains("private exception text"))
        }
    }

    @Test fun onlyAnUnsentAdmissionWithoutAnExplicitVetoCanConsiderASmallerRequest() {
        val error = RequestCapacityException("CONTEXT_CAPACITY_EXCEEDED", "Admission", 6146, 2570, 768, 8273, TokenMeasurementKind.UTF8_ESTIMATE)
        for (case in listOf("unsent", "explicitDenial", "dispatched", "partial", "visible", "completed", "httpStarted", "reconcile", "opaque")) {
            val receipt = buildJsonObject {
                put("attempt_dispatch_state", "NOT_DISPATCHED")
                put("dispatched", false)
                put("request_replay_allowed", false)
                put("failure_origin", "APPLICATION")
                if (case == "explicitDenial") put("logical_continuation_allowed", false)
            }
            val details = providerTransportFailureDetails(
                receipt,
                if (case == "opaque") IllegalArgumentException("unknown") else error,
                timing = null,
                dispatched = case == "dispatched",
                receivedPayload = case == "partial",
                receivedVisibleText = case == "visible",
                generationCompleted = case == "completed",
                replayAllowed = true,
                requiresReconciliation = case == "reconcile",
                httpAttempt = HttpAttemptEvidence(HttpAttemptPhase.CALL_STARTED).takeIf { case == "httpStarted" }
            )
            assertEquals(case, JsonPrimitive(false), details["request_replay_allowed"])
            assertEquals(case, JsonPrimitive(false).takeUnless { case == "unsent" }, details["logical_continuation_allowed"])
        }
    }

    @Test fun capabilityTimeoutDoesNotGrantReplayOrContinuation() {
        val error = GatewayCapabilityDiscoveryException("PRIVATE", java.net.SocketTimeoutException("PRIVATE"))
        val details = providerTransportFailureDetails(
            GatewayCapabilityFailureEvidence.failureDetails(error, partialOutput = false), error, null,
            dispatched = false, receivedPayload = false, receivedVisibleText = false, generationCompleted = false,
            replayAllowed = true, requiresReconciliation = false
        )
        assertEquals(JsonPrimitive(false), details["dispatched"])
        assertEquals(JsonPrimitive("NO"), details["remote_acceptance"])
        assertEquals(JsonPrimitive("TIMEOUT"), details[GatewayCapabilityFailureEvidence.KIND])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
        assertFalse(details.toString().contains("PRIVATE"))
    }

    @Test fun laterCapabilityFailureCannotResolveEarlierUnknownMutationOrAuthorizeReplay() {
        val error = GatewayCapabilityDiscoveryException("PRIVATE", java.net.SocketTimeoutException("PRIVATE"))
        val details = providerTransportFailureDetails(
            GatewayCapabilityFailureEvidence.failureDetails(error, partialOutput = false), error, null,
            dispatched = true, receivedPayload = false, receivedVisibleText = false, generationCompleted = false,
            replayAllowed = true, requiresReconciliation = true
        )
        assertEquals(JsonPrimitive(true), details["dispatched"])
        assertEquals(JsonPrimitive("UNKNOWN"), details["remote_acceptance"])
        assertEquals(JsonPrimitive(true), details["requires_reconciliation"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
    }

    @Test fun reconciliationForbidsReplayEvenWithoutAnExplicitProducerDenial() {
        val details = providerTransportFailureDetails(null, EOFException(), null, true, false, false, false, true, true)
        assertEquals(JsonPrimitive("UNKNOWN"), details["remote_acceptance"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
    }

    @Test fun acceptedOrPartiallyParsedStreamCannotBeReplayedByAnOptimisticProducer() {
        for (partial in listOf(false, true)) {
            val details = providerTransportFailureDetails(
                buildJsonObject {
                    put("code", "PROVIDER_INVOCATION_FAILED")
                    put("failed_stage", "stage_not_recorded")
                },
                IllegalStateException("private parser failure"),
                if (partial) null else ProviderResponseTiming(httpStatus = 200),
                dispatched = true, receivedPayload = partial, receivedVisibleText = false, generationCompleted = false,
                replayAllowed = true, requiresReconciliation = false
            )
            assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
            assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
            assertEquals(JsonPrimitive(if (partial) "response_stream" else "stage_not_recorded"), details["failed_stage"])
            assertEquals(JsonPrimitive(partial), details["partial_output_preserved"])
            assertEquals(JsonPrimitive("NO_TEXT_EMITTED"), details["stream_answer_state"])
            assertEquals(JsonPrimitive(false), details["retryable"])
            assertFalse(details.toString().contains("private parser failure"))
        }
    }

    @Test fun unknownContinuationFailureRetainsOwnedFrameAndDispatchFacts() {
        val failure = IllegalArgumentException("private request").apply {
            stackTrace = arrayOf(StackTraceElement("dev.chungjungsoo.gptmobile.data.network.OpenAIAPIImpl", "prepare", "private-file", 42))
        }
        val details = providerTransportFailureDetails(
            buildJsonObject { put("code", "PROVIDER_INVOCATION_FAILED") }, failure, null,
            dispatched = false, receivedPayload = false, receivedVisibleText = false, generationCompleted = false,
            replayAllowed = false, requiresReconciliation = false
        )
        assertEquals(JsonPrimitive("IllegalArgumentException"), details["exception_report_type"])
        assertEquals(JsonArray(listOf(JsonPrimitive("dev.chungjungsoo.gptmobile.data.network.OpenAIAPIImpl.prepare:42"))), details["exception_application_frames"])
        assertEquals(JsonPrimitive(false), details["dispatched"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertFalse(details.toString().contains("private"))
    }

    @Test fun reasoningOnlyAcceptedStreamKeepsItsIdentityAndCannotReplayTheRequest() {
        val observer = ProviderResponseObserver { 100L }
        observer.headersReceived(200) { name -> mapOf("X-Request-ID" to "req-17", "X-Generation-ID" to "gen-29")[name] }
        val guard = ProviderDispatchRetryGuard(ProviderRequestConfig("https://provider.example/v1", null))
        guard.dispatched()
        guard.accepted()
        assertFalse(guard.mayRetry(false))
        assertFalse(guard.mayRetry(true))
        val details = providerTransportFailureDetails(
            buildJsonObject { put("failed_stage", "response_stream") },
            IOException("private endpoint https://private.example?token=secret", EOFException("private response")),
            observer.parsed(true),
            dispatched = true,
            receivedPayload = true,
            receivedVisibleText = false,
            generationCompleted = false,
            replayAllowed = guard.mayRetry(true),
            requiresReconciliation = false
        )
        assertEquals(JsonPrimitive("CONNECTION_ABORTED"), details["failure_kind"])
        assertEquals(JsonPrimitive("YES"), details["remote_acceptance"])
        assertEquals(JsonPrimitive(200), details["http_status"])
        assertEquals(JsonPrimitive("req-17"), details["server_request_id"])
        assertEquals(JsonPrimitive("gen-29"), details["generation_id"])
        assertEquals(JsonPrimitive(false), details["generation_completed"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(true), details["logical_continuation_allowed"])
        assertEquals(JsonPrimitive(false), details["visible_output_preserved"])
        assertEquals(JsonArray(listOf(JsonPrimitive("java.io.IOException"), JsonPrimitive("java.io.EOFException"))), details["cause_types"])
        assertFalse(details.toString().contains("secret"))
        assertFalse(details.toString().contains("private.example"))
    }

    @Test fun unknownRemoteToolsRequireReconciliationEvenAfterAnAcceptedResponse() {
        val details = providerTransportFailureDetails(null, EOFException(), ProviderResponseTiming(httpStatus = 200), true, true, true, false, false, true)
        assertEquals(JsonPrimitive("YES"), details["remote_acceptance"])
        assertEquals(JsonPrimitive(true), details["requires_reconciliation"])
        assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
    }

    @Test fun precheckIsUnsentWithoutClaimingACompletedTransport() {
        val details = providerTransportFailureDetails(buildJsonObject { put("failed_stage", "provider_admission") }, IllegalStateException("Model not ready"), null, false, false, false, false, false, false)
        assertEquals(JsonPrimitive(false), details["dispatched"])
        assertEquals(JsonPrimitive("NO"), details["remote_acceptance"])
        assertEquals(JsonPrimitive(false), details["generation_completed"])
        assertEquals(JsonPrimitive("provider_admission"), details["failed_stage"])
        assertFalse(details.containsKey("http_status"))
        assertFalse(details.containsKey("failure_kind"))
    }

    @Test fun arbitraryProviderFailureKeepsObservedDispatchWithoutInventingANetworkDiagnosis() {
        val details = providerTransportFailureDetails(
            buildJsonObject { put("failed_stage", "stage_not_recorded") },
            IllegalStateException("Provider failed without a recorded transport cause"),
            null, true, false, false, false, false, false
        )
        assertEquals(JsonPrimitive("stage_not_recorded"), details["failed_stage"])
        assertEquals(JsonPrimitive(true), details["dispatched"])
        assertEquals(JsonPrimitive("UNKNOWN"), details["remote_acceptance"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
        assertFalse(details.containsKey("failure_kind"))
        assertFalse(details.containsKey("http_status"))
    }

    @Test fun unsafeResponseIdentifiersAreExcludedAndCausesAreBounded() {
        val observer = ProviderResponseObserver { 1L }
        observer.headersReceived(200) { "secret=token\nCookie: private" }
        assertEquals(null, observer.snapshot().serverRequestId)
        assertEquals(null, observer.snapshot().generationId)
        var chain: Throwable = EOFException("private")
        repeat(40) { chain = IOException("secret-$it", chain) }
        assertEquals(16, sanitizedCauseTypes(chain).size)
        assertTrue(sanitizedCauseTypes(chain).all { it == "java.io.IOException" })
    }

    @Test fun laterUnsentPrecheckDoesNotBorrowAnEarlierAttemptsAcceptedIdentity() {
        val details = providerTransportFailureDetails(
            buildJsonObject {
                put("failed_stage", "provider_admission")
                put("dispatched", false)
            },
            IOException("NETWORK_DISCONNECTED"),
            ProviderResponseTiming(httpStatus = 200, serverRequestId = "earlier-request"),
            true, false, false, false, false, false
        )
        assertEquals(JsonPrimitive(false), details["dispatched"])
        assertEquals(JsonPrimitive("NO"), details["remote_acceptance"])
        assertFalse(details.containsKey("http_status"))
        assertFalse(details.containsKey("server_request_id"))
    }
}
