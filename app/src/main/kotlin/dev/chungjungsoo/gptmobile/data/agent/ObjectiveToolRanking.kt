package dev.chungjungsoo.gptmobile.data.agent

import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Orders an already-authorized catalog. The caller still owns discovery, transition checks and dispatch. */
internal class ObjectiveToolRanking(objective: String) {
    private val words = terms(objective.take(8192))
    private val needsHistory = words.any { it in historical }
    private val needsCurrent = words.any { it in current }
    private val needsOverview = words.any { it in overview }

    fun relevance(tool: AgentToolDefinition): Int {
        val name = terms(tool.name)
        val description = terms(tool.description.take(1024))
        val fields = (tool.inputSchema["properties"] as? JsonObject)?.keys.orEmpty()
        val schemaWords = fields.flatMap(::terms).toSet()
        val overlap = words.count { it in name } * 4 + words.count { it in schemaWords } * 2 + words.count { it in description }
        val archive = name.any { it in historical } || description.any { it in historical }
        val live = name.any { it in current } || description.any { it in current }
        val general = name.any { it in overview }
        // Scope is a ranking signal, not proof of freshness or authorization.
        // Mixed-scope comparison tools must not be classified as archive-only.
        val temporal = when {
            needsCurrent && needsHistory -> when {
                live && archive -> 24
                live || archive -> 8
                else -> 0
            }
            needsHistory -> when {
                archive && !live -> 16
                archive -> 8
                live -> -8
                else -> 0
            }
            else -> when {
                archive && !live -> -16
                live && !archive -> if (needsCurrent) 12 else 4
                live -> if (needsCurrent) 4 else 0
                else -> 0
            }
        }
        val scope = temporal + if (general) (if (needsOverview) 12 else -8) else 0
        return overlap + scope
    }

    /** Only locally declared relationships influence order. Evidence and dispatch admission remain separate. */
    fun forSession(catalog: List<AgentToolDefinition>, previous: List<AgentToolExchange>): List<AgentToolDefinition> {
        if (catalog.size < 2 || catalog.size > 128 || catalog.distinctBy { it.name }.size != catalog.size) return catalog
        val recent = previous.takeLast(32)
        // Count ownership before filtering successes. A later failed call or an
        // orphan result reusing the same identity also makes it ambiguous.
        val callCounts = recent.flatMap { it.calls }.groupingBy { it.callId }.eachCount()
        val resultCounts = recent.flatMap { it.results }.groupingBy { it.callId }.eachCount()
        val calls = recent.flatMap { exchange ->
            val results = exchange.results.associateBy { it.callId }
            exchange.calls.mapNotNull { call ->
                if (call.callId.isBlank() || callCounts[call.callId] != 1 || resultCounts[call.callId] != 1) return@mapNotNull null
                val result = results[call.callId] ?: return@mapNotNull null
                call.takeIf { result.dispatched && !result.isError && result.errorCode == null && !result.outputBudgetExhausted }
            }
        }
        val seenLookups = calls.filter { it.arguments.isEmpty() }.map { it.name }.toSet()
        val observedActions = calls.mapNotNull { call ->
            val action = if ("action" !in call.arguments) {
                "default"
            } else {
                (call.arguments["action"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
            }
            action?.let { call.name to it }
        }.toSet()
        val ordered = catalog.sortedByDescending { relevance(it) - if (it.name in seenLookups) 12 else 0 }
        val byName = catalog.associateBy { it.name }
        val traversed = mutableSetOf<String>()
        val result = ArrayList<AgentToolDefinition>(catalog.size)
        fun visit(tool: AgentToolDefinition) {
            if (!traversed.add(tool.name)) return
            val action = (
                (((tool.inputSchema["properties"] as? JsonObject)?.get("action") as? JsonObject)?.get("enum") as? JsonArray)
                    ?.singleOrNull() as? JsonPrimitive
                )?.content
            val links = tool.workflowLinks.filter { link ->
                link.action == action || link.action == "default" || action == null && link.action in words
            }
            // A prior operation is only a selection signal. Re-read and mutation guards
            // still check scope, freshness and revision on every proposed dispatch.
            val prerequisites = tool.dependsOn + links.filterNot { link ->
                (link.sourceTool to link.sourceAction) in observedActions
            }.map { it.sourceTool }
            prerequisites.mapNotNull(byName::get).forEach(::visit)
            result += tool
        }
        ordered.forEach(::visit)
        return result
    }

    companion object {
        private val word = Regex("[\\p{L}\\p{N}]+")
        private val camelBoundary = Regex("(?<=[\\p{Ll}\\p{N}])(?=\\p{Lu})|(?<=\\p{Lu})(?=\\p{Lu}\\p{Ll})")
        private val historical = setOf("archive", "archives", "archived", "history", "historical", "previous", "past")
        private val current = setOf("current", "active", "latest", "live", "head", "today", "fresh")
        private val overview = setOf("overview", "catalog", "ownership", "owner", "summary")
        private fun terms(text: String) = word.findAll(camelBoundary.replace(text, " ").lowercase(Locale.ROOT))
            .map { it.value }.filter { it.length > 2 }.toSet()
    }
}
