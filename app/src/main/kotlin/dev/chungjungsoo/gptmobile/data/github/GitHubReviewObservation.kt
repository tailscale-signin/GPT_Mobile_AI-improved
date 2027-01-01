package dev.chungjungsoo.gptmobile.data.github

import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Task progress only. Never substitute this projection for the original evidence, freshness or permission checks. */
internal object GitHubReviewObservation {
    /** A new receipt, live flag or display projection is not a new resolved source. */
    fun resolvedRevision(tool: String, args: JsonObject, execution: JsonObject?, payload: () -> JsonObject?): String? {
        if (tool.githubOperationFamily() != "github_context" || "view_cursor" in args || args["action"] != JsonPrimitive("resolve")) return null
        val raw = payload() ?: return null
        val data = GitHubSemanticSummary.data(raw)
        fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
        val resource = execution?.get("resource_context") as? JsonObject
        val owner = data.text("owner").ifBlank { resource?.text("owner").orEmpty() }
        val repository = data.text("repo").ifBlank { resource?.text("repo").orEmpty() }
        val commit = data.text("commit_sha")
        val tree = data.text("tree_sha")
        if (owner.isBlank() || repository.isBlank() || GitHubInventoryQuery.commitSha(data["commit_sha"]) == null || GitHubInventoryQuery.commitSha(data["tree_sha"]) == null) return null
        if (resource != null && listOf("owner" to owner, "repo" to repository).any { (key, value) -> resource.text(key).let { it.isNotBlank() && !it.equals(value, true) } }) return null
        val snapshot = data["snapshot"] as? JsonObject
        val scope = listOf("accountId", "connectionUid", "conversationId", "taskId").map { snapshot?.get(it) }
        return "resolved|${tool.substringAfter("__", "")}|${owner.lowercase(Locale.ROOT)}/${repository.lowercase(Locale.ROOT)}|$scope|${data.text("persistent_scope")}|${data.text("ref")}|${commit.lowercase(Locale.ROOT)}|${tree.lowercase(Locale.ROOT)}"
    }

    fun key(tool: String, args: JsonObject, execution: JsonObject?, payload: () -> JsonObject?): String? {
        if ("view_cursor" in args ||
            execution?.get("schema") != JsonPrimitive("github.dispatch.v1") ||
            execution["phase"] != JsonPrimitive("OBSERVED") ||
            execution["requires_reconciliation"] == JsonPrimitive(true) ||
            execution["parent_result_successful"] == JsonPrimitive(false)
        ) {
            return null
        }
        val family = tool.githubOperationFamily()
        val requested = (args["action"] as? JsonPrimitive)?.content.orEmpty()
        val action = when (family) {
            "github_issue" -> when (requested) {
                "" -> if ("issue_number" in args) "context" else "list"
                "list", "list_issues" -> "list"
                "context", "issue_context" -> "context"
                else -> return null
            }
            "github_pr" -> when (requested) {
                "list", "list_pull_requests" -> "list"
                "" -> if ("pull_number" in args) "context" else "list"
                "context", "pr_context" -> "context"
                else -> return null
            }
            "github_context" -> when (requested) {
                "branches", "list_branches" -> "branches"
                "branch", "branch_context" -> "branch"
                else -> return null
            }
            else -> return null
        }
        val resource = execution["resource_context"] as? JsonObject ?: return null
        val scope = listOf("owner", "repo").associateWith { field ->
            val value = (resource[field] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: return null
            if (field in args && (args[field] as? JsonPrimitive)?.content?.equals(value, true) != true) return null
            JsonPrimitive(value.lowercase(Locale.ROOT))
        }
        val data = GitHubSemanticSummary.data(payload() ?: return null)
        val listing = action == "list" || action == "branches"
        val rows = if (family == "github_pr") "pull_requests" else "items"
        val numbers = when {
            listing -> {
                if (family == "github_issue" && data["resource_type"] != JsonPrimitive("issue")) return null
                val entries = data[rows] as? JsonArray ?: return null
                entries.filterIsInstance<JsonObject>().mapNotNull { it["number"] }.toSet()
            }
            action == "branch" -> {
                if (data["branch"] == null || GitHubInventoryQuery.commitSha(data["observed_head_sha"]) == null) return null
                emptySet()
            }
            else -> {
                val issue = family == "github_issue"
                val selector = if (issue) "issue_number" else "pull_number"
                val row = data[if (issue) "issue" else "pull_request"] as? JsonObject
                val number = (row?.get("number") ?: data[selector]) as? JsonPrimitive ?: return null
                if (number.isString ||
                    (number.intOrNull ?: 0) < 1 ||
                    args[selector] != number ||
                    selector in resource &&
                    resource[selector] != number
                ) {
                    return null
                }
                setOf(number)
            }
        }
        val scoped = JsonObject(args + scope + ("action" to JsonPrimitive(action)))
        val query = if (listing) {
            GitHubInventoryQuery.arguments(tool, scoped) - setOf("per_page", "sort", "direction")
        } else {
            scoped - setOf("verify_live", "response_detail")
        }
        val facts = data.toMutableMap()
        if (listing) {
            facts.remove("per_page")
            facts.remove("pagination_checkpoint_state")
            (facts["pagination_progress"] as? JsonObject)?.let { progress ->
                facts["pagination_progress"] = JsonObject(progress - setOf("operation_id", "query_id", "continuation_expiry", "continuation_expiry_scope"))
            }
        }
        if (action == "branch") facts.remove("observed_at")
        if (family == "github_issue") {
            // The next request's freshness preference is not a new comment or timeline event.
            for (field in listOf("comments_continuation", "history_continuation")) {
                (facts[field] as? JsonObject)?.let { facts[field] = JsonObject(it - "verify_live") }
            }
            (facts["retained_issue_inventory"] as? JsonObject)?.let { inventory ->
                val retained = inventory.toMutableMap()
                retained.remove("last_complete_scan_received_at_ms")
                for (field in listOf("added_issue_numbers", "changed_issue_numbers")) {
                    val delta = retained[field] as? JsonArray ?: continue
                    val offPage = delta.filterNot { it in numbers }
                    if (offPage.isEmpty()) retained.remove(field) else retained[field] = JsonArray(offPage)
                }
                if (retained.isEmpty()) facts.remove("retained_issue_inventory") else facts["retained_issue_inventory"] = JsonObject(retained)
            }
        }
        fun digest(value: JsonObject) = GitHubEvidenceBook.digest(GitHubExecutionJournal.canonical(value).toString())
        return listOf(family, tool.substringAfter("__", ""), digest(JsonObject(query)), digest(JsonObject(facts))).joinToString("|")
    }
}

/** The visible receipt window may shrink between checks. Reappearing facts cannot fund another correction. */
internal class GitHubCorrectionProgress {
    private val seen = hashSetOf<String>()

    fun advances(keys: Set<String>): Boolean = seen.size < LIMIT && keys.any { it !in seen }

    fun remember(keys: Set<String>) {
        for (key in keys) {
            if (seen.size >= LIMIT) break
            seen.add(key)
        }
    }

    private companion object {
        const val LIMIT = 4096
    }
}
