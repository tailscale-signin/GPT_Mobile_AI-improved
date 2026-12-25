package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Checklist transport coverage may advance even when it supplies no new source code. */
internal class GitHubChecklistReadProgress(task: String) {
    private val required = GitHubTestChecklist.integration(task)
    private val identityFields = setOf(
        "commit_sha", "base_sha", "head_sha", "expected_head_sha", "expected_base_sha", "workflow_id", "run_id", "run_attempt",
        "job_id", "pull_number", "issue_number", "milestone_number", "release_id", "tag_name", "path", "ref", "branch"
    )
    private val operations = linkedSetOf<String>()
    private val pages = linkedMapOf<String, Pair<Set<Int>, Int>>()

    fun advances(call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean {
        if (!required ||
            result.isError ||
            result.sharedResult ||
            !result.dispatched ||
            call.callId != result.callId ||
            result.toolCallBudgetExhausted ||
            result.outputBudgetExhausted ||
            result.combinedWorkBudgetExhausted ||
            "view_cursor" in call.arguments
        ) {
            return false
        }
        val family = call.name.githubOperationFamily()
        if (family !in setOf("github_context", "github_ci", "github_pr", "github_issue", "github_release", "github_search", "github_read")) return false
        val receipt = result.executionReceipt ?: return false
        if (receipt["schema"] != JsonPrimitive("github.dispatch.v1") ||
            receipt["phase"] != JsonPrimitive("OBSERVED") ||
            receipt["parent_result_successful"] != JsonPrimitive(true) ||
            listOf("call_id", "saved_view_source_call_id").any { it in receipt && receipt[it] != JsonPrimitive(call.callId) } ||
            receipt.number("read_response_observations")?.let { it > 0 } != true ||
            receipt.number("mutation_requests") != 0 ||
            receipt["requires_reconciliation"] == JsonPrimitive(true) ||
            listOf("accepted_mutations", "rejected_mutations", "unknown_mutations").any { it in receipt && receipt.number(it) != 0 }
        ) {
            return false
        }
        val resource = receipt["resource_context"] as? JsonObject ?: return false
        val scope = listOf("owner", "repo").map { field ->
            val value = (resource[field] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: return false
            if ((call.arguments[field] as? JsonPrimitive)?.content?.equals(value, true) == false) return false
            value.lowercase(java.util.Locale.ROOT)
        }
        val action = (call.arguments["action"] as? JsonPrimitive)?.content.orEmpty()
        // Page sizes, timestamps and changed response hashes cannot create new capability coverage.
        // Older receipts omit some selectors. A conflicting value is never a fresh observation.
        if (identityFields.any { it in call.arguments && it in resource && call.arguments[it] != resource[it] }) return false
        val selectors = call.arguments.filterKeys { it in identityFields }.toSortedMap()
        val key = "${call.name}|$scope|$action|$selectors"
        val raw = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject ?: return false
        val data = GitHubSemanticSummary.data(raw)
        val progress = data["pagination_progress"] as? JsonObject
        if (progress != null) {
            if (receipt["pagination_progress"] != progress ||
                progress["schema"] != JsonPrimitive("github.pagination-progress.v1") ||
                progress["upstream_changed_during_traversal"] == JsonPrimitive(true) ||
                progress["cursor_repeated"] == JsonPrimitive(true)
            ) {
                return false
            }
            val reportedPages = progress["remote_pages_observed"] as? JsonArray ?: return false
            if (reportedPages.size !in 1..512) return false
            val observed = reportedPages.map {
                (it as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull?.takeIf { number -> number in 1..1000 } ?: return false
            }.toSet()
            val count = progress.number("unique_records_observed")?.takeIf { it >= 0 } ?: return false
            val page = progress.number("remote_page") ?: return false
            val requestedPage = if ("page" in call.arguments) call.arguments.number("page") ?: return false else 1
            if (page != requestedPage || page !in observed || observed.size != reportedPages.size) return false
            if ("page" in resource && resource.number("page") != page) return false
            val previous = pages[key]
            // A replay of an already credited page cannot claim another page's
            // accumulated progress. Leave that observation available for its own receipt.
            if (previous != null && (page in previous.first || !observed.containsAll(previous.first) || count < previous.second)) return false
            if (previous != null && count == previous.second && progress["complete"] != JsonPrimitive(true)) return false
            if (pages.size >= 256 && key !in pages) return false
            pages[key] = observed to count
            operations += key
            return true
        }
        return operations.size < 256 && operations.add(key)
    }

    private fun JsonObject.number(key: String): Int? = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
}
