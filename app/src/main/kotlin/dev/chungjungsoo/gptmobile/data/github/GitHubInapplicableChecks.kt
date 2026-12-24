package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Checks that a read-only suite cannot answer because this repository has none of the resource.
 *
 * A complete live inventory must prove that the repository has none of the resource. A failed,
 * filtered, cached or partial inventory proves nothing, so the check stays required. The report
 * keeps each excluded check and its reason. An exclusion never counts as a pass. A check that
 * needs another connection, such as a Gateway, is not inapplicable and stays required.
 */
internal object GitHubInapplicableChecks {
    private data class Dependency(val inventory: Pair<String, String>, val rows: String, val actions: Set<String>, val code: String)

    private val issueReads = setOf("headers", "context", "comments", "history", "dependencies", "dependents")
    private val pullReads = setOf("headers", "context", "comments", "reviews", "threads", "agent_merge_status")
    private val dependencies = listOf(
        Dependency("github_issue" to "milestones", "items", setOf("milestone"), "EXCLUDED_REPOSITORY_HAS_NO_MILESTONES"),
        Dependency("github_issue" to "list", "items", issueReads, "EXCLUDED_REPOSITORY_HAS_NO_ISSUES"),
        Dependency("github_pr" to "list", "pull_requests", pullReads, "EXCLUDED_REPOSITORY_HAS_NO_PULL_REQUESTS"),
        Dependency("github_pr" to "copilot_tasks", "tasks", setOf("copilot_task_status"), "EXCLUDED_REPOSITORY_HAS_NO_COPILOT_TASKS")
    )
    private val stateful = setOf("milestones", "list")
    private val controls = setOf("action", "state", "per_page", "page", "verify_live", "owner", "repo", "sort", "direction")

    fun exclusion(tool: String, action: String, observations: List<JsonObject>): String? {
        val dependency = dependencies.firstOrNull { it.inventory.first == tool && action in it.actions } ?: return null
        val selected = GitHubSelfTestPrerequisites.selected(observations)?.receipts ?: return null
        val inventory = selected.lastOrNull { receipt ->
            receipt.text("tool").githubOperationFamily() == dependency.inventory.first &&
                (receipt["arguments"] as? JsonObject)?.text("action") == dependency.inventory.second
        } ?: return null
        return dependency.code.takeIf { empty(inventory, dependency) }
    }

    fun explain(code: String): String? = when (code) {
        "EXCLUDED_REPOSITORY_HAS_NO_MILESTONES" -> "The repository has no milestones. The complete milestone inventory returned no rows."
        "EXCLUDED_REPOSITORY_HAS_NO_ISSUES" -> "The repository has no issues. The complete issue inventory returned no rows."
        "EXCLUDED_REPOSITORY_HAS_NO_PULL_REQUESTS" -> "The repository has no pull requests. The complete pull request inventory returned no rows."
        "EXCLUDED_REPOSITORY_HAS_NO_COPILOT_TASKS" -> "The repository has no Copilot tasks. The complete task inventory returned no rows."
        else -> null
    }

    private fun empty(receipt: JsonObject, dependency: Dependency): Boolean {
        val arguments = receipt["arguments"] as? JsonObject ?: return false
        val page = arguments["page"] as? JsonPrimitive
        if (receipt["trusted"] != JsonPrimitive(true) ||
            receipt["success"] != JsonPrimitive(true) ||
            receipt["verification_eligible"] == JsonPrimitive(false) ||
            receipt["repository_role"] == JsonPrimitive("READ_SOURCE") ||
            GitHubEvidenceOrigin.of(receipt) != "LIVE" ||
            arguments.keys.any { it !in controls } ||
            page != null &&
            page.longOrNull != 1L ||
            dependency.inventory.second in stateful &&
            arguments.text("state") != "all"
        ) {
            return false
        }
        val data = GitHubInventoryObservation.planningRoot(receipt) ?: return false
        return (data[dependency.rows] as? JsonArray)?.isEmpty() == true &&
            data["complete"] == JsonPrimitive(true) &&
            data["has_more"] == JsonPrimitive(false)
    }

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
