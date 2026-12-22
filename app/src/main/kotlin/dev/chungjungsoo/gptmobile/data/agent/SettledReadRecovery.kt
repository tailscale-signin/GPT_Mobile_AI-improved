package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Only an unaccepted request with a complete transport receipt can resume automatically. */
internal object SettledReadRecovery {
    private val transient = setOf("DNS_RESOLUTION_FAILED", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED", "NETWORK_TIMEOUT")
    private val vetoes = listOf("requires_reconciliation", "resume_required", "mutation", "inference_dispatched")
    private val permissions = listOf("retryable", "resume_allowed", "replay_safe")

    fun eligible(receipt: JsonObject?): Boolean {
        if (receipt == null) return false
        val kind = receipt["failure_kind"] as? JsonPrimitive ?: return false
        return kind.isString &&
            kind.content in transient &&
            receipt["logical_continuation_allowed"] == JsonPrimitive(true) &&
            receipt["request_replay_allowed"] == JsonPrimitive(true) &&
            receipt["dispatched"] == JsonPrimitive(false) &&
            receipt["remote_acceptance"] == JsonPrimitive("NO") &&
            receipt["generation_completed"] == JsonPrimitive(false) &&
            receipt["visible_output_preserved"] == JsonPrimitive(false) &&
            receipt["partial_output_preserved"] == JsonPrimitive(false) &&
            receipt["attempt_dispatch_state"]?.let { it == JsonPrimitive("NOT_DISPATCHED") } != false &&
            receipt["authority_invalidation_code"] == null &&
            receipt["generation_id"] == null &&
            receipt["http_status"] == null &&
            vetoes.none { receipt[it]?.let { flag -> flag != JsonPrimitive(false) } == true } &&
            permissions.none { receipt[it]?.let { flag -> flag != JsonPrimitive(true) } == true }
    }
}
