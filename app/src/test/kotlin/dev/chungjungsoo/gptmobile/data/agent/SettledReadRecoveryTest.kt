package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettledReadRecoveryTest {
    @Test fun admissionRequiresCompleteConsistentTransportEvidence() {
        assertTrue(SettledReadRecovery.eligible(receipt))
        assertFalse(SettledReadRecovery.eligible(null))
        for (key in receipt.keys) {
            assertFalse(key, SettledReadRecovery.eligible(JsonObject(receipt - key)))
        }
        val incompatible = buildJsonObject {
            put("failure_kind", "TLS_FAILURE")
            put("logical_continuation_allowed", false)
            put("request_replay_allowed", false)
            put("dispatched", true)
            put("remote_acceptance", "UNKNOWN")
            put("generation_completed", true)
            put("partial_output_preserved", true)
            put("visible_output_preserved", true)
            put("attempt_dispatch_state", "DISPATCHED")
            put("requires_reconciliation", true)
            put("resume_required", true)
            put("authority_invalidation_code", "REVOKED")
            put("http_status", 429)
            put("retryable", false)
            put("mutation", true)
            put("resume_allowed", false)
            put("replay_safe", false)
        }
        for ((key, value) in incompatible) {
            assertFalse(key, SettledReadRecovery.eligible(JsonObject(receipt + (key to value))))
        }
        assertFalse(SettledReadRecovery.eligible(JsonObject(receipt + ("dispatched" to JsonPrimitive("false")))))
    }

    companion object {
        val receipt = buildJsonObject {
            put("failure_kind", "NETWORK_DISCONNECTED")
            put("logical_continuation_allowed", true)
            put("request_replay_allowed", true)
            put("dispatched", false)
            put("remote_acceptance", "NO")
            put("generation_completed", false)
            put("visible_output_preserved", false)
            put("partial_output_preserved", false)
        }
    }
}
