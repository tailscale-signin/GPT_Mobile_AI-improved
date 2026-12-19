package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Newly observed typed identifiers can unlock reads even when no capability passes yet. */
internal class GitHubReadPrerequisiteProgress(task: String) {
    private val active = GitHubTestChecklist.integration(task)
    private val resolved = linkedSetOf<String>()

    fun advances(call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean {
        if (!active || result.isError || result.sharedResult || !result.dispatched || call.callId != result.callId || result.toolCallBudgetExhausted || result.outputBudgetExhausted || result.combinedWorkBudgetExhausted) return false
        val receipt = result.executionReceipt ?: return false
        if (receipt.text("schema") != "github.dispatch.v1" ||
            receipt.text("phase") != "OBSERVED" ||
            receipt["parent_result_successful"] != JsonPrimitive(true) ||
            listOf("call_id", "saved_view_source_call_id").any { it in receipt && receipt[it] != JsonPrimitive(call.callId) } ||
            receipt.number("read_response_observations")?.let { it > 0 } != true ||
            receipt.number("mutation_requests") != 0L
        ) {
            return false
        }
        val resource = receipt["resource_context"] as? JsonObject ?: return false
        val repository = listOf("owner", "repo").map { field ->
            val value = resource.text(field).takeIf(String::isNotBlank) ?: return false
            if (call.arguments.text(field).let { it.isNotEmpty() && !it.equals(value, true) }) return false
            value.lowercase(java.util.Locale.ROOT)
        }
        val raw = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject ?: return false
        val data = GitHubSemanticSummary.data(raw)
        val family = call.name.githubOperationFamily()
        val action = call.arguments.text("action")
        val fields = when (family to action) {
            "github_pr" to "list" -> listOf("pull_requests", "items")
            "github_issue" to "list" -> listOf("issues", "items")
            "github_ci" to "runs" -> listOf("workflow_runs", "items")
            "github_ci" to "workflows" -> listOf("workflows", "items")
            "github_ci" to "jobs" -> listOf("jobs", "items")
            "github_release" to "list" -> listOf("releases", "items")
            "github_release" to "tags" -> listOf("tags", "items")
            else -> return false
        }
        val head = if (family == "github_ci" && action == "runs") {
            // The scoped CI runs contract pins head_sha, whereas status and
            // older receipt producers use commit_sha. Accept either spelling
            // only when all supplied revision identities agree.
            val heads = listOfNotNull(
                call.arguments["head_sha"],
                call.arguments["commit_sha"],
                call.arguments["expected_head_sha"],
                resource["head_sha"],
                resource["commit_sha"],
                data["head_sha"],
                data["commit_sha"]
            ).map { value ->
                (value as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[a-fA-F0-9]{40}")) }
                    ?.content?.lowercase(java.util.Locale.ROOT) ?: return false
            }.distinct()
            JsonPrimitive(heads.singleOrNull() ?: return false)
        } else {
            call.arguments["commit_sha"] ?: resource["commit_sha"] ?: data["commit_sha"]
        }
        var advanced = false
        for (row in fields.firstNotNullOfOrNull { data[it] as? JsonArray }.orEmpty().filterIsInstance<JsonObject>().take(100)) {
            if (family == "github_issue" && "pull_request" in row) continue
            if (family == "github_ci" &&
                action == "runs" &&
                !row.text("head_sha").equals((head as? JsonPrimitive)?.content.orEmpty(), ignoreCase = true)
            ) {
                continue
            }
            val id = if (action == "tags") {
                row.text("name").takeIf { it.length in 1..255 }
            } else {
                row.number(if (family in setOf("github_pr", "github_issue")) "number" else "id")?.takeIf { it > 0 }?.toString()
            } ?: continue
            val state = if (family == "github_ci" && action in setOf("runs", "jobs")) listOf(row["status"], row["conclusion"], row["run_attempt"]) else emptyList()
            if (resolved.size < 256 && resolved.add("$repository|$head|$family|$action|$id|$state")) advanced = true
        }
        return advanced
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.longOrNull
}
