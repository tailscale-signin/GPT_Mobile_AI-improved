package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Retain cause types, not exception messages that can contain endpoints, credentials or user input. */
internal fun sanitizedCauseTypes(error: Throwable): List<String> {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    return generateSequence(error) { it.cause }.takeWhile(seen::add).take(16)
        .map { it.javaClass.name.take(160) }.filter { it.matches(Regex("[A-Za-z0-9_.$]+")) }.toList()
}

/**
 * An open connection that broke before the first byte of an answer. The handshake had already succeeded, so this is
 * an interruption like a reset and says nothing about the certificate. The next connection verifies it again.
 */
internal fun interruptedSecureConnection(error: Throwable, attempt: HttpAttemptEvidence?, responseStarted: Boolean): Boolean =
    !responseStarted &&
        attempt != null &&
        !attempt.responseHeadersObserved &&
        attempt.tlsVersion in HttpAttemptEvidenceCollector.TLS_VERSIONS &&
        attempt.phase in setOf(HttpAttemptPhase.CONNECTION_ACQUIRED, HttpAttemptPhase.REQUEST_HEADERS, HttpAttemptPhase.REQUEST_BODY, HttpAttemptPhase.REQUEST_BODY_COMPLETE) &&
        classifyNetworkFailure(error).causeChainComplete &&
        tlsFailureKind(error) == TlsFailureKind.PROTOCOL

