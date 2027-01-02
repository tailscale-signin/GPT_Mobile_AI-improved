package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A scoped, bounded observation mirror. Saved inventory never grants write authority. */
internal class GitHubIssueInventory(
    private val store: GitHubRepositoryStateStore,
    private val scope: String,
    private val now: () -> Long = System::currentTimeMillis
) {
    companion object {
        private const val SCHEMA = "github.issue-inventory.v1"
        private const val MAX_ISSUES = 512
        private const val MAX_BYTES = 2 * 1024 * 1024
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull.orEmpty()
    private fun JsonObject.integer(key: String) = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
    private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun key(repository: String) = "issue-inventory:" + GitHubRepositoryStateStore.digest(repository.lowercase(java.util.Locale.ROOT))

    private fun query(args: JsonObject) = buildJsonObject {
        put("state", args.text("state").ifBlank { "open" })
        put("sort", args.text("sort").ifBlank { "created" })
        put("direction", args.text("direction").ifBlank { "asc" })
        put("per_page", args.integer("per_page") ?: 30)
    }

    /** List and detail endpoints encode labels differently. Only compare complete, named sets. */
    private fun headerDigest(issue: JsonObject): String? {
        val title = issue.text("title").takeIf(String::isNotBlank) ?: return null
        val labels = issue["labels"] as? JsonArray ?: return null
        if (issue["labels_truncated"] == JsonPrimitive(true) || labels.size > 100) return null
        val names = labels.map { label ->
            val value = if (label is JsonObject) label["name"] else label
            (value as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: return null
        }
        return GitHubRepositoryStateStore.digest(JsonArray((listOf(title) + names.sorted()).map(::JsonPrimitive)).toString())
    }

    private fun retainDetail(header: JsonObject, prior: JsonObject?): JsonObject {
        if (prior == null ||
            "body_sha256" in header ||
            "body_sha256" !in prior ||
            header.text("updated_at").isBlank() ||
            "header_sha256" !in header ||
            (header["id"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank() ||
            listOf("id", "number", "state", "updated_at", "header_sha256").any { header[it] != prior[it] }
        ) {
            return header
        }
        return prior
    }

    private fun item(issue: JsonObject, repository: String): JsonObject? {
        val number = issue.integer("number")?.takeIf { it > 0 } ?: return null
        if ("pull_request" in issue || issue.text("resource_type") == "pull_request" || issue.text("state").lowercase() !in setOf("open", "closed")) return null
        return buildJsonObject {
            put("number", number)
            put("title", issue.text("title").take(240))
            put("state", issue.text("state").lowercase(java.util.Locale.ROOT))
            put("updated_at", issue.text("updated_at"))
            issue["id"]?.let { put("id", it) }
            headerDigest(issue)?.let { put("header_sha256", it) }
            issue["body"]?.let { put("body_sha256", GitHubRepositoryStateStore.digest(it.toString())) }
            put("issue_intelligence", GitHubIssueIntelligence.detail(issue, repository))
            put("triage", GitHubIssueTriage.detail(issue))
        }
    }

    /** Commit a cursor-checked page atomically; an incomplete refresh keeps the prior complete scan. */
    suspend fun observe(repository: String, args: JsonObject, result: JsonObject): JsonObject {
        val selection = query(args)
        var outcome = "PAGE_REJECTED"
        var unmatched: JsonObject? = null
        val updated = store.update(scope, key(repository)) { raw ->
            val previous = raw?.takeIf { it.text("schema") == SCHEMA && it.text("repository") == repository && it["query"] == selection }
                ?: buildJsonObject {
                    put("schema", SCHEMA)
                    put("repository", repository)
                    put("query", selection)
                }
            val page = args.integer("page") ?: 1
            if (page > 1 && raw != null && raw["query"] != selection) {
                unmatched = previous
                return@update raw
            }
            val rows = (result["items"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { issue -> item(issue, repository) } }
            val valid = result.text("resource_type") == "issue" &&
                result.integer("page") == page &&
                page in 1..1000 &&
                rows != null &&
                rows.size == (result["items"] as? JsonArray)?.size &&
                rows.size == result.integer("returned") &&
                rows.size <= (selection.integer("per_page") ?: 30) &&
                rows.all { selection.text("state") == "all" || it.text("state") == selection.text("state") } &&
                result["observationTruncated"] != JsonPrimitive(true) &&
                result["truncated"] != JsonPrimitive(true) &&
                result["pagination_inconsistent"] != JsonPrimitive(true) &&
                (result["pagination_progress"] as? JsonObject)?.get("upstream_changed_during_traversal") != JsonPrimitive(true)
            if (!valid) return@update previous
            val fingerprint = GitHubRepositoryStateStore.digest(
                buildJsonObject {
                    put("args", args)
                    put("result", result)
                }.toString()
            )
            val retained = previous["pending"] as? JsonObject
            // A replay of page one must not erase pages already retained for this scan.
            if (page == 1 && args.text("after").isBlank() && retained?.text("first_page_fingerprint") == fingerprint) {
                outcome = "PAGE_ALREADY_RETAINED"
                return@update previous
            }
            if (page > 1 && (retained?.text("last_page_fingerprint") == fingerprint || (previous["complete"] as? JsonObject)?.text("last_page_fingerprint") == fingerprint)) {
                outcome = "PAGE_ALREADY_RETAINED"
                return@update previous
            }
            val pending = if (page == 1 && args.text("after").isBlank()) {
                buildJsonObject {
                    put("items", JsonArray(emptyList()))
                    put("started_at_ms", now())
                }
            } else {
                retained?.takeIf { it.integer("next_page") == page && it["next_after"] == args["after"] }
                    ?: return@update previous
            }
            val old = (previous["complete"] as? JsonObject)?.rows("items").orEmpty().associateBy { it.integer("number") }
            val all = pending.rows("items") + requireNotNull(rows).map { row -> retainDetail(row, old[row.integer("number")]) }
            if (all.map { it.integer("number") }.distinct().size != all.size) {
                outcome = "INCONSISTENT_REFRESH"
                return@update previous
            }
            if (all.size > MAX_ISSUES) {
                outcome = "CAPACITY_REACHED"
                return@update previous
            }
            val total = result.integer("total_count")
            val priorTotal = pending.integer("total_count")
            if (total != null && (total < all.size || priorTotal != null && total != priorTotal)) {
                outcome = "INCONSISTENT_REFRESH"
                return@update previous
            }
            val more = result["has_more"] == JsonPrimitive(true)
            val continuation = result["continuation"] as? JsonObject
            if (more && (continuation?.integer("page") != page + 1 || query(continuation) != selection)) return@update previous
            val complete = result["has_more"] == JsonPrimitive(false) &&
                result.text("traversal_state") == "COMPLETE" &&
                result["complete"] != JsonPrimitive(false) &&
                result["upstream_has_more"] != JsonPrimitive(true) &&
                (result["pagination_progress"] as? JsonObject)?.get("complete") != JsonPrimitive(false) &&
                (total ?: priorTotal)?.let { it == all.size } != false
            if (!more && !complete) return@update previous
            val scan = buildJsonObject {
                put("items", JsonArray(all))
                put("started_at_ms", pending.getValue("started_at_ms"))
                put("received_at_ms", now())
                put("pages", page)
                put("first_page_fingerprint", if (page == 1) fingerprint else pending.text("first_page_fingerprint"))
                (total ?: priorTotal)?.let { put("total_count", it) }
                put("last_page_fingerprint", fingerprint)
                if (more) {
                    put("next_page", page + 1)
                    continuation?.get("after")?.let { put("next_after", it) }
                }
            }
            val candidate = buildJsonObject {
                previous.filterKeys { it !in setOf("pending", "complete") }.forEach { (key, value) -> put(key, value) }
                if (complete) {
                    put("complete", scan)
                    put("added_issue_numbers", JsonArray(all.filter { it.integer("number") !in old }.map { it.getValue("number") }))
                    val current = all.mapTo(hashSetOf()) { it.getValue("number") }
                    put("absent_from_refreshed_query", JsonArray(old.values.map { it.getValue("number") }.filterNot { it in current }))
                    put("changed_issue_numbers", JsonArray(all.filter { old[it.integer("number")]?.let { prior -> prior != it } == true }.map { it.getValue("number") }))
                } else {
                    previous["complete"]?.let { put("complete", it) }
                    put("pending", scan)
                }
            }
            if (ReplayJsonBytes.countUpTo(candidate, MAX_BYTES) > MAX_BYTES) {
                outcome = "CAPACITY_REACHED"
                previous
            } else {
                outcome = if (complete) "REFRESH_COMPLETE" else "REFRESH_IN_PROGRESS"
                candidate
            }
        }
        return present(unmatched ?: updated, outcome)
    }

    /** Enrich only the same observed issue revision; a changed detail invalidates its old triage hints. */
    suspend fun detail(repository: String, issue: JsonObject): JsonObject? {
        val observed = item(issue, repository) ?: return null
        var changed = false
        val updated = store.update(scope, key(repository)) { previous ->
            if (previous?.text("schema") != SCHEMA || previous.text("repository") != repository) return@update previous ?: JsonObject(emptyMap())
            val candidate = buildJsonObject {
                previous.forEach { (key, value) ->
                    if (key !in setOf("pending", "complete") || value !is JsonObject) {
                        put(key, value)
                    } else {
                        val rows = value.rows("items").map { row ->
                            if (row["number"] == observed["number"] &&
                                row.text("updated_at").isNotBlank() &&
                                row["updated_at"] == observed["updated_at"] &&
                                row["state"] == observed["state"] &&
                                row["title"] == observed["title"] &&
                                ("header_sha256" !in row || row["header_sha256"] == observed["header_sha256"]) &&
                                (row["id"] == null || observed["id"] == row["id"])
                            ) {
                                changed = true
                                observed
                            } else {
                                row
                            }
                        }
                        put(key, JsonObject(value + ("items" to JsonArray(rows))))
                    }
                }
            }
            if (ReplayJsonBytes.countUpTo(candidate, MAX_BYTES) > MAX_BYTES) {
                changed = false
                previous
            } else {
                candidate
            }
        }
        return updated.takeIf { it.text("schema") == SCHEMA }?.let { present(it, if (changed) "DETAIL_ENRICHED" else "DETAIL_REVISION_NOT_IN_SCAN") }
    }

    private fun present(state: JsonObject, outcome: String): JsonObject = buildJsonObject {
        val complete = state["complete"] as? JsonObject
        val pending = state["pending"] as? JsonObject
        val rows = complete?.rows("items").orEmpty()
        put("schema", SCHEMA)
        put("outcome", outcome)
        put("query", state["query"] ?: JsonObject(emptyMap()))
        put("inventory_complete", complete != null)
        put("refresh_in_progress", pending != null)
        put("retained_issue_count", rows.size)
        put("refresh_observed_issue_count", pending?.rows("items")?.size ?: 0)
        put("maximum_retained_issues", MAX_ISSUES)
        put("authority", "OBSERVATIONS_ONLY")
        put("atomic_github_snapshot", false)
        put("fresh_read_required_before_mutation", true)
        complete?.get("received_at_ms")?.let { put("last_complete_scan_received_at_ms", it) }
        pending?.integer("next_page")?.let { put("next_page", it) }
        for (key in listOf("added_issue_numbers", "changed_issue_numbers", "absent_from_refreshed_query")) state[key]?.let { put(key, it) }
        put("absence_proves_closed_or_deleted", false)
        if (complete != null) put("triage_queue", GitHubIssueIntelligence.retainedInventory(rows, state.text("repository")))
    }
}
