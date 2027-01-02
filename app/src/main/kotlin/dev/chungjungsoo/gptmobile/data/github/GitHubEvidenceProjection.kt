package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.boundedJsonBytes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Review material is bounded independently of the immutable, encrypted source receipt. */
internal object GitHubEvidenceProjection {
    private val catalogFields = setOf(
        "authorized_inventory",
        "inventory_version",
        "authorized_tool_count",
        "inventory_offset",
        "returned",
        "has_more",
        "continuation_call"
    )
    private val catalogEntryFields = setOf("name", "schema_fingerprint", "semantic_schema_fingerprint", "invocation_contract_version")
    private val identities = setOf(
        "path", "expected_blob_sha", "id", "number", "sha", "commit_sha", "head_sha", "base_sha", "tree_sha", "source_sha", "expected_head_sha",
        "stage_id", "task_id", "engineering_task_id", "card_id", "approval_state", "user_input_required", "execution_id", "correlation_id", "run_id", "workflow_run_id", "workflow_id", "release_id", "pull_number",
        "status", "state", "conclusion", "success", "error", "error_code", "message", "committed", "published", "merged", "draft",
        "commit", "pull_request", "release", "dispatch_receipt", "workflow_run", "execution", "receipt", "head", "base", "result", "data", "verification",
        "accepted_mutations", "unknown_mutations", "dispatched", "head_ref", "head_branch", "source_head_sha",
        "reconciled", "remote_state_verified", "remote_reconciled", "proof", "reconciliation", "verification_evidence", "parent_sha", "object",
        "branch", "ref", "tag_name", "target_commitish", "html_url", "url", "has_more", "next_page", "continuation"
    )

    /** The answer of a pull request read, ahead of the inventories that support it. */
    private val pullDecisionFields = setOf(
        "merge_health", "headSha", "baseSha", "review", "requiredChecks", "observedAt", "expected_head", "files_total", "files_included", "checks_included",
        "pr_completed_stages", "changed_file_coverage", "github_review_decision", "github_merge_state", "merge_readiness", "required_checks_state", "inventory_complete",
        "unresolved_threads", "latest_decisive_reviews", "requested_reviewers", "requested_teams", "outcomes", "observed", "total", "reason"
    )

