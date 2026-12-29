package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Bounded protocol proof is independent of exhaustive inventory coverage. */
internal object GitHubPaginationConformance {
    private val controls = setOf("page", "per_page", "after", "verify_live", "response_detail")
    private data class IssuedPage(val issuer: JsonObject, val recipe: JsonObject, val position: Int)

    fun collection(tool: String, arguments: JsonObject): Boolean = when (tool.githubOperationFamily()) {
        "github_context" -> arguments.text("action") in setOf("branches", "commits", "checks", "commit_search")
        "github_pr" -> arguments.text("action") in setOf("list", "files", "context", "reviews", "comments", "review_comments", "commits")
        "github_issue" -> arguments.text("action") in setOf("list", "comments", "timeline", "events", "labels", "milestones")
        "github_release" -> arguments.text("action") in setOf("list", "tags")
        "github_ci" -> arguments.text("action") in setOf("workflows", "runs", "jobs", "artifacts")
        else -> false
    }

    private fun key(tool: String, arguments: JsonObject, receipt: JsonObject? = null): String =
        tool.githubReadFacade() + "|" + JsonObject(GitHubInventoryQuery.arguments(tool, arguments, receipt?.let(::data)?.get("commit_sha")).filterKeys { it !in controls })

    private fun eligible(receipt: JsonObject): Boolean = receipt["trusted"] == JsonPrimitive(true) &&
        receipt["verification_eligible"] != JsonPrimitive(false) &&
        receipt["repository_role"] != JsonPrimitive("READ_SOURCE")

    private fun issuers(recipe: JsonObject, observations: List<JsonObject>): List<IssuedPage> {
        val args = recipe["arguments"] as? JsonObject ?: return emptyList()
        val identity = key(recipe.text("tool"), args)
        return observations.withIndex().filter { eligible(it.value) }.flatMap { (position, issuer) ->
            GitHubTestChecklist.issuedPages(issuer).filter { issued ->
                val next = issued["arguments"] as? JsonObject
                next != null && "view_cursor" !in next && collection(issued.text("tool"), next) && key(issued.text("tool"), next) == identity
            }.map { IssuedPage(issuer, it, position) }
        }
    }

    /** A bounded suite needs one advancing sample. A newly issued page on the same
     * PR replaces only the old queue entry, never the old evidence or its SHA. */
    fun replacementPullPage(recipe: JsonObject, observations: List<JsonObject>): JsonObject? {
        if (recipe.text("tool").githubOperationFamily() != "github_pr") return null
        val args = recipe["arguments"] as? JsonObject ?: return null
        if (args.text("action") != "context" ||
            args["include_files"] != JsonPrimitive(true) ||
            args.number("page") != 2L ||
            args.number("pull_number") == null ||
            GitHubInventoryQuery.commitSha(args["expected_base_sha"]) == null ||
            GitHubInventoryQuery.commitSha(args["expected_head_sha"]) == null
        ) {
            return null
        }
        val original = observations.indexOfLast { row ->
            row.text("tool").githubReadFacadeMatches(recipe.text("tool")) &&
                eligible(row) &&
                row["success"] == JsonPrimitive(true) &&
                row.text("repository").isNotBlank() &&
                row.text("binding").isNotBlank() &&
                GitHubTestChecklist.issuedPages(row).any { it["arguments"] == args && it.text("tool").githubReadFacadeMatches(recipe.text("tool")) }
        }
        if (original < 0) return null
        val issuer = observations[original]
        for (index in observations.lastIndex downTo original + 1) {
            val row = observations[index]
            if (!row.text("tool").githubReadFacadeMatches(recipe.text("tool")) ||
                !eligible(row) ||
                row["success"] != JsonPrimitive(true) ||
                row["binding"] != issuer["binding"] ||
                row["repository"] != issuer["repository"] ||
                row["execution_context"] != issuer["execution_context"] ||
                !GitHubConformanceSummary.executionObserved(row)
            ) {
                continue
            }
            val first = row["arguments"] as? JsonObject ?: continue
            if (first["action"] != args["action"] ||
                first["pull_number"] != args["pull_number"] ||
                "page" in first &&
                first.number("page") != 1L ||
                first["include_files"] == JsonPrimitive(false)
            ) {
                continue
            }
            val head = GitHubInventoryQuery.commitSha(first["expected_head_sha"]) ?: continue
            if (head == args["expected_head_sha"] || !GitHubSelfTestPullReads.observedAt(row, head) || GitHubActionIdentity.digest(row) == null) return null
            // Never transplant a page number, base pin, filter, owner or cursor.
            val expected = JsonObject(args + ("expected_head_sha" to head))
            return GitHubTestChecklist.issuedPages(row).singleOrNull { it.text("tool").githubReadFacadeMatches(recipe.text("tool")) && it["arguments"] == expected }
        }
        return null
    }

