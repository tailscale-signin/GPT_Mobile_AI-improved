package dev.chungjungsoo.gptmobile.data.agent.provider

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderCredentialRotationTest {
    @Test fun anAuthorizedAlternativeStillCannotOverrideReplayDenialOrUnknownAcceptance() {
        val rejected = buildJsonObject {
            put("http_status", 429)
            put("dispatched", true)
            put("remote_acceptance", "NO")
            put("request_replay_allowed", true)
        }
        assertTrue(permitsCredentialRotation(rejected))
        for ((field, value) in mapOf(
            "http_status" to JsonPrimitive(200),
            "remote_acceptance" to JsonPrimitive("YES"),
            "retryable" to JsonPrimitive(false),
            "request_replay_allowed" to JsonPrimitive(false),
            "logical_continuation_allowed" to JsonPrimitive(false),
            "visible_output_preserved" to JsonPrimitive(true),
            "partial_output_preserved" to JsonPrimitive(true),
            "requires_reconciliation" to JsonPrimitive(true),
            "generation_completed" to JsonPrimitive(true)
        )) {
            assertFalse(field, permitsCredentialRotation(JsonObject(rejected + (field to value))))
        }
        assertFalse(permitsCredentialRotation(buildJsonObject { put("remote_acceptance", "UNKNOWN") }))
        assertFalse(permitsCredentialRotation(buildJsonObject { put("dispatched", true) }))
    }
}
