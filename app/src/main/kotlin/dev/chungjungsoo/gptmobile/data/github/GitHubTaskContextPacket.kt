package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Projection never grants read authority or substitutes an excerpt for its immutable identity. */
internal object GitHubTaskContextPacket {
    const val MIN_BYTES = 1024
    private val diagnostic = setOf("test_paths", "source_read_progress", "source_read_progress_omitted", "stale_manifest_paths", "missing_paths", "wiring_candidates", "limitations", "cache", "ranking_explanation")

    fun fit(value: JsonObject, budgetBytes: Int, verbose: Boolean = false): JsonObject {
        val budget = budgetBytes.coerceAtMost(64_000)
        if (budget < MIN_BYTES) exhausted(budget)
        val fields = value.toMutableMap()
        if ("metadata_omitted" !in fields) fields["metadata_omitted"] = JsonPrimitive(false)
        var selectionTruncated = value["selection_truncated"] == JsonPrimitive(true)
        fun rows(key: String) = (fields[key] as? JsonArray).orEmpty()
        fun compact() {
            if (diagnostic.any { it in fields } || rows("features").any { it is JsonObject && it.keys.any { key -> key !in setOf("id", "freshness", "routing") } }) fields["metadata_omitted"] = JsonPrimitive(true)
            diagnostic.forEach(fields::remove)
            fields["features"] = JsonArray(
                rows("features").filterIsInstance<JsonObject>().take(3).map { feature ->
                    JsonObject(
                        feature.filterKeys { it in setOf("id", "freshness") } + listOfNotNull(
                            (feature["routing"] as? JsonObject)?.let { route ->
                                "routing" to JsonObject(route.filterKeys { it in setOf("entry", "role", "execution_authority") })
                            }
                        ).toMap()
                    )
                }
            )
            fields["projection"] = JsonPrimitive("COMPACT")
            fields["source_data_only"] = JsonPrimitive(true)
            fields["execution_authority"] = JsonPrimitive(false)
        }
        if (verbose) fields["projection"] = JsonPrimitive("FULL") else compact()
        fun refresh() {
            val ranges = rows("selected_ranges").filterIsInstance<JsonObject>()
            val source = ranges.filter { it["excerpt"] is JsonPrimitive && it["read_required"] != JsonPrimitive(true) }
            fields["selected_paths"] = JsonArray(ranges.mapNotNull { it["path"] }.distinct())
            fields["selection_truncated"] = JsonPrimitive(selectionTruncated)
            if (selectionTruncated && "source_complete" in fields) {
                fields["source_complete"] = JsonPrimitive(false)
                fields["source_completeness_scope"] = JsonPrimitive("DELIVERED_TASK_SELECTION")
            }
            fields["coverage"] = JsonObject(
                (fields["coverage"] as? JsonObject).orEmpty() + buildJsonObject {
                    put("selected_files", source.map { it["path"] }.distinct().size)
                    put("selected_source_bytes", source.sumOf { it.text("excerpt").encodeToByteArray().size })
                    put("selected_source_lines", source.sumOf { (it.number("end_line") - it.number("start_line") + 1).coerceAtLeast(0) })
                    put("exhaustive", false)
                    put("compiler_resolution", false)
                }
            )
            fields["source_readiness"] = JsonPrimitive(
                when {
                    fields["variant"] == JsonPrimitive("CURRENT") -> "DISABLED"
                    source.isNotEmpty() -> "SOURCE_WINDOWS_PREPARED"
                    rows("documents").isNotEmpty() -> "REFERENCES_ONLY"
                    rows("source_read_candidates").isNotEmpty() || ranges.isNotEmpty() -> "LEXICAL_PLAN_READY"
                    else -> "SOURCE_UNAVAILABLE"
                }
            )
        }
        fun measured(): JsonObject {
            refresh()
            return measure(JsonObject(fields))
        }
        fun fits() = measured().toString().encodeToByteArray().size <= budget
        if (fits()) return measured()
        // Verbose diagnostics are the first optional content to yield to source.
        compact()
        if (!fits()) fields.remove("hydration_call")
        val optional = listOf("features", "test_candidates", "documents", "source_read_candidates")
        while (!fits()) {
            val removable = optional.firstOrNull { key -> rows(key).isNotEmpty() && (key != "documents" || rows("selected_ranges").isNotEmpty()) && (key != "source_read_candidates" || rows("selected_ranges").isNotEmpty() || rows(key).size > 1) }
            if (removable != null) {
                fields[removable] = JsonArray(rows(removable).dropLast(1))
                if (removable in setOf("documents", "source_read_candidates")) selectionTruncated = true
                continue
            }
            val key = if (rows("selected_ranges").isNotEmpty()) {
                "selected_ranges"
            } else if (rows("documents").isNotEmpty()) {
                "documents"
            } else {
                null
            }
            if (key == null) {
                // The minimal identity/coverage record still cannot fit. Never
                // truncate hashes or pretend a larger packet honored this limit.
                exhausted(budget)
            }
            val originals = rows(key).toList()
            val row = originals.last() as? JsonObject
            val excerpt = row?.text("excerpt").orEmpty()
            val lines = excerpt.split('\n').let { if (row?.get("range_complete") == JsonPrimitive(false)) it.dropLast(1) else it }
            val start = row?.number("start_line") ?: 0
            val matched = row?.number("matched_line")?.takeIf { it > 0 }
            val offset = matched?.minus(start) ?: 0
            selectionTruncated = true
            if (row != null && excerpt.isNotEmpty() && start > 0 && offset in lines.indices) {
                val available = lines.drop(offset)
                var low = 1
                var high = available.size
                var accepted: JsonObject? = null
                while (low <= high) {
                    val count = low + (high - low) / 2
                    val text = available.take(count).joinToString("\n")
                    val candidate = JsonObject(
                        row + buildJsonObject {
                            put("start_line", start + offset)
                            put("end_line", start + offset + count - 1)
                            put("excerpt", text)
                            put("content_sha256", GitHubRepositoryStateStore.digest(text))
                            put("range_complete", true)
                            put("window_truncated", true)
                            if (key == "documents") put("section_complete", false)
                        }
                    )
                    fields[key] = JsonArray(originals.dropLast(1) + candidate)
                    if (fits()) {
                        accepted = candidate
                        low = count + 1
                    } else {
                        high = count - 1
                    }
                }
                if (accepted != null) {
                    fields[key] = JsonArray(originals.dropLast(1) + accepted)
                    return measured()
                }
            }
            fields[key] = JsonArray(originals.dropLast(1))
            if (originals.size == 1 && row != null) {
                val pointer = JsonObject(
                    row.filterKeys { it in setOf("path", "blob_sha", "start_line", "end_line", "matched_line", "source_sha", "commit_sha", "repository") } + buildJsonObject {
                        put("source_loaded", true)
                        put("source_delivered", false)
                        put("read_required", true)
                        put("deferred_reason", "OUTPUT_BUDGET")
                    }
                )
                fields["source_read_candidates"] = JsonArray(listOf(pointer))
            }
        }
        return measured()
    }

    /** Counts cover serialized framing; no selected-tokenizer count is claimed. */
    fun measure(value: JsonObject): JsonObject {
        var result = JsonObject(
            value + buildJsonObject {
                put("token_count", JsonNull)
                put("token_count_basis", "UNKNOWN_WITHOUT_SELECTED_TOKENIZER")
                put("token_estimate_basis", "UTF8_BYTES_DIVIDED_BY_THREE")
            }
        )
        repeat(4) {
            val text = result.toString()
            result = JsonObject(
                result + buildJsonObject {
                    put("content_bytes", text.encodeToByteArray().size)
                    put("bytes", text.encodeToByteArray().size)
                    put("token_estimate", TextTokenEstimate.estimate(text))
                }
            )
        }
        return result
    }

    private fun exhausted(budget: Int): Nothing = throw GitHubReadValidation(
        "OUTPUT_LIMIT",
        buildJsonObject {
            put("reason", "The remaining output allowance cannot retain task context identity and coverage.")
            put("remaining_tool_bytes", budget.coerceAtLeast(0))
        }
    )
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.intOrNull ?: 0
}
