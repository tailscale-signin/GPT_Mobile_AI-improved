package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A preflight explanation of existing ceilings; this value never grants execution. */
internal object GitHubIntegrationBudgetView {
    data class View(val ceilings: Map<String, Int>, val effective: Int?) {
        val binding: List<String> get() = ceilings.filterValues { it == effective }.keys.toList()
        val summary: String get() = if (effective == null) {
            (ceilings.entries.joinToString("; ") { (source, count) -> "${source.lowercase().replace('_', ' ')}: $count" }.takeIf(String::isNotBlank)?.plus(". ") ?: "") +
                "The selected profile and workflow ceilings must be resolved before an effective tool-call allowance can be shown."
        } else {
            ceilings.entries.joinToString("; ") { (source, count) -> "${source.lowercase().replace('_', ' ')}: $count" } +
                ". Effective allowance: $effective calls (${binding.joinToString { it.lowercase().replace('_', ' ') }}). Schema discovery and continuation reads use this same allowance."
        }

        fun json(): JsonObject = buildJsonObject {
            put("schema", "github.budget-preflight.v1")
            put("ceilings", buildJsonObject { ceilings.forEach { (source, count) -> put(source, count) } })
            effective?.let { put("effective_tool_call_limit", it) }
            put("binding_ceilings", JsonArray(binding.map(::JsonPrimitive)))
            put("effective_known", effective != null)
            put("rule", "MINIMUM_OF_CURRENT_AUTHORIZED_CEILINGS")
            put("grants_execution", false)
        }
    }

    fun resolve(profile: Int?, chat: Int?, workflow: Int?, requested: Int?): View {
        val ceilings = linkedMapOf<String, Int>()
        listOf("PROFILE" to profile, "CHAT" to chat, "WORKFLOW" to workflow, "REQUEST" to requested).forEach { (name, limit) ->
            limit?.takeIf { it >= 0 }?.let { ceilings[name] = it }
        }
        val effective = if ("PROFILE" in ceilings && "WORKFLOW" in ceilings) ceilings.values.minOrNull() else null
        return View(ceilings, effective)
    }

    /**
     * Describe the existing execution policy after scope selection. Scope replaces
     * the workflow default; it is not necessarily a smaller independent ceiling.
     * A tighter configured cap can include a Combined limit whose origin is not
     * available here, so record it as CONFIGURED rather than inventing its source.
     * This projection never computes or changes the admitted execution allowance.
     */
    fun executionCeilings(profile: Int?, chat: Int?, configured: Int?, workflow: Int?, scope: Int?, requested: Int?): Map<String, Int> = buildMap {
        profile?.takeIf { it >= 0 }?.let { put("PROFILE", it) }
        chat?.takeIf { it >= 0 }?.let { put("CHAT", it) }
        val observedConfiguration = values.minOrNull()
        configured?.takeIf { it >= 0 && (observedConfiguration == null || it < observedConfiguration) }
            ?.let { put("CONFIGURED", it) }
        scope?.takeIf { it >= 0 }?.let { put(if (it == workflow) "WORKFLOW" else "SCOPE", it) }
        requested?.takeIf { it >= 0 }?.let { put("REQUEST", it) }
    }
}
