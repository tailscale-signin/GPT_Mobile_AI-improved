package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Compact model view. Originals remain in the evidence ledger; full detail can be requested explicitly. */
internal object GitHubResultProjection {
    private val noise = setOf("node_id", "external_id", "avatar_url", "gravatar_id", "followers_url", "following_url", "gists_url", "starred_url", "subscriptions_url", "organizations_url", "repos_url", "events_url", "received_events_url", "site_admin", "app", "performed_via_github_app", "signature", "payload")
    private val actions = mapOf(
        "github_context" to setOf("commits", "checks", "repository", "status"),
        "github_ci" to setOf("runs", "workflows", "jobs", "status"),
        "github_pr" to setOf("list"),
        "github_issue" to setOf("list", "context", "headers", "comments", "history")
    )

    // The report is the evidence. In REST order it follows some forty account and link fields, so a small
    // first page held only URLs and the body took several more model rounds to reach.
    private val issueLead = listOf("number", "title", "state", "body", "labels", "created_at", "updated_at", "html_url")
    private val issueLinks = setOf("url", "repository_url", "labels_url", "comments_url", "timeline_url", "user_view_type", "reactions", "sub_issues_summary", "issue_dependencies_summary")

    private fun issue(value: JsonObject): JsonObject {
        val author = (value["user"] as? JsonObject)?.get("login")
        val kept = value.filterKeys { it !in issueLinks && it != "user" }
        return JsonObject(
            issueLead.mapNotNull { key -> kept[key]?.let { key to it } }.toMap() +
                listOfNotNull(author?.let { "author" to it }) +
                kept.filterKeys { it !in issueLead }
        )
    }

    // Large check pages often repeat the same 40-character revision 100 times.
    // Preserve all projected fields, including absent values and null conclusions.
    private const val CHECK_COLUMNS = "captured_check_columns"

    private fun packCheckRows(page: JsonObject): JsonObject {
        val details = page["check_details"] as? JsonObject ?: return page
        val rows = details["check_runs"] as? JsonArray ?: return page
        if (rows.size !in 2..100 || CHECK_COLUMNS in page || page.toString().encodeToByteArray().size < 8192) return page
        val first = rows.first() as? JsonObject ?: return page
        if ("id" !in first || rows.any { it !is JsonObject || it.keys != first.keys || it.values.any { field -> field is JsonArray } }) return page
        if (rows.map { (it as JsonObject)["id"] }.distinct().size < 2) return page
        val columns = buildJsonObject {
            first.keys.forEach { field ->
                val values = rows.map { (it as JsonObject).getValue(field) }
                put(field, if (values.all { it == values.first() }) values.first() else JsonArray(values))
            }
        }
        val packed = buildJsonObject {
            details["total_count"]?.let { put("total_count", it) }
            put("row_count", rows.size)
            put("columns", columns)
        }
        return JsonObject(page - "check_details" + (CHECK_COLUMNS to packed))
    }

    /** Expand only a complete set of columns before normal identity and pagination checks. */
    fun checkDetails(page: JsonObject): JsonObject? {
        if (CHECK_COLUMNS !in page) return page["check_details"] as? JsonObject
        if ("check_details" in page || (page["projection"] as? JsonObject)?.get("kind") != JsonPrimitive("CAPTURED_STATUS_COUNTS")) return null
        val packed = page[CHECK_COLUMNS] as? JsonObject ?: return null
        val count = (packed["row_count"] as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it in 2..100 } ?: return null
        val columns = packed["columns"] as? JsonObject ?: return null
        if (columns["id"] !is JsonArray || columns.values.any { it is JsonArray && it.size != count }) return null
        return buildJsonObject {
            packed["total_count"]?.let { put("total_count", it) }
            put("check_runs", JsonArray(List(count) { index -> JsonObject(columns.mapValues { (_, value) -> if (value is JsonArray) value[index] else value }) }))
        }
    }

