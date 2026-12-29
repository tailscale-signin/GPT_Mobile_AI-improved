package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.network.ProviderRetryPolicy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Bounded recovery of the current model round, retaining tool receipts and authorization. */
internal object GitHubTaskRecovery {
    const val MAX_RECOVERIES = 6
    const val MAX_CONNECTION_RECOVERIES = 1
    private val connectionCodes = setOf("CONNECTION_ABORTED", "DNS_RESOLUTION_FAILED", "NETWORK_DISCONNECTED", "NETWORK_TIMEOUT", "TRANSPORT_EOF", "STREAM_INTERRUPTED", "INCOMPLETE_PROVIDER_STREAM", "LOCAL_SERVICE_UNREACHABLE")

    /** The transport proved an interruption after a complete handshake. Certificate and handshake failures never carry this. */
    private fun interruptedSecureConnection(failure: ProviderEvent.Failed): Boolean =
        failure.errorCode?.uppercase() == "TLS_FAILURE" &&
            failure.failureDetails?.get("logical_continuation_allowed") == JsonPrimitive(true) &&
            failure.failureDetails["tls_failure_kind"] == JsonPrimitive("PROTOCOL") &&
            failure.failureDetails["tls_response_started"] == JsonPrimitive(false)

    fun isConnectionUnavailable(failure: ProviderEvent.Failed): Boolean {
        if (failure.providerLimit != null) return false
        val code = failure.errorCode?.uppercase()
        return code in connectionCodes ||
            interruptedSecureConnection(failure) ||
            (code == null || code in setOf("CONNECTION", "NETWORK", "PROVIDER_INVOCATION_FAILED", "UNCLASSIFIED_PROVIDER_FAILURE")) &&
            isConnectionUnavailable(failure.message)
    }

    /**
     * A typed interruption can prohibit replaying its POST yet allow one new
     * generation from confirmed receipts. Use the same decision when saving
     * the draft and when the runner considers waking it.
     */
    fun permitsContinuation(failure: ProviderEvent.Failed): Boolean {
        val details = failure.failureDetails
        if (failure.taskOutcome in setOf("BLOCKED", "CONFIGURATION_INVALIDATED", "WAITING_FOR_APPROVAL") ||
            failure.errorCode == "WAITING_FOR_APPROVAL" ||
            details?.get("resume_allowed") == JsonPrimitive(false) ||
            details?.get("requires_reconciliation") == JsonPrimitive(true) ||
            details?.get("user_input_required") == JsonPrimitive(true)
        ) {
            return false
        }
        val interruption = failure.errorCode?.uppercase() in connectionCodes || interruptedSecureConnection(failure)
        if (interruption && (failure.transportComplete || details?.get("generation_completed") == JsonPrimitive(true))) return false
        // A typed rate limit owns a separate deferred request. Live
        // interruption recovery must always respect the transport veto.
        val limit = failure.providerLimit
        if (limit != null && !interruption) {
            return (limit.knownNotAccepted || limit.checkpointContinuationAllowed) && details?.get("retryable") != JsonPrimitive(false)
        }
        if (details?.get("logical_continuation_allowed") == JsonPrimitive(false)) return false
        if (details?.get("retryable") != JsonPrimitive(false)) return true
        return interruption &&
            limit == null &&
            details["logical_continuation_allowed"] == JsonPrimitive(true) &&
            details["request_replay_allowed"] == JsonPrimitive(false)
    }

