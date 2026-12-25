package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** An index frontier or newly observed graph input is work; a changed cursor alone is not. */
internal class GitHubGraphReadProgress {
    private data class Frontier(val counts: Map<String, Int>, val complete: Boolean, val treeComplete: Boolean)
    private val frontiers = linkedMapOf<String, Frontier>()
    private val observations = linkedSetOf<String>()
    private val sourceRanges = linkedMapOf<String, MutableList<IntRange>>()

    /** Null means this is not a graph call. False deliberately bypasses generic argument novelty. */
    fun observe(call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean? {
        if (call.name.githubOperationFamily() != "repository_graph") return null
        if (result.isError || result.errorCode != null || result.sharedResult || result.callId != call.callId || result.toolCallBudgetExhausted || result.outputBudgetExhausted || result.combinedWorkBudgetExhausted) return false
        val receipt = result.executionReceipt ?: return false
        if (receipt.text("schema") != "gptmobile.repository-graph.v1" ||
            receipt.text("phase") != "COMPLETED" ||
            receipt.text("call_id") != call.callId ||
            receipt["action"] != call.arguments["action"] ||
            listOf("index_outcome_unknown", "current_index_outcome_unknown", "requires_reconciliation").any { receipt[it] == JsonPrimitive(true) }
        ) {
            return false
        }
        val scope = receipt.text("scope_hash").takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return false
        val head = receipt.text("source_head_sha").takeIf { it.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")) } ?: return false
        val raw = ((result.retainedContent ?: result.content) as? ToolResultContent.Json)?.value as? JsonObject ?: return false
        val data = (raw["data"] as? JsonObject) ?: raw
        if (listOfNotNull(raw, data, data["task_context"] as? JsonObject).any {
                it["source_current"] == JsonPrimitive(false) || it["selected_task_changed_during_operation"] == JsonPrimitive(true)
            }
        ) {
            return false
        }
        val graph = (data["graph"] as? JsonObject) ?: data
        if (!graph.text("commit_sha").equals(head, true) || graph.text("repository").isBlank() || !graph.text("repository").equals(receipt.text("repository_scope"), true)) return false
        val options = call.arguments["options"] as? JsonObject
        val key = listOf(scope, graph["repository"], head.lowercase(java.util.Locale.ROOT), graph["tree_sha"], receipt["map_source"], data["index_order_version"], data["qualification_scope"], data["qualification_paths"] ?: options?.get("paths")).joinToString("|")
        val action = call.arguments.text("action")
        if (action in setOf("status", "index")) {
            // Missing counters are unknown, not malformed counters. Never let a
            // string, negative value or overflowing integer fall back to zero and
            // establish a new frontier. Local cached phone reads can be valid even
            // without an external dispatch, so qualify their completed evidence.
            val counters = listOf(
                data to "prepared_through",
                graph to "processed_files",
                data to "total_paths",
                data to "expected_files",
                graph to "expected_files"
            )
            if (counters.any { (owner, field) ->
                    owner[field]?.let { it != JsonNull && owner.number(field)?.let { count -> count >= 0 } != true } == true
                }
            ) {
                return false
            }
            val flags = listOf(
                data to "processing_complete",
                graph to "processing_complete",
                data to "tree_complete",
                graph to "tree_complete"
            )
            if (flags.any { (owner, field) ->
                    owner[field]?.let { it != JsonNull && owner.flag(field) == null } == true
                }
            ) {
                return false
            }
            if (counters.none { (owner, field) -> owner.number(field) != null } &&
                flags.none { (owner, field) -> owner.flag(field) != null }
            ) {
                return false
            }
            // Preparation position, indexed supported files, tree paths and expected
            // sources are different units. Never substitute one frontier for another.
            // A status response may omit a preparation cursor while its indexed
            // source count still advances.
            val prepared = data.number("prepared_through")
            val counts = buildMap {
                prepared?.let { put("prepared_through", it) }
                graph.number("processed_files")?.let { put("processed_files", it) }
                data.number("total_paths")?.let { put("total_paths", it) }
                graph.number("expected_files")?.let { put("expected_files", it) }
                if (data !== graph) {
                    data.number("expected_files")?.let { put("outer_expected_files", it) }
                }
            }
            val cursor = data.text("index_cursor")
            if (receipt["map_source"] == JsonPrimitive("phone") && cursor.isNotEmpty()) {
                if (prepared == null || !cursor.matches(Regex("phone-index:[a-f0-9]{32}:[0-9]+")) || cursor.substringAfterLast(':').toIntOrNull() != prepared) return false
            }
            val complete = data["processing_complete"] == JsonPrimitive(true) || graph["processing_complete"] == JsonPrimitive(true)
            val treeComplete = data["tree_complete"] == JsonPrimitive(true) || graph["tree_complete"] == JsonPrimitive(true)
            val previous = frontiers[key]
            if (previous == null && frontiers.size >= 32) return false
            val advances = previous == null || counts.any { (field, count) -> count > (previous.counts[field] ?: 0) } || complete && !previous.complete || treeComplete && !previous.treeComplete
            val retained = previous?.counts.orEmpty().toMutableMap()
            for ((field, count) in counts) retained[field] = maxOf(count, retained[field] ?: 0)
            frontiers[key] = Frontier(retained, complete || previous?.complete == true, treeComplete || previous?.treeComplete == true)
            return advances
        }
        // Identifier discovery unlocks dependent graph reads. Retain bounded stable
        // identities, not changing timing/queue metadata or response hashes.
        val nodes = listOf("nodes", "items", "candidates", "sections").flatMap { field ->
            (data[field] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().take(64).mapNotNull { row ->
                listOf("id", "path", "symbol").mapNotNull { row[it] }.takeIf { it.isNotEmpty() }?.joinToString(":")
            }
        } + (data["selected_paths"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().filter { it.isString && it.content.isNotBlank() }.take(64).map { it.content }
        var advanced = false
        if (observations.size < 256 && observations.add("operation|$key|$action")) advanced = true
        for (node in nodes) if (observations.size < 256 && observations.add("node|$key|$action|$node")) advanced = true
        for (range in (data["selected_ranges"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().take(24)) {
            val path = range.text("path").takeIf { it.isNotBlank() && it.length <= 1024 } ?: continue
            val blob = range.text("blob_sha").takeIf { it.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")) } ?: continue
            val first = range.number("start_line")?.takeIf { it > 0 } ?: continue
            val last = range.number("end_line")?.takeIf { it >= first } ?: continue
            if (range["read_required"] == JsonPrimitive(true) || range.text("excerpt").isEmpty()) continue
            val identity = "$scope|$head|$path|$blob"
            if (sourceRanges.size >= 128 && identity !in sourceRanges) continue
            val intervals = sourceRanges.getOrPut(identity) { mutableListOf() }
            if (intervals.any { first >= it.first && last <= it.last }) continue
            if (intervals.size >= 64) continue
            val overlapping = intervals.filter { first.toLong() <= it.last.toLong() + 1 && last.toLong() + 1 >= it.first.toLong() }
            intervals.removeAll(overlapping.toSet())
            intervals += minOf(first, overlapping.minOfOrNull { it.first } ?: first)..maxOf(last, overlapping.maxOfOrNull { it.last } ?: last)
            advanced = true
        }
        return advanced
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
    private fun JsonObject.flag(key: String) = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull
}