    fun project(operation: String, request: JsonObject, source: JsonObject, retainedSource: JsonElement = source): JsonObject {
        if (operation == "github_release" && request["response_detail"] != JsonPrimitive("full") && request["action"] in setOf(JsonPrimitive("list"), JsonPrimitive("status"))) {
            var notes = 0
            fun releaseView(value: JsonElement): JsonElement = when (value) {
                is JsonObject -> buildJsonObject {
                    value.forEach { (key, child) ->
                        val body = (child as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (key == "body" && body != null && body.length > 512) {
                            notes++
                            put("body_preview", body.take(if (body[512].isLowSurrogate()) 511 else 512))
                            put("body_characters", body.length)
                            put("body_sha256", GitHubRepositoryStateStore.digest(body))
                        } else {
                            put(key, releaseView(child))
                        }
                    }
                }
                is JsonArray -> JsonArray(value.map(::releaseView))
                else -> value
            }
            val projected = releaseView(source) as JsonObject
            if (notes > 0) {
                return JsonObject(
                    projected + (
                        "projection" to buildJsonObject {
                            put("release_note_previews", notes)
                            put("detail", "Release notes are previews with original hashes. Full captured notes remain in the durable evidence receipt; detail retrieves the selected release. IDs, SHAs, assets, errors and remote pagination are preserved.")
                        }
                        )
                )
            }
            return source
        }
        if (operation == "github_read" && request["response_detail"] != JsonPrimitive("full")) {
            val graph = source["context_graph"] as? JsonObject ?: return source
            return JsonObject(
                source + (
                    "context_graph" to JsonObject(
                        graph.filterKeys { it !in setOf("edges", "suggested_ranges", "test_candidates", "guidance_paths") } + mapOf(
                            "detail" to JsonPrimitive("Import edges omitted from this compact read. Request response_detail=full with the same immutable selectors to inspect them.")
                        )
                    )
                    )
            )
        }
        if (request["response_detail"] == JsonPrimitive("full") || (request["action"] as? JsonPrimitive)?.content !in actions[operation].orEmpty()) return source
        if (operation == "github_context" && request["action"] == JsonPrimitive("checks") && request["response_detail"] == JsonPrimitive("compact")) {
            val data = GitHubSemanticSummary.data(source)
            val summary = GitHubSemanticSummary.from(operation, request, source)

            // Status verification needs the identities and states of every captured row.
            // Keep those fields while removing repeated REST metadata and large output bodies.
            fun details(key: String, rowsKey: String, fields: Set<String>): JsonObject? {
                val details = data[key] as? JsonObject ?: return null
                val rows = details[rowsKey] as? JsonArray
                return buildJsonObject {
                    details["total_count"]?.let { put("total_count", it) }
                    if (rows != null) {
                        put(
                            rowsKey,
                            JsonArray(
                                rows.map { row ->
                                    if (row is JsonObject) {
                                        // GitHub check rows do not state branch policy. Keep a requirement only
                                        // after the policy reader has verified it.
                                        val verified = row["required_verified"] == JsonPrimitive(true)
                                        val projected = JsonObject(row.filterKeys { it in fields && (verified || it !in setOf("required", "required_verified")) })
                                        val app = row["app"] as? JsonObject
                                        if (app != null) {
                                            JsonObject(projected + ("app" to JsonObject(app.filterKeys { it == "id" })))
                                        } else {
                                            projected
                                        }
                                    } else {
                                        row
                                    }
                                }
                            )
                        )
                    }
                }
            }
            val compact = JsonObject(
                data.filterKeys { it !in setOf("check_details", "status_details") } + buildJsonObject {
                    details("check_details", "check_runs", setOf("id", "name", "head_sha", "status", "conclusion", "html_url", "details_url", "app", "required", "required_verified"))?.let { put("check_details", it) }
                    details("status_details", "statuses", setOf("id", "context", "state", "target_url", "description", "created_at", "updated_at"))?.let { put("status_details", it) }
                    summary["observed_checks"]?.let { put("observed_checks", it) }
                    summary["observed_statuses"]?.let { put("observed_statuses", it) }
                    summary["check_counts"]?.let { put("captured_check_counts", it) }
                    summary["check_inventory_complete"]?.let { put("check_inventory_complete", it) }
                    put(
                        "projection",
                        buildJsonObject {
                            put("kind", "CAPTURED_STATUS_COUNTS")
                            put("source_result_sha256", GitHubEvidenceBook.digest(retainedSource.toString()))
                            put("detail", "Rows retain identity and state for this captured page. Full metadata remains in the immutable source receipt; follow remote pagination for complete inventory or request response_detail=full for row detail.")
                        }
                    )
                }
            )
            val page = packCheckRows(compact)
            return if (data === source) page else JsonObject(source + ("data" to page))
        }
        if (operation == "github_ci" && request["action"] == JsonPrimitive("workflows")) {
            val data = GitHubSemanticSummary.data(source)
            val rows = data["workflows"] as? JsonArray ?: return source
            val projectedRows = JsonArray(
                rows.map { row ->
                    if (row is JsonObject) JsonObject(row.filterKeys { it in setOf("id", "name", "path", "state") }) else row
                }
            )
            if (projectedRows == rows) return source
            val compact = JsonObject(data + ("workflows" to projectedRows))
            return if (data === source) compact else JsonObject(source + ("data" to compact))
        }
        var omitted = 0
        fun check(value: JsonObject): JsonObject = buildJsonObject {
            // Check-run REST objects repeat the producer, repository and owner for
            // every run. These are display metadata, not eighteen independent
            // pieces of evidence. Keep the immutable producer identity for
            // distinguishing checks with the same name.
            setOf("id", "name", "head_sha", "status", "conclusion", "started_at", "completed_at").forEach { key -> value[key]?.let { put(key, it) } }
            (value["html_url"] ?: value["details_url"])?.let { put("html_url", it) }
            (value["app"] as? JsonObject)?.get("id")?.let { put("app", buildJsonObject { put("id", it) }) }
            if (value["required_verified"] == JsonPrimitive(true)) {
                value["required"]?.let { put("required", it) }
                put("required_verified", true)
            }
            val conclusion = (value["conclusion"] as? JsonPrimitive)?.content
            if (conclusion in setOf("failure", "timed_out", "cancelled", "action_required", "startup_failure", "stale")) {
                val output = value["output"] as? JsonObject
                val failure = listOfNotNull(output?.get("title"), output?.get("summary"))
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }
                    .joinToString(" — ").trim()
                if (failure.isNotEmpty()) put("failure_summary", failure.take(256))
            }
        }
        fun status(value: JsonObject): JsonObject = JsonObject(value.filterKeys { it in setOf("id", "context", "state", "target_url", "description", "created_at", "updated_at") })
        fun visit(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(
                (if (operation == "github_issue" && "number" in value && "title" in value) issue(value).also { omitted += value.size - it.size } else value).mapNotNull { (key, child) ->
                    if (key in noise) {
                        omitted++
                        null
                    } else if (key == "check_runs" && child is JsonArray) {
                        omitted += child.size
                        key to JsonArray(child.map { if (it is JsonObject) check(it) else it })
                    } else if (key == "statuses" && child is JsonArray) {
                        omitted += child.size
                        key to JsonArray(child.map { if (it is JsonObject) status(it) else it })
                    } else {
                        key to visit(child)
                    }
                }.toMap()
            )
            is JsonArray -> JsonArray(value.map(::visit))
            else -> value
        }
        var compact = visit(source) as JsonObject
        if (operation == "github_context" && request["action"] == JsonPrimitive("commits")) {
            val items = compact["items"] as? JsonArray
            if (items != null) {
                compact = JsonObject(
                    compact - "history_graph" - "recent_commits" + (
                        "items" to JsonArray(
                            items.map { raw ->
                                val item = raw as? JsonObject ?: return@map raw
                                val commit = item["commit"] as? JsonObject
                                buildJsonObject {
                                    item["sha"]?.let { put("sha", it) }
                                    item["html_url"]?.let { put("html_url", it) }
                                    put(
                                        "commit",
                                        buildJsonObject {
                                            put("subject", ((commit?.get("message") ?: commit?.get("subject")) as? JsonPrimitive)?.content.orEmpty().lineSequence().firstOrNull().orEmpty().take(240))
                                            commit?.get("author")?.let { put("author", it) }
                                        }
                                    )
                                }
                            }
                        )
                        )
                )
                omitted++
            }
        }
        if (omitted == 0) return source
        return JsonObject(
            compact + (
                "projection" to buildJsonObject {
                    put("omitted_metadata_fields", omitted)
                    put("detail", "Check identities, states, URLs, timestamps and brief failure summaries are preserved. Requiredness is shown only when verified. Complete original evidence is retained; display metadata does not require pagination. Request response_detail=full for original detail.")
                }
                )
        )
    }
}
