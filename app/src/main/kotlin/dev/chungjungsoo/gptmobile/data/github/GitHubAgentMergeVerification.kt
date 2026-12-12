package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Validate the entire authority set before sending a mutation or trusting a readback. */
internal fun agentMergeActions(values: JsonArray?): List<String>? {
    if (values == null || values.size !in 1..2) return null
    val actions = values.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return null }
    if (actions.distinct().size != actions.size || actions.any { it != "fix_ci" && it != "resolve_merge_conflicts" }) return null
    return actions
}

internal fun agentMergeSourceMatches(pull: JsonObject, repository: String, expectedHead: String): Boolean {
    val head = pull["head"] as? JsonObject ?: return false
    val source = head["repo"] as? JsonObject ?: return false
    val name = (source["full_name"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return false
    return repository.isNotBlank() &&
        name.equals(repository, ignoreCase = true) &&
        expectedHead.matches(Regex("[a-fA-F0-9]{40}")) &&
        head["sha"] == JsonPrimitive(expectedHead) &&
        pull["state"] == JsonPrimitive("open")
}

/** Interpret readback of an accepted enrollment request, without granting write or merge authority. */
internal fun verifyAgentMergeEnrollment(
    pull: JsonObject,
    configuration: JsonObject,
    expectedHead: String,
    requestedActions: Set<String>,
    repository: String
): JsonObject? {
    if (!agentMergeSourceMatches(pull, repository, expectedHead)) return null
    val values = configuration["allowed_actions"] as? JsonArray ?: return null
    val observed = agentMergeActions(values) ?: return null
    if (observed.toSet() != requestedActions) return null
    return buildJsonObject {
        put("state", "ENROLLMENT_VERIFIED")
        put("head_sha", expectedHead)
        put("allowed_actions", values)
    }
}
