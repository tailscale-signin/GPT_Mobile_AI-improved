package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.BuildConfig
import dev.chungjungsoo.gptmobile.data.agent.EvidenceAcquisitionPolicy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** A live continuation is authorized by a progressing immutable tree checkpoint, never by a local view cursor. */
internal object GitHubAdaptiveReview {
    val enabled = BuildConfig.GITHUB_ADAPTIVE_REVIEW

    // The 218-file deployment delta spans 93 directory pairs (24 batches).
    // This independent safety bound cannot replenish the run's call or time budget.
    private const val MAX_WAVES = 32
    private val objectId = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

    data class PairScope(val repository: String, val binding: String?, val connection: String?, val base: String, val head: String)
    data class Advance(val tool: String, val arguments: JsonObject, val directories: Int)

    /** A base-only comparison takes its other endpoint from the selected task. */
    fun usesSelectedHead(args: JsonObject) = args["refresh"] != JsonPrimitive(true) &&
        listOf("commit_sha", "head", "ref", "branch").none { it in args }

    fun matchesSelectedPair(row: JsonObject, args: JsonObject, base: String, head: String): Boolean {
        if (!usesSelectedHead(args) ||
            row["success"] != JsonPrimitive(true) ||
            row["dispatched"] != JsonPrimitive(true) ||
            row["shared_result"] == JsonPrimitive(true) ||
            row["source_observation_receipt_id"] != null
        ) {
            return false
        }
        val observed = GitHubSemanticSummary.data(row["result"] as? JsonObject ?: return false)
        if (listOf(args, observed).any {
                ("owner" in it || "repo" in it) && !"${it.text("owner")}/${it.text("repo")}".equals(row.text("repository"), true)
            }
        ) {
            return false
        }
        return observed["comparison_method"] in setOf(JsonPrimitive("PINNED_TREE_PAIR"), JsonPrimitive("PINNED_RECURSIVE_TREES")) &&
            observed["head_sha"] == JsonPrimitive(head) &&
            observed["base_sha"] == JsonPrimitive(base)
    }

    private fun PairScope.matches(row: JsonObject, walkStarted: Boolean = false): Boolean {
        val args = row["arguments"] as? JsonObject ?: return false
        if (("owner" in args || "repo" in args) && !"${args.text("owner")}/${args.text("repo")}".equals(repository, true)) return false
        if (!walkStarted && args["include_patches"] == JsonPrimitive(true)) {
            // A successful directory walk can precede patch availability. Continue only
            // that inventory, without making a second bulk patch request.
            val result = GitHubSemanticSummary.data(row["result"] as? JsonObject ?: return false)
            if (row["success"] != JsonPrimitive(true) ||
                result["patches_unavailable_reason"] != JsonPrimitive("TREE_DISCOVERY_INCOMPLETE") ||
                (result["tree_walk"] as? JsonObject)?.get("status") != JsonPrimitive("IN_PROGRESS")
            ) {
                return false
            }
        }
        return row["trusted"] == JsonPrimitive(true) &&
            row["verification_eligible"] != JsonPrimitive(false) &&
            row["repository_role"] != JsonPrimitive("READ_SOURCE") &&
            row.text("repository").equals(repository, true) &&
            (binding == null || row.text("binding") == binding) &&
            row.text("tool").githubOperationFamily() == "github_context" &&
            (connection == null || row.text("tool").substringAfter("__", "") == connection) &&
            args.text("action") == "changes" &&
            args.text("base_sha") == base &&
            (GitHubComparisonPage.pinnedHead(args) == JsonPrimitive(head) || matchesSelectedPair(row, args, base, head)) &&
            "view_cursor" !in args &&
            (args["page"] ?: JsonPrimitive(1)) == JsonPrimitive(1)
    }

    fun attemptedInventory(pair: PairScope, rows: Collection<JsonObject>) = rows.any { pair.matches(it) }

    fun advance(pair: PairScope, rows: Collection<JsonObject>): Advance? {
        if (pair.repository.isBlank() || pair.binding.isNullOrBlank() || pair.connection == null || pair.base == pair.head) return null
        var directories = 0
        var waves = 0
        var previous: JsonObject? = null
        var trees: Pair<String, String>? = null
        for (row in rows) {
            // A later patch response can finish or block an earlier metadata-only walk.
            if (!pair.matches(row, walkStarted = previous != null)) continue
            if (row["success"] != JsonPrimitive(true) ||
                row["dispatched"] != JsonPrimitive(true) ||
                row["shared_result"] == JsonPrimitive(true) ||
                row["source_observation_receipt_id"] != null ||
                GitHubReviewComparison.inventoryRetryBlocked(row)
            ) {
                return null
            }
            val result = GitHubSemanticSummary.data(row["result"] as? JsonObject ?: return null)
            val walk = result["tree_walk"] as? JsonObject ?: return null
            val next = (walk["directories_compared"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
            fun treeId(key: String) = (result[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.length == pair.base.length && objectId.matches(it) }
            val objects = (treeId("base_tree_sha") ?: return null) to (treeId("head_tree_sha") ?: return null)
            if (result.text("comparison_method") != "PINNED_TREE_PAIR" ||
                ("owner" in result || "repo" in result) &&
                !"${result.text("owner")}/${result.text("repo")}".equals(pair.repository, true) ||
                result.text("base_sha") != pair.base ||
                result.text("head_sha") != pair.head ||
                result["tree_complete"] != JsonPrimitive(false) ||
                walk.text("status") != "IN_PROGRESS" ||
                objects.first == objects.second ||
                trees != null &&
                trees != objects ||
                previous != null &&
                previous.text("tool") != row.text("tool")
            ) {
                return null
            }
            val decision = EvidenceAcquisitionPolicy.decide(
                hasEvidence = (result["files_observed"] as? JsonPrimitive)?.intOrNull?.let { it > 0 } == true,
                coverageComplete = false,
                progress = EvidenceAcquisitionPolicy.Progress(directories, next, ++waves, MAX_WAVES)
            )
            if (decision != EvidenceAcquisitionPolicy.Decision.CONTINUE) return null
            previous = row
            trees = objects
            directories = next
        }
        val last = previous ?: return null
        val args = last["arguments"] as JsonObject
        val pinned = args - setOf("ref", "branch", "head") + mapOf("commit_sha" to JsonPrimitive(pair.head), "include_patches" to JsonPrimitive(false), "verify_live" to JsonPrimitive(true))
        return Advance(last.text("tool"), JsonObject(pinned), directories)
    }
}