/** HTTP acceptance, generation completion and request replay are independent observations. */
internal fun providerTransportFailureDetails(
    details: JsonObject?,
    error: Throwable,
    timing: ProviderResponseTiming?,
    dispatched: Boolean,
    receivedPayload: Boolean,
    receivedVisibleText: Boolean,
    generationCompleted: Boolean,
    replayAllowed: Boolean,
    requiresReconciliation: Boolean,
    httpAttempt: HttpAttemptEvidence? = null
): JsonObject = JsonObject(
    details.orEmpty() + buildJsonObject {
        val classification = classifyNetworkFailure(error)
        val kind = classification.kind
        (error as? Exception)?.let(::transportRateLimitFailure)?.takeIf { it.status == 429 }?.waitRefusal
            ?.let { put("provider_wait_no_wait_reason", it.name) }
        val effectiveDispatch = details?.get("dispatched") ?: details?.get("inference_dispatched") ?: JsonPrimitive(dispatched)
        val attemptTiming = timing.takeUnless { effectiveDispatch == JsonPrimitive(false) }
        put("dispatched", effectiveDispatch)
        attemptTiming?.httpStatus?.let { put("http_status", it) }
        put(
            "remote_acceptance",
            when {
                attemptTiming?.httpStatus in 200..299 -> "YES"
                effectiveDispatch == JsonPrimitive(false) -> "NO"
                attemptTiming?.httpStatus in 400..499 && !requiresReconciliation -> "NO"
                else -> "UNKNOWN"
            }
        )
        attemptTiming?.serverRequestId?.let { put("server_request_id", it) }
        attemptTiming?.generationId?.let { put("generation_id", it) }
        put("generation_completed", generationCompleted)
        // An optimistic producer hint cannot override typed terminal transport
        // evidence or an incomplete cause chain. Nontransport retry admission
        // remains owned by the caller (for example an observed provider limit).
        val streamObserved = receivedPayload || receivedVisibleText || generationCompleted
        val accepted = attemptTiming?.httpStatus in 200..299
        val transportAllowsReplay = !streamObserved &&
            !accepted &&
            classification.causeChainComplete &&
            kind != NetworkFailureKind.TLS &&
            kind != NetworkFailureKind.CANCELLED
        put("request_replay_allowed", !requiresReconciliation && transportAllowsReplay && replayAllowed && details?.get("request_replay_allowed") != JsonPrimitive(false))
        // An unsent admission failure has no transport retry decision. Preserve the
        // planner's opportunity to submit a strictly smaller request without ever
        // granting replay, overriding a producer veto or continuing a partial stream.
        val localReplan = !dispatched &&
            !requiresReconciliation &&
            !receivedPayload &&
            !receivedVisibleText &&
            !generationCompleted &&
            timing == null &&
            (httpAttempt == null || httpAttempt.phase == HttpAttemptPhase.NOT_OBSERVED) &&
            classification.causeChainComplete &&
            kind == NetworkFailureKind.UNKNOWN &&
            effectiveDispatch == JsonPrimitive(false) &&
            details != null &&
            details["attempt_dispatch_state"] == JsonPrimitive("NOT_DISPATCHED") &&
            details["request_replay_allowed"] == JsonPrimitive(false) &&
            details["logical_continuation_allowed"] == null &&
            when (error) {
                is RequestCapacityException -> error.code in setOf("CONTEXT_CAPACITY_EXCEEDED", "INPUT_CAPACITY_EXCEEDED")
                is RequestByteLimitException -> details["payload_replan_allowed"] == JsonPrimitive(true)
                else -> false
            }
        if (!localReplan) {
            // The saved task may go on over a new connection. The request itself is still never sent twice.
            val interrupted = kind == NetworkFailureKind.TLS &&
                effectiveDispatch != JsonPrimitive(false) &&
                interruptedSecureConnection(error, httpAttempt, streamObserved || accepted || attemptTiming?.httpStatus != null)
            put("logical_continuation_allowed", !requiresReconciliation && (kind.retryable || interrupted) && details?.get("logical_continuation_allowed") != JsonPrimitive(false))
        }
        put("partial_output_preserved", receivedPayload)
        put("visible_output_preserved", receivedVisibleText)
        // Dispatch/acceptance are boundary observations. They do not turn an
        // arbitrary provider/preparation exception into a network diagnosis.
        if (kind != NetworkFailureKind.UNKNOWN) put("failure_kind", kind.code)
        httpAttempt?.takeUnless { effectiveDispatch == JsonPrimitive(false) || it.phase == HttpAttemptPhase.NOT_OBSERVED }?.diagnosticFields()?.forEach { (key, value) ->
            when (value) {
                is Boolean -> put(key, value)
                is Long -> put(key, value)
                is String -> put(key, value)
            }
        }
        if (kind == NetworkFailureKind.TLS) {
            put("tls_failure_kind", tlsFailureKind(error).name)
            put("tls_response_started", attemptTiming?.httpStatus != null || receivedPayload)
            httpAttempt?.takeUnless { effectiveDispatch == JsonPrimitive(false) }?.let { attempt ->
                put("tls_last_observed_phase", attempt.phase.name)
                put("tls_request_body_completed", attempt.requestBodyCompleted)
                attempt.connectionReused?.let { put("tls_connection_reused", it) }
                attempt.tlsVersion?.takeIf { it in HttpAttemptEvidenceCollector.TLS_VERSIONS }?.let { put("tls_version", it) }
                attempt.httpProtocol?.takeIf { it in HttpAttemptEvidenceCollector.HTTP_PROTOCOLS }?.let { put("tls_http_protocol", it) }
            }
        }
        if (kind == NetworkFailureKind.UNKNOWN && details?.get("code") == JsonPrimitive("PROVIDER_INVOCATION_FAILED")) {
            // Headers prove acceptance, but only a parsed frame proves we reached the response stream.
            if ((accepted || streamObserved) && !generationCompleted && effectiveDispatch == JsonPrimitive(true)) {
                if (streamObserved && (details["failed_stage"] == null || details["failed_stage"] == JsonPrimitive("stage_not_recorded"))) {
                    put("failed_stage", "response_stream")
                }
                put("failure_boundary", if (receivedVisibleText) "AFTER_VISIBLE_OUTPUT" else "BEFORE_VISIBLE_OUTPUT")
                put("stream_answer_state", if (receivedVisibleText) "PARTIAL_TEXT_EMITTED" else "NO_TEXT_EMITTED")
                put("retryable", false)
            }
            val captured = IssueReportIncidentCapsule.exceptionFields(error, IssueReportIncidentCapsule.ExceptionCaptureSite.OPENAI_ADAPTER_STREAM_CATCH)
            captured.forEach { (key, value) -> if (key !in details) put(key, value) }
        }
        put("cause_types", JsonArray(sanitizedCauseTypes(error).map(::JsonPrimitive)))
        if (requiresReconciliation) put("requires_reconciliation", true)
    }
)
