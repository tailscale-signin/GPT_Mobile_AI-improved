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
        val budget = maxBytes.coerceIn(0, Int.MAX_VALUE - 1)
        fun bytes(element: JsonElement) = ReplayJsonBytes.countUpTo(element, budget).toInt()
        if (bytes(value) <= budget) return ToolResultContent.Json(value)
        if (budget < 96) return ToolResultContent.Text(truncateUtf8("Projected evidence needs more space; original retained.", budget))
        val marker = linkedMapOf<String, JsonElement>(
            "projection_only" to JsonPrimitive(true),
            "evidence_complete" to JsonPrimitive(false)
        )
        val available = (budget - bytes(JsonObject(marker)) - 9).coerceAtLeast(0)
        var visited = 0
        // One bounded lexical scan allowance for the entire projection. Minified
        // sources and huge lines must not allocate body-sized substrings or keep
        // the regex engine occupied after the display budget has been exhausted.
        var remainingOutlineScan = 256 * 1024
        fun sourceOutline(source: String, start: Int?): Pair<List<JsonObject>, Boolean> {
            val limit = minOf(source.length, remainingOutlineScan)
            remainingOutlineScan -= limit
            val rows = mutableListOf<JsonObject>()
            var complete = limit == source.length
            var offset = 0
            var lineIndex = 0
            while (offset < limit && rows.size < 24) {
                var end = offset
                while (end < limit && source[end] != '\n' && source[end] != '\r') end++
                if (end == limit && limit < source.length) {
                    complete = false
                    break
                }
                if (end - offset <= 1024) {
                    val line = source.substring(offset, end)
                    if (signature.containsMatchIn(line)) {
                        val trimmed = line.trim()
                        rows += JsonObject(
                            buildMap {
                                put("signature", JsonPrimitive(trimmed.take(240)))
                                if (trimmed.length > 240) put("signature_complete", JsonPrimitive(false))
                                // No native line origin means no verified absolute line number.
                                val absolute = start?.toLong()?.plus(lineIndex)
                                if (absolute != null && absolute <= Int.MAX_VALUE) put("line", JsonPrimitive(absolute))
                            }
                        )
                    }
                } else {
                    complete = false
                }
                offset = end
                if (offset < limit && source[offset] == '\r') offset++
                if (offset < limit && source[offset] == '\n') offset++
                lineIndex++
            }
            return rows to (complete && offset >= source.length)
        }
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
                            val (outline, scanComplete) = sourceOutline(child.content, start)
                            if (outline.isNotEmpty()) {
                                // Partial lexical coverage must not masquerade as a full scan.
                                if (!scanComplete) add("source_outline_scan_complete", JsonPrimitive(false))
                                val outlineAllowance = limit - bytes(JsonObject(kept)) - 20
                                project(JsonArray(outline), outlineAllowance.coerceAtLeast(0), depth + 1)?.let { add("source_outline", it) }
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
}
