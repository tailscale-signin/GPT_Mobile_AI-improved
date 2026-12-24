package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Checks that a read-only suite cannot run here, although nothing is wrong.
 *
 * Either the repository has none of the resource, or the operation exists only on a Gateway and this
 * chat uses the phone's own map. A complete live inventory must prove the first. A failed, filtered,
 * cached or partial inventory proves nothing, so the check stays required. A completed read of the
 * phone map proves the second. A Gateway that is connected but fails is a failure, not an exclusion.
 *
 * The report names every excluded check and its reason. An exclusion never counts as a pass, and a
 * check that the request names stays required.
 */
internal object GitHubInapplicableChecks {
    const val GATEWAY_NOT_CONNECTED = "EXCLUDED_GATEWAY_NOT_CONNECTED"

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
        GATEWAY_NOT_CONNECTED -> "This check runs only on a Gateway. This chat uses the phone's own map, so the check was not run. Connect a Gateway for this repository and test again to include it."
        else -> null
    }

    /** One line per reason for the report. The names come from the suite, never from a repository. */
    fun summary(capabilities: List<JsonObject>): List<String> = capabilities
        .filter { it["required"] == JsonPrimitive(false) }
        .groupBy { it.text("exclusion_reason") }
        .mapNotNull { (code, rows) ->
            val names = rows.map { it.text("id").substringAfter(':') }.filter(String::isNotBlank).sorted()
            explain(code)?.let { "**Not run (${rows.size}):** ${names.joinToString(", ")}. $it" }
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