    fun attempts(recipe: JsonObject, observations: List<JsonObject>): Int {
        val issued = issuers(recipe, observations)
        return observations.withIndex().count { (position, child) ->
            eligible(child) &&
                GitHubConformanceSummary.executionObserved(child) &&
                issued.any { page -> page.position < position && GitHubTestChecklist.sameCall(child, page.recipe, page.issuer) }
        }
    }

    fun advanced(recipe: JsonObject, observations: List<JsonObject>): Boolean = issuers(recipe, observations).any { (issuer, issued, position) ->
        issuer["success"] == JsonPrimitive(true) &&
            GitHubConformanceSummary.executionObserved(issuer) &&
            // Retained receipt order is authoritative. An earlier page cannot
            // have followed a recipe issued by a later first-page observation.
            observations.drop(position + 1).any { child ->
                eligible(child) &&
                    child["success"] == JsonPrimitive(true) &&
                    GitHubConformanceSummary.executionObserved(child) &&
                    GitHubTestChecklist.sameCall(child, issued, issuer) &&
                    advances(issuer, child, issued)
            }
    }

    /**
     * The next page answered with records that the first page did not have.
     *
     * That is all a sample has to show. When the first page expired, or a moving list ended here,
     * both pages belong to no single traversal, so [advanced] and every inventory claim refuse them.
     */
    private fun answeredNextPage(recipe: JsonObject, observations: List<JsonObject>): Boolean = issuers(recipe, observations).any { (issuer, issued, position) ->
        issuer["success"] == JsonPrimitive(true) &&
            GitHubConformanceSummary.executionObserved(issuer) &&
            observations.drop(position + 1).any { child ->
                eligible(child) &&
                    (child["success"] == JsonPrimitive(true) || movedLastPage(child)) &&
                    GitHubConformanceSummary.executionObserved(child) &&
                    GitHubTestChecklist.sameCall(child, issued, issuer) &&
                    addsRecords(issuer, child)
            }
    }

    /** GitHub answered. The app refused the list as complete because it changed during the read. */
    fun movedLastPage(receipt: JsonObject): Boolean = receipt["success"] == JsonPrimitive(false) &&
        receipt["dispatched"] == JsonPrimitive(true) &&
        receipt.text("error_code") == "GITHUB_PAGINATION_INCOMPLETE" &&
        data(receipt)?.let { it.text("traversal_state") == "SOURCE_CHANGED" && it.text("reason") == "REMOTE_SOURCE_CHANGED" } == true

    private fun addsRecords(issuer: JsonObject, child: JsonObject): Boolean {
        if (issuer["source_head_sha"] != child["source_head_sha"] || issuer["execution_context"] != child["execution_context"]) return false
        val body = data(child) ?: return false
        val before = progress(issuer)
        val after = progress(child)
        if (listOfNotNull(body, after).any { it["pagination_inconsistent"] == JsonPrimitive(true) || it["cursor_repeated"] == JsonPrimitive(true) }) return false
        // The page tracker counted both pages in one traversal.
        if (before != null && after != null && before["operation_id"] == after["operation_id"]) {
            val pages = (after["remote_pages_observed"] as? JsonArray).orEmpty()
            val known = before.number("unique_records_observed")
            if (listOf(before, after).all { it["remote_page"] in pages } && known != null && (after.number("unique_records_observed") ?: 0) > known) return true
        }
        // The first page expired. The saved identities of both pages still show whether they differ.
        val first = GitHubInventoryObservation.of(issuer) ?: return false
        val second = GitHubInventoryObservation.of(child) ?: return false
        if (listOf(first, second).any { it["record_keys_complete"] != JsonPrimitive(true) } || first["field"] != second["field"]) return false
        val seen = (first["record_keys"] as? JsonArray).orEmpty().toSet()
        return seen.isNotEmpty() && (second["record_keys"] as? JsonArray).orEmpty().any { it !in seen }
    }