    /**
     * The durable connectivity wait only owns a fresh turn. A local DNS gate
     * encountered after settled tool results may use the runner's one live
     * connection recovery instead. Keep the wire veto and the full deadline.
     */
    fun afterToolDnsPreflight(failure: ProviderEvent.Failed, context: JsonObject): ProviderEvent.Failed {
        val wait = failure.providerLimit ?: return failure
        val details = failure.failureDetails ?: return failure
        if (wait.retrySource != "CONNECTIVITY_BACKOFF" ||
            !wait.knownNotAccepted ||
            wait.checkpointContinuationAllowed ||
            wait.category != "DNS_RESOLUTION_FAILED" ||
            failure.errorCode != wait.category ||
            context["profile_uid"] != JsonPrimitive(wait.profileUid) ||
            context["model"] != JsonPrimitive(wait.model) ||
            details["failed_stage"] != JsonPrimitive("provider_admission") ||
            details["dispatch_state"] != JsonPrimitive("PRECHECK_REJECTED") ||
            details["waiting_for_connectivity"] != JsonPrimitive(true) ||
            details["dispatched"] != JsonPrimitive(false) ||
            details["remote_acceptance"] != JsonPrimitive("NO") ||
            details["generation_completed"] != JsonPrimitive(false) ||
            details["partial_output_preserved"] != JsonPrimitive(false) ||
            details["visible_output_preserved"] != JsonPrimitive(false) ||
            details["logical_continuation_allowed"] != JsonPrimitive(true) ||
            details["request_replay_allowed"] != JsonPrimitive(false) ||
            details["retryable"] != JsonPrimitive(false) ||
            "http_status" in details
        ) {
            return failure
        }
        val delay = (details["retry_after_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return failure
        val remaining = ProviderRetryPolicy.remainingMillis(wait.retryAt, System.currentTimeMillis())
        if (delay !in 0..60_000L || remaining > 60_000L) return failure
        val live = failure.copy(
            providerLimit = null,
            failureDetails = JsonObject(details + ("retry_after_ms" to JsonPrimitive(maxOf(delay, remaining))))
        )
        return live.takeIf(::permitsContinuation) ?: failure
    }

    /** Permission to continue saved work is independent from permission to repeat its HTTP request. */
    fun delayMillis(failure: ProviderEvent.Failed, recoveries: Int, hasUnknownOutcome: Boolean = false): Long? {
        if (hasUnknownOutcome || failure.providerLimit != null || !permitsContinuation(failure)) return null
        if (GatewayOutcomeRecovery.requiresReconciliation(failure.message, failure.errorCode) || failure.errorCode in ToolResultEnvelope.unknownOutcomeCodes) return null
        val code = failure.errorCode?.uppercase()
        // A structured rejection wins over transport words in its display text.
        // Only older events without a specific category use the legacy predicate.
        if (code !in connectionCodes && !interruptedSecureConnection(failure)) {
            if (code != null && code !in setOf("CONNECTION", "NETWORK", "PROVIDER_INVOCATION_FAILED", "UNCLASSIFIED_PROVIDER_FAILURE")) return null
            return delayMillis(failure.message, recoveries, failure.errorCode)
        }
        if (recoveries >= MAX_CONNECTION_RECOVERIES) return null
        val cooldown = (failure.failureDetails?.get("retry_after_ms") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            ?: retryAfter.find(failure.message)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        if (cooldown !in 0..60_000L) return null
        return maxOf(1000L, cooldown)
    }

    fun recoveryLimit(failure: ProviderEvent.Failed): Int = if (isConnectionUnavailable(failure)) MAX_CONNECTION_RECOVERIES else recoveryLimit(failure.message)

    fun isConnectionUnavailable(message: String): Boolean = message.contains("LOCAL_SERVICE_UNREACHABLE", true)

    fun recoveryLimit(message: String): Int = if (isConnectionUnavailable(message) ||
        listOf("unable to resolve", "unknownhost", "dns_recovery", "circuit_breaker_open").any { message.contains(it, true) }
    ) {
        MAX_CONNECTION_RECOVERIES
    } else {
        MAX_RECOVERIES
    }
    private val retryAfter = Regex("(?i)retryAfterMs\\s*[=:]\\s*(\\d+)")
    private val blockedStatus = Regex("(?<!\\d)(?:401|403|429)(?!\\d)")

    fun delayMillis(message: String, recoveries: Int, errorCode: String? = null): Long? {
        if (GatewayOutcomeRecovery.requiresReconciliation(message, errorCode)) return null
        val code = errorCode.orEmpty().lowercase()
        if (ProfileFailureRecord.classify(message).category in setOf("ENDPOINT_RETIRED", "BILLING_UNAVAILABLE") || code in setOf("payment_required", "billing_unavailable", "insufficient_credits", "insufficient_quota", "budget_exceeded", "credit_limit_exceeded")) return null
        if (code.startsWith("client_tool_") || code.startsWith("terminal_job_") || code.startsWith("invalid_") || code.startsWith("completion_repair_") || code in setOf("context_capacity_unverified", "reasoning_off_unsupported", "reasoning_on_unsupported", "tool_batch_oversize", "tool_stream_invalid")) return null
        if (Regex("REASONING_(?:ON|OFF)_UNSUPPORTED", RegexOption.IGNORE_CASE).containsMatchIn(message)) return null
        if (recoveries >= recoveryLimit(message)) return null
        val text = message.lowercase()
        if (listOf("policy_restricted", "no endpoints found matching your data policy", "personal_data_", "precheck_rejected", "permission_denied", "permission_revoked", "auth_required", "auth_failed", "invalid_arguments", "unsupported_operation").any { it in text }) return null
        if (blockedStatus.containsMatchIn(text) || listOf("rate limit", "certificate", "handshake", "unauthorized", "context limit", "cancelled by user").any { it in text }) return null
        if (!isRecoverableStreamFailure(message) && listOf("local_service_unreachable", "dns_recovery", "stream was reset", "connection refused").none { it in text }) return null
        val cooldown = retryAfter.find(message)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        if (cooldown > 60_000L) return null
        return maxOf((1000L shl recoveries.coerceAtMost(5)).coerceAtMost(30_000L), cooldown)
    }
}
