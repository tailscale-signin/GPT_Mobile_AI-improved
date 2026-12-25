package dev.chungjungsoo.gptmobile.data.network

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Only a fully read HTTP rejection with no possible ongoing work retires this request. */
internal fun providerSchemaRejectionBoundary(
    details: JsonObject,
    status: Int,
    receivedPayload: Boolean,
    remoteOutcomeUnknown: Boolean,
    gatewayBound: Boolean
): JsonObject {
    // Incoming provider/backend detail is not allowed to supply this client-owned proof.
    val clean = details - "provider_request_rejected"
    val rejected = status == 400 &&
        details["provider_schema_rejection"] == JsonPrimitive(true) &&
        details["payload_contract"] in setOf(JsonPrimitive("CHAT_COMPLETIONS"), JsonPrimitive("OPENAI_RESPONSES")) &&
        !receivedPayload &&
        !remoteOutcomeUnknown &&
        !gatewayBound &&
        listOf("job_id", "active_job_id", "conversation_id", "pending_client_tool_call_ids").none { details[it] != null } &&
        details["inference_dispatched"] != JsonPrimitive(true) &&
        details["upstream_inference_dispatched"] != JsonPrimitive(true) &&
        details["requires_reconciliation"] != JsonPrimitive(true) &&
        details["remote_acceptance"] !in setOf(JsonPrimitive("YES"), JsonPrimitive("UNKNOWN"))
    return if (rejected) {
        JsonObject(clean + mapOf("provider_request_rejected" to JsonPrimitive(true), "remote_acceptance" to JsonPrimitive("NO")))
    } else {
        JsonObject(clean)
    }
}
