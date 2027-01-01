package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import dev.chungjungsoo.gptmobile.data.github.GitHubExecutionContinuation
import dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery
import dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontier
import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import dev.chungjungsoo.gptmobile.data.github.GitHubTargetPolicy
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Bounded working state; bulk receipts remain in the durable task/evidence stores. */
internal class GitHubInvestigationProgress(private val acceptedTask: String = "") {
    // Compact task-local identities must not be evicted and credited again during a long investigation.
    // At capacity, conservatively stop granting ordinary novelty; exact independent progress still applies.
    private val observed = hashSetOf<String>()
    private var observationLimitReached = false

    private fun recordObservation(key: String): Boolean {
        if (observed.size >= MAX_OBSERVATIONS) {
            observationLimitReached = true
            return false
        }
        return observed.add(GitHubEvidenceBook.digest(key))
    }

    // Keep immutable revision identities separate from the evictable observation window.
    private val resolvedRevisions = hashSetOf<String>()
    private val requiredSearchCalls = linkedSetOf<JsonObject>()
    private val requiredSearchEnds = linkedMapOf<String, Int>()
    private val recentPageFailures = ArrayDeque<Boolean>()
    private var staleRounds = 0
    private var zeroGainRecoveryRounds = 0
    private var alternateReadReplanUsed = false
    private val expiredRestartGrace = hashSetOf<String>()

    /** A native restart opportunity is not source evidence and never resets either progress counter. */
    fun claimExpiredRestartGrace(restart: ProviderEvent.ToolCall?): Boolean {
        val id = restart?.callId ?: return false
        return id.startsWith("remote-result-consume-expired-") &&
            expiredRestartGrace.size < 32 &&
            expiredRestartGrace.add(id)
    }

    private val ciProgress = GitHubCiReadProgress(acceptedTask)
    private val checklistDiscovery = GitHubChecklistDiscoveryProgress(acceptedTask)
    private val checklistReads = GitHubChecklistReadProgress(acceptedTask)
    private val graphProgress = GitHubGraphReadProgress()
    private val prerequisiteProgress = GitHubReadPrerequisiteProgress(acceptedTask)
    private val partialReads = GitHubPartialReadProgress()
    var partialPageAdvanced = false
        private set

    fun partialReadAdvances(exchange: AgentToolExchange): Set<String> {
        val calls = exchange.calls.associateBy { it.callId }
        return exchange.results.filter { result -> calls[result.callId]?.let { partialReads.observe(it, result) } == true }.mapTo(linkedSetOf()) { it.callId }
    }

    fun observe(exchange: AgentToolExchange): String? = observe(exchange, partialReadAdvances(exchange))