    /**
     * This page outlived its first page, so it proves nothing about the way from one to the other.
     *
     * An issue list refuses such a page before it is sent. Every other list answers it alone.
     */
    private fun lapsed(receipt: JsonObject): Boolean {
        if (receipt["success"] != JsonPrimitive(true)) {
            return receipt["dispatched"] == JsonPrimitive(false) && data(receipt)?.text("reason") == "PAGINATION_CHECKPOINT_EXPIRED"
        }
        val progress = progress(receipt) ?: return false
        return (progress.number("remote_page") ?: 1) > 1 && JsonPrimitive(1) !in (progress["remote_pages_observed"] as? JsonArray).orEmpty()
    }

    /**
     * A fresh first page for a sampled list whose next page lapsed.
     *
     * The refusal of an issue list already names its own restart.
     */
    fun overlappingRunRefresh(receipt: JsonObject): JsonObject? {
        if (!eligible(receipt) ||
            receipt.text("tool").githubOperationFamily() != "github_ci" ||
            receipt["success"] != JsonPrimitive(false) ||
            receipt["dispatched"] != JsonPrimitive(true) ||
            receipt.text("error_code") != "GITHUB_PAGINATION_INCOMPLETE" ||
            receipt["shared_result"] == JsonPrimitive(true) ||
            receipt["source_observation_receipt_id"] != null ||
            receipt.text("binding").isBlank() ||
            receipt.text("repository").isBlank()
        ) {
            return null
        }
        val args = receipt["arguments"] as? JsonObject ?: return null
        val page = args.number("page") ?: return null
        val size = args.number("per_page") ?: return null
        if (args.text("action") != "runs" ||
            page !in 2L..1000L ||
            size !in 1L..99L ||
            listOf("view_cursor", "index_cursor", "cursor", "after").any { it in args }
        ) {
            return null
        }
        val body = data(receipt) ?: return null
        val progress = progress(receipt) ?: return null
        val total = progress.number("reported_total") ?: return null
        val seen = progress.number("unique_records_observed") ?: return null
        if (body.text("reason") != "INCOMPLETE_REMOTE_COVERAGE" ||
            body.text("traversal_state") != "INCOMPLETE" ||
            progress["complete"] != JsonPrimitive(false) ||
            progress["contiguous_from_first_page"] != JsonPrimitive(true) ||
            progress["upstream_changed_during_traversal"] != JsonPrimitive(false) ||
            progress.number("terminal_page") != page ||
            progress.number("remote_page") != page ||
            total !in (size + 1)..100L ||
            seen !in 1 until total ||
            (progress.number("duplicate_records_on_page") ?: 0) < 1
        ) {
            return null
        }
        // One live page can fit the entire observed total. Preserve all original selectors.
        val first = JsonObject(args + mapOf("page" to JsonPrimitive(1), "per_page" to JsonPrimitive(100), "verify_live" to JsonPrimitive(true)))
        return JsonObject(recipe(receipt) + ("arguments" to first))
    }

