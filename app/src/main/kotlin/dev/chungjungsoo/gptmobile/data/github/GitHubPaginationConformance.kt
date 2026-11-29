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
        tool + "|" + JsonObject(GitHubInventoryQuery.arguments(tool, arguments, receipt?.let(::data)?.get("commit_sha")).filterKeys { it !in controls })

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

    private fun advances(issuer: JsonObject, child: JsonObject, issued: JsonObject): Boolean {
        val before = data(issuer) ?: return false
        val after = data(child) ?: return false
        val original = issuer["arguments"] as? JsonObject ?: return false
        val next = issued["arguments"] as? JsonObject ?: return false
        val start = original.number("page") ?: 1L
        val end = next.number("page")
        if (start != 1L || issuer["source_head_sha"] != child["source_head_sha"] || issuer["execution_context"] != child["execution_context"]) return false
        if (end != null && end <= start || end == null && (next["after"] == null || next["after"] == original["after"])) return false
        val previous = before["pagination_progress"] as? JsonObject
        val progress = after["pagination_progress"] as? JsonObject
        if (listOf(before, after, previous, progress).filterNotNull().any { value ->
                listOf("pagination_inconsistent", "upstream_changed_during_traversal", "cursor_repeated").any { value[it] == JsonPrimitive(true) }
            }
        ) {
            return false
        }
        if (progress != null) {
            val pages = (progress["remote_pages_observed"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.longOrNull }
            if (progress.text("schema") != "github.pagination-progress.v1" || end == null || progress.number("remote_page") != end || start !in pages || end !in pages) return false
            val count = progress.number("unique_records_observed") ?: return false
            val prior = previous?.number("unique_records_observed") ?: GitHubInventoryObservation.of(issuer)?.number("fetched") ?: return false
            val fetched = GitHubInventoryObservation.of(child)?.number("fetched")
            return count > prior || count == prior && fetched == 0L && progress["complete"] == JsonPrimitive(true)
        }
        // Legacy page receipts can prove a hop only when both full identity sets
        // survive. A new cursor, timestamp, digest or page argument alone is not proof.
        val first = GitHubInventoryObservation.of(issuer) ?: return false
        val second = GitHubInventoryObservation.of(child) ?: return false
        if (first["record_keys_complete"] != JsonPrimitive(true) || second["record_keys_complete"] != JsonPrimitive(true)) return false
        val keys = (second["record_keys"] as? JsonArray).orEmpty()
        val previousKeys = (first["record_keys"] as? JsonArray).orEmpty().toSet()
        return keys.any { it !in previousKeys } || keys.isEmpty() && after["has_more"] == JsonPrimitive(false)
    }

    fun required(task: String, recipe: JsonObject, observations: List<JsonObject>): Boolean {
        val args = recipe["arguments"] as? JsonObject ?: return true
        if (!GitHubChecklistScope.boundedConformance(task) || "view_cursor" in args || !collection(recipe.text("tool"), args)) return true
        return !advanced(recipe, observations)
    }

    fun snapshot(tool: String, action: String, observations: List<JsonObject>): JsonObject {
        val rows = observations.filter { eligible(it) && it.text("tool").githubOperationFamily() == tool.githubOperationFamily() && (it["arguments"] as? JsonObject)?.text("action") == action }
        val recipes = rows.flatMap(GitHubTestChecklist::issuedPages).filter { (it["arguments"] as? JsonObject)?.containsKey("view_cursor") == false }
        val proved = recipes.any { advanced(it, observations) }
        return buildJsonObject {
            put("schema", "github.pagination-conformance.v1")
            put("required_continuation_hops", 1)
            put("continuation_exercised", proved)
            put(
                "status",
                when {
                    proved -> "ADVANCEMENT_VERIFIED"
                    recipes.isNotEmpty() -> "CONTINUATION_NOT_VERIFIED"
                    rows.any { it["success"] == JsonPrimitive(true) && data(it)?.get("has_more") == JsonPrimitive(false) } -> "NO_CONTINUATION_AVAILABLE"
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
