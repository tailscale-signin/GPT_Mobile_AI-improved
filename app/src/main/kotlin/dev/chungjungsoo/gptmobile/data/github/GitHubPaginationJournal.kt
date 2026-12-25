package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Persist observed page identities independently of disposable response previews. */
internal class GitHubPaginationJournal(private val state: GitHubRepositoryStateStore, private val scope: String) {
    suspend fun load(queryId: String): JsonObject? = state.read(scope, key(queryId))

    suspend fun save(queryId: String, snapshot: JsonObject) {
        require(snapshot["query_id"] == JsonPrimitive(queryId)) { "Pagination checkpoint query changed." }
        require(snapshot.toString().encodeToByteArray().size <= 5 * 1024 * 1024) { "Pagination checkpoint exceeds its byte bound." }
        val key = key(queryId)
        state.update(scope, key) { previous -> merge(previous, snapshot) }
        check(state.containsRetainedBody(scope, key)) { "Pagination checkpoint was not retained." }
    }

    private fun key(queryId: String): String {
        require(queryId.matches(Regex("[a-f0-9]{64}")))
        return "pagination-checkpoint:$queryId"
    }

    companion object {
        /** Concurrent completions cannot discard an already observed page or revive an older refresh. */
        internal fun merge(previous: JsonObject?, snapshot: JsonObject): JsonObject {
            if (previous == null || previous["schema"] != snapshot["schema"] || previous["query_id"] != snapshot["query_id"]) return snapshot
            fun JsonObject.time(field: String) = (get(field) as? JsonPrimitive)?.longOrNull ?: -1L
            if (previous["pagination_generation"] != snapshot["pagination_generation"]) {
                val before = GitHubComparisonPage.generation(previous)
                val after = GitHubComparisonPage.generation(snapshot)
                // A process-local ordinal is stronger than a millisecond clock;
                // delayed old responses cannot replace a same-tick live refresh.
                if (before != null && after != null && before.namespace == after.namespace) {
                    return if (before.ordinal > after.ordinal) previous else snapshot
                }
                val oldStart = previous.time("started_at_ms")
                val newStart = snapshot.time("started_at_ms")
                return when {
                    oldStart > newStart -> previous
                    oldStart < newStart -> snapshot
                    // Different process namespaces have no comparable ordinal.
                    // Retain the conflict so a fresh read must establish order.
                    else -> JsonObject(previous + mapOf("generation_ambiguous" to JsonPrimitive(true), "inconsistent" to JsonPrimitive(true)))
                }
            }
            val pages = linkedMapOf<JsonPrimitive, JsonObject>()
            var changed = previous["changed"] == JsonPrimitive(true) || snapshot["changed"] == JsonPrimitive(true)
            for (source in listOf(previous, snapshot)) {
                for (raw in (source["pages"] as? JsonArray).orEmpty()) {
                    val page = raw as? JsonObject ?: continue
                    val number = page["page"] as? JsonPrimitive ?: continue
                    val old = pages[number]
                    if (old != null && (old["identities"] != page["identities"] || old["terminal"] != page["terminal"])) changed = true
                    pages[number] = if (old != null && old["identities"] == page["identities"] && old.time("observed_at_ms") < page.time("observed_at_ms")) old else page
                }
            }
            val oldCursors = (previous["cursors"] as? JsonObject).orEmpty()
            val cursors = (snapshot["cursors"] as? JsonObject).orEmpty()
            val cursorConflict = cursors.any { (cursor, page) -> oldCursors[cursor]?.let { it != page } == true }
            val oldIssued = (previous["issued_issue_cursors"] as? JsonObject).orEmpty()
            val issued = (snapshot["issued_issue_cursors"] as? JsonObject).orEmpty()
            val mergedIssued = oldIssued + issued
            val issuedConflict = issued.any { (hash, page) -> oldIssued[hash]?.let { it != page } == true } ||
                mergedIssued.values.toSet().size != mergedIssued.size
            if (previous["total"] != null && snapshot["total"] != null && previous["total"] != snapshot["total"]) changed = true
            return JsonObject(
                snapshot + buildJsonObject {
                    put("saved_at_ms", maxOf(previous.time("saved_at_ms"), snapshot.time("saved_at_ms")))
                    put("changed", changed)
                    put("inconsistent", cursorConflict || issuedConflict || previous["inconsistent"] == JsonPrimitive(true) || snapshot["inconsistent"] == JsonPrimitive(true))
                    if (previous["generation_ambiguous"] == JsonPrimitive(true) || snapshot["generation_ambiguous"] == JsonPrimitive(true)) put("generation_ambiguous", true)
                    put("pages", JsonArray(pages.entries.sortedBy { it.key.longOrNull }.map { it.value }))
                    put("cursors", JsonObject(oldCursors + cursors))
                    // Conflicting issued tokens must not authorize a restart.
                    put("issued_issue_cursors", JsonObject(if (issuedConflict) emptyMap() else mergedIssued))
                    (snapshot["total"] ?: previous["total"])?.let { put("total", it) }
                }
            )
        }
    }
}
