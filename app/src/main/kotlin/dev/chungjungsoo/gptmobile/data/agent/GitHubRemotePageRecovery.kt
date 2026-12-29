package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery
import dev.chungjungsoo.gptmobile.data.github.GitHubPullFileInventory
import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Native read proof shared by missing-page recovery and bounded acquisition progress. */
internal object GitHubRemotePageRecovery {
    internal data class Observation(val query: JsonObject, val pages: Set<Int>, val records: Int, val correction: JsonObject, val remotePage: Int)

    fun correction(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? = observation(call, result)?.correction

    /**
     * Runs of one push share their time, so their order can differ between two pages: one run appears twice and another
     * one never. The native tool then issues a read of the whole list as one page. Nothing but that exact read is accepted.
     */
    fun overlapRefresh(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? {
        if (call.name.githubOperationFamily() != "github_ci" ||
            call.arguments["action"] != JsonPrimitive("runs") ||
            !result.isError ||
            result.errorCode != "GITHUB_PAGINATION_INCOMPLETE" ||
            !result.dispatched ||
            result.sharedResult ||
            call.callId != result.callId ||
            result.toolCallBudgetExhausted ||
            result.outputBudgetExhausted ||
            result.combinedWorkBudgetExhausted ||
            "view_cursor" in call.arguments
        ) {
            return null
        }
        val receipt = result.executionReceipt ?: return null
        val raw = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject ?: return null
        val data = GitHubSemanticSummary.data(raw)
        val progress = data["pagination_progress"] as? JsonObject ?: return null
        val resource = receipt["resource_context"] as? JsonObject ?: return null
        val total = progress.number("reported_total")?.takeIf { it in 2..100 } ?: return null
        if (receipt["schema"] != JsonPrimitive("github.dispatch.v1") ||
            receipt["phase"] != JsonPrimitive("OBSERVED") ||
            receipt["parent_result_successful"] != JsonPrimitive(true) ||
            receipt["requires_reconciliation"] == JsonPrimitive(true) ||
            receipt["pagination_progress"] != progress ||
            progress["complete"] != JsonPrimitive(false) ||
            progress["contiguous_from_first_page"] != JsonPrimitive(true) ||
            progress.number("remote_page")?.let { it >= 2 && it == call.arguments.number("page") } != true ||
            progress.number("unique_records_observed")?.let { it in 1 until total } != true ||
            progress.number("duplicate_records_on_page")?.let { it >= 1 } != true ||
            listOf("owner", "repo").any { call.arguments.text(it)?.equals(resource.text(it), ignoreCase = true) == false }
        ) {
            return null
        }
        val expected = JsonObject(call.arguments + mapOf("page" to JsonPrimitive(1), "per_page" to JsonPrimitive(100), "verify_live" to JsonPrimitive(true)))
        return (data["correction_call"] as? JsonObject)?.takeIf { it["tool"] == JsonPrimitive(call.name) && it["arguments"] == expected }
    }

    /**
     * Expiration is a local rejection, not a remote observation or proof of coverage.
     * Only the native facade's exact issued restart may re-enter normal admission.
     */
    fun expiredRestart(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? {
        if (!result.isError ||
            result.errorCode != "GITHUB_PAGINATION_INCOMPLETE" ||
            result.dispatched ||
            result.sharedResult ||
            call.callId != result.callId ||
            result.toolCallBudgetExhausted ||
            result.outputBudgetExhausted ||
            result.combinedWorkBudgetExhausted ||
            call.arguments.number("page")?.let { it in 2..1000 } != true ||
            listOf("view_cursor", "index_cursor", "cursor", "next_cursor").any { it in call.arguments }
        ) {
            return null
        }
        val receipt = result.executionReceipt ?: return null
        val opaqueIssue = "after" in call.arguments
        if (opaqueIssue) {
            val token = call.arguments.text("after")?.takeIf { it.isNotBlank() && it.length <= 4096 } ?: return null
            if (call.name.githubOperationFamily() != "github_issue" ||
                call.arguments["action"] != JsonPrimitive("list") ||
                receipt["schema"] != JsonPrimitive("github.pagination-restart.v2") ||
                receipt["issued_cursor_sha256"] != JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(token))
            ) {
                return null
            }
        } else if (receipt["schema"] != JsonPrimitive("github.pagination-restart.v1")) {
            return null
        }
        val expected = JsonObject((call.arguments - "after") + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
        if (receipt["call_id"] != JsonPrimitive(call.callId) ||
            receipt["tool"] != JsonPrimitive(call.name) ||
            receipt["reason"] != JsonPrimitive("PAGINATION_CHECKPOINT_EXPIRED") ||
            receipt["dispatched"] != JsonPrimitive(false) ||
            receipt["source_arguments"] != call.arguments ||
            receipt["restart_arguments"] != expected ||
            !dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(call.name, expected)
        ) {
            return null
        }
        return expected
    }

    fun coverage(call: ProviderEvent.ToolCall, result: AgentToolResult): Pair<String, Int>? =
        observation(call, result)?.let { it.query.toString() to it.records }

    fun observation(call: ProviderEvent.ToolCall, result: AgentToolResult): Observation? {
        if (!result.isError ||
            result.errorCode != "GITHUB_PAGINATION_INCOMPLETE" ||
            !result.dispatched ||
            result.sharedResult ||
            call.callId != result.callId ||
            result.toolCallBudgetExhausted ||
            result.outputBudgetExhausted ||
            result.combinedWorkBudgetExhausted ||
            "view_cursor" in call.arguments
        ) {
            return null
        }
        // The facade adds coverage to the native dispatch receipt. Provider prose,
        // MCP payload fields, cached copies and unanswered reads are not this proof.
        val receipt = result.executionReceipt ?: return null
        if (receipt["schema"] != JsonPrimitive("github.dispatch.v1") ||
            receipt["phase"] != JsonPrimitive("OBSERVED") ||
            receipt["parent_result_successful"] != JsonPrimitive(true) ||
            listOf("call_id", "saved_view_source_call_id").any { it in receipt && receipt[it] != JsonPrimitive(call.callId) } ||
            receipt.number("read_response_observations")?.let { it > 0 } != true
        ) {
            return null
        }
        val raw = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject ?: return null
        val data = GitHubSemanticSummary.data(raw)
        val progress = data["pagination_progress"] as? JsonObject ?: return null
        if (receipt["pagination_progress"] != progress ||
            progress["schema"] != JsonPrimitive("github.pagination-progress.v1") ||
            progress["complete"] != JsonPrimitive(false) ||
            progress["upstream_changed_during_traversal"] == JsonPrimitive(true) ||
            progress["acceptance_status"] != JsonPrimitive("NOT_MEASURED")
        ) {
            return null
        }
        val page = progress.number("remote_page")?.takeIf { it in 1..1000 } ?: return null
        val requestedPage = if ("page" in call.arguments) call.arguments.number("page") ?: return null else 1
        if (page != requestedPage) return null
        val gap = progress.number("first_unobserved_page")?.takeIf { it in 1..1000 && it != page } ?: return null
        val pages = progress["remote_pages_observed"] as? JsonArray ?: return null
        if (pages.size !in 1..1000) return null
        val numbers = pages.map { (it as? JsonPrimitive)?.takeUnless { number -> number.isString }?.intOrNull?.takeIf { number -> number in 1..1000 } ?: return null }.toSet()
        val records = progress.number("unique_records_observed")?.takeIf { it in 1..100_000 } ?: return null
        val total = progress.number("reported_total")
        if ("reported_total" in progress && (total == null || total < records)) return null
        if (numbers.size != pages.size ||
            page !in numbers ||
            gap in numbers ||
            progress.number("upstream_rows_returned")?.let { it in 1..100 && it <= records } != true
        ) {
            return null
        }
        val resource = receipt["resource_context"] as? JsonObject ?: return null
        if ("page" in resource && resource.number("page") != page) return null
        val scope = buildJsonObject {
            for (field in listOf("owner", "repo")) {
                val value = resource.text(field)?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return null
                if (call.arguments.text(field)?.equals(value, ignoreCase = true) == false) return null
                put(field, value.lowercase(java.util.Locale.ROOT))
            }
        }
        val arguments = JsonObject(call.arguments + scope)
        val family = call.name.githubOperationFamily()
        val action = arguments.text("action") ?: if (family == "github_pr" && "action" !in arguments && arguments.number("pull_number")?.let { it > 0 } == true) "context" else null
        val expected = when (family to action) {
            "github_ci" to "workflows", "github_ci" to "runs",
            "github_ci" to "jobs", "github_ci" to "artifacts" -> ciGap(call, receipt, resource, data, gap)
            "github_pr" to "context" -> GitHubPullFileInventory.recoveryArguments(call.arguments, data, JsonPrimitive(gap))
            "github_pr" to "list" -> JsonObject(call.arguments + ("page" to JsonPrimitive(gap)))
            "github_pr" to "comments", "github_pr" to "reviews",
            "github_issue" to "comments", "github_issue" to "history" -> {
                val field = if (family == "github_pr") "pull_number" else "issue_number"
                val number = arguments.number(field)?.takeIf { it > 0 } ?: return null
                if (resource.number(field) != number) return null
                JsonObject(call.arguments + ("page" to JsonPrimitive(gap)))
            }
            "github_issue" to "list" -> {
                // Issue inventories use opaque cursors. Only page one can be
                // restarted without a native-issued cursor for the missing page.
                if (gap != 1) return null
                JsonObject((call.arguments - "after") + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
            }
            "github_context" to "commits" -> {
                val pinned = GitHubInventoryQuery.commitSha(data["commit_sha"]) ?: return null
                if (listOf("commit_sha", "ref", "branch").mapNotNull { GitHubInventoryQuery.commitSha(arguments[it]) }.any { it != pinned }) return null
                if (!resource.matchesRevisions(listOf("commit_sha", "head_sha", "expected_head_sha"), pinned)) return null
                for (field in listOf("ref", "branch")) {
                    if (field !in resource) continue
                    val selector = resource.text(field)?.takeIf { it.isNotBlank() } ?: return null
                    val revision = GitHubInventoryQuery.commitSha(JsonPrimitive(selector))
                    if (revision != null && revision != pinned || arguments[field]?.let { it != resource[field] } == true) return null
                }
                JsonObject(call.arguments + mapOf("page" to JsonPrimitive(gap), "ref" to pinned, "commit_sha" to pinned))
            }
            else -> null
        } ?: return null
        val correction = data["correction_call"] as? JsonObject ?: return null
        if (correction["tool"] != JsonPrimitive(call.name) || correction["arguments"] != expected) return null
        val pageSize = expected.number("per_page") ?: when (family to action) {
            "github_pr" to "list" -> 20
            "github_ci" to "runs" -> 100
            else -> 30
        }
        if (pageSize !in 1..100 || "per_page" in resource && resource.number("per_page") != pageSize) return null
        val query = if (family == "github_pr" && action == "context") {
            val coverage = data["changed_file_coverage"] as? JsonObject ?: return null
            val expectedTotal = data.number("files_total")?.takeIf { it in 1..GitHubPullFileInventory.REST_LIMIT } ?: return null
            if (total != expectedTotal ||
                coverage.number("expected") != total ||
                coverage.number("observed_unique") != records ||
                coverage.number("missing") != total - records ||
                coverage["complete"] != JsonPrimitive(false) ||
                coverage["remote_pages_observed"] != pages ||
                !resource.matchesRevisions(listOf("expected_head_sha", "head_sha"), expected.getValue("expected_head_sha")) ||
                (
                    "commit_sha" in resource &&
                        (
                            GitHubInventoryQuery.commitSha(resource["commit_sha"]) == null ||
                                arguments["commit_sha"]?.let { GitHubInventoryQuery.commitSha(it) != GitHubInventoryQuery.commitSha(resource["commit_sha"]) } == true
                            )
                    ) ||
                !resource.matchesRevisions(listOf("expected_base_sha", "base_sha"), expected.getValue("expected_base_sha"))
            ) {
                return null
            }
            buildJsonObject {
                scope.forEach { (key, value) -> put(key, value) }
                put("action", "context")
                put("pull_number", arguments["pull_number"] ?: return null)
                put("head_sha", expected.getValue("expected_head_sha"))
                put("base_sha", expected.getValue("expected_base_sha"))
                put("per_page", expected.getValue("per_page"))
                put("files_total", expectedTotal)
            }
        } else {
            GitHubInventoryQuery.arguments(call.name, arguments, data["commit_sha"])
        }
        val key = buildJsonObject {
            put("tool", call.name)
            put("query", query)
        }
        return Observation(key, numbers, records, correction, page)
    }

    /** Reconstruct only the missing numbered page of the same native CI inventory. */
    private fun ciGap(call: ProviderEvent.ToolCall, receipt: JsonObject, resource: JsonObject, data: JsonObject, gap: Int): JsonObject? {
        if (receipt["mutation_requests"] != JsonPrimitive(0) || receipt["requires_reconciliation"] == JsonPrimitive(true)) return null
        val resolved = receipt["resolved_arguments"] as? JsonObject ?: return null
        val source = call.arguments
        if ("job_id" in source || "index_cursor" in source || ("owner" in source) != ("repo" in source)) return null
        // Native normalization binds an omitted repository to the authorized selection.
        // Reconstruct it from the receipt, never from the correction supplied in the body.
        val repository = resolved.filterKeys { it in setOf("owner", "repo") }
        if (repository.size != 2 || repository.keys.any { resolved.text(it)?.equals(resource.text(it), ignoreCase = true) != true }) return null
        val bound = if ("owner" in source) source else JsonObject(source + repository)
        val native = GitHubOperationTool.nativeArguments(call.name, JsonObject(bound - "response_detail")) ?: return null
        if (native != resolved || data["page"] != native["page"] || data["pagination_inconsistent"] == JsonPrimitive(true)) return null
        val selectors = listOf("branch", "ref", "commit_sha", "head_sha", "expected_head_sha", "workflow_id", "run_id", "run_attempt", "job_id")
        if (selectors.any { resource[it] != native[it] }) return null
        if ("commit_sha" in native && "head_sha" in native && native["commit_sha"] != native["head_sha"]) return null
        val collection = when (native.text("action")) {
            "list_workflow_runs" -> "workflow_runs"
            "list_workflows" -> "workflows"
            "list_workflow_jobs" -> "jobs"
            "list_workflow_artifacts" -> "artifacts"
            else -> return null
        }
        val size = native.number("per_page") ?: if (collection == "workflow_runs") 100 else 30
        if (data.number("per_page") != size || data[collection] !is JsonArray) return null
        if (collection == "jobs" || collection == "artifacts") {
            if ("run_id" !in native || "run_attempt" !in native || "expected_head_sha" !in native) return null
        }
        return JsonObject(bound + ("page" to JsonPrimitive(gap)))
    }

    private fun JsonObject.number(key: String): Int? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.matchesRevisions(fields: List<String>, expected: kotlinx.serialization.json.JsonElement): Boolean =
        fields.all { it !in this || GitHubInventoryQuery.commitSha(get(it))?.let { actual -> actual == GitHubInventoryQuery.commitSha(expected) } == true }
}