    fun freshFirstPage(task: String, receipt: JsonObject, observations: List<JsonObject>): JsonObject? {
        if (receipt["success"] != JsonPrimitive(true) || !sampledLapse(task, receipt)) return null
        val page = recipe(receipt)
        val arguments = page.getValue("arguments") as JsonObject
        if ("after" in arguments || !required(task, page, observations)) return null
        return JsonObject(page + ("arguments" to JsonObject(arguments + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))))
    }

    /** Lapsed pages that a later first page issued again. Each may be read once more, never a third time. */
    fun reissued(task: String, observations: List<JsonObject>): List<JsonObject> = observations.withIndex()
        .filter { (_, receipt) -> sampledLapse(task, receipt) }
        .filter { (index, receipt) ->
            val page = recipe(receipt)
            observations.count { GitHubTestChecklist.sameCall(it, page) } == 1 &&
                issuers(page, observations).any { it.position > index && it.recipe["arguments"] == page["arguments"] && it.issuer["success"] == JsonPrimitive(true) } &&
                required(task, page, observations)
        }.map { recipe(it.value) }

    private fun sampledLapse(task: String, receipt: JsonObject): Boolean {
        val arguments = receipt["arguments"] as? JsonObject ?: return false
        return GitHubChecklistScope.boundedConformance(task) &&
            eligible(receipt) &&
            listOf("view_cursor", "index_cursor").none { it in arguments } &&
            collection(receipt.text("tool"), arguments) &&
            lapsed(receipt)
    }

    private fun recipe(receipt: JsonObject) = buildJsonObject {
        put("tool", receipt.text("tool"))
        put("arguments", receipt.getValue("arguments"))
    }

    private fun progress(receipt: JsonObject): JsonObject? =
        listOf(data(receipt), receipt["execution"] as? JsonObject).firstNotNullOfOrNull { it?.get("pagination_progress") as? JsonObject }
            ?.takeIf { it.text("schema") == "github.pagination-progress.v1" }

    private fun advances(issuer: JsonObject, child: JsonObject, issued: JsonObject): Boolean {
        val before = data(issuer) ?: return false
        val after = data(child) ?: return false
        val original = issuer["arguments"] as? JsonObject ?: return false
        val next = issued["arguments"] as? JsonObject ?: return false
        val start = original.number("page") ?: 1L
        val end = next.number("page")
        if (start != 1L || issuer["source_head_sha"] != child["source_head_sha"] || issuer["execution_context"] != child["execution_context"]) return false
        if (end != null && end <= start || end == null && (next["after"] == null || next["after"] == original["after"])) return false
        // A compact response may retain the canonical progress only in the dispatch receipt.
        // It cannot qualify a different page or turn an unsuccessful parent into evidence.
        if (!validDispatch(issuer, start) || !validDispatch(child, end, live = true)) return false
        val previousDispatch = dispatchProgress(issuer, start)
        val nextDispatch = end?.let { dispatchProgress(child, it) }
        val previousBody = before["pagination_progress"] as? JsonObject
        val nextBody = after["pagination_progress"] as? JsonObject
        if ("pagination_progress" in before && previousBody == null || "pagination_progress" in after && nextBody == null) return false
        if (!consistentProgress(previousBody, previousDispatch) || !consistentProgress(nextBody, nextDispatch)) return false
        val previous = previousBody ?: previousDispatch
        val progress = nextBody ?: nextDispatch
        val following = listOfNotNull(after, progress, nextDispatch, GitHubInventoryObservation.of(child))
        if (listOfNotNull(before, previous, previousDispatch).any(::inconsistent) || following.any(::broken)) return false
        // A list that gains a row while it is read is normal for a live repository. The hop is
        // proven when the next page still added records. It never proves a complete inventory.
        val moved = following.any(::moved)
        if (progress != null) {
            val pages = (progress["remote_pages_observed"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.longOrNull }
            if (progress.text("schema") != "github.pagination-progress.v1" || end == null || progress.number("remote_page") != end || start !in pages || end !in pages) return false
            val count = progress.number("unique_records_observed")?.takeIf { it >= 0 } ?: return false
            if (previous != null && (previous.text("schema") != "github.pagination-progress.v1" || previous.number("remote_page") != start)) return false
            val prior = (previous?.number("unique_records_observed") ?: GitHubInventoryObservation.of(issuer)?.number("fetched"))?.takeIf { it >= 0 } ?: return false
            val fetched = GitHubInventoryObservation.of(child)?.number("fetched")
            return count > prior || !moved && count == prior && fetched == 0L && progress["complete"] == JsonPrimitive(true)
        }
        if (moved) return false
        // Legacy page receipts can prove a hop only when both full identity sets
        // survive. A new cursor, timestamp, digest or page argument alone is not proof.
        val first = GitHubInventoryObservation.of(issuer) ?: return false
        val second = GitHubInventoryObservation.of(child) ?: return false
        if (first["record_keys_complete"] != JsonPrimitive(true) || second["record_keys_complete"] != JsonPrimitive(true)) return false
        val keys = (second["record_keys"] as? JsonArray).orEmpty()
        val previousKeys = (first["record_keys"] as? JsonArray).orEmpty().toSet()
        if (first["field"] == JsonPrimitive("files") || second["field"] == JsonPrimitive("files")) {
            return issued.text("tool").githubOperationFamily() == "github_pr" &&
                next.text("action") == "context" &&
                listOf(first, second).all {
                    it["field"] == JsonPrimitive("files") &&
                        it["head_sha"] == next["expected_head_sha"] &&
                        it["base_sha"] == next["expected_base_sha"] &&
                        it["per_page"] == next["per_page"]
                } &&
                first.number("page") == 1L &&
                end == 2L &&
                second.number("page") == end &&
                first.number("total_count") != null &&
                first["total_count"] == second["total_count"] &&
                first["has_more"] == JsonPrimitive(true) &&
                first.number("fetched") == previousKeys.size.toLong() &&
                second.number("fetched") == keys.size.toLong() &&
                GitHubInventoryQuery.commitSha(next["expected_head_sha"]) != null &&
                GitHubInventoryQuery.commitSha(next["expected_base_sha"]) != null &&
                previousKeys.isNotEmpty() &&
                keys.isNotEmpty() &&
                keys.none { it in previousKeys }
        }
        return keys.any { it !in previousKeys } || keys.isEmpty() && after["has_more"] == JsonPrimitive(false)
    }

    private fun inconsistent(value: JsonObject): Boolean = broken(value) || moved(value)
    private fun broken(value: JsonObject): Boolean = listOf("pagination_inconsistent", "cursor_repeated").any { value[it] == JsonPrimitive(true) }
    private fun moved(value: JsonObject): Boolean = value["upstream_changed_during_traversal"] == JsonPrimitive(true)

    // A rejected parent or malformed retained dispatch cannot be hidden by a
    // successful-looking body or legacy record identities. Missing legacy
    // dispatch metadata is still permitted; contradictory v1 evidence is not.
    private fun validDispatch(receipt: JsonObject, expectedPage: Long?, live: Boolean = false): Boolean {
        val execution = receipt["execution"] as? JsonObject ?: return true
        if (execution["schema"] != JsonPrimitive("github.dispatch.v1")) return true
        if (execution["parent_result_successful"] == JsonPrimitive(false)) return false
        if ("pagination_progress" !in execution) return true
        val progress = execution["pagination_progress"] as? JsonObject ?: return false
        return progress.text("schema") == "github.pagination-progress.v1" &&
            !(if (live) broken(progress) else inconsistent(progress)) &&
            (expectedPage == null || progress.number("remote_page") == expectedPage)
    }

    private fun consistentProgress(body: JsonObject?, dispatch: JsonObject?): Boolean {
        if (body == null || dispatch == null) return true
        return listOf(
            "schema", "remote_page", "remote_pages_observed", "unique_records_observed", "complete", "reported_total",
            "upstream_rows_returned", "source_revision", "terminal_page", "first_unobserved_page", "contiguous_from_first_page"
        ).all { key ->
            key !in body || key !in dispatch || body[key] == dispatch[key]
        }
    }

    private fun dispatchProgress(receipt: JsonObject, expectedPage: Long): JsonObject? {
        if (!eligible(receipt) || !GitHubConformanceSummary.executionObserved(receipt) || receipt["success"] != JsonPrimitive(true)) return null
        val execution = receipt["execution"] as? JsonObject ?: return null
        if (execution["schema"] != JsonPrimitive("github.dispatch.v1") || execution["parent_result_successful"] == JsonPrimitive(false)) return null
        val progress = execution["pagination_progress"] as? JsonObject ?: return null
        return progress.takeIf { it.text("schema") == "github.pagination-progress.v1" && it.number("remote_page") == expectedPage }
    }

    private fun exhaustedFirstPage(receipt: JsonObject): Boolean {
        if (receipt["success"] != JsonPrimitive(true) || !GitHubConformanceSummary.executionObserved(receipt)) return false
        val args = receipt["arguments"] as? JsonObject ?: return false
        if ("view_cursor" in args || "page" in args && args.number("page") != 1L || !args.text("after").isBlank()) return false
        val body = data(receipt) ?: return false
        val envelope = receipt["result"] as? JsonObject ?: return false
        val inventory = GitHubInventoryObservation.of(receipt)
        if (!validDispatch(receipt, 1)) return false
        val bodyProgress = body["pagination_progress"] as? JsonObject
        if ("pagination_progress" in body && bodyProgress == null) return false
        if (bodyProgress != null && (bodyProgress.text("schema") != "github.pagination-progress.v1" || bodyProgress.number("remote_page") != 1L)) return false
        val retainedProgress = dispatchProgress(receipt, 1)
        if (!consistentProgress(bodyProgress, retainedProgress)) return false
        val observations = listOfNotNull(body, inventory, bodyProgress, retainedProgress)
        if (observations.any { inconsistent(it) || it["complete"] == JsonPrimitive(false) || it["has_more"] == JsonPrimitive(true) }) return false
        if (envelope["observationTruncated"] == JsonPrimitive(true) || receipt["review_projection"] != null) {
            // A legacy excerpt's last visible row is not a canonical end-of-inventory receipt.
            return (receipt["inventory_observation"] as? JsonObject)?.get("schema") == JsonPrimitive("github.inventory-observation.v1") &&
                inventory?.get("has_more") == JsonPrimitive(false)
        }
        return body["has_more"] == JsonPrimitive(false) || inventory?.get("has_more") == JsonPrimitive(false)
    }

    fun required(task: String, recipe: JsonObject, observations: List<JsonObject>): Boolean {
        val args = recipe["arguments"] as? JsonObject ?: return true
        if (GitHubChecklistScope.boundedConformance(task) && GitHubBoundedObservation.windowAdvanced(recipe, observations)) return false
        if (!GitHubChecklistScope.boundedConformance(task) || "view_cursor" in args || !collection(recipe.text("tool"), args)) return true
        if (args["action"] in setOf(JsonPrimitive("checks"), JsonPrimitive("runs")) &&
            GitHubRepresentativeScope.branchSample(task, observations)?.accepts(recipe) == false
        ) {
            return false
        }
        val page = replacementPullPage(recipe, observations) ?: recipe
        return !advanced(page, observations) && !answeredNextPage(page, observations)
    }

    fun snapshot(tool: String, action: String, observations: List<JsonObject>): JsonObject {
        val rows = observations.filter {
            eligible(it) &&
                GitHubConformanceSummary.executionObserved(it) &&
                it.text("tool").githubOperationFamily() == tool.githubOperationFamily() &&
                (it["arguments"] as? JsonObject)?.let { args -> args.text("action") == action && "view_cursor" !in args } == true
        }
        val recipes = rows.flatMap(GitHubTestChecklist::issuedPages).filter { (it["arguments"] as? JsonObject)?.containsKey("view_cursor") == false }
        val proved = recipes.any { advanced(it, observations) }
        val answered = proved || recipes.any { answeredNextPage(it, observations) }
        return buildJsonObject {
            put("schema", "github.pagination-conformance.v1")
            put("required_continuation_hops", 1)
            put("continuation_exercised", answered)
            put(
                "status",
                when {
                    proved -> "ADVANCEMENT_VERIFIED"
                    answered -> "NEXT_PAGE_OBSERVED"
                    recipes.isNotEmpty() -> "CONTINUATION_NOT_VERIFIED"
                    rows.any(::exhaustedFirstPage) -> "NO_CONTINUATION_AVAILABLE"
                    else -> "NOT_OBSERVED"
                }
            )
            put("inventory_completeness_inferred", false)
        }
    }

    private fun data(receipt: JsonObject): JsonObject? = GitHubInventoryObservation.planningRoot(receipt)
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.longOrNull
}
