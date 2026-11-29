package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Durable semantic progress for Continue; observation IDs, timestamps and cursor strings are excluded. */
internal object GitHubChecklistProgressEvidence {
    fun snapshot(receipts: Map<String, JsonObject>, ready: List<ProviderEvent.ToolCall>): JsonObject {
        val selected = GitHubSelfTestPrerequisites.selected(receipts.values.toList())
        val inputs = ready.flatMap { call ->
            val recipe = buildJsonObject {
                put("tool", call.name)
                put("arguments", call.arguments)
            }
            (GitHubReadDependencyEvidence.resolve(recipe, receipts)["inputs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                .filter { it["state"] == JsonPrimitive("RESOLVED") }.map { input ->
                    buildJsonObject {
                        put("operation", call.name.githubOperationFamily() + ":" + call.arguments.text("action"))
                        put("parameter", input.getValue("parameter"))
                        // Availability unlocks the dependent operation. Choosing a different
                        // already-known first row after inventory reordering is not progress.
                    }
                }
        }.distinct().sortedBy(JsonObject::toString)
        data class Frontier(var prepared: Int = 0, var paths: Int = 0, var complete: Boolean = false, var treeComplete: Boolean = false)
        val frontiers = sortedMapOf<String, Frontier>()
        for (receipt in selected?.receipts.orEmpty()) {
            if (receipt["success"] != JsonPrimitive(true) || receipt.text("tool").githubOperationFamily() != "repository_graph") continue
            val execution = receipt["execution"] as? JsonObject ?: continue
            if (execution.text("schema") != "gptmobile.repository-graph.v1" ||
                execution.text("phase") != "COMPLETED" ||
                receipt.text("call_id").isBlank() ||
                execution["call_id"] != receipt["call_id"] ||
                listOf("index_outcome_unknown", "current_index_outcome_unknown", "requires_reconciliation").any { execution[it] == JsonPrimitive(true) }
            ) {
                continue
            }
            val root = GitHubInventoryObservation.planningRoot(receipt) ?: continue
            if (listOfNotNull(root, root["task_context"] as? JsonObject).any { it["source_current"] == JsonPrimitive(false) || it["selected_task_changed_during_operation"] == JsonPrimitive(true) }) continue
            val graph = (root["graph"] as? JsonObject) ?: root
            val scope = execution.text("scope_hash").takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: continue
            if (!graph.text("repository").equals(selected?.source?.text("repository"), true) || !graph.text("repository").equals(execution.text("repository_scope"), true) || graph["commit_sha"] != selected?.head || execution["source_head_sha"] != selected?.head) continue
            val action = (receipt["arguments"] as? JsonObject)?.text("action")
            if (action !in setOf("status", "index") || execution.text("action") != action) continue
            val prepared = root.number("prepared_through") ?: graph.number("processed_files") ?: 0
            val paths = root.number("total_paths") ?: root.number("expected_files") ?: 0
            if (prepared < 0 || paths < 0) continue
            val cursor = root.text("index_cursor")
            if (execution["map_source"] == JsonPrimitive("phone") && cursor.isNotBlank() && (!cursor.matches(Regex("phone-index:[a-f0-9]{32}:[0-9]+")) || cursor.substringAfterLast(':').toIntOrNull() != prepared)) continue
            val key = listOf(scope, graph["commit_sha"], graph["tree_sha"], execution["map_source"], root["index_order_version"], root["qualification_scope"], root["qualification_paths"]).joinToString("|")
            if (frontiers.size >= 32 && key !in frontiers) continue
            val previous = frontiers.getOrPut(key) { Frontier() }
            previous.prepared = maxOf(previous.prepared, prepared)
            previous.paths = maxOf(previous.paths, paths)
            previous.complete = previous.complete || root["processing_complete"] == JsonPrimitive(true) || graph["processing_complete"] == JsonPrimitive(true)
            previous.treeComplete = previous.treeComplete || root["tree_complete"] == JsonPrimitive(true)
        }
        return buildJsonObject {
            put("schema", "github.checklist-semantic-progress.v1")
            put("resolved_inputs", JsonArray(inputs))
            put(
                "graph_frontiers",
                JsonArray(
                    frontiers.map { (key, value) ->
                        buildJsonObject {
                            put("identity", key)
                            put("prepared_through", value.prepared)
                            put("observed_paths", value.paths)
                            put("processing_complete", value.complete)
                            put("tree_complete", value.treeComplete)
                        }
                    }
                )
            )
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
}
