package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Operation proof for a bounded suite, apart from the state of the observed subject.
 *
 * An index can be partial, checks can still run and a tree walk can have directories left. The
 * read that reported this state finished. The row keeps its partial inventory status, and a
 * complete-inventory task never uses this proof.
 */
internal object GitHubBoundedObservation {
    private val sha = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")

    /** The latest qualifying receipt completed the bounded read and names its exact revision. */
    fun completed(operation: String, receipt: JsonObject): Boolean {
        if (receipt["success"] != JsonPrimitive(true) || !GitHubConformanceSummary.operationObserved(receipt)) return false
        val data = GitHubInventoryObservation.planningRoot(receipt) ?: return false
        val arguments = receipt["arguments"] as? JsonObject ?: return false
        return when (operation) {
            "github_context:index" -> data.revision("commit_sha") && data.count("indexed_blobs") && data.count("eligible_paths")
            "github_watch_checks:" -> GitHubBoundedCheckWait.hasObservation(data)
            "github_context:changes" -> comparedDirectories(data) && same(arguments, "base_sha", data, "base_sha") && same(arguments, "commit_sha", data, "head_sha")
            "repository_graph:status" -> (data["graph"] as? JsonObject ?: data).revision("commit_sha")
            else -> false
        }
    }

    /**
     * The saved walk resumes on the same revision pair, so its remaining directories stay visible.
     * A count of changes is an answer only together with changes that it counted.
     */
    private fun comparedDirectories(data: JsonObject): Boolean {
        val walk = data["tree_walk"] as? JsonObject ?: return false
        return walk.text("status") == "IN_PROGRESS" &&
            (walk.number("directories_compared") ?: 0) > 0 &&
            ((data.number("files_observed") ?: 0) == 0L || data.rows("files_confirmed").any { it.text("filename").isNotBlank() })
    }

    /** One following window proves the continuation of a list that has no page inventory of its own. */
    fun windowAdvanced(recipe: JsonObject, observations: List<JsonObject>): Boolean {
        val next = recipe["arguments"] as? JsonObject ?: return false
        if ("view_cursor" in next) return false
        return when (recipe.text("tool").githubOperationFamily() to next.text("action")) {
            "github_ci" to "definitions" -> definitionsAdvanced(recipe, next, observations)
            "github_context" to "branch_dependencies" -> dependenciesAdvanced(recipe, next, observations)
            "github_context" to "commit" -> commitFilesAdvanced(recipe, next, observations)
            else -> searchAdvanced(recipe, observations)
        }
    }

    /** Workflow files of one commit: the second batch starts at the count of the first and names other files. */
    private fun definitionsAdvanced(recipe: JsonObject, next: JsonObject, observations: List<JsonObject>): Boolean {
        val batches = reads(recipe, next, observations).mapNotNull { receipt ->
            val page = GitHubInventoryObservation.planningRoot(receipt) ?: return@mapNotNull null
            val names = page.rows("workflows").map { it.text("path") }.filter(String::isNotBlank).toSet()
            if (!page.revision("commit_sha") || page["commit_sha"] != next["commit_sha"] || page["page_complete"] != JsonPrimitive(true)) return@mapNotNull null
            ((receipt["arguments"] as JsonObject).number("index_cursor") ?: 0L) to names
        }
        return followed(batches) { start, names -> start + names.size }
    }

    /** Pull requests and runs that use a branch: page two follows page one with other runs. */
    private fun dependenciesAdvanced(recipe: JsonObject, next: JsonObject, observations: List<JsonObject>): Boolean {
        val pages = reads(recipe, next, observations).filter { (it["arguments"] as JsonObject)["branch"] == next["branch"] }.mapNotNull { receipt ->
            val page = GitHubInventoryObservation.planningRoot(receipt) ?: return@mapNotNull null
            val runs = (page["workflow_runs"] as? JsonObject)?.rows("workflow_runs").orEmpty().map { it.text("id") }.filter(String::isNotBlank).toSet()
            (page.number("page") ?: return@mapNotNull null) to runs
        }
        return followed(pages) { page, _ -> page + 1 }
    }

    /** Files of one commit: page two names files that page one did not. */
    private fun commitFilesAdvanced(recipe: JsonObject, next: JsonObject, observations: List<JsonObject>): Boolean {
        val pages = reads(recipe, next, observations).mapNotNull { receipt ->
            val page = GitHubInventoryObservation.planningRoot(receipt) ?: return@mapNotNull null
            if (!page.revision("commit_sha") || page["commit_sha"] != next["commit_sha"]) return@mapNotNull null
            (page.number("page") ?: return@mapNotNull null) to page.rows("files").map { it.text("filename") }.filter(String::isNotBlank).toSet()
        }
        return followed(pages) { page, _ -> page + 1 }
    }

    private fun followed(windows: List<Pair<Long, Set<String>>>, end: (Long, Set<String>) -> Long): Boolean = windows.any { (start, records) ->
        records.isNotEmpty() && windows.any { (earlier, before) -> earlier < start && before.isNotEmpty() && end(earlier, before) == start && records.any { it !in before } }
    }

    private fun reads(recipe: JsonObject, next: JsonObject, observations: List<JsonObject>) = observations.filter { receipt ->
        receipt.text("tool").githubReadFacadeMatches(recipe.text("tool")) &&
            receipt["trusted"] == JsonPrimitive(true) &&
            receipt["verification_eligible"] != JsonPrimitive(false) &&
            receipt["repository_role"] != JsonPrimitive("READ_SOURCE") &&
            receipt["success"] == JsonPrimitive(true) &&
            (receipt["arguments"] as? JsonObject)?.get("action") == next["action"] &&
            GitHubConformanceSummary.operationObserved(receipt)
    }

    /** One follow-on window of the same pinned search must start where its issuer ended. */
    fun searchAdvanced(recipe: JsonObject, observations: List<JsonObject>): Boolean {
        val next = recipe["arguments"] as? JsonObject ?: return false
        if (recipe.text("tool").githubOperationFamily() != "github_search" || "index_cursor" !in next) return false
        val windows = reads(recipe, next, observations).mapNotNull(GitHubInventoryObservation::planningRoot).filter { page ->
            page["search_id"] == next["search_id"] && page["commit_sha"] == next["commit_sha"] && page["page_complete"] == JsonPrimitive(true) && page["query"] == next["query"]
        }
        return windows.any { page ->
            val start = page.number("interval_start") ?: return@any false
            val end = page.number("interval_end") ?: return@any false
            start > 0 && end > start && windows.any { it.number("interval_end") == start }
        }
    }

    private fun same(arguments: JsonObject, requested: String, data: JsonObject, observed: String): Boolean =
        data.revision(observed) && arguments.text(requested).equals(data.text(observed), ignoreCase = true)

    private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun JsonObject.revision(key: String) = text(key).matches(sha)
    private fun JsonObject.count(key: String) = (number(key) ?: -1) >= 0
    private fun JsonObject.number(key: String): Long? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
