package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** An exact issued read recipe and its coverage survive display compaction together. */
internal object GitHubSearchFrontier {
    private val sha = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")
    private val searchId = Regex("[a-f0-9]{64}")
    private const val UNFINISHABLE_SEARCH_PAGES = 4
    private val coverageKeys = setOf("search_id", "commit_sha", "interval_start", "interval_end", "total_candidate_files", "complete", "matches_complete", "coverage_from_start", "tree_complete", "total_skipped_files", "total_deferred_files", "has_more", "stop_reason", "returned")

    fun capture(name: String, arguments: JsonObject, data: JsonObject, recipes: List<JsonObject>): JsonObject? {
        if (name.githubOperationFamily() != "github_search" || "view_cursor" in arguments) return null
        val id = data.text("search_id")?.takeIf(searchId::matches) ?: return null
        val commit = data.text("commit_sha")?.takeIf(sha::matches) ?: return null
        val start = data.integer("interval_start") ?: return null
        val end = data.integer("interval_end") ?: return null
        val total = data.integer("total_candidate_files") ?: return null
        if (start < 0 || end < start || total < end) return null
        val identity = identity(arguments) ?: return null
        val continuation = recipes.distinct().singleOrNull { recipe ->
            val next = recipe["arguments"] as? JsonObject ?: return@singleOrNull false
            recipe["tool"] == JsonPrimitive(name) &&
                next["search_id"] == JsonPrimitive(id) &&
                next["commit_sha"] == JsonPrimitive(commit) &&
                next.integer("index_cursor") == end &&
                identity(next) == identity &&
                next["action"] in setOf(null, JsonPrimitive("search"), JsonPrimitive("search_repository"), JsonPrimitive("search_code")) &&
                "view_cursor" !in next
        }?.takeIf { data["has_more"] == JsonPrimitive(true) && end > start && end < total && it.toString().length <= 4096 }
        return buildJsonObject {
            put("schema", "github.search-frontier.v1")
            data.filterKeys { it in coverageKeys }.forEach { (key, value) -> put(key, value) }
            put("query_identity", identity)
            put("query_identity_version", 2)
            put("query_identity_sha256", GitHubRepositoryStateStore.digest(identity.toString()))
            continuation?.let { put("continuation_call", it) }
            put("continuation_available", continuation != null)
            put("coverage_policy", "Zero hits are not absence proof while coverage is incomplete. Deferred and skipped files remain unsearched.")
        }.takeIf { it.toString().length <= 8192 }
    }

    /** The native dispatch receipt supplies omitted repository selectors, never model text. */
    fun continuation(name: String, arguments: JsonObject, receipt: JsonObject?): JsonObject? {
        if (receipt?.get("schema") != JsonPrimitive("github.dispatch.v1")) return null
        val resolved = receipt["resolved_arguments"] as? JsonObject ?: return null
        val resource = receipt["resource_context"] as? JsonObject ?: return null
        if (resolved["action"] != JsonPrimitive("search_repository")) return null
        val frontier = receipt["search_frontier"] as? JsonObject ?: return null
        if (frontier["schema"] != JsonPrimitive("github.search-frontier.v1") || frontier["has_more"] != JsonPrimitive(true) || frontier["complete"] == JsonPrimitive(true)) return null
        val recipe = frontier["continuation_call"] as? JsonObject ?: return null
        val next = recipe["arguments"] as? JsonObject ?: return null
        val end = frontier.integer("interval_end") ?: return null
        val start = frontier.integer("interval_start") ?: return null
        val total = frontier.integer("total_candidate_files") ?: return null
        if (recipe["tool"] != JsonPrimitive(name) ||
            next["action"] !in setOf(null, JsonPrimitive("search"), JsonPrimitive("search_repository"), JsonPrimitive("search_code")) ||
            "view_cursor" in next ||
            start < 0 ||
            end <= start ||
            end >= total ||
            next.integer("index_cursor") != end
        ) {
            return null
        }
        if ((arguments.integer("index_cursor") ?: 0) != start || next["search_id"] != frontier["search_id"] || next["commit_sha"] != frontier["commit_sha"]) return null
        if (arguments["search_id"] != null && arguments["search_id"] != frontier["search_id"] || arguments["commit_sha"] != null && arguments["commit_sha"] != frontier["commit_sha"]) return null
        val identity = identity(arguments) ?: return null
        val retainedIdentity = frontier["query_identity"] as? JsonObject ?: return null
        // Legacy frontiers hashed per-call work limits into the query. Verify
        // their original digest before comparing the semantic portion.
        val semanticIdentity = JsonObject(retainedIdentity - setOf("batch_size", "max_new_blobs"))
        if (identity != semanticIdentity || identity(next) != identity || GitHubRepositoryStateStore.digest(retainedIdentity.toString()) != frontier.text("query_identity_sha256")) return null
        for (key in listOf("owner", "repo")) {
            val selected = resource.text(key) ?: return null
            if (!selected.equals(resolved.text(key), true) || !selected.equals(next.text(key), true)) return null
            if (arguments[key] != null && !selected.equals(arguments.text(key), true)) return null
        }
        return recipe
    }

