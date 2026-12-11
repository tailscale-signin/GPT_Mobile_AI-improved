package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Interpret readback of an accepted enrollment request, without granting write or merge authority. */
internal fun verifyAgentMergeEnrollment(
    pull: JsonObject,
    configuration: JsonObject,
    expectedHead: String,
    requestedActions: Set<String>
): JsonObject? {
    val currentHead = (pull["head"] as? JsonObject)?.get("sha")
    if (currentHead != JsonPrimitive(expectedHead) || pull["state"] != JsonPrimitive("open")) return null
    val values = configuration["allowed_actions"] as? JsonArray ?: return null
    if (requestedActions.isEmpty() || values.size != requestedActions.size) return null
    val observed = values.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return null }
    if (observed.toSet() != requestedActions) return null
    return buildJsonObject {
        put("state", "ENROLLMENT_VERIFIED")
        put("head_sha", expectedHead)
        put("allowed_actions", values)
    }
}
