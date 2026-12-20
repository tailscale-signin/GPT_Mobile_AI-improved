package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnsentCapacityReplanTest {
    private val receipt = buildJsonObject {
        put("attempt_dispatch_state", "NOT_DISPATCHED")
        put("dispatched", false)
        put("remote_acceptance", "NO")
        put("failure_origin", "APPLICATION")
        put("request_replay_allowed", false)
        put("prompt_tokens", 6146)
        put("safety_tokens", 2570)
        put("output_allowance", 768)
        put("capacity_tokens", 8273)
    }

    @Test fun searchDeficitExceedsReplayButAnInputOnlyLimitDoesNotChargeOutput() {
        assertEquals(0, target(receipt))
        assertEquals(603, UnsentCapacityReplan.replayTarget("INPUT_CAPACITY_EXCEEDED", receipt, 1110, 4000))
        assertEquals(725, UnsentCapacityReplan.replayTarget("CONTEXT_CAPACITY_EXCEEDED", receipt, 4000, 2000))
    }

    @Test fun secondReductionRequiresSmallerMeasuredInputAndDeficitOnTheSameBudget() {
        val code = "CONTEXT_CAPACITY_EXCEEDED"
        val first = requireNotNull(UnsentCapacityReplan.plan(code, receipt, 4000, 4000))
        val smaller = JsonObject(receipt + ("prompt_tokens" to JsonPrimitive(5000)))
        fun next(details: JsonObject, limit: Int = first.target) = UnsentCapacityReplan.plan(code, details, 2400, limit, first)
        assertEquals(2271, next(smaller)?.target)
        assertNull(next(receipt))
        assertNull(next(smaller, first.target + 1))
        for ((key, value) in mapOf("capacity_tokens" to 8200, "output_allowance" to 767, "safety_tokens" to 4000)) {
            assertNull(key, next(JsonObject(smaller + (key to JsonPrimitive(value)))))
        }
        assertNull(next(JsonObject(smaller + ("partial_output_preserved" to JsonPrimitive(true)))))
    }

    @Test fun noCapacityReplanForUnverifiedOrContradictoryAdmission() {
        for (key in receipt.keys) assertNull(key, target(JsonObject(receipt - key)))
        for ((key, value) in mapOf(
            "dispatched" to JsonPrimitive(true),
            "remote_acceptance" to JsonPrimitive("UNKNOWN"),
            "failure_origin" to JsonPrimitive("PROVIDER"),
            "request_replay_allowed" to JsonPrimitive(true),
            "logical_continuation_allowed" to JsonPrimitive(false),
            "requires_reconciliation" to JsonPrimitive(true),
            "partial_output_preserved" to JsonPrimitive(true),
            "visible_output_preserved" to JsonPrimitive(true),
            "http_status" to JsonPrimitive(200),
            "generation_completed" to JsonPrimitive(true),
            "inference_dispatched" to JsonPrimitive(true),
            "response_started" to JsonPrimitive("false"),
            "remote_mutation" to JsonPrimitive(true),
            "http_request_body_completed" to JsonPrimitive(true),
            "http_response_headers_observed" to JsonPrimitive(true),
            "http_last_observed_phase" to JsonPrimitive("REQUEST_BODY"),
            "dispatch_state" to JsonPrimitive("DISPATCHED"),
            "generation_id" to JsonPrimitive("remote"),
            "server_request_id" to JsonPrimitive("remote"),
            "provider_failure_code" to JsonPrimitive("OUTPUT_LIMIT"),
            "prompt_tokens" to JsonPrimitive("6146"),
            "safety_tokens" to JsonPrimitive(-1),
            "output_allowance" to JsonPrimitive(Long.MAX_VALUE),
            "capacity_tokens" to JsonPrimitive(10000)
        )) {
            assertNull(key, target(JsonObject(receipt + (key to value))))
        }
        assertNull(target(JsonObject(receipt + ("output_allowance" to JsonPrimitive(0)))))
        assertNull(UnsentCapacityReplan.replayTarget("OUTPUT_CAPACITY_EXCEEDED", receipt, 1110, 4000))
    }

    private fun target(details: JsonObject) = UnsentCapacityReplan.replayTarget("CONTEXT_CAPACITY_EXCEEDED", details, 1110, 4000)
}
