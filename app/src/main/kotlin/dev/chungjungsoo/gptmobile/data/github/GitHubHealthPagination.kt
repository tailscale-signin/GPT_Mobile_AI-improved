package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Collects at most 2,000 checks, retaining explicit incompleteness on any changing inventory. */
internal suspend fun collectGitHubHealth(fetch: suspend (String?) -> JsonObject): JsonObject {
    fun pr(root: JsonObject) = ((root["data"] as? JsonObject)?.get("repository") as? JsonObject)?.get("pullRequest") as? JsonObject
    fun commit(root: JsonObject): JsonObject? {
        val nodes = (pr(root)?.get("commits") as? JsonObject)?.get("nodes") as? JsonArray
        return (nodes?.singleOrNull() as? JsonObject)?.get("commit") as? JsonObject
    }
    fun rollup(root: JsonObject) = commit(root)?.get("statusCheckRollup") as? JsonObject
    fun contexts(root: JsonObject) = rollup(root)?.get("contexts") as? JsonObject
    val first = fetch(null)
    val initial = contexts(first) ?: return first
    if ((initial["pageInfo"] as? JsonObject)?.get("hasNextPage") != JsonPrimitive(true)) return first
    val total = (initial["totalCount"] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull ?: return first
    if (total !in 1..2000) return first
    // Missing identities cannot establish that pages belong to one revision.
    fun oid(value: kotlinx.serialization.json.JsonElement?): String? =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
    val head = oid(pr(first)?.get("headRefOid")) ?: return first
    if (oid(pr(first)?.get("baseRefOid")) == null || oid(commit(first)?.get("oid")) != head) return first
    fun sameInventory(root: JsonObject): Boolean =
        pr(root)?.get("headRefOid") == pr(first)?.get("headRefOid") &&
            pr(root)?.get("baseRefOid") == pr(first)?.get("baseRefOid") &&
            commit(root)?.get("oid") == commit(first)?.get("oid") &&
            rollup(root)?.get("state") == rollup(first)?.get("state") &&
            contexts(root)?.get("totalCount") == initial["totalCount"]
    val rows = linkedMapOf<String, JsonObject>()
    val cursors = mutableSetOf<String>()
    var page = first
    var complete = false
    for (pageIndex in 0 until 20) {
        if ((page["errors"] as? JsonArray)?.isNotEmpty() == true) return page
        val value = contexts(page) ?: return first
        if (!sameInventory(page)) return first
        val nodes = value["nodes"] as? JsonArray ?: return first
        for (raw in nodes) {
            val node = raw as? JsonObject ?: return first
            val key = (node["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() } ?: return first
            if (rows.putIfAbsent(key, node) != null) return first
        }
        if (rows.size > total) return first
        val info = value["pageInfo"] as? JsonObject ?: return first
        if (info["hasNextPage"] == JsonPrimitive(false)) {
            complete = rows.size == total
            break
        }
        if (info["hasNextPage"] != JsonPrimitive(true) || nodes.isEmpty()) return first
        val cursor = (info["endCursor"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() } ?: return first
        if (!cursors.add(cursor) || rows.size >= total || pageIndex == 19) return first
        page = fetch(cursor)
    }
    if (!complete) return first
    val after = fetch(null)
    if ((after["errors"] as? JsonArray)?.isNotEmpty() == true) return after
    if (!sameInventory(after)) return first
    // Compare the exact first-page boundary, not merely membership in the accumulated
    // rows. Reordered, shortened or overlapping pages are not one verified inventory.
    val refreshed = contexts(after) ?: return first
    if (refreshed["nodes"] != initial["nodes"] || refreshed["pageInfo"] != initial["pageInfo"]) return after
    fun replace(value: JsonObject): JsonObject = JsonObject(
        value.mapValues { (key, child) ->
            when {
                key == "contexts" && child is JsonObject && child.containsKey("totalCount") -> JsonObject(child + mapOf("nodes" to JsonArray(rows.values.toList()), "pageInfo" to JsonObject(mapOf("hasNextPage" to JsonPrimitive(false)))))
                child is JsonObject -> replace(child)
                child is JsonArray -> JsonArray(child.map { if (it is JsonObject) replace(it) else it })
                else -> child
            }
        }
    )
    return replace(after)
}
