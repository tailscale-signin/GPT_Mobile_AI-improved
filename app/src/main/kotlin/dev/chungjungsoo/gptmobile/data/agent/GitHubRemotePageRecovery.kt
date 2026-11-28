package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubPullFileInventory
import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** A missing-page receipt can advance coverage without becoming a successful or complete result. */
internal object GitHubRemotePageRecovery {
    fun correction(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? {
        if (!result.dispatched ||
            result.sharedResult ||
            result.errorCode != "GITHUB_PAGINATION_INCOMPLETE" ||
            result.executionReceipt?.get("schema") != JsonPrimitive("github.dispatch.v1") ||
            "view_cursor" in call.arguments
        ) {
            return null
        }
        val body = body(result) ?: return null
        val progress = body["pagination_progress"] as? JsonObject ?: return null
        val gap = (progress["first_unobserved_page"] as? JsonPrimitive)?.takeIf { !it.isString && it.intOrNull in 1..1000 } ?: return null
        if (progress["schema"] != JsonPrimitive("github.pagination-progress.v1") ||
            progress["complete"] != JsonPrimitive(false) ||
            progress["upstream_changed_during_traversal"] == JsonPrimitive(true) ||
            gap == call.arguments["page"]
        ) {
            return null
        }
        val recipe = body["correction_call"] as? JsonObject ?: return null
        if (recipe["tool"] != JsonPrimitive(call.name)) return null
        val expected = when (call.name.githubOperationFamily() to call.arguments.text("action")) {
            "github_pr" to "list" -> JsonObject(call.arguments + ("page" to gap))
            "github_pr" to "context" -> GitHubPullFileInventory.recoveryArguments(call.arguments, body, gap)
            "github_context" to "commits" -> {
                val head = body["commit_sha"] as? JsonPrimitive ?: return null
                if (!head.isString ||
                    !revision.matches(head.content) ||
                    listOf("commit_sha", "ref", "branch").mapNotNull { (call.arguments[it] as? JsonPrimitive)?.contentOrNull }
                        .any { revision.matches(it) && !it.equals(head.content, true) }
                ) {
                    return null
                }
                JsonObject(call.arguments + mapOf("page" to gap, "ref" to head, "commit_sha" to head))
            }
            else -> null
        } ?: return null
        return recipe.takeIf { it["arguments"] == expected }
    }

    fun coverage(call: ProviderEvent.ToolCall, result: AgentToolResult): Pair<String, Int>? {
        val recipe = correction(call, result) ?: return null
        val progress = body(result)?.get("pagination_progress") as? JsonObject ?: return null
        val count = (progress["unique_records_observed"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } ?: return null
        val arguments = recipe["arguments"] as? JsonObject ?: return null
        val query = JsonObject((arguments - setOf("page", "verify_live", "response_detail")).toSortedMap())
        return "${call.name}|$query" to count
    }

    private fun body(result: AgentToolResult): JsonObject? =
        ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value?.let { it as? JsonObject }?.let(GitHubSemanticSummary::data)

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private val revision = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")
}
