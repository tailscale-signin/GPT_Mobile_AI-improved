package dev.chungjungsoo.gptmobile.data.agent

import java.util.Locale
import kotlinx.serialization.json.JsonObject

/** Orders an already-authorized catalog. The caller still owns discovery, transition checks and dispatch. */
internal class ObjectiveToolRanking(objective: String) {
    private val words = terms(objective.take(8192))
    private val needsHistory = words.any { it in historical }
    private val needsOverview = words.any { it in overview }

    fun relevance(tool: AgentToolDefinition): Int {
        val name = terms(tool.name)
        val description = terms(tool.description.take(1024))
        val fields = (tool.inputSchema["properties"] as? JsonObject)?.keys.orEmpty()
        val schemaWords = fields.flatMap(::terms).toSet()
        val overlap = words.count { it in name } * 4 + words.count { it in schemaWords } * 2 + words.count { it in description }
        val archive = name.any { it in historical } || "previous" in description && "release" in description
        val general = name.any { it in overview }
        val scope = when {
            archive -> if (needsHistory) 16 else -16
            general -> if (needsOverview) 12 else -8
            else -> 0
        }
        return overlap + scope
    }

    /** A successful argument-free lookup can be reused in this session. Parameterized continuations stay eligible. */
    fun forSession(catalog: List<AgentToolDefinition>, previous: List<AgentToolExchange>): List<AgentToolDefinition> {
        val observed = previous.flatMap { exchange ->
            val completed = exchange.results.filter { it.dispatched && !it.isError }.map { it.callId }.toSet()
            exchange.calls.filter { it.callId in completed && it.arguments.isEmpty() }.map { it.name }
        }.toSet()
        return catalog.map { it to (relevance(it) - if (it.name in observed) 12 else 0) }.sortedByDescending { it.second }.map { it.first }
    }

    companion object {
        private val word = Regex("[\\p{L}\\p{N}]+")
        private val historical = setOf("archive", "archives", "archived", "history", "historical", "previous", "past")
        private val overview = setOf("overview", "catalog", "ownership", "owner", "summary")
        private fun terms(text: String) = word.findAll(text.lowercase(Locale.ROOT)).map { it.value }.filter { it.length > 2 }.toSet()
    }
}
