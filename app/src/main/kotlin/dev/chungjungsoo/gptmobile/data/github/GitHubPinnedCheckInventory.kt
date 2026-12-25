package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Check runs are mutable even on an immutable commit. Never certify a partial traversal. */
internal object GitHubPinnedCheckInventory {
    const val PAGE_SIZE = 100
    private const val MAX_PAGES = 50

    data class Result(val requestedPage: JsonObject?, val evidence: JsonObject)

    suspend fun collect(head: String, requested: Int, read: suspend (Int) -> JsonObject): Result {
        require(head.matches(Regex("[a-fA-F0-9]{40}")) && requested in 1..1000)
        val ids = mutableSetOf<String>()
        val outcomes = sortedMapOf<String, Int>()
        var total: Int? = null
        var selected: JsonObject? = null
        var reason = "PAGE_LIMIT"
        for (page in 1..MAX_PAGES) {
            val response = try {
                read(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                reason = "READ_UNAVAILABLE"
                break
            }
            val count = (response["total_count"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            val rows = response["check_runs"] as? JsonArray
            if (count == null || count < 0 || rows == null || rows.size > PAGE_SIZE) {
                reason = "INVALID_PAGE"
                break
            }
            if (total != null && total != count) {
                reason = "TOTAL_CHANGED"
                break
            }
            total = count
            // Stage the entire page. A duplicate, wrong head, or malformed
            // trailing row invalidates every count on this page.
            val staged = mutableMapOf<String, String>()
            var valid = true
            for (raw in rows) {
                val row = raw as? JsonObject
                val id = (row?.get("id") as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull
                val sha = (row?.get("head_sha") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                val status = (row?.get("status") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                if (row == null || id == null || id.toLongOrNull()?.let { it > 0 } != true || !head.equals(sha, true) || status.isNullOrBlank() || "conclusion" !in row || id in ids || id in staged) {
                    valid = false
                    break
                }
                val outcome = if (status != "completed") "in_progress" else (row["conclusion"] as? JsonPrimitive)?.contentOrNull ?: "unknown"
                staged[id] = outcome
            }
            if (!valid || ids.size + staged.size > count || rows.size != minOf(PAGE_SIZE, (count - (page - 1) * PAGE_SIZE).coerceAtLeast(0))) {
                reason = "INVALID_OR_OVERLAPPING_PAGE"
                break
            }
            ids.addAll(staged.keys)
            for (outcome in staged.values) outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
            if (page == requested) selected = response
            if (ids.size == count) {
                reason = "COMPLETE"
                break
            }
        }
        val evidence = buildJsonObject {
            put("head_sha", head)
            put("complete", reason == "COMPLETE")
            put("state", reason)
            put("observed", ids.size)
            total?.let { put("total", it) }
            put("page_size", PAGE_SIZE)
            put("outcomes", buildJsonObject { outcomes.forEach { (key, count) -> put(key, count) } })
        }
        return Result(selected, evidence)
    }
}
