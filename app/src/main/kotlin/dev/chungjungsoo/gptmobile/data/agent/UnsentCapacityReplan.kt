package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Only local, unsent admission receipts can start a smaller preparation. No request replay. */
internal object UnsentCapacityReplan {
    private const val SERIALIZATION_HEADROOM = 64L

    data class Reduction(val target: Int, val prompt: Long, val ceiling: Long, val output: Long, val overage: Long)

    /** Null stops recovery. Zero means there is no room to shrink replay alone. */
    fun replayTarget(code: String?, details: JsonObject?, replayTokens: Long, replayLimit: Int): Int? =
        plan(code, details, replayTokens, replayLimit)?.target

    /** A further reduction needs measured progress on the same budget, never a looser ceiling or a smaller answer. */
    fun plan(code: String?, details: JsonObject?, replayTokens: Long, replayLimit: Int, previous: Reduction? = null): Reduction? {
        if (details == null) return null
        fun contradicts(key: String, expected: Boolean) = details[key]?.let { it != JsonPrimitive(expected) } ?: false
        if (details["attempt_dispatch_state"] != JsonPrimitive("NOT_DISPATCHED") ||
            details["dispatched"] != JsonPrimitive(false) ||
            details["remote_acceptance"] != JsonPrimitive("NO") ||
            details["failure_origin"] != JsonPrimitive("APPLICATION") ||
            details["request_replay_allowed"] != JsonPrimitive(false) ||
            contradicts("logical_continuation_allowed", true) ||
            contradicts("requires_reconciliation", false) ||
            contradicts("partial_output_preserved", false) ||
            contradicts("visible_output_preserved", false) ||
            contradicts("generation_completed", false) ||
            contradicts("inference_dispatched", false) ||
            contradicts("remote_mutation", false) ||
            contradicts("response_started", false) ||
            contradicts("http_request_body_completed", false) ||
            contradicts("http_response_headers_observed", false) ||
            "dispatch_state" in details &&
            details["dispatch_state"] !in setOf(JsonPrimitive("NOT_DISPATCHED"), JsonPrimitive("PRECHECK_REJECTED")) ||
            "http_last_observed_phase" in details &&
            details["http_last_observed_phase"] != JsonPrimitive("NOT_OBSERVED") ||
            listOf("http_status", "generation_id", "server_request_id").any(details::containsKey) ||
            listOf("provider_failure_code", "code").any { it in details && details[it] != JsonPrimitive(code) }
        ) {
            return null
        }
        fun count(key: String) = (details[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            ?.takeIf { it in 0..Int.MAX_VALUE }
        val prompt = count("prompt_tokens") ?: return null
        val safety = count("safety_tokens") ?: return null
        val ceiling = count("capacity_tokens")?.takeIf { it > 0 } ?: return null
        val output = when (code) {
            "INPUT_CAPACITY_EXCEEDED" -> 0L
            "CONTEXT_CAPACITY_EXCEEDED" -> count("output_allowance")?.takeIf { it > 0 } ?: return null
            else -> return null
        }
        val overage = prompt + safety + output - ceiling
        if (overage <= 0 || replayTokens <= 0 || replayLimit <= 0) return null
        if (previous != null) {
            if (previous.ceiling != ceiling || previous.output != output || replayLimit > previous.target) return null
            if (prompt >= previous.prompt || overage >= previous.overage) return null
        }
        val target = (minOf(replayTokens, replayLimit.toLong()) - overage - SERIALIZATION_HEADROOM).coerceAtLeast(0).toInt()
        return Reduction(target, prompt, ceiling, output, overage)
    }
}
