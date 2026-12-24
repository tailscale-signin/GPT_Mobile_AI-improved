package dev.chungjungsoo.gptmobile.data.github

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

    /** The saved walk resumes on the same revision pair, so its remaining directories stay visible. */
    private fun comparedDirectories(data: JsonObject): Boolean {
        val walk = data["tree_walk"] as? JsonObject ?: return false
        return walk.text("status") == "IN_PROGRESS" && (walk.number("directories_compared") ?: 0) > 0
    }

    /** One follow-on window of the same pinned search must start where its issuer ended. */
    fun searchAdvanced(recipe: JsonObject, observations: List<JsonObject>): Boolean {
        val next = recipe["arguments"] as? JsonObject ?: return false
        if (recipe.text("tool").githubOperationFamily() != "github_search" || "index_cursor" !in next) return false
        val windows = observations.filter { receipt ->
            receipt["tool"] == recipe["tool"] &&
                receipt["trusted"] == JsonPrimitive(true) &&
                receipt["verification_eligible"] != JsonPrimitive(false) &&
                receipt["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                receipt["success"] == JsonPrimitive(true) &&
                (receipt["arguments"] as? JsonObject)?.get("action") == next["action"] &&
                GitHubConformanceSummary.operationObserved(receipt)
        }.mapNotNull(GitHubInventoryObservation::planningRoot).filter { page ->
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

    private fun JsonObject.revision(key: String) = text(key).matches(sha)
    private fun JsonObject.count(key: String) = (number(key) ?: -1) >= 0
    private fun JsonObject.number(key: String): Long? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
