package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One local discovery per missing capability and catalog revision, within the original turn budget. */
internal object CatalogMissRecovery {
    private const val PREFIX = "catalog-recovery-"
    private val nativeReads = setOf("web_search", "read_url")
    private val readCapabilities = setOf(setOf(AgentToolCapability.WEB_SEARCH), setOf(AgentToolCapability.PAGE_READER))
    private val nativeGitHubReads = setOf("github_context", "github_pr", "github_read", "github_search", "github_ci", "github_issue", "github_release")
    private val hash = Regex("[a-f0-9]{64}")

    fun isRecovery(id: String) = id.startsWith(PREFIX)

    /**
     * Restore attempt identities from accepted-task history, completed batches
     * and pending invocations. A pending invocation is owned by the existing
     * checkpoint replay path; the recovery planner must not create it again.
     * Retain identities independently of whether a result body still fits.
     */
    fun restoreAttempts(exchanges: List<AgentToolExchange>, pending: List<ProviderEvent.ToolCall>): MutableSet<String> {
        val attempts = linkedSetOf<String>()
        for (exchange in exchanges) {
            for (call in exchange.calls) {
                if (isRecovery(call.callId)) attempts.add(call.callId)
            }
        }
        for (call in pending) {
            if (isRecovery(call.callId)) attempts.add(call.callId)
        }
        return attempts
    }

    /**
     * Replay only a freshly rejected, host-issued local catalog search. Rebuild
     * the recipe from the original proposal and current schema before matching
     * the receipt. Never infer an action, follow a cursor or acquire a connection.
     */
    private fun nextLocalCorrection(exchanges: List<AgentToolExchange>, catalog: AgentToolDefinition, attempted: Set<String>): ProviderEvent.ToolCall? {
        val latest = exchanges.lastOrNull() ?: return null
        val original = latest.calls.singleOrNull()?.takeIf { it.name == catalog.name && !isRecovery(it.callId) } ?: return null
        val result = latest.results.singleOrNull()?.takeIf { it.callId == original.callId && DiscoveryArgumentProgress.pending(it) } ?: return null
        val receipt = result.executionReceipt ?: return null
        if (receipt["argument_repair_attempt"] != JsonPrimitive(1) ||
            receipt["argument_repair_pending"] != JsonPrimitive(true) ||
            !ToolArgumentValidator.compatibleSource(receipt) ||
            receipt["tool_schema_hash"] != JsonPrimitive(ToolContractFingerprint.schema(catalog.inputSchema))
        ) {
            return null
        }
        val signature = (receipt["argument_repair_signature_hash"] as? JsonPrimitive)?.content?.takeIf(hash::matches) ?: return null
        val id = "${PREFIX}correction-${signature.take(32)}"
        if (id in attempted || exchanges.any { exchange -> exchange.calls.any { it.callId == id } }) return null
        val payload = GitHubContinuationMemory.payload(result)
        val recordedRecipe = payload?.get("correction_call") as? JsonObject
        val recipeHash = (receipt["argument_repair_local_recipe_sha256"] as? JsonPrimitive)?.content
        if (payload?.get("schema")?.let { it != JsonPrimitive("gptmobile.arguments.v2") } == true ||
            payload?.get("operation")?.let { it != JsonPrimitive(catalog.name) } == true ||
            payload?.get("correction_calls") != null
        ) {
            return null
        }
        // Re-run the current local validator on the retained original proposal.
        // When replay compaction removed the body, its receipt fingerprint must
        // still match this exact singular recipe. No other tool can be selected.
        val originalErrors = ToolArgumentValidator.errors(original.arguments, catalog.inputSchema)
        if (originalErrors.isEmpty()) return null
        val expected = ToolArgumentValidator.rejection(original.callId, catalog.name, original.arguments, catalog.inputSchema, originalErrors)
        val expectedPayload = (expected.content as? ToolResultContent.Json)?.value as? JsonObject ?: return null
        val recipe = expectedPayload["correction_call"] as? JsonObject ?: return null
        if (recordedRecipe != null && recordedRecipe != recipe) return null
        if (recipeHash != null) {
            if (!hash.matches(recipeHash) || ScopedToolGrant.canonicalHash(recipe) != recipeHash) return null
        } else if (recordedRecipe != recipe ||
            payload?.get("schema") != JsonPrimitive("gptmobile.arguments.v2") ||
            payload["operation"] != JsonPrimitive(catalog.name)
        ) {
            // Legacy receipts lack the recipe digest; require their full body.
            return null
        }
        if (recipe["tool"] != JsonPrimitive(catalog.name)) return null
        val arguments = recipe["arguments"] as? JsonObject ?: return null
        if (arguments["catalog_only"] != JsonPrimitive(true) ||
            arguments.keys.any { it !in setOf("query", "names", "catalog_only") } ||
            arguments.keys.none { it in setOf("query", "names") } ||
            ToolArgumentValidator.errors(arguments, catalog.inputSchema).isNotEmpty() ||
            ToolArgumentValidator.errors(arguments, catalog.contractSchema).isNotEmpty()
        ) {
            return null
        }
        return ProviderEvent.ToolCall(id, catalog.name, arguments)
    }

    /**
     * An automatic recovery never changes repository, connection, arguments or
     * operation for a native GitHub request. Read classification is not a
     * grant: normal executor admission and current repository permissions apply.
     */
    private fun exactNativeRead(miss: ProviderEvent.ToolCall, admitted: AgentToolDefinition): Boolean {
        val operation = GitHubOperationTool.operationName(admitted.name) ?: return false
        return admitted.name == miss.name &&
            operation in nativeGitHubReads &&
            "view_cursor" !in miss.arguments &&
            GitHubAuthorizationBoundary.isReplayableRead(admitted.name, miss.arguments) &&
            !GitHubAuthorizationBoundary.requiresElevatedAuthorization(admitted.name, miss.arguments) &&
            GitHubOperationArguments.errors(operation, miss.arguments).isEmpty()
    }

