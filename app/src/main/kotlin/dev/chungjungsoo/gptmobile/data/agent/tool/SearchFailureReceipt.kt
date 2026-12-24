package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.network.ConnectionHealth
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Search is read-only, but a lost response is still different from a rejected preflight. */
internal data class SearchTransportFailure(val code: String, val phase: String, val requestSent: Boolean?, val message: String) {
    companion object {
        fun from(failure: Throwable): SearchTransportFailure = when (LocalServiceHealth.classify(failure)) {
            ConnectionHealth.DNS_FAILED -> SearchTransportFailure("DNS_FAILED", "DNS", false, "The search hostname could not be resolved. Retry after connectivity returns.")
            ConnectionHealth.DNS_RECOVERY -> SearchTransportFailure("DNS_RECOVERY", "CONNECTIVITY_PRECHECK", false, "Search is waiting for network recovery.")
            ConnectionHealth.CONNECTION_REFUSED, ConnectionHealth.ROUTE_UNAVAILABLE -> SearchTransportFailure("CONNECTION_FAILED", "CONNECT", false, "The search service could not be reached.")
            ConnectionHealth.CONNECT_TIMEOUT -> SearchTransportFailure("TIMEOUT", "CONNECT", null, "The connection to the search service timed out.")
            ConnectionHealth.REQUEST_TIMEOUT, ConnectionHealth.STREAM_IDLE_TIMEOUT -> SearchTransportFailure("TIMEOUT", "RESPONSE", null, "The search response timed out.")
            ConnectionHealth.STREAM_INTERRUPTED -> SearchTransportFailure("STREAM_INTERRUPTED", "RESPONSE", null, "The search connection ended before a complete response arrived.")
            ConnectionHealth.TLS_FAILED -> SearchTransportFailure("TLS_FAILURE", "CONNECT", null, "The secure connection to the search service failed.")
            else -> SearchTransportFailure("UNAVAILABLE", "TRANSPORT", null, "No usable search response was received.")
        }
    }
}

/** A reused observation can carry a real deadline, but cannot restart its local timer. */
internal fun searchCooldownDeadline(outcome: String, observedAt: Long, serverRetryAt: Long?, newDispatch: Boolean): Long? {
    if (outcome !in setOf("authentication_failed", "rate_limited", "challenge", "cooldown")) return null
    val remote = serverRetryAt?.takeIf { it > observedAt }
    if (!newDispatch) return remote
    val delay = if (outcome == "authentication_failed") 300_000L else 60_000L
    val local = observedAt.coerceAtMost(Long.MAX_VALUE - delay) + delay
    return maxOf(remote ?: local, local)
}

internal fun searchFailureRetryable(code: String): Boolean = code in setOf(
    "DNS_FAILED",
    "DNS_RECOVERY",
    "CONNECTION_FAILED",
    "STREAM_INTERRUPTED",
    "TIMEOUT",
    "RATE_LIMITED",
    "UNAVAILABLE",
    "SEARCH_PROVIDERS_UNAVAILABLE",
    "SOURCE_SERVER_ERROR"
)

internal fun searchOperationReceipt(
    callId: String,
    provider: String,
    phase: String,
    requestSent: Boolean?,
    bodyReceived: Boolean,
    code: String? = null,
    status: Int? = null,
    requestId: String? = null,
    effect: ToolOperationEffect = ToolOperationEffect.UNKNOWN
): JsonObject = buildJsonObject {
    put("schema", "gptmobile.search-operation.v1")
    put("callId", callId)
    put("provider", provider)
    put("phase", phase)
    put("requestSent", requestSent)
    put("bodyReceived", bodyReceived)
    // Transport uncertainty remains visible even when the executor knows
    // that no mutation could have occurred. Never infer this from a label.
    if (effect == ToolOperationEffect.READ_ONLY) {
        put("mutation_state", "NOT_APPLICABLE_READ_ONLY")
        if (requestSent == null && !bodyReceived) put("transport_state", "UNKNOWN_OUTCOME")
    }
    put(
        "state",
        when {
            code == null -> "COMPLETED"
            requestSent == false -> "PRECHECK_REJECTED"
            requestSent == null && !bodyReceived && effect != ToolOperationEffect.READ_ONLY -> "UNKNOWN_OUTCOME"
            else -> "FAILED"
        }
    )
    put("retryable", code != null && searchFailureRetryable(code))
    code?.let { put("errorCode", it) }
    status?.let { put("httpStatus", it) }
    // Provider headers are untrusted. Never retain arbitrary diagnostic/header contents.
    requestId?.takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) }?.let { put("requestId", it) }
}