    /**
     * Values are either exact or omitted. A shortened string must never become verified source text.
     *
     * Siblings of one class are admitted smallest first. One large inventory can then never use up the
     * budget that a short decision beside it needs, whatever order the producer wrote them in.
     */
    fun result(source: JsonElement, maxBytes: Int = 32 * 1024, priority: Set<String> = emptySet()): JsonElement {
        var remaining = maxBytes
        fun visit(value: JsonElement, depth: Int): JsonElement? {
            if (depth > 12 || remaining < 16) return null
            return when (value) {
                is JsonObject -> {
                    val children = linkedMapOf<String, JsonElement>()
                    // An object that fits completely keeps every field, so its order cannot matter.
                    val complete = boundedJsonBytes(value, remaining) <= remaining
                    val ordered = if (complete) {
                        value.entries.toList()
                    } else {
                        value.entries.map { entry ->
                            val group = when (entry.key) {
                                in priority -> 0
                                in identities -> 1
                                else -> 2
                            }
                            Triple(group, boundedJsonBytes(entry.value, remaining + 1), entry)
                        }.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }
                    }
                    for ((key, child) in ordered) {
                        val cost = key.encodeToByteArray().size + 8
                        if (cost >= remaining) continue
                        remaining -= cost
                        visit(child, depth + 1)?.let { children[key] = it }
                    }
                    JsonObject(children)
                }
                is JsonArray -> {
                    // Null placeholders preserve the original JSON pointers of admitted records.
                    JsonArray(value.take(256).map { visit(it, depth + 1) ?: JsonNull })
                }
                else -> {
                    val cost = value.toString().encodeToByteArray().size
                    if (cost > minOf(4096, remaining)) null else value.also { remaining -= cost }
                }
            }
        }
        return visit(source, 0) ?: JsonNull
    }

    fun receipt(source: JsonObject): JsonObject {
        val original = source["result"] ?: return source
        if (source["review_projection"] == JsonPrimitive("EXACT_VALUES_WITH_DURABLE_ORIGINAL")) return source
        val compact = when {
            source["tool"] == JsonPrimitive(GitHubAuthorizedCatalog.TOOL) -> catalog(original) ?: result(original)
            (source["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_read" ->
                result(original, priority = setOf("data", "commit_sha", "items", "path", "sha", "expected_blob_sha", "range_complete", "continuation", "has_more", "start_line", "end_line", "start_offset", "total_lines"))
            source["error_code"] == JsonPrimitive("GITHUB_PAGINATION_INCOMPLETE") &&
                (
                    (source["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_pr" ||
                        (source["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_context" &&
                        (source["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("commits")
                    ) ->
                result(original, priority = setOf("data", "correction_call", "pagination_progress", "changed_file_coverage", "effective_per_page", "first_unobserved_page", "upstream_changed_during_traversal", "complete", "source", "reason", "commit_sha", "head_sha", "base_sha", "schema"))
            (source["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_context" &&
                (source["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("checks") &&
                original is JsonObject -> checkProjection(original)
            (source["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_pr" &&
                (source["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("context") &&
                original is JsonObject -> pullProjection(original)
            (source["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_ci" && original is JsonObject -> {
                val page = retainedCiPage(original, 32 * 1024)
                if (page === original) result(original) else page
            }
            else -> result(original)
        }
        val pinnedDigest = if (source["immutable"] == JsonPrimitive(true) && (source["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_read") {
            JsonPrimitive(GitHubRepositoryStateStore.digest(original.toString())).takeIf { it == source["result_sha256"] }
        } else {
            null
        }
        var excerptBytes = 0
        val excerpts = GitHubEvidenceExcerpts.collect(source).filter { (key, value) ->
            val cost = key.encodeToByteArray().size + value.toString().encodeToByteArray().size
            (excerptBytes + cost <= 24 * 1024).also { if (it) excerptBytes += cost }
        }
        return JsonObject(
            source + buildJsonObject {
                put("result", compact)
                put("retained_excerpts", JsonObject(excerpts))
                put("review_projection", "EXACT_VALUES_WITH_DURABLE_ORIGINAL")
                put("review_projection_complete", compact == original)
                pinnedDigest?.let {
                    put("verified_source_digest", it)
                    // Compute coverage before long content fields leave memory.
                    // Store only indices, never duplicate the source or promote a
                    // display projection to evidence for an implementation claim.
                    val paths = GitHubCriterionAcceptance.observedSourcePaths(source)
                    val items = ((original as? JsonObject)?.let(GitHubSemanticSummary::data)?.get("items") as? JsonArray).orEmpty()
                    val indices = items.take(8).mapIndexedNotNull { index, item ->
                        if (((item as? JsonObject)?.get("path") as? JsonPrimitive)?.content in paths) JsonPrimitive(index) else null
                    }
                    if (indices.isNotEmpty()) put("review_observed_path_indices", JsonArray(indices))
                    val lengths = items.take(8).map { item ->
                        val content = (item as? JsonObject)?.get("content") as? JsonPrimitive
                        JsonPrimitive(content?.takeIf { value -> value.isString && value.content.isNotBlank() }?.content?.length ?: 0)
                    }
                    if (lengths.isNotEmpty()) put("review_content_lengths", JsonArray(lengths))
                }
                source["receipt_id"]?.let { put("original_receipt_id", it) }
                put("original_result_sha256", source["result_sha256"] ?: JsonPrimitive(GitHubRepositoryStateStore.digest(original.toString())))
                put("original_retrieval", "The immutable receipt and saved result pages retain omitted text. A projection does not establish omitted facts or complete remote coverage.")
            }
        )
    }

    /** Display coverage only. Verification still needs the actual text of its source window. */
    fun reviewPaths(row: JsonObject): Set<String> {
        val observed = GitHubCriterionAcceptance.observedSourcePaths(row)
        val indices = row["review_observed_path_indices"] as? JsonArray ?: return observed
        val digest = row["verified_source_digest"] as? JsonPrimitive ?: return observed
        val result = (row["result"] as? JsonObject)?.let(GitHubSemanticSummary::data) ?: return observed
        if (row["review_projection"] != JsonPrimitive("EXACT_VALUES_WITH_DURABLE_ORIGINAL") ||
            row["immutable"] != JsonPrimitive(true) ||
            row["trusted"] != JsonPrimitive(true) ||
            row["success"] != JsonPrimitive(true) ||
            row["verification_eligible"] != JsonPrimitive(true) ||
            row["original_result_sha256"] != digest ||
            row["result_sha256"] != digest ||
            row["original_receipt_id"] == null ||
            row["receipt_id"] != row["original_receipt_id"] ||
            row["source_head_sha"] != result["commit_sha"]
        ) {
            return observed
        }
        return observed + (result["items"] as? JsonArray).orEmpty().take(8).mapIndexedNotNull { index, value ->
            val item = value as? JsonObject ?: return@mapIndexedNotNull null
            if (JsonPrimitive(index) !in indices || item["commit_sha"] != result["commit_sha"] || item["range_complete"] != JsonPrimitive(true)) return@mapIndexedNotNull null
            (item["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }
    }

    private data class Window(val binding: String, val repository: String, val reader: String, val commit: String, val blob: String, val path: String, val start: Int, val end: Int, val total: Int)
    private val revision = Regex("[a-fA-F0-9]{40}")

    /** A suffix alone never establishes a window. Match every UTF-16 boundary
     * from offset zero to an observed terminal fragment of the very same blob. */
    fun reviewCoverage(rows: List<JsonObject>): Set<String> {
        val paths = rows.flatMapTo(linkedSetOf(), ::reviewPaths)
        val fragments = mutableMapOf<Window, MutableMap<Int, Int>>()
        fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        for (row in rows) {
            if (row["immutable"] != JsonPrimitive(true) ||
                row["trusted"] != JsonPrimitive(true) ||
                row["success"] != JsonPrimitive(true) ||
                row["verification_eligible"] != JsonPrimitive(true) ||
                row["repository_role"] == JsonPrimitive("READ_SOURCE") ||
                row.string("tool").githubOperationFamily() != "github_read"
            ) {
                continue
            }
            val binding = row.string("binding")
            val repo = row.string("repository")
            val commit = row.string("source_head_sha")
            val args = row["arguments"] as? JsonObject ?: continue
            val ranges = args["ranges"] as? JsonArray ?: continue
            val data = (row["result"] as? JsonObject)?.let(GitHubSemanticSummary::data) ?: continue
            if (binding.isBlank() ||
                repo.isBlank() ||
                !revision.matches(commit) ||
                data.string("commit_sha") != commit ||
                args.string("commit_sha") != commit
            ) {
                continue
            }
            val lengths = if ("review_projection" in row) {
                if (row["verified_source_digest"] == null ||
                    row["verified_source_digest"] != row["result_sha256"] ||
                    row["original_result_sha256"] != row["result_sha256"] ||
                    row["receipt_id"] == null ||
                    row["receipt_id"] != row["original_receipt_id"]
                ) {
                    continue
                }
                row["review_content_lengths"] as? JsonArray
            } else {
                null
            }
            val items = data["items"] as? JsonArray ?: continue
            for ((index, value) in items.take(8).withIndex()) {
                val item = value as? JsonObject ?: continue
                val range = ranges.getOrNull(index) as? JsonObject ?: continue
                val path = item.string("path")
                val blob = item.string("sha")
                val start = item.number("start_line") ?: continue
                val end = item.number("end_line") ?: continue
                val total = item.number("total_lines") ?: continue
                val offset = item.number("start_offset") ?: continue
                if (item["range_complete"] != JsonPrimitive(false) ||
                    item.string("commit_sha") != commit ||
                    !revision.matches(blob) ||
                    item.string("expected_blob_sha") != blob ||
                    path in paths ||
                    path.isBlank() ||
                    path.split('/').any { it in setOf("", ".", "..") } ||
                    range.string("path") != path ||
                    range.number("start_line") != start ||
                    (range["start_offset"] ?: JsonPrimitive(0)) != JsonPrimitive(offset) ||
                    start !in 1..end ||
                    end > total ||
                    offset < 0
                ) {
                    continue
                }
                val length = (lengths?.getOrNull(index) as? JsonPrimitive)?.intOrNull ?: item.string("content").takeIf(String::isNotBlank)?.length ?: continue
                if (length <= 0 || offset > Int.MAX_VALUE - length) continue
                val next = item["continuation"] as? JsonObject
                val advance = when {
                    next?.number("start_offset") == offset + length &&
                        next.number("start_line") == start &&
                        next.string("path") == path &&
                        next.string("commit_sha") == commit &&
                        next.number("end_line")?.let { minOf(it, total) == end } == true -> offset + length
                    offset > 0 && next == null && item["has_more"] == JsonPrimitive(false) && end == total -> -1
                    offset > 0 &&
                        next != null &&
                        "start_offset" !in next &&
                        next.number("start_line") == end + 1 &&
                        next.string("path") == path &&
                        next.string("commit_sha") == commit -> -1
                    else -> continue
                }
                val key = Window(binding, repo, row.string("tool"), commit, blob, path, start, end, total)
                val offsets = fragments.getOrPut(key) { mutableMapOf() }
                if (offsets.putIfAbsent(offset, advance)?.let { it != advance } == true) offsets[offset] = 0
            }
        }
        for ((window, offsets) in fragments) {
            var cursor = 0
            while (true) {
                val next = offsets[cursor] ?: break
                if (next == -1) paths += window.path
                if (next <= cursor) break
                cursor = next
            }
        }
        return paths
    }

    /** A pull request read answers with its merge and review state. Feeds and repository metadata only support it. */
    private fun pullProjection(source: JsonObject): JsonElement {
        val nested = source["data"] as? JsonObject
        val page = nested ?: source
        val compact = (page["pull_request"] as? JsonObject)?.let { JsonObject(page + ("pull_request" to GitHubPullSides.compact(it))) } ?: page
        return result(if (nested == null) compact else JsonObject(source + ("data" to compact)), priority = pullDecisionFields)
    }

    private fun checkProjection(source: JsonObject): JsonElement {
        val compact = checkRows(source)
        val nested = compact["data"] as? JsonObject
        val page = nested ?: compact
        val rows = (page["check_details"] as? JsonObject)?.get("check_runs") as? JsonArray
        val statuses = (page["status_details"] as? JsonObject)?.get("statuses") as? JsonArray
        if ((rows?.size ?: 0) > 100 || (statuses?.size ?: 0) > 100) return result(compact)
        val pageKeys = setOf(
            "commit_sha", "state", "checks", "statuses", "observed_checks", "observed_statuses",
            "page", "per_page", "has_more", "continuation", "pagination_progress", "observationTruncated"
        )
        val proof = buildJsonObject {
            page.filterKeys { it in pageKeys }.forEach { (key, value) -> put(key, value) }
            for ((key, arrayKey) in listOf("check_details" to "check_runs", "status_details" to "statuses")) {
                val detail = page[key] as? JsonObject ?: continue
                put(key, JsonObject(detail.filterKeys { it in setOf(arrayKey, "total_count", "sha", "state") }))
            }
        }
        if (proof.toString().encodeToByteArray().size > 128 * 1024) return result(compact)
        val generic = result(compact) as? JsonObject ?: return result(compact)
        // Keep the envelope and preserve its paths. Generic budgeting may omit rows
        // or replace them with null even when the bounded page proof fits as a unit.
        return if (nested == null) JsonObject(generic + proof) else JsonObject(generic + ("data" to JsonObject((generic["data"] as? JsonObject).orEmpty() + proof)))
    }

    /** Exact CI identity/outcome rows survive model budgeting; repeated producer metadata stays in the durable original. */
    fun retainedCiPage(source: JsonObject, limit: Int = 64 * 1024): JsonObject {
        if (boundedJsonBytes(source, limit) <= limit) return source
        val data = source["data"] as? JsonObject
        val page = data ?: source
        val arrays = setOf("workflow_runs", "jobs", "workflows", "artifacts")
        if (arrays.none { page[it] is JsonArray } || page["observationTruncated"] == JsonPrimitive(true) || source["observationTruncated"] == JsonPrimitive(true)) return source
        val fields = setOf("id", "number", "workflow_id", "run_id", "run_attempt", "head_sha", "head_branch", "name", "path", "event", "state", "status", "conclusion", "html_url", "created_at", "updated_at", "run_started_at", "started_at", "completed_at", "duration_seconds", "duration_ms", "timing", "required", "required_verified", "size_in_bytes", "expired", "expires_at", "digest")
        val changes = linkedMapOf<String, JsonElement>()
        for (key in arrays) {
            val rows = page[key] as? JsonArray ?: continue
            if (rows.size > 100 || rows.any { it !is JsonObject }) return source
            changes[key] = JsonArray(
                rows.map { raw ->
                    val row = raw as JsonObject
                    buildJsonObject {
                        row.filterKeys { it in fields }.forEach { (name, value) -> put(name, value) }
                        (row["steps"] as? JsonArray)?.let { steps ->
                            put("steps", JsonArray(steps.map { step -> if (step is JsonObject) JsonObject(step.filterKeys { it in setOf("number", "name", "status", "conclusion", "started_at", "completed_at") }) else step }))
                        }
                        (row["workflow_run"] as? JsonObject)?.let { run -> put("workflow_run", JsonObject(run.filterKeys { it in fields })) }
                    }
                }
            )
        }
        // Pagination, continuation and source identity fields outside the row arrays remain exact.
        val compact = JsonObject(page + changes)
        val projected = JsonObject(
            (if (data == null) compact else JsonObject(source + ("data" to compact))) + buildJsonObject {
                put("ci_row_projection", "EXACT_SCHEDULING_AND_OUTCOME_FIELDS")
                put("source_result_sha256", GitHubEvidenceBook.digest(source.toString()))
                put("original_source_required_for_omitted_fields", true)
            }
        )
        return if (boundedJsonBytes(projected, limit) <= limit) projected else source
    }

    /** Keep a complete page of verifier inputs before the executor applies its generic observation cap. */
    fun retainedCheckPage(source: JsonObject, limit: Int = 64 * 1024): JsonObject {
        if (boundedJsonBytes(source, limit) <= limit) return source
        val compact = checkRows(source)
        val page = compact["data"] as? JsonObject ?: compact
        if (page["observationTruncated"] == JsonPrimitive(true) || compact["observationTruncated"] == JsonPrimitive(true)) return source
        if (page["check_details"] !is JsonObject || page["status_details"] !is JsonObject) return source
        val projected = JsonObject(
            compact + buildJsonObject {
                put("check_row_projection", "EXACT_INVENTORY_FIELDS")
                put("source_result_sha256", GitHubEvidenceBook.digest(source.toString()))
            }
        )
        return if (boundedJsonBytes(projected, limit) <= limit) projected else source
    }

    /** Keep exact check pointers while removing repeated producer metadata before the byte budget. */
    private fun checkRows(source: JsonObject): JsonObject {
        val data = source["data"] as? JsonObject
        val page = data ?: source
        val changes = linkedMapOf<String, JsonElement>()
        val checks = page["check_details"] as? JsonObject
        (checks?.get("check_runs") as? JsonArray)?.let { rows ->
            changes["check_details"] = JsonObject(
                checks.filterKeys { it != "check_runs" && it in setOf("total_count", "page", "per_page", "has_more", "returned", "truncated") } + (
                    "check_runs" to JsonArray(
                        rows.map { raw ->
                            val row = raw as? JsonObject ?: return@map raw
                            buildJsonObject {
                                row.filterKeys { it in setOf("id", "name", "head_sha", "status", "conclusion", "required", "required_verified", "run_id", "run_attempt", "workflow_run_id") }.forEach { (key, value) -> put(key, value) }
                                row["details_url"]?.let { put("details_url", it) }
                                (row["app"] as? JsonObject)?.let { app -> put("app", JsonObject(app.filterKeys { it in setOf("id", "slug") })) }
                            }
                        }
                    )
                    )
            )
        }
        val statuses = page["status_details"] as? JsonObject
        (statuses?.get("statuses") as? JsonArray)?.let { rows ->
            changes["status_details"] = JsonObject(
                statuses.filterKeys { it in setOf("total_count", "sha", "state", "page", "per_page", "has_more") } + (
                    "statuses" to JsonArray(
                        rows.map { raw ->
                            if (raw is JsonObject) JsonObject(raw.filterKeys { it in setOf("id", "context", "state", "target_url", "description", "created_at", "updated_at") }) else raw
                        }
                    )
                    )
            )
        }
        val compact = JsonObject(page + changes)
        return if (data == null) compact else JsonObject(source + ("data" to compact))
    }

    /** Discovery metadata may be large; its exact, bounded page proof must survive independently. */
    private fun catalog(source: JsonElement): JsonElement? {
        val envelope = source as? JsonObject ?: return null
        val data = envelope["data"] as? JsonObject
        val page = data ?: envelope
        val inventory = page["authorized_inventory"] as? JsonArray ?: return null
        // Match the producer's maximum page size. Never silently truncate or repair
        // malformed pages, duplicate names, fingerprints or continuation recipes.
        if (inventory.size > 256) return null
        val proof = JsonObject(
            page.filterKeys { it in catalogFields } + (
                "authorized_inventory" to JsonArray(
                    inventory.map { entry ->
                        if (entry is JsonObject) JsonObject(entry.filterKeys { it in catalogEntryFields }) else entry
                    }
                )
                )
        )
        if (proof.toString().encodeToByteArray().size > 128 * 1024) return null
        return if (data == null) proof else JsonObject((result(envelope) as? JsonObject).orEmpty() + ("data" to proof))
    }
}
