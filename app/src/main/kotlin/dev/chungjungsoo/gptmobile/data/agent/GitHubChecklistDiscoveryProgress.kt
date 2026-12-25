package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontier
import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** An explicit tool checklist owes catalog coverage, without turning discovery into source evidence. */
internal class GitHubChecklistDiscoveryProgress(task: String) {
    private val required = GitHubTestChecklist.integration(task)
    private var inventoryVersion: String? = null
    private var inventoryCount: Int? = null
    private var nextPage: JsonObject? = null
    private val inventoryNames = linkedSetOf<String>()
    private val acquiredSchemas = linkedSetOf<Pair<String, String>>()
    private val completedSearchAliases = mutableSetOf<String>()

    fun advances(call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean {
        if (!required || result.isError || result.sharedResult || result.callId != call.callId) return false
        val data = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject ?: return false
        if (call.name != ProgressiveToolCatalog.NAME) return completedAlias(call, result, GitHubSemanticSummary.data(data))
        if (data["authorized_inventory"] is JsonArray) return directory(call, data)
        val requested = (call.arguments["names"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content } ?: return false
        if (requested.isEmpty() || requested.size > 12 || data["wire_context_budget_enforced"] != JsonPrimitive(true)) return false
        val action = call.arguments.text("action")
        val selections = data["selected_actions"] as? JsonObject
        val available = (data["available_next_round"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { it.text("name") }.toSet()
        // One allowance per exact requested tool/action. Re-advertising or changing
        // descriptions cannot replenish it; actual dispatch still needs round admission.
        var advanced = false
        for (name in requested) {
            if (name in available && (action.isBlank() || selections?.get(name) == JsonPrimitive(action)) && acquiredSchemas.size < MAX_SCHEMAS) {
                if (acquiredSchemas.add(name to action)) advanced = true
            }
        }
        return advanced
    }

    // The self-test deliberately exercises both aliases on one pinned path. A cache hit
    // can finish that schema handoff once, without renewing the source-progress budget.
    private fun completedAlias(call: ProviderEvent.ToolCall, result: AgentToolResult, data: JsonObject): Boolean {
        val args = call.arguments
        val action = args.text("action")
        if (call.name.githubOperationFamily() != "github_search" ||
            !call.callId.startsWith("checklist-") ||
            action !in setOf("search_repository", "search_code") ||
            action in completedSearchAliases ||
            (call.name to action) !in acquiredSchemas ||
            args["mode"] != JsonPrimitive("paths") ||
            args["verify_live"] == JsonPrimitive(true) ||
            args["query"] != args["path_suffix"] ||
            "index_cursor" in args ||
            "search_id" in args ||
            result.dispatched ||
            result.toolCallBudgetExhausted ||
            result.outputBudgetExhausted ||
            result.combinedWorkBudgetExhausted
        ) {
            return false
        }
        val receipt = result.executionReceipt ?: return false
        val trace = receipt["tool_trace"] as? JsonObject ?: return false
        val resource = receipt["resource_context"] as? JsonObject ?: return false
        if (receipt.text("schema") != "github.dispatch.v1" ||
            receipt.text("phase") != "LOCAL_OR_REPLAYED" ||
            receipt.text("model_tool_name") != call.name ||
            receipt["parent_result_successful"] != JsonPrimitive(true) ||
            receipt.text("read_source") != "RETAINED" ||
            (receipt.number("cached_read_observations") ?: 0) < 1 ||
            receipt.number("mutation_requests") != 0 ||
            receipt["requires_reconciliation"] != JsonPrimitive(false) ||
            trace.text("schema") != "github.trace.v1" ||
            trace.text("call_id") != call.callId ||
            trace.text("tool") != "github_search" ||
            trace.text("action") != action ||
            trace["success"] != JsonPrimitive(true) ||
            trace["reused_receipt"] != JsonPrimitive(false) ||
            listOf("owner", "repo").any { resource.text(it).isBlank() || it in args && !resource.text(it).equals(args.text(it), true) }
        ) {
            return false
        }
        val frontier = GitHubSearchFrontier.capture(call.name, args, data, emptyList()) ?: return false
        if (frontier != receipt["search_frontier"] ||
            frontier["complete"] != JsonPrimitive(true) ||
            frontier["has_more"] != JsonPrimitive(false) ||
            frontier.number("interval_start") != 0 ||
            frontier["interval_end"] != frontier["total_candidate_files"] ||
            args["commit_sha"] != resource["commit_sha"] ||
            args["commit_sha"] != frontier["commit_sha"] ||
            (data["items"] as? JsonArray).orEmpty().none { (it as? JsonObject)?.get("path") == args["query"] }
        ) {
            return false
        }
        return completedSearchAliases.add(action)
    }

    private fun directory(call: ProviderEvent.ToolCall, data: JsonObject): Boolean {
        val inventory = data["authorized_inventory"] as JsonArray
        val entries = inventory.filterIsInstance<JsonObject>()
        val names = entries.map { it.text("name") }
        val version = data.text("inventory_version")
        val total = data.number("authorized_tool_count") ?: return false
        val offset = data.number("inventory_offset") ?: return false
        val end = offset.toLong() + names.size
        if (!version.matches(Regex("[a-fA-F0-9]{64}")) ||
            data["contract_version"] != JsonPrimitive(1) ||
            data["permissions_changed"] != JsonPrimitive(false) ||
            total < 0 ||
            offset < 0 ||
            end > total ||
            data.number("returned") != names.size ||
            entries.size != inventory.size ||
            names.isEmpty() ||
            names.size > 256 ||
            names.any(String::isBlank) ||
            names.distinct().size != names.size ||
            names.any { it in inventoryNames } ||
            inventoryNames.size + names.size > MAX_INVENTORY_NAMES
        ) {
            return false
        }
        if (inventoryVersion == null) {
            if (offset != 0 || call.arguments.isNotEmpty() && call.arguments != JsonObject(mapOf("catalog_only" to JsonPrimitive(true)))) return false
        } else if (version != inventoryVersion || total != inventoryCount || call.arguments != nextPage || offset != inventoryNames.size) {
            return false
        }
        val continuation = data["continuation_call"] as? JsonObject
        val arguments = continuation?.get("arguments") as? JsonObject
        if (data["has_more"] == JsonPrimitive(true)) {
            if (end >= total ||
                continuation?.text("tool") != ProgressiveToolCatalog.NAME ||
                arguments?.keys != setOf("inventory_cursor", "inventory_version") ||
                arguments.number("inventory_cursor")?.toLong() != end ||
                arguments.text("inventory_version") != version
            ) {
                return false
            }
        } else if (data["has_more"] != JsonPrimitive(false) || end != total.toLong() || continuation != null) {
            return false
        }
        inventoryVersion = version
        inventoryCount = total
        inventoryNames += names
        nextPage = arguments
        return true
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull

    private companion object {
        const val MAX_SCHEMAS = 256
        const val MAX_INVENTORY_NAMES = 4096
    }
}
