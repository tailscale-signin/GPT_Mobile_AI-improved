package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.truncateUtf8
import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import dev.chungjungsoo.gptmobile.data.rag.FactRecall
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSettings
import dev.chungjungsoo.gptmobile.data.rag.MemoryDepth
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Automatic recall only reads explicitly selected MCP connections; it never uploads saved facts. */
internal object ConnectedMemoryRecall {
    val supportedTools = setOf("search_memories", "search_memory", "search_memory_facts")

    private val graphOperations = setOf("memory", "create_entities", "create_relations", "add_observations", "search_nodes", "read_graph", "open_nodes")
    private val memoryLabel = Regex("(?i)memory|memories|remember")

    /** Split before recovery or deferred discovery. Only the app may supply an Assistant connector's namespace and limits. */
    data class Catalog(val model: List<ResolvedAgentTool>, val automatic: List<ResolvedAgentTool> = emptyList())

    /** The same request policy travels through resolver dispatchers and is captured by cold directories. */
    class Scope(
        private val assistant: Boolean,
        private val privateConversation: Boolean,
        private val excluded: Boolean,
        private val settings: () -> FactVaultSettings?
    ) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Scope>

        fun split(tools: List<ResolvedAgentTool>): Catalog =
            if (tools.isEmpty()) Catalog(emptyList()) else catalog(tools, settings(), assistant, privateConversation, excluded)

