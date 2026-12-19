package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A failed feed must not discard observations from the other feed. */
internal suspend fun collectGitHubCommitFeeds(
    checks: suspend () -> JsonObject,
    statuses: suspend () -> JsonObject
): Pair<JsonObject, JsonObject> = coroutineScope {
    suspend fun observe(fetch: suspend () -> JsonObject): JsonObject = try {
        fetch()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        val causes = generateSequence(failure as Throwable) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
        val kind = when {
            causes.any { it is java.net.UnknownHostException } -> "DNS"
            causes.any { it is java.net.SocketTimeoutException } -> "TIMEOUT"
            causes.any { it is java.io.IOException } -> "TRANSPORT"
            else -> "UNAVAILABLE"
        }
        // Keep exception messages, URLs and credentials out of retained evidence.
        buildJsonObject {
            put("feed_state", "UNAVAILABLE")
            put("failure_kind", kind)
        }
    }
    val checkPage = async { observe(checks) }
    val statusPage = async { observe(statuses) }
    checkPage.await() to statusPage.await()
}

/** Never infer a green PR from an empty, partial or unavailable check response. */
internal fun gitHubCheckSummary(checks: JsonObject, status: JsonObject, waitForAll: Boolean = false, expectedHead: String? = null): String {
    // A successful response from a commit endpoint still needs to identify the
    // requested revision before it can establish a current green result.
    if (expectedHead != null) {
        if (!expectedHead.matches(Regex("[a-fA-F0-9]{40}"))) return "UNKNOWN"
        val rows = checks["check_runs"] as? kotlinx.serialization.json.JsonArray ?: return "UNKNOWN"
        if (rows.any { row ->
                val sha = ((row as? JsonObject)?.get("head_sha") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                !expectedHead.equals(sha, ignoreCase = true)
            }
        ) {
            return "UNKNOWN"
        }
        val count = (status["total_count"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return "UNKNOWN"
        if (count > 0 && !expectedHead.equals((status["sha"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull, ignoreCase = true)) return "UNKNOWN"
    }
    val observed = checks["check_runs"] as? kotlinx.serialization.json.JsonArray ?: return "UNKNOWN"
    val runs = observed.map { it as? JsonObject ?: return "UNKNOWN" }
    val identified = runs.mapNotNull { (it["id"] as? JsonPrimitive)?.longOrNull?.takeIf { id -> id > 0 } }
    if (identified.distinct().size != identified.size) return "UNKNOWN"
    if (runs.any { "id" in it && ((it["id"] as? JsonPrimitive)?.longOrNull ?: 0) <= 0 }) return "UNKNOWN"
    if (waitForAll && identified.size != observed.size) return "UNKNOWN"
    // Both ordinary and whole-commit summaries consume the endpoint's selected rows.
    // A check ID orders creation, not workflow/job/attempt identity. The same publisher
    // can run identically named jobs in independent workflows or matrix variants.
    // Supersession belongs to an identity-qualified selector, never this summary.
    val statuses = (status["total_count"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return "UNKNOWN"
    if (statuses < 0 || runs.any { it["status"] != null && it["status"] !is JsonPrimitive }) return "UNKNOWN"
    val conclusions = runs.map { (it["conclusion"] as? JsonPrimitive)?.contentOrNull.orEmpty() }
    val statusState = (status["state"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val pending = runs.any { (it["status"] as? JsonPrimitive)?.contentOrNull != "completed" } || statuses > 0 && statusState == "pending"
    val expected = (checks["total_count"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return "UNKNOWN"
    if (expected != observed.size) return "UNKNOWN"
    if (waitForAll) {
        if (pending) return "RUNNING"
        val contexts = status["statuses"] as? kotlinx.serialization.json.JsonArray
        if (contexts.orEmpty().size != statuses) return "UNKNOWN"
        val names = contexts.orEmpty().map { ((it as? JsonObject)?.get("context") as? JsonPrimitive)?.contentOrNull }
        if (names.any { it.isNullOrBlank() } || names.distinct().size != names.size) return "UNKNOWN"
        val states = contexts.orEmpty().map { ((it as? JsonObject)?.get("state") as? JsonPrimitive)?.contentOrNull }
        if ("pending" in states) return "RUNNING"
        if (states.any { it == "error" || it == "failure" }) return "FAILED"
        if (states.any { it != "success" }) return "UNKNOWN"
    }
    if (conclusions.any { it in setOf("failure", "cancelled", "timed_out", "action_required", "startup_failure") } || statuses > 0 && statusState in setOf("failure", "error")) return "FAILED"
    if (pending) return "RUNNING"
    // The combined endpoint's state can cover more contexts than this page.
    // A green result requires the complete, independently observed status feed.
    if (statuses > 0) {
        val contexts = status["statuses"] as? kotlinx.serialization.json.JsonArray ?: return "UNKNOWN"
        if (contexts.size != statuses) return "UNKNOWN"
        val rows = contexts.map { it as? JsonObject ?: return "UNKNOWN" }
        val names = rows.map { (it["context"] as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull }
        if (names.any { it.isNullOrBlank() } || names.distinct().size != names.size) return "UNKNOWN"
        val states = rows.map { (it["state"] as? JsonPrimitive)?.contentOrNull }
        if (states.any { it == "failure" || it == "error" }) return "FAILED"
        if ("pending" in states) return "RUNNING"
        if (states.any { it != "success" }) return "UNKNOWN"
    }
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
