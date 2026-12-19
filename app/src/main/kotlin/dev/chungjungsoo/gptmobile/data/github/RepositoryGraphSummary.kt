package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Retained structural facts are useful context, never proof that source or tests were read. */
internal object RepositoryGraphSummary {
    fun from(arguments: JsonObject, source: JsonObject, capturedAtMillis: Long? = null, taskRequest: String? = null): JsonObject {
        val graph = source["graph"] as? JsonObject ?: source
        val selected = (source["selected_ranges"] ?: source["nodes"] ?: graph["nodes"]) as? JsonArray
        val paths = selected.orEmpty().filterIsInstance<JsonObject>().mapNotNull { row ->
            val path = (row["path"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 384 } ?: return@mapNotNull null
            buildJsonObject {
                put("path", path)
                for (key in listOf("blob_sha", "sha", "start_line", "end_line", "symbol", "kind", "confidence")) {
                    (row[key] as? JsonPrimitive)?.takeIf { it.toString().length <= 160 }?.let { put(key, it) }
                }
            }
        }
        val terms = taskRequest?.let(GitHubTaskContextBundle::terms).orEmpty()
        val rankedPaths = if (terms.isEmpty()) {
            paths
        } else {
            paths.sortedByDescending { row ->
                val candidate = GitHubTaskContextBundle.terms(row.toString())
                terms.count(candidate::contains)
            }
        }
        return bounded(
            buildJsonObject {
                put("schema", "github.semantic-summary.v1")
                put("operation", "repository_graph")
                (arguments["action"] as? JsonPrimitive)?.let { put("action", it) }
                put("source_result_sha256", GitHubEvidenceBook.digest(source.toString()))
                put("hash_scope", "IMMUTABLE_SOURCE_RESULT")
                put("scope", "Captured graph observations; candidates and selected ranges are not source-delivery or executed-test proof.")
                put("source_read_verified", false)
                put("freshness", "CAPTURED_OBSERVATION")
                capturedAtMillis?.let { put("captured_at_epoch_ms", it) }
                for (key in listOf("repository", "branch", "commit_sha", "source_sha", "tree_sha", "source_head_sha", "map_source", "graph_source", "status", "source_coverage_state", "parser_version", "index_digest", "reference_digest", "analysis_kind", "compiler_resolution", "expected_files", "processed_files", "prepared_through", "cached_files", "inventory_files", "coverage_scope", "coverage_complete", "tree_complete", "graph_truncated", "retryable_files", "has_more", "complete", "qualification_scope", "qualification_complete", "observed_at_ms", "indexed_at_ms")) {
                    ((source[key] ?: graph[key]) as? JsonPrimitive)?.takeIf { it.toString().length <= 384 }?.let { put(key, it) }
                }
                val checkpoint = source["index_checkpoint"] as? JsonObject
                for (key in listOf("index_outcome_unknown", "current_index_outcome_unknown", "requires_reconciliation", "recovery_action")) {
                    ((source[key] ?: checkpoint?.get(key)) as? JsonPrimitive)?.takeIf { it.toString().length <= 160 }?.let { put(key, it) }
                }
                // Keep exact returned handles. A large or omitted handle is not
                // replaced with a guessed cursor or an automatic index request.
                for (key in listOf("index_cursor", "next_index_cursor", "next_cursor", "result_cursor")) {
                    val value = source[key] ?: continue
                    if (value is JsonPrimitive && value.isString && value.content.length <= 512) put(key, value) else put("continuation_omitted", true)
                }
                val coverage = source["coverage"] as? JsonObject
                coverage?.let {
                    put("coverage", JsonObject(it.filterValues { value -> value is JsonPrimitive && value.toString().length <= 160 }.entries.take(12).associate { entry -> entry.toPair() }))
                }
                if (paths.isNotEmpty()) {
                    put("path_observations", JsonArray(rankedPaths.take(4)))
                    put("paths_observed", paths.size)
                    put("path_preview_complete", paths.size <= 4)
                }
                val tests = (source["test_candidates"] ?: source["test_paths"]) as? JsonArray
                tests?.let {
                    put("test_candidates", JsonArray(it.filterIsInstance<JsonPrimitive>().filter { value -> value.isString && value.content.length <= 384 }.take(3)))
                    put("test_candidates_are_execution", false)
                }
            }
        )
    }

    private fun bounded(summary: JsonObject): JsonObject {
        val maximum = 1200
        if (summary.toString().length <= maximum) return summary
        val priority = listOf(
            "schema", "operation", "action", "source_result_sha256", "hash_scope", "source_read_verified", "freshness", "captured_at_epoch_ms",
            "index_outcome_unknown", "current_index_outcome_unknown", "requires_reconciliation", "recovery_action", "commit_sha", "source_head_sha", "source_sha",
            "coverage_complete", "tree_complete", "source_coverage_state", "prepared_through", "has_more", "index_cursor", "next_index_cursor", "next_cursor", "result_cursor",
            "paths_observed", "test_candidates_are_execution", "path_observations", "path_preview_complete", "scope"
        )
        val result = linkedMapOf<String, kotlinx.serialization.json.JsonElement>("summary_truncated" to JsonPrimitive(true))
        for (key in priority + summary.keys) {
            if (key in result) continue
            var value = summary[key] ?: continue
            if (key == "path_preview_complete") {
                value = JsonPrimitive(value == JsonPrimitive(true) && result["path_observations"] == summary["path_observations"])
            }
            if (value is JsonArray) {
                var rows = value.toList()
                // Reserve the completeness field while fitting paths. It must
                // describe retained rows, not whether unrelated metadata fit.
                val flags = if (key == "path_observations") mapOf("path_preview_complete" to JsonPrimitive(false)) else emptyMap()
                while (rows.isNotEmpty() && JsonObject(result + (key to JsonArray(rows)) + flags).toString().length > maximum) rows = rows.dropLast(1)
                if (rows.isEmpty()) continue
                value = JsonArray(rows)
            }
            if (JsonObject(result + (key to value)).toString().length <= maximum) result[key] = value
        }
        return JsonObject(result)
    }
}