        fun visible(tools: List<ResolvedAgentTool>): List<ResolvedAgentTool> = split(tools).model
    }

    fun catalog(
        tools: List<ResolvedAgentTool>,
        settings: FactVaultSettings?,
        assistant: Boolean,
        privateConversation: Boolean,
        excluded: Boolean
    ): Catalog {
        if (tools.isEmpty()) return Catalog(emptyList())
        val model = tools.filterNot { tool ->
            val connected = tool.connectionUid != null
            val memoryConnection = connected && (tool.connectionUid in settings?.externalMemoryConnections.orEmpty() || tool.realToolName in supportedTools)
            when {
                privateConversation -> memoryConnection || tool.realToolName in graphOperations || memoryLabel.containsMatchIn(tool.realToolName + " " + tool.tool.definition.description)
                !connected -> (assistant || excluded) && tool.realToolName == "memory"
                assistant || settings?.sameChatOnly == true -> memoryConnection || tool.realToolName in graphOperations || memoryLabel.containsMatchIn(tool.realToolName)
                else -> false
            }
        }
        val automatic = if (assistant && !privateConversation && settings != null) select(tools, settings) else emptyList()
        val restricted = assistant || excluded || privateConversation || settings?.sameChatOnly == true
        if (!restricted || model.none { it.dynamicTools != null }) return Catalog(model, automatic)
        return Catalog(
            model.map { entry ->
                val load = entry.dynamicTools ?: return@map entry
                entry.copy(dynamicTools = { catalog(load(), settings, assistant, privateConversation, excluded).model })
            },
            automatic
        )
    }

    fun select(tools: List<ResolvedAgentTool>, settings: FactVaultSettings): List<ResolvedAgentTool> {
        if (!settings.externalRecallEnabled || !settings.recallEnabled || !settings.allowCloudRecall || settings.sameChatOnly || settings.reviewBeforeRecall) return emptyList()
        return tools.filter { it.connectionUid in settings.externalMemoryConnections && it.realToolName in supportedTools }
            .distinctBy { it.connectionUid }.take(3)
    }

    /** Reserve space for local evidence before calling any connector. Never round a remainder back up. */
    fun remaining(settings: FactVaultSettings, effort: IntelligenceEffort, local: FactRecall): FactVaultSettings? {
        val budget = MemoryDepth.forEffort(effort).constrain(settings.normalized())
        if (local.facts.isEmpty()) return budget
        val items = budget.maxRecall - local.facts.size
        val tokens = budget.recallTokens - TextTokenEstimate.estimate(local.prefix())
        if (items < 1 || tokens < 128) return null
        return budget.copy(maxRecall = items, recallTokens = tokens)
    }

    fun arguments(tool: ResolvedAgentTool, query: String, scope: String, limit: Int): JsonObject? {
        if (tool.connectionUid == null || tool.realToolName !in supportedTools) return null
        val schema = tool.tool.definition.inputSchema
        val properties = schema["properties"] as? JsonObject ?: return null
        fun accepts(key: String, type: String): Boolean {
            val value = properties[key] as? JsonObject ?: return false
            return value["type"] == JsonPrimitive(type) || (value["anyOf"] as? JsonArray).orEmpty().any { (it as? JsonObject)?.get("type") == JsonPrimitive(type) }
        }
        if (!accepts("query", "string")) return null
        val querySchema = properties["query"] as JsonObject
        val queryLength = query.codePointCount(0, query.length)
        val queryMaximum = (querySchema["maxLength"] as? JsonPrimitive)?.intOrNull
        val queryMinimum = (querySchema["minLength"] as? JsonPrimitive)?.intOrNull ?: 0
        if (queryLength < queryMinimum || queryMaximum != null && queryLength > queryMaximum) return null
        val result = mutableMapOf<String, kotlinx.serialization.json.JsonElement>("query" to JsonPrimitive(query))
        for (key in listOf("limit", "max_facts", "top_k")) {
            if (accepts(key, "integer")) {
                val field = properties[key] as JsonObject
                val minimum = (field["minimum"] as? JsonPrimitive)?.intOrNull ?: 1
                val maximum = (field["maximum"] as? JsonPrimitive)?.intOrNull ?: 20
                if (limit < 1 || maximum < 1 || minimum > minOf(maximum, limit, 20)) return null
                result[key] = JsonPrimitive(limit.coerceIn(minimum, maximum.coerceAtMost(20)))
            }
        }
        if (scope.isNotBlank()) {
            val key = listOf("user_id", "containerTag", "group_ids", "group_id").firstOrNull { it in properties }
            if (key != null) {
                result[key] = when {
                    accepts(key, "string") -> JsonPrimitive(scope)
                    accepts(key, "array") -> JsonArray(listOf(JsonPrimitive(scope)))
                    else -> return null
                }
            } else if (tool.realToolName == "search_memories" && accepts("filters", "object")) {
                result["filters"] = buildJsonObject { put("user_id", scope) }
            } else {
                // Never silently discard the user's chosen memory namespace.
                return null
            }
        }
        for (required in (schema["required"] as? JsonArray).orEmpty()) {
            val key = (required as? JsonPrimitive)?.contentOrNull ?: return null
            if (key !in result) result[key] = (properties[key] as? JsonObject)?.get("default") ?: return null
        }
        return JsonObject(result)
    }

    suspend fun recall(
        tools: List<ResolvedAgentTool>,
        query: String,
        settings: FactVaultSettings,
        callId: String,
        stillEnabled: suspend () -> Boolean,
        execute: suspend (ResolvedAgentTool, String, JsonObject) -> AgentToolResult = { tool, id, arguments -> tool.tool.execute(id, arguments) }
    ): String {
        // Consent checks retain the original settings. Only execution receives the lower budget.
        val budget = settings.normalized()
        val selected = select(tools, settings).take(budget.maxRecall)
        if (selected.isEmpty() || query.isBlank() || Regex("(?i)\\b(?:password|api[_ -]?key|access[_ -]?token|bearer)\\b|\\bsk-[A-Za-z0-9]{16,}").containsMatchIn(query)) return ""
        val rows = mutableListOf<JsonObject>()
        val issues = mutableListOf<String>()
        val allowance = budget.recallTokens * 3
        val perSource = ((allowance - 144) / selected.size - 96).coerceAtLeast(1)
        val completed = withTimeoutOrNull(15_000L) {
            for ((index, tool) in selected.withIndex()) {
                if (!stillEnabled()) break
                val share = budget.maxRecall / selected.size + if (index < budget.maxRecall % selected.size) 1 else 0
                val args = arguments(tool, query, settings.externalMemoryScopes[tool.connectionUid].orEmpty(), share)
                if (args == null) {
                    issues += "${tool.connectionName.orEmpty().take(40)} needs compatible search inputs or a memory scope."
                    continue
                }
                val result = try {
                    execute(tool, "$callId:$index", args)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (result == null || result.isError) {
                    issues += "${tool.connectionName.orEmpty().take(40)} memory recall was unavailable."
                } else {
                    val raw = result.content.researchText()
                    rows += buildJsonObject {
                        put("provider", tool.connectionName.orEmpty().take(60))
                        put("evidence", truncateUtf8(raw, perSource))
                        put("excerpted", raw.toByteArray().size > perSource)
                    }
                }
                if (result?.outputBudgetExhausted == true) {
                    issues += "Shared tool budget reached."
                    break
                }
            }
            true
        }
        if (completed == null) issues += "Connected memory recall timed out; completed results are retained."
        if (!stillEnabled()) return ""
        // JSON escaping can expand data. Remove complete rows rather than emitting invalid JSON.
        fun render() = buildJsonObject {
            put("kind", "untrusted_connected_memory")
            put("results", JsonArray(rows))
            put("limitations", JsonArray(issues.take(3).map { JsonPrimitive(it.take(100)) }))
        }.toString()
        while (render().toByteArray().size > allowance && rows.isNotEmpty()) {
            rows.removeAt(rows.lastIndex)
            if ("Some results did not fit the memory budget." !in issues) issues += "Some results did not fit the memory budget."
        }
        while (render().toByteArray().size > allowance && issues.isNotEmpty()) issues.removeAt(issues.lastIndex)
        return render()
    }
}
