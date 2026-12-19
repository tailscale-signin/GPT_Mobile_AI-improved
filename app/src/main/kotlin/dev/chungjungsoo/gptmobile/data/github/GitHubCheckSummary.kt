package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Never infer a green PR from an empty, partial or unavailable check response. */
internal fun gitHubCheckSummary(checks: JsonObject, status: JsonObject, waitForAll: Boolean = false): String {
    val observed = checks["check_runs"]?.jsonArray ?: return "UNKNOWN"
    val runs = observed.map { it as? JsonObject ?: return "UNKNOWN" }
    val identified = runs.mapNotNull { it["id"]?.jsonPrimitive?.longOrNull?.takeIf { id -> id > 0 } }
    if (identified.distinct().size != identified.size) return "UNKNOWN"
    if (runs.any { "id" in it && (it["id"]?.jsonPrimitive?.longOrNull ?: 0) <= 0 }) return "UNKNOWN"
    if (waitForAll && identified.size != observed.size) return "UNKNOWN"
    // Both ordinary and whole-commit summaries consume the endpoint's selected rows.
    // A check ID orders creation, not workflow/job/attempt identity. The same publisher
    // can run identically named jobs in independent workflows or matrix variants.
    // Supersession belongs to an identity-qualified selector, never this summary.
    val statuses = status["total_count"]?.jsonPrimitive?.intOrNull ?: return "UNKNOWN"
    val conclusions = runs.map { it.jsonObject["conclusion"]?.jsonPrimitive?.contentOrNull.orEmpty() }
    val statusState = status["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val pending = runs.any { it.jsonObject["status"]?.jsonPrimitive?.contentOrNull != "completed" } || statuses > 0 && statusState == "pending"
    val expected = checks["total_count"]?.jsonPrimitive?.intOrNull ?: return "UNKNOWN"
    if (expected != observed.size) return "UNKNOWN"
    if (waitForAll) {
        if (pending) return "RUNNING"
        val contexts = status["statuses"] as? kotlinx.serialization.json.JsonArray
        if (contexts.orEmpty().size != statuses) return "UNKNOWN"
        val names = contexts.orEmpty().map { (it as? JsonObject)?.get("context")?.jsonPrimitive?.contentOrNull }
        if (names.any { it.isNullOrBlank() } || names.distinct().size != names.size) return "UNKNOWN"
        val states = contexts.orEmpty().map { it.jsonObject["state"]?.jsonPrimitive?.contentOrNull }
        if ("pending" in states) return "RUNNING"
        if (states.any { it == "error" || it == "failure" }) return "FAILED"
        if (states.any { it != "success" }) return "UNKNOWN"
    }
    if (conclusions.any { it in setOf("failure", "cancelled", "timed_out", "action_required", "startup_failure") } || statuses > 0 && statusState in setOf("failure", "error")) return "FAILED"
    if (pending) return "RUNNING"
    if (runs.isEmpty() && statuses == 0) return "NONE"
    if (conclusions.any { it !in setOf("success", "neutral", "skipped") } || statuses > 0 && statusState != "success") return "UNKNOWN"
    return if ("success" in conclusions || statuses > 0 && statusState == "success") {
        "PASSED"
    } else if (waitForAll) {
        "SKIPPED"
    } else {
        "NONE"
    }
}
