package dev.chungjungsoo.gptmobile.data.network

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ProviderSchemaRejectionBoundaryTest {
    private val schemaRejection = JsonObject(
        mapOf(
            "provider_schema_rejection" to JsonPrimitive(true),
            "payload_contract" to JsonPrimitive("CHAT_COMPLETIONS"),
            "http_status" to JsonPrimitive(400)
        )
    )

    @Test fun fullyReadSchemaRejectionRetiresOnlyTheRejectedRequest() {
        val result = providerSchemaRejectionBoundary(schemaRejection, 400, false, false, false)
        assertEquals(JsonPrimitive(true), result["provider_request_rejected"])
        assertEquals(JsonPrimitive("NO"), result["remote_acceptance"])
        assertEquals(schemaRejection["payload_contract"], result["payload_contract"])
    }

    @Test fun payloadGatewayWorkOrUncertainOutcomeCannotAcquireRetirementProof() {
        for ((payload, unknown, gateway) in listOf(Triple(true, false, false), Triple(false, true, false), Triple(false, false, true))) {
            val incoming = JsonObject(schemaRejection + ("provider_request_rejected" to JsonPrimitive(true)))
            assertFalse(providerSchemaRejectionBoundary(incoming, 400, payload, unknown, gateway).containsKey("provider_request_rejected"))
        }
    }

    @Test fun ordinary400AndProviderClaimAloneAreNotRetirementProof() {
        val incoming = JsonObject(mapOf("provider_request_rejected" to JsonPrimitive(true)))
        assertFalse(providerSchemaRejectionBoundary(incoming, 400, false, false, false).containsKey("provider_request_rejected"))
        assertFalse(providerSchemaRejectionBoundary(schemaRejection, 500, false, false, false).containsKey("provider_request_rejected"))
    }

    @Test fun jobIdentityOrPriorInferenceInTheErrorBodyAlsoPreventsRetirement() {
        for ((key, value) in listOf(
            "job_id" to JsonPrimitive("job"),
            "active_job_id" to JsonPrimitive("active"),
            "conversation_id" to JsonPrimitive("conversation"),
            "inference_dispatched" to JsonPrimitive(true),
            "upstream_inference_dispatched" to JsonPrimitive(true)
        )) {
            val incoming = JsonObject(schemaRejection + (key to value))
            assertFalse(key, providerSchemaRejectionBoundary(incoming, 400, false, false, false).containsKey("provider_request_rejected"))
        }
    }

    @Test fun acceptedOrUncertainRemoteEvidenceRemainsAuthoritative() {
        for (acceptance in listOf("YES", "UNKNOWN")) {
            val incoming = JsonObject(schemaRejection + ("remote_acceptance" to JsonPrimitive(acceptance)))
            val result = providerSchemaRejectionBoundary(incoming, 400, false, false, false)
            assertFalse(result.containsKey("provider_request_rejected"))
            assertEquals(JsonPrimitive(acceptance), result["remote_acceptance"])
        }
        val incoming = JsonObject(schemaRejection + ("requires_reconciliation" to JsonPrimitive(true)))
        assertFalse(providerSchemaRejectionBoundary(incoming, 400, false, false, false).containsKey("provider_request_rejected"))
    }
}