    /**
     * Deliver a page's useful matches before automatic traversal can displace its source read.
     * The exact cursor stays retained, so a requested exhaustive search can continue after those hits
     * are inspected. Empty pages may advance while the remaining search fits the allowance; an
     * unfinishable search gets only a few such pages before the model chooses its next action.
     */
    fun worthContinuing(frontier: JsonObject?, pagesRead: Int, pagesLeft: Int): Boolean {
        if (pagesLeft <= 0) return false
        if ((frontier?.integer("returned") ?: 0) > 0) return false
        if (pagesRead < UNFINISHABLE_SEARCH_PAGES) return true
        val start = frontier?.integer("interval_start") ?: return false
        val end = frontier.integer("interval_end") ?: return false
        val total = frontier.integer("total_candidate_files") ?: return false
        if (start < 0 || end <= start || total < end) return false
        return total - end <= pagesLeft.toLong() * (end - start)
    }

    /** Retain the furthest observation of each exact query; a terminal page retires its earlier recipe. */
    fun pending(receipts: Map<String, JsonObject>, binding: String, repository: String, commit: String): List<JsonObject> {
        val frontiers = linkedMapOf<String, Pair<JsonObject, JsonObject?>>()
        for (receipt in receipts.values.toList().takeLast(128)) {
            if (receipt["trusted"] != JsonPrimitive(true) ||
                receipt["success"] != JsonPrimitive(true) ||
                receipt["verification_eligible"] == JsonPrimitive(false) ||
                receipt["binding"] != JsonPrimitive(binding) ||
                !repository.equals(receipt.text("repository"), true) ||
                receipt["repository_role"] == JsonPrimitive("READ_SOURCE") ||
                receipt["source_observation_receipt_id"] != null
            ) {
                continue
            }
            val name = receipt.text("tool") ?: continue
            if (name.githubOperationFamily() != "github_search") continue
            val arguments = receipt["arguments"] as? JsonObject ?: continue
            if ("view_cursor" in arguments) continue
            val result = receipt["result"] as? JsonObject ?: continue
            if (receipt["source_result_sha256"] != JsonPrimitive(GitHubRepositoryStateStore.digest(result.toString()))) continue
            val native = receipt["execution"] as? JsonObject ?: continue
            val frontier = native["search_frontier"] as? JsonObject ?: continue
            if (native["schema"] != JsonPrimitive("github.dispatch.v1") ||
                frontier["schema"] != JsonPrimitive("github.search-frontier.v1") ||
                frontier["commit_sha"] != JsonPrimitive(commit) ||
                frontier.text("search_id")?.matches(searchId) != true ||
                receipt["source_head_sha"]?.let { it != JsonPrimitive(commit) } == true
            ) {
                continue
            }
            val retained = frontier["query_identity"] as? JsonObject ?: continue
            if (identity(arguments) != JsonObject(retained - setOf("batch_size", "max_new_blobs")) ||
                frontier["query_identity_sha256"] != JsonPrimitive(GitHubRepositoryStateStore.digest(retained.toString())) ||
                (arguments.integer("index_cursor") ?: 0) != frontier.integer("interval_start")
            ) {
                continue
            }
            val end = frontier.integer("interval_end") ?: continue
            val total = frontier.integer("total_candidate_files") ?: continue
            if (end < (frontier.integer("interval_start") ?: continue) || end > total) continue
            val key = "$name|${frontier["search_id"]}|$commit|${identity(arguments)}"
            val previous = frontiers[key]?.first?.integer("interval_end") ?: -1
            if (end >= previous) frontiers[key] = frontier to continuation(name, arguments, native)
        }
        return frontiers.values.toList().asReversed().mapNotNull { it.second }.take(16)
    }

    fun recipes(source: JsonObject?, receipt: JsonObject?): List<JsonObject> =
        listOfNotNull(source?.get("continuation_call") as? JsonObject) +
            listOf(source?.get("remote_continuations"), receipt?.get("retained_remote_continuations"))
                .flatMap { (it as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>().mapNotNull { it["call"] as? JsonObject }

    private fun identity(arguments: JsonObject): JsonObject? {
        val options = try {
            GitHubSearchArguments.validate(arguments)
        } catch (_: GitHubSearchArgumentFailure) {
            return null
        }
        return buildJsonObject {
            put("query", arguments.getValue("query"))
            put("mode", arguments["mode"] ?: JsonPrimitive("literal"))
            put("path_prefix", arguments["path_prefix"] ?: JsonPrimitive(""))
            put("file_extension", arguments.text("file_extension").orEmpty().removePrefix(".").lowercase(java.util.Locale.ROOT))
            options.json().forEach { (key, value) -> put(key, value) }
        }.takeIf { it.toString().length <= 2048 }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.integer(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
}