    private fun validRead(miss: ProviderEvent.ToolCall, admitted: AgentToolDefinition): Boolean {
        if (ToolArgumentValidator.errors(miss.arguments, admitted.inputSchema).isNotEmpty() ||
            ToolArgumentValidator.errors(miss.arguments, admitted.contractSchema).isNotEmpty()
        ) {
            return false
        }
        return if (GitHubOperationTool.operationName(miss.name) != null || GitHubOperationTool.operationName(admitted.name) != null) {
            exactNativeRead(miss, admitted)
        } else {
            admitted.name in nativeReads && admitted.capabilities in readCapabilities
        }
    }

    fun next(exchanges: List<AgentToolExchange>, definitions: List<AgentToolDefinition>, attempted: Set<String>): ProviderEvent.ToolCall? {
        val tools = definitions.filter { it.modelVisible }.associateBy { it.name }
        val catalog = tools[ProgressiveToolCatalog.NAME]
        if (catalog != null) nextLocalCorrection(exchanges, catalog, attempted)?.let { return it }
        if (exchanges.none { exchange -> exchange.results.any { it.errorCode == "TOOL_NOT_AVAILABLE" && !it.dispatched } }) return null
        val results = exchanges.flatMap { it.results }.associateBy { it.callId }
        val calls = exchanges.flatMap { it.calls }
        val issued = calls.associateBy { it.callId }
        for (miss in calls) {
            val result = results[miss.callId] ?: continue
            val receipt = result.executionReceipt ?: continue
            if (result.dispatched ||
                !result.isError ||
                result.errorCode != "TOOL_NOT_AVAILABLE" ||
                receipt["call_id"] != JsonPrimitive(miss.callId) ||
                receipt["reason_code"] != JsonPrimitive("UNKNOWN_TOOL") ||
                receipt["schema"] != JsonPrimitive("gptmobile.round-tool-catalog.v1") ||
                receipt["same_catalog_rejection"] == JsonPrimitive(true) ||
                receipt["discovery_available"] !in setOf(JsonPrimitive(true), JsonPrimitive(false))
            ) {
                continue
            }
            val revision = (receipt["catalog_revision_hash"] as? JsonPrimitive)?.content?.takeIf(hash::matches) ?: continue
            val key = GitHubRepositoryStateStore.digest("$revision|${miss.name}").take(32)
            val lookupId = "${PREFIX}lookup-$key"
            val legacyReadId = "${PREFIX}read-$key"
            val nativeRead = GitHubOperationTool.operationName(miss.name) != null
            // A single capability lookup can serve several independent reads.
            // Bind retries to the exact canonical request, without storing raw
            // repository selectors or arguments in the invocation ID.
            val readId = if (nativeRead) {
                val readKey = GitHubRepositoryStateStore.digest("$key|${ScopedToolGrant.canonicalHash(miss.arguments)}").take(32)
                "${PREFIX}read-$readKey"
            } else {
                legacyReadId
            }
            val suggested = (receipt["suggested_tool"] as? JsonPrimitive)?.content
            // Never route a native repository operation to an external reader,
            // even if a malformed retained receipt suggests such a reader.
            val target = if (nativeRead) {
                miss.name
            } else {
                suggested?.takeIf { it in nativeReads } ?: miss.name
            }
            val admitted = tools[target]
            // Older checkpoints used a capability-wide read ID. Never replay
            // its original call, and fail closed if its arguments were evicted.
            val legacyAttempt = legacyReadId in attempted || legacyReadId in issued
            val legacyCall = issued[legacyReadId]
            val blockedByLegacy = nativeRead &&
                legacyAttempt &&
                (legacyCall == null || legacyCall.name != target || legacyCall.arguments == miss.arguments)
            val alreadyAttempted = readId in attempted ||
                readId in issued ||
                blockedByLegacy ||
                calls.any { it.name == target && it.arguments == miss.arguments && results[it.callId]?.dispatched == true }
            // A restored dispatch is authoritative even when the discovery exchange was compacted away.
            if (alreadyAttempted) continue
            if (catalog == null || receipt["discovery_available"] == JsonPrimitive(false)) {
                // With no directory, only the exact newly admitted native
                // operation can recover. A generic reader alias still requires
                // its catalog handoff; do not invent another provider or URL.
                if (admitted != null && exactNativeRead(miss, admitted) && validRead(miss, admitted)) {
                    return ProviderEvent.ToolCall(readId, admitted.name, miss.arguments)
                }
                continue
            }
            val query = buildJsonObject {
                put("query", target.take(160))
                put("catalog_only", true)
            }
            val lookup = issued[lookupId]
            if (lookup == null) {
                if (lookupId !in attempted && ToolArgumentValidator.errors(query, catalog.inputSchema).isEmpty()) {
                    return ProviderEvent.ToolCall(lookupId, catalog.name, query)
                }
                continue
            }
            if (lookup.name != catalog.name || lookup.arguments != query) continue
            val discovery = results[lookupId]?.takeUnless { it.isError } ?: continue
            val available = ((discovery.content as? ToolResultContent.Json)?.value as? JsonObject)?.get("available_next_round") as? JsonArray ?: continue
            if (admitted == null || available.none { (it as? JsonObject)?.get("name") == JsonPrimitive(target) }) continue
            if (!validRead(miss, admitted)) continue
            return ProviderEvent.ToolCall(readId, admitted.name, miss.arguments)
        }
        return null
    }
}