    fun observe(exchange: AgentToolExchange, advancedPartialReadIds: Set<String>): String? {
        var acquired = false
        partialPageAdvanced = advancedPartialReadIds.isNotEmpty()
        var requiredCoverageAdvanced = false
        val calls = exchange.calls.associateBy { it.callId }
        for (result in exchange.results) {
            val call = calls[result.callId] ?: continue
            val payload = (result.content as? ToolResultContent.Json)?.value as? JsonObject
            if (call.callId in advancedPartialReadIds) {
                acquired = true
                continue
            }
            if (result.isError || payload?.get("schema") == JsonPrimitive("github.repeat.v1")) continue
            // Required checklist pages/schema handoffs may finish their bounded work,
            // but neither they nor answered questions reset source-acquisition staleness.
            if (call.name == ProgressiveToolCatalog.NAME) {
                if (checklistDiscovery.advances(call, result)) requiredCoverageAdvanced = true
                continue
            }
            if (call.name.githubOperationFamily() == "github_decide") continue
            val graphAdvanced = graphProgress.observe(call, result)
            if (graphAdvanced != null) {
                if (graphAdvanced) acquired = true
                continue
            }
            // Native search pagination is traversal evidence. A changed response hash,
            // query or cursor alone must not restart the useful-source progress budget.
            val raw = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject
            val data = raw?.let(GitHubSemanticSummary::data)
            // A first native response or strictly advancing remote page is
            // useful checklist progress, independently of source/test evidence.
            // Replayed pages, schema prose and merely changed timestamps do not qualify.
            if (checklistReads.advances(call, result)) acquired = true
            if (prerequisiteProgress.advances(call, result)) acquired = true
            val ciAdvanced = ciProgress.observe(call, result) { requiredCoverageAdvanced = true }
            if (ciAdvanced != null) {
                if (ciAdvanced) acquired = true
                continue
            }
            if (call.name.githubOperationFamily() == "github_search" && "view_cursor" !in call.arguments && data?.get("items") is JsonArray) {
                if (checklistDiscovery.advances(call, result)) requiredCoverageAdvanced = true
                if (advancesRequiredCoverage(call, result, data)) requiredCoverageAdvanced = true
                val scope = listOf(call.name.substringAfter("__", ""), call.arguments["owner"], call.arguments["repo"], data["commit_sha"])
                for (row in (data["items"] as JsonArray).filterIsInstance<JsonObject>()) {
                    val path = (row["path"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: continue
                    val key = "search-source|$scope|$path|${row["sha"]}"
                    if (recordObservation(key)) acquired = true
                    for (match in (row["matches"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                        val line = (match["line"] as? JsonPrimitive)?.contentOrNull ?: continue
                        if (recordObservation("$key|$line|${match["text"]}")) acquired = true
                    }
                }
                continue
            }
            val source = ((result.executionReceipt?.get("saved_view_source_sha256") ?: result.executionReceipt?.get("source_result_sha256")) as? JsonPrimitive)?.contentOrNull
            val cursor = (call.arguments["view_cursor"] as? JsonPrimitive)?.contentOrNull
            val revisionKey = resolvedRevision(call, result)
            if (revisionKey != null) {
                if (resolvedRevisions.size < 4096 && resolvedRevisions.add(GitHubEvidenceBook.digest(revisionKey))) acquired = true
                continue
            }
            val key = inventoryObservation(call, result) ?: mutableObservation(call, result) ?: if (source != null && source.matches(Regex("[a-f0-9]{64}"))) {
                // Cursors may use another byte budget for exactly the same start position.
                val offset = cursor?.split(':')?.getOrNull(1) ?: "initial"
                val ranges = (payload?.get("items") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().joinToString { row ->
                    "${row["sha"]}:${row["range_offset"]}:${(row["content"] as? JsonPrimitive)?.content?.length}"
                }
                "${call.name}|$source|$offset|$ranges"
            } else {
                toolRepeatKey(call)
            }
            if (recordObservation(key)) acquired = true
        }
        staleRounds = if (acquired) 0 else staleRounds + 1
        val recoveryRound = exchange.calls.isNotEmpty() && exchange.calls.all { "view_cursor" in it.arguments || GitHubCiInvestigationRecovery.isAutomaticRead(it) }
        zeroGainRecoveryRounds = if (acquired || !recoveryRound || requiredCoverageAdvanced) 0 else zeroGainRecoveryRounds + 1
        recentPageFailures.addLast(exchange.results.any { it.errorCode in pageFailures })
        while (recentPageFailures.size > 8) recentPageFailures.removeFirst()
        return when {
            zeroGainRecoveryRounds >= 4 -> "Four recovery rounds added no new task-relevant facts or source ranges. Use one bounded native alternative, or deliver the retained partial findings and the exact missing evidence; do not repeat the same model recovery."
            recentPageFailures.count { it } >= 4 -> "Repeated saved-page failures prevented further progress. Report the retained findings, exact failures and remaining source-recovery actions."
            staleRounds >= 4 && !requiredCoverageAdvanced && observationLimitReached -> "The bounded investigation observation inventory is full and no independently verified source progress was observed in four rounds. Retain the evidence and report the remaining scope; do not treat replayed reads as new findings."
            staleRounds >= 4 && !requiredCoverageAdvanced -> "Four rounds added no new source or result evidence. Retain the exact search frontier; replan the next task-relevant source read or report the concrete remaining blocker. Cursor movement alone is not source inspection."
            else -> null
        }
    }

    /** Required traversal can continue its issued frontier without becoming useful-source progress. */
    private fun advancesRequiredCoverage(call: ProviderEvent.ToolCall, result: AgentToolResult, data: JsonObject): Boolean {
        if (!GitHubExecutionContinuation.requiresExhaustiveSearch(acceptedTask, call.arguments)) return false
        val issued = requiredSearchCalls.remove(JsonObject(mapOf("tool" to JsonPrimitive(call.name), "arguments" to call.arguments)))
        val next = GitHubSearchFrontier.continuation(call.name, call.arguments, result.executionReceipt)?.takeIf { recipe ->
            val arguments = recipe["arguments"] as JsonObject
            val frontier = result.executionReceipt?.get("search_frontier") as JsonObject
            val key = "${call.name}|${arguments["owner"]}|${arguments["repo"]}|${frontier["commit_sha"]}|${frontier["search_id"]}|${frontier["query_identity_sha256"]}"
            val end = (arguments["index_cursor"] as JsonPrimitive).intOrNull ?: return@takeIf false
            (end > (requiredSearchEnds[key] ?: -1)).also { advanced -> if (advanced) requiredSearchEnds[key] = end }
        }
        if (next != null) requiredSearchCalls += next
        while (requiredSearchCalls.size > 16) requiredSearchCalls.remove(requiredSearchCalls.first())
        while (requiredSearchEnds.size > 16) requiredSearchEnds.remove(requiredSearchEnds.keys.first())
        if (!issued) return false
        if (next != null) return true
        // A complete final page may have no next recipe. It must close the exact
        // issued pinned search interval; a repeated or newly invented cursor cannot.
        val terminal = GitHubSearchFrontier.capture(call.name, call.arguments, data, emptyList()) ?: return false
        return terminal["complete"] == JsonPrimitive(true) &&
            terminal["has_more"] == JsonPrimitive(false) &&
            terminal["commit_sha"] == call.arguments["commit_sha"] &&
            terminal["search_id"] == call.arguments["search_id"] &&
            terminal["interval_start"] == call.arguments["index_cursor"] &&
            terminal["interval_end"] == terminal["total_candidate_files"] &&
            terminal["interval_end"] != terminal["interval_start"]
    }

    /** Give unused read actions one bounded correction; the original guard still ends another stall. */
    fun replan(
        exchanges: List<AgentToolExchange>,
        tools: Collection<AgentToolDefinition>,
        admit: (AgentToolDefinition, String) -> Boolean = { _, _ -> true }
    ): String? {
        if (alternateReadReplanUsed) return null
        fun surface(name: String) = name.githubOperationFamily() + "__" + name.substringAfter("__", "")
        val attempted = exchanges.flatMap { it.calls }.mapTo(hashSetOf()) { surface(it.name) to (it.arguments["action"] as? JsonPrimitive)?.contentOrNull.orEmpty() }
        val alternatives = tools.filter { it.modelVisible && GitHubOperationTool.operationName(it.name) in setOf("github_context", "github_ci", "github_pr", "github_read", "github_search") }
            .flatMap { tool ->
                val properties = tool.inputSchema["properties"] as? JsonObject
                val actions = ((properties?.get("action") as? JsonObject)?.get("enum") as? JsonArray).orEmpty()
                actions.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter { action ->
                    surface(tool.name) to action !in attempted &&
                        GitHubOperationTool.nativeArguments(tool.name, JsonObject(mapOf("action" to JsonPrimitive(action))))
                            ?.get("action")?.let { (it as? JsonPrimitive)?.contentOrNull }?.let(GitHubTargetPolicy::isReadAction) == true
                }.map { tool to it }
            }.sortedBy { (_, action) ->
                listOf("runs", "status", "ranges", "context", "search", "checks", "jobs", "logs").indexOf(action).takeIf { it >= 0 } ?: Int.MAX_VALUE
            }
        val selected = alternatives.firstOrNull { (tool, action) -> admit(tool, action) } ?: return null
        alternateReadReplanUsed = true
        resume()
        val otherReads = alternatives.filterNot { it == selected }.take(7).joinToString { (tool, action) -> "${tool.name} action=$action" }
        return "The last investigation steps added no new evidence. Replan once using the selected unread action ${selected.first.name} action=${selected.second} for the accepted task. " +
            (if (otherReads.isBlank()) "" else "Other authorized reads remain discoverable when required: $otherReads. ") +
            "Retain successful receipts and scoped failures. Do not repeat failed or suppressed arguments, invent identifiers, renew the budget, or repeat a write. " +
            "An unavailable source does not block independent authorized reads. If no remaining requirement has a usable read, report the exact unresolved requirements."
    }

    fun resume() {
        staleRounds = 0
        recentPageFailures.clear()
    }

    /** Restore accepted-task progress from durable receipts; Continue is not a new investigation. */
    fun restore(exchanges: List<AgentToolExchange>) {
        val calls = hashSetOf<String>()
        exchanges.forEach { exchange ->
            val fresh = exchange.calls.filter { calls.add(it.callId) }
            if (fresh.isNotEmpty()) observe(AgentToolExchange(fresh, exchange.results.filter { result -> fresh.any { it.callId == result.callId } }))
        }
    }

    /** A new local pagination lease for the same collection page is not new evidence. */
    private fun inventoryObservation(call: ProviderEvent.ToolCall, result: AgentToolResult): String? {
        if ("view_cursor" in call.arguments) return null
        val action = (call.arguments["action"] as? JsonPrimitive)?.contentOrNull
        val family = call.name.githubOperationFamily()
        val supported = when (family) {
            "github_issue" -> action in setOf("list", "list_issues")
            "github_pr" -> action in setOf("list", "list_pull_requests")
            "github_context" -> action in setOf("branches", "list_branches")
            else -> false
        }
        if (!supported) return null
        val receipt = result.executionReceipt ?: return null
        if (receipt["schema"] != JsonPrimitive("github.dispatch.v1") || receipt["phase"] != JsonPrimitive("OBSERVED")) return null
        val resource = receipt["resource_context"] as? JsonObject ?: return null
        val scope = listOf("owner", "repo").associateWith { field ->
            val observed = (resource[field] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: return null
            if ((call.arguments[field] as? JsonPrimitive)?.content?.equals(observed, true) == false) return null
            JsonPrimitive(observed.lowercase(java.util.Locale.ROOT))
        }
        val raw = GitHubContinuationMemory.payload(result) ?: return null
        val data = GitHubSemanticSummary.data(raw)
        if (family == "github_issue" && data["resource_type"] != JsonPrimitive("issue")) return null
        val rows = if (family == "github_pr") "pull_requests" else "items"
        if (data[rows] !is JsonArray) return null
        val query = GitHubInventoryQuery.arguments(call.name, JsonObject(call.arguments + scope)) - setOf("per_page", "sort", "direction")
        val facts = data.toMutableMap().apply {
            remove("per_page")
            remove("pagination_checkpoint_state")
            if (family == "github_issue") {
                (get("retained_issue_inventory") as? JsonObject)?.let { inventory ->
                    // A refresh can move an unchanged issue from added to changed to neither.
                    // Keep actual fields and any differences outside this page.
                    val listed = (data[rows] as JsonArray).filterIsInstance<JsonObject>().mapNotNull { it["number"] }.toSet()
                    val retained = inventory.toMutableMap()
                    retained.remove("last_complete_scan_received_at_ms")
                    for (key in listOf("added_issue_numbers", "changed_issue_numbers")) {
                        val numbers = retained[key] as? JsonArray ?: continue
                        val others = numbers.filterNot { it in listed }
                        if (others.isEmpty()) retained.remove(key) else retained[key] = JsonArray(others)
                    }
                    put("retained_issue_inventory", JsonObject(retained))
                }
            }
            (get("pagination_progress") as? JsonObject)?.let { progress ->
                put("pagination_progress", JsonObject(progress - setOf("operation_id", "query_id", "continuation_expiry", "continuation_expiry_scope")))
            }
        }

        // Keep row content, branch and PR revisions, page boundaries and observed
        // coverage. Only local capture identity and display controls
        // are removed; this digest is a progress key, never a source/evidence identity.
        fun ordered(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(value.toSortedMap().mapValues { ordered(it.value) })
            is JsonArray -> JsonArray(value.map(::ordered))
            else -> value
        }
        return listOf(family, call.name.substringAfter("__", ""), GitHubEvidenceBook.digest(ordered(JsonObject(query)).toString()), GitHubEvidenceBook.digest(ordered(JsonObject(facts)).toString())).joinToString("|")
    }

    private fun mutableObservation(call: ProviderEvent.ToolCall, result: AgentToolResult): String? {
        // Saved pages have an immutable source/offset identity below. Cursor-only
        // reads are not implicit status requests, even on the context tool.
        if ("view_cursor" in call.arguments) return null
        val operation = call.name.githubOperationFamily()
        val action = (call.arguments["action"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (operation != "github_context" || action !in setOf("", "status", "checks", "efficiency", "capabilities")) return null
        val raw = GitHubContinuationMemory.payload(result) ?: return null
        val summary = (result.executionReceipt?.get("semantic_summary") as? JsonObject)
            ?: GitHubSemanticSummary.from(operation, call.arguments, raw)
        // Observation timestamps, response digests and presentation options can
        // change while the repository, selected revision and check facts do not.
        val facts = JsonObject(summary.filterKeys { it !in setOf("source_result_sha256", "hash_scope", "scope", "observed_at_ms", "observed_at", "timestamp") })
        val resource = result.executionReceipt?.get("resource_context") as? JsonObject
        val scope = listOf("owner", "repo", "branch", "ref", "commit_sha").map { resource?.get(it) ?: call.arguments[it] }
        return "observation|$operation|${call.name.substringAfter("__", "")}|$scope|$facts"
    }

    /** A new receipt, live flag or display projection is not a new resolved source. */
    private fun resolvedRevision(call: ProviderEvent.ToolCall, result: AgentToolResult): String? {
        if (call.name.githubOperationFamily() != "github_context" || call.arguments["action"] != JsonPrimitive("resolve")) return null
        val raw = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject ?: return null
        val data = GitHubSemanticSummary.data(raw)
        fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
        val resource = result.executionReceipt?.get("resource_context") as? JsonObject
        val owner = data.text("owner").ifBlank { resource?.text("owner").orEmpty() }
        val repository = data.text("repo").ifBlank { resource?.text("repo").orEmpty() }
        val commit = data.text("commit_sha")
        val tree = data.text("tree_sha")
        if (owner.isBlank() || repository.isBlank() || !commit.matches(revision) || !tree.matches(revision)) return null
        if (resource != null && listOf("owner" to owner, "repo" to repository).any { (key, value) -> resource.text(key).let { it.isNotBlank() && !it.equals(value, true) } }) return null
        val snapshot = data["snapshot"] as? JsonObject
        val scope = listOf("accountId", "connectionUid", "conversationId", "taskId").map { snapshot?.get(it) }
        return "resolved|${call.name.substringAfter("__", "")}|${owner.lowercase(java.util.Locale.ROOT)}/${repository.lowercase(java.util.Locale.ROOT)}|$scope|${data.text("persistent_scope")}|${data.text("ref")}|${commit.lowercase(java.util.Locale.ROOT)}|${tree.lowercase(java.util.Locale.ROOT)}"
    }

    private val pageFailures = setOf("SAVED_VIEW_UNAVAILABLE", "SAVED_VIEW_WRONG_OPERATION", "SAVED_VIEW_CURSOR_ALTERED", "OUTPUT_LIMIT")
    private val revision = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")

    private companion object {
        const val MAX_OBSERVATIONS = 4096
    }
}
