package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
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
    private val hash = Regex("[a-f0-9]{64}")

    fun isRecovery(id: String) = id.startsWith(PREFIX)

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
            receipt["tool_schema_hash"] != JsonPrimitive(ToolContractFingerprint.schema(catalog.inputSchema))
        ) {
            return null
        }
        val signature = (receipt["argument_repair_signature_hash"] as? JsonPrimitive)?.content?.takeIf(hash::matches) ?: return null
        val id = "${PREFIX}correction-${signature.take(32)}"
        if (id in attempted || exchanges.any { exchange -> exchange.calls.any { it.callId == id } }) return null
        val payload = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return null
        if (payload["schema"] != JsonPrimitive("gptmobile.arguments.v2") || payload["operation"] != JsonPrimitive(catalog.name)) return null
        val recipe = payload["correction_call"] as? JsonObject ?: return null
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
        val originalErrors = ToolArgumentValidator.errors(original.arguments, catalog.inputSchema)
        if (originalErrors.isEmpty()) return null
        val expected = ToolArgumentValidator.rejection(original.callId, catalog.name, original.arguments, catalog.inputSchema, originalErrors)
        val expectedPayload = (expected.content as? ToolResultContent.Json)?.value as? JsonObject ?: return null
        if (expectedPayload["correction_call"] != recipe) return null
        return ProviderEvent.ToolCall(id, catalog.name, arguments)
    }

    fun next(exchanges: List<AgentToolExchange>, definitions: List<AgentToolDefinition>, attempted: Set<String>): ProviderEvent.ToolCall? {
        val tools = definitions.filter { it.modelVisible }.associateBy { it.name }
        val catalog = tools[ProgressiveToolCatalog.NAME] ?: return null
        nextLocalCorrection(exchanges, catalog, attempted)?.let { return it }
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
                receipt["discovery_available"] != JsonPrimitive(true)
            ) {
                continue
            }
            val revision = (receipt["catalog_revision_hash"] as? JsonPrimitive)?.content?.takeIf(hash::matches) ?: continue
            val key = GitHubRepositoryStateStore.digest("$revision|${miss.name}").take(32)
            val lookupId = "${PREFIX}lookup-$key"
            val readId = "${PREFIX}read-$key"
            val suggested = (receipt["suggested_tool"] as? JsonPrimitive)?.content
            val target = suggested?.takeIf { it in nativeReads } ?: miss.name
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
            if (lookup.name != catalog.name || lookup.arguments != query || readId in attempted || readId in issued) continue
            val discovery = results[lookupId]?.takeUnless { it.isError } ?: continue
            val available = ((discovery.content as? ToolResultContent.Json)?.value as? JsonObject)?.get("available_next_round") as? JsonArray ?: continue
            val admitted = tools[target] ?: continue
            if (available.none { (it as? JsonObject)?.get("name") == JsonPrimitive(target) }) continue
            // Only bounded reading tools may reuse the original arguments automatically.
            if (admitted.capabilities !in readCapabilities) continue
            if (ToolArgumentValidator.errors(miss.arguments, admitted.inputSchema).isNotEmpty() || ToolArgumentValidator.errors(miss.arguments, admitted.contractSchema).isNotEmpty()) continue
            if (calls.any { it.name == target && it.arguments == miss.arguments && results[it.callId]?.dispatched == true }) continue
            return ProviderEvent.ToolCall(readId, admitted.name, miss.arguments)
        }
        return null
    }
}
