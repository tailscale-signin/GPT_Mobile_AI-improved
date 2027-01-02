package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Scheduling only. The native reader still validates each recipe and its original receipt. */
internal object GitHubIssueSourceOrder {
    /**
     * Give every complete issue its first distinct signal before returning to
     * secondary errors in a batch. Equal codes share a lookup, never a verdict.
     * The accepted cohort and diagnostic parser bound the input (256 × 13).
     */
    fun interleave(issues: List<List<String>>): Set<String> {
        val queues = issues.map { it.distinct() }
        return buildSet {
            repeat(queues.maxOfOrNull { it.size } ?: 0) { round ->
                for (signals in queues) signals.getOrNull(round)?.let { add(it) }
            }
        }
    }

    /**
     * Give untouched signals their first lookup before spending the remaining
     * calls paging through an empty search. Break ties in original case order.
     * A pending hit is handled by the caller before any of these lookups.
     */
    fun lookups(codes: Set<String>, attempts: Map<String, Map<String, JsonObject>>, allowPaging: Boolean): List<String> {
        if (!allowPaging) return codes.filterNot(attempts::containsKey)
        if (attempts.isEmpty()) return codes.toList()
        return codes.sortedBy { attempts[it]?.size ?: 0 }
    }

    /** A local rejection of a read cannot invalidate a different issue's pinned
     * lookup. The caller still requires a trusted precheck for this repository
     * and task. This does not correct or replay the rejected request. */
    fun independentReadRefusal(family: String?, row: JsonObject): Boolean {
        if (row["dispatched"] != JsonPrimitive(false) ||
            row["remote_mutation"] == JsonPrimitive(true) ||
            row["requires_reconciliation"] == JsonPrimitive(true)
        ) {
            return false
        }
        val args = row["arguments"] as? JsonObject ?: return false
        val action = (args["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val code = (row["error_code"] as? JsonPrimitive)?.content
        return when (family) {
            "github_context" -> code == "GITHUB_TASK_SOURCE_MISMATCH" && action in setOf("status", "branch", "branch_context", "get_branch_head", "repo_status")
            "github_ci" -> code == "GITHUB_TASK_SOURCE_MISMATCH" && action in setOf("runs", "list_workflow_runs", "status", "get_commit_status_summary", "ci_failure_digest")
            "github_search" -> code == "GITHUB_TASK_SOURCE_MISMATCH" && (action in setOf("search", "search_repository", "search_code") || "action" !in args && "query" in args)
            "github_read" -> code in setOf("GITHUB_TASK_SOURCE_MISMATCH", "GITHUB_PATH_NOT_FOUND", "GITHUB_PATH_IS_DIRECTORY") &&
                (action in setOf("ranges", "read_ranges", "read_code") || "action" !in args && "ranges" in args)
            "github_issue" -> code == "INVALID_ARGUMENTS" && args.keys == setOf("view_cursor", "view_query")
            else -> false
        }
    }

    /**
     * An unrelated branch's literal search cannot spend this branch's allowance.
     * Uncertain or malformed identity stays in the retry history. It cannot
     * supply read authority. The caller checks all unresolved effects first.
     */
    fun appliesToRevision(row: JsonObject, head: String): Boolean {
        val args = row["arguments"] as? JsonObject ?: return true
        val requested = (args["commit_sha"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return true
        if (!revision.matches(requested) || requested.equals(head, ignoreCase = true)) return true
        return row["source_head_sha"] != JsonPrimitive(requested) ||
            row["trusted"] != JsonPrimitive(true) ||
            row["success"] != JsonPrimitive(true) ||
            row["verification_eligible"] == JsonPrimitive(false) ||
            row["remote_mutation"] == JsonPrimitive(true) ||
            row["requires_reconciliation"] == JsonPrimitive(true)
    }

    private val revision = Regex("[a-fA-F0-9]{40}")
}
