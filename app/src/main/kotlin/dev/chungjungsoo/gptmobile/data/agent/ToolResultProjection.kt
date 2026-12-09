package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Display-only projection. Original records and native continuation authority stay retained. */
internal object ToolResultProjection {
    private val recipeKeys = setOf("continuation_call", "continuation_options", "recovery_call", "recovery_options", "source_recovery_call", "next_call")
    private val identityKeys = setOf("id", "node_id", "path", "repository", "owner", "repo", "ref", "commit_sha", "source_sha", "blob_sha", "url", "kind", "name")
    private val controlKeys = setOf("error", "error_code", "code", "reason", "status", "outcome", "coverage", "source_complete", "complete", "has_more", "next_cursor", "cursor", "continuation_required", "requires_reconciliation", "execution", "notice", "indexedFallback", "graph", "metadata", "compiler_resolution", "compiler_resolved", "confidence", "analysis_kind", "source_coverage_state", "coverage_complete", "source_identity_kind", "source_read_verified", "source_projection_delivered")
    private val dataKeys = setOf("documents", "selected_ranges", "source_window", "matches", "hunks", "nodes", "edges", "items", "results", "data", "result", "excerpt")
    private val sourceKeys = setOf("text", "content", "source", "patch", "diff")
    private val signature = Regex("\\b(class|interface|object|enum|record|fun|def|function|typealias)\\s+|^[ \\t]*(public|protected|private|static|suspend|internal|override|open|final)[^;{}]*\\(")

    fun compact(value: JsonElement, maxBytes: Int): ToolResultContent {
        val budget = maxBytes.coerceAtLeast(0)
        if (bytes(value) <= budget) return ToolResultContent.Json(value)
        if (budget < 96) return ToolResultContent.Text(truncateUtf8("Projected evidence needs more space; original retained.", budget))
        val marker = linkedMapOf<String, JsonElement>(
            "projection_only" to JsonPrimitive(true),
            "evidence_complete" to JsonPrimitive(false)
        )
        val available = (budget - bytes(JsonObject(marker)) - 9).coerceAtLeast(0)
        var visited = 0
        fun project(element: JsonElement, limit: Int, depth: Int): JsonElement? {
            if (limit < 2 || depth > 12 || visited++ >= 2048) return null
            if (bytes(element) <= limit) return element
            return when (element) {
                is JsonPrimitive -> {
                    if (!element.isString || limit < 40) return null
                    var textLimit = (limit - 35).coerceAtLeast(0)
                    var excerpt: JsonObject
                    do {
                        excerpt = JsonObject(mapOf("excerpt" to JsonPrimitive(truncateUtf8(element.content, textLimit)), "truncated" to JsonPrimitive(true)))
                        textLimit /= 2
                    } while (bytes(excerpt) > limit && textLimit > 0)
                    excerpt.takeIf { bytes(it) <= limit }
                }
                is JsonArray -> {
                    val kept = mutableListOf<JsonElement>()
                    var remaining = limit - 2
                    for (entry in element.take(64)) {
                        if (remaining < 8) break
                        // One huge row must not evict every useful neighboring row.
                        val allocation = if (kept.isEmpty() && element.size > 1) maxOf(remaining / 2, minOf(512, remaining)) else remaining
                        val selected = project(entry, allocation, depth + 1) ?: continue
                        val cost = bytes(selected) + if (kept.isEmpty()) 0 else 1
                        if (cost <= remaining) {
                            kept += selected
                            remaining -= cost
                        }
                    }
                    JsonArray(kept).takeIf { kept.isNotEmpty() }
                }
                is JsonObject -> {
                    val kept = linkedMapOf<String, JsonElement>()
                    fun add(key: String, child: JsonElement): Boolean {
                        if (key.length > 128) return false
                        val candidate = JsonObject(kept + (key to child))
                        if (bytes(candidate) > limit) return false
                        kept[key] = child
                        return true
                    }
                    val ordered = element.entries.take(128).sortedBy { (key, _) ->
                        when (key) {
                            in recipeKeys -> 0
                            in identityKeys -> 1
                            in controlKeys -> 2
                            in dataKeys, in sourceKeys -> 3
                            "schema", "limitations", "source_read_progress", "test_candidates" -> 9
                            else -> 5
                        }
                    }
                    for ((key, child) in ordered) {
                        val remaining = limit - bytes(JsonObject(kept)) - bytes(JsonPrimitive(key)) - 2
                        if (remaining < 4) continue
                        // Never cut opaque cursors, hashes, identifiers or executable recipes.
                        if (key in recipeKeys || key in identityKeys || key.contains("cursor", ignoreCase = true) || listOf("sha", "sha256", "hash", "digest").any { key.endsWith(it, ignoreCase = true) }) {
                            if (bytes(child) <= remaining && (key !in recipeKeys || bytes(child) <= limit / 2)) add(key, child)
                            continue
                        }
                        if (key in sourceKeys && child is JsonPrimitive && child.isString && bytes(child) > remaining) {
                            val start = (element["start_line"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
                            val outline = child.content.lineSequence().withIndex().filter { signature.containsMatchIn(it.value) }.take(24).map { line ->
                                JsonObject(
                                    buildMap {
                                        put("signature", JsonPrimitive(line.value.trim().take(240)))
                                        // A snippet without a native start line has no verified absolute line numbers.
                                        if (start != null) put("line", JsonPrimitive(start + line.index))
                                    }
                                )
                            }.toList()
                            if (outline.isNotEmpty()) {
                                project(JsonArray(outline), (remaining - 16).coerceAtLeast(0), depth + 1)?.let { add("source_outline", it) }
                            } else {
                                project(child, (remaining - 16).coerceAtLeast(0), depth + 1)?.let { add("${key}_excerpt", it) }
                            }
                        } else {
                            val allocation = if (key in controlKeys) minOf(remaining, maxOf(96, limit / 3)) else remaining
                            project(child, allocation, depth + 1)?.let { add(key, it) }
                        }
                    }
                    if (kept.isEmpty()) {
                        // The record still supplies a useful structural outline when values do not fit.
                        for (key in element.keys.take(8)) {
                            if (!add("fields", JsonArray((kept["fields"] as? JsonArray).orEmpty() + JsonPrimitive(key.take(64))))) break
                        }
                    }
                    JsonObject(kept).takeIf { kept.isNotEmpty() }
                }
            }
        }
        val selected = project(value, available, 0)
        marker["data"] = selected ?: JsonPrimitive("Retained record exceeds this display allowance.")
        val result = JsonObject(marker)
        return if (bytes(result) <= budget) ToolResultContent.Json(result) else ToolResultContent.Text(truncateUtf8("Projected evidence needs more space; original retained.", budget))
    }

    private fun bytes(value: JsonElement) = ReplayUtf8.byteCount(value.toString()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
