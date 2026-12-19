package dev.chungjungsoo.gptmobile.data.agent.provider

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A veto only. The adapter still needs a configured key, a quota rejection and no payload or pending work. */
internal fun permitsCredentialRotation(evidence: JsonObject?): Boolean {
    if (evidence == null) return true
    fun contradicts(key: String, expected: Boolean) = evidence[key]?.let { it != JsonPrimitive(expected) } ?: false
    if (contradicts("retryable", true) ||
        contradicts("request_replay_allowed", true) ||
        contradicts("logical_continuation_allowed", true) ||
        contradicts("requires_reconciliation", false) ||
        contradicts("generation_completed", false) ||
        contradicts("partial_output_preserved", false) ||
        contradicts("visible_output_preserved", false)
    ) {
        return false
    }
    val status = (evidence["http_status"] as? JsonPrimitive)?.intOrNull
    if (status in 200..299) return false
    val acceptance = evidence["remote_acceptance"]
    if (acceptance != null && acceptance != JsonPrimitive("NO")) return false
    return evidence["dispatched"] != JsonPrimitive(true) || acceptance == JsonPrimitive("NO") || status == 429
}
