package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Deterministic queries over one exact captured body; neither a remote read nor a coverage grant. */
internal object GitHubSavedEvidenceQuery {
    private const val MAX_RECORDS = 100_000
    private const val MAX_POINTER_CHARACTERS = 512
    private val issueColumns = setOf("number", "title", "state", "updated_at", "created_at", "html_url", "labels", "assignees", "comments")
    private val keys = setOf("path", "where", "select", "limit", "after", "count_only")
    private val cursor = Regex("sq1:([a-f0-9]{64}):([0-9]{1,6})")
    private val invalidEscape = Regex("~(?![01])")
    private val arrayIndex = Regex("[1-9][0-9]*")

    data class Result(val body: JsonObject, val errorCode: String? = null, val recovery: JsonObject? = null)

    fun schema(): JsonObject = buildJsonObject {
        put("type", "object")
        put("description", "RFC 6901 path selects a captured array; where applies typed AND equality (null differs from missing), select uses relative pointers such as /number and /title. count_only returns captured counts; copy after exactly. Empty pointer=root, ~0=~, ~1=/.")
        put("additionalProperties", false)
        put("required", JsonArray(listOf(JsonPrimitive("path"))))
        put(
            "properties",
            buildJsonObject {
                put("path", pointerSchema())
                put(
                    "where",
                    buildJsonObject {
                        put("type", "object")
                        put("maxProperties", 8)
                        put("additionalProperties", buildJsonObject { put("type", JsonArray(listOf("string", "number", "boolean", "null").map(::JsonPrimitive))) })
                    }
                )
                put(
                    "select",
                    buildJsonObject {
                        put("type", "array")
                        put("maxItems", 16)
                        put("uniqueItems", true)
                        put("items", pointerSchema())
                    }
                )
                put(
                    "limit",
                    buildJsonObject {
                        put("type", "integer")
                        put("minimum", 1)
                        put("maximum", 100)
                    }
                )
                put(
                    "count_only",
                    buildJsonObject {
                        put("type", "boolean")
                    }
                )
                put(
                    "after",
                    buildJsonObject {
                        put("type", "string")
                        put("maxLength", 80)
                    }
                )
            }
        )
    }

    private fun pointerSchema() = buildJsonObject {
        put("type", "string")
        put("maxLength", MAX_POINTER_CHARACTERS)
    }

    fun execute(
        source: JsonElement,
        sourceSha256: String,
        sourceIdentity: JsonObject,
        operation: String,
        modelName: String,
        viewCursor: String,
        query: JsonObject,
        byteLimit: Int
    ): Result {
        fun error(reason: String, message: String, code: String = "INVALID_ARGUMENTS") = Result(
            buildJsonObject {
                put("schema", "github.operation.v1")
                put("operation", operation)
                put("source_sha256", sourceSha256)
                put("query_error", reason)
                put("message", message)
                put("remote_dispatched", false)
                put("source_coverage_advanced", false)
            },
            code
        )
        if (query.keys.any { it !in keys }) return error("SAVED_QUERY_FIELDS_INVALID", "Use only path, where, select, limit, count_only and the exact query after cursor.")
        val path = (query["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return error("SAVED_QUERY_PATH_REQUIRED", "Provide the JSON pointer of a captured array.")
        val pathSegments = segments(path) ?: return error("SAVED_QUERY_PATH_INVALID", "The selected array path must be a valid bounded JSON pointer.")
        val filters = when (val value = query["where"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> value
            else -> return error("SAVED_QUERY_FILTER_INVALID", "where must map relative JSON pointers to scalar values.")
        }
        if (filters.size > 8 || filters.values.any { value -> value !is JsonPrimitive || ReplayJsonBytes.countCharactersUpTo(value, 1024) > 1024 }) {
            return error("SAVED_QUERY_FILTER_INVALID", "Use at most eight bounded scalar equality filters with valid JSON pointers.")
        }
        val filterSegments = filters.keys.associateWith(::segments)
        if (filterSegments.values.any { it == null }) {
            return error("SAVED_QUERY_FILTER_INVALID", "Use at most eight bounded scalar equality filters with valid JSON pointers.")
        }
        val selected = when (val value = query["select"]) {
            null -> emptyList()
            is JsonArray -> {
                if (value.size > 16) return error("SAVED_QUERY_PROJECTION_INVALID", "Use at most sixteen distinct bounded JSON pointers.")
                // Accept familiar issue column names only on the initial local list
                // projection. Subsequent pages must use our exact canonical recipe.
                val columns = operation == "github_issue" && path == "/items" && "after" !in query
                value.map { item ->
                    val pointer = (item as? JsonPrimitive)?.takeIf { it.isString }?.content
                        ?: return error("SAVED_QUERY_PROJECTION_INVALID", "select must contain JSON pointer strings.")
                    if (columns && pointer in issueColumns) "/$pointer" else pointer
                }
            }
            else -> return error("SAVED_QUERY_PROJECTION_INVALID", "select must contain JSON pointer strings.")
        }
        val selectedSegments = selected.associateWith(::segments)
        if (selected.size > 16 || selected.distinct().size != selected.size || selectedSegments.values.any { it == null }) {
            return error("SAVED_QUERY_PROJECTION_INVALID", "Use at most sixteen distinct bounded JSON pointers.")
        }
        val limit = when (val value = query["limit"]) {
            null -> 25
            is JsonPrimitive -> value.takeUnless { it.isString }?.intOrNull
            else -> null
        } ?: return error("SAVED_QUERY_LIMIT_INVALID", "limit must be an integer from 1 through 100.")
        if (limit !in 1..100) return error("SAVED_QUERY_LIMIT_INVALID", "limit must be an integer from 1 through 100.")
        val countOnly = when (val value = query["count_only"]) {
            null -> false
            is JsonPrimitive -> value.takeUnless { it.isString }?.booleanOrNull
            else -> null
        } ?: return error("SAVED_QUERY_COUNT_INVALID", "count_only must be a boolean.")
        if (countOnly && (selected.isNotEmpty() || "after" in query)) return error("SAVED_QUERY_COUNT_INVALID", "A count-only query cannot select record fields or continue a record cursor.")
        val array = at(source, pathSegments) as? JsonArray
        if (array == null) {
            // Only disclose known collection names. An untrusted property name is not a query instruction.
            val candidates = if (source is JsonObject) {
                listOf("items", "pull_requests", "workflow_runs", "jobs", "check_runs", "comments", "files").filter { source[it] is JsonArray }
            } else {
                emptyList()
            }
            val guidance = when {
                candidates.isNotEmpty() -> "Captured array paths include " + candidates.joinToString { "/$it" } + ". Use only the collection needed for this request."
                operation == "github_issue" && source is JsonObject && source["issue"] is JsonObject -> "This is one issue. Read its saved page without view_query."
                else -> "Read the saved page without view_query to check its structure."
            }
            return error("SAVED_QUERY_ARRAY_REQUIRED", "The requested path does not select a captured array. $guidance")
        }
        if (array.size > MAX_RECORDS) return error("SAVED_QUERY_SCAN_LIMIT", "The captured array exceeds the bounded local scan allowance; select a smaller captured collection.", "SAVED_VIEW_PAGE_CAPACITY")
        val canonical = buildJsonObject {
            put("path", path)
            put("where", JsonObject(filters.toSortedMap()))
            put("select", JsonArray(selected.map(::JsonPrimitive)))
            put("limit", limit)
            put("count_only", countOnly)
        }
        val identity = GitHubRepositoryStateStore.digest(
            buildJsonObject {
                put("schema", "github.saved-evidence-query-identity.v1")
                put("source", sourceIdentity)
                put("source_sha256", sourceSha256)
                put("view_id", viewCursor.substringBefore(':'))
                put("operation", operation)
                put("model_tool", modelName)
                put("query", canonical)
            }.toString()
        )
        val after = when (val value = query["after"]) {
            null -> null
            is JsonPrimitive -> value.takeIf { it.isString }?.content ?: return error("SAVED_QUERY_CURSOR_INVALID", "Copy the exact query after cursor.")
            else -> return error("SAVED_QUERY_CURSOR_INVALID", "Copy the exact query after cursor.")
        }
        val offset = if (after == null) {
            0
        } else {
            val match = cursor.matchEntire(after) ?: return error("SAVED_QUERY_CURSOR_INVALID", "A query after cursor has the sq1 domain; remote and saved-view cursors cannot be substituted.")
            if (match.groupValues[1] != identity) return error("SAVED_QUERY_CURSOR_MISMATCH", "The query, captured source, repository, revision or account differs from this query cursor. Start the intended query without after.")
            match.groupValues[2].toInt()
        }
        val matched = SavedQueryMatchWindow.scan(array.size, offset, limit, countOnly) { index ->
            filters.all { (pointer, expected) -> at(array[index], requireNotNull(filterSegments[pointer])) == expected }
        }
        if (offset > matched.total) return error("SAVED_QUERY_CURSOR_RANGE", "The query cursor lies outside the exact retained match set.")
        val records = mutableListOf<JsonObject>()
        var end = offset
        fun recipe(next: Int) = buildJsonObject {
            put("tool", modelName)
            put(
                "arguments",
                buildJsonObject {
                    put("view_cursor", viewCursor)
                    put("view_query", if (countOnly) canonical else JsonObject(canonical + ("after" to JsonPrimitive("sq1:$identity:$next"))))
                }
            )
        }
        fun envelope() = buildJsonObject {
            put("schema", "github.operation.v1")
            put("operation", operation)
            put("source_sha256", sourceSha256)
            put(
                "query_result",
                buildJsonObject {
                    put("schema", "github.saved-evidence-query.v1")
                    put("scope", "CAPTURED_ARRAY_ONLY")
                    put("source_identity", sourceIdentity)
                    put("query_sha256", identity)
                    put("cursor_domain", "SAVED_QUERY_RECORDS")
                    put("ordering", "CAPTURED_SOURCE_ORDER")
                    put("path", path)
                    put("captured_records", array.size)
                    put("matched_records", matched.total)
                    put("match_count_complete", true)
                    put("records_requested", !countOnly)
                    put("returned_offset", offset)
                    put("returned_end", end)
                    put("returned_records", records.size)
                    put("full_match_set_returned", offset == 0 && end == matched.total)
                    put("has_more", !countOnly && end < matched.total)
                    put("remote_inventory_completeness", "NOT_INFERRED")
                    put("legacy_fragment_coverage_advanced", false)
                    put("records", JsonArray(records))
                }
            )
            put("recovery_call", recipe(offset))
            if (!countOnly && end < matched.total) put("continuation_call", recipe(end))
        }

        // A rejected candidate may itself be megabytes. Bound the measurement
        // before rendering it, while retaining the exact wire-size check for fits.
        fun fits(body: JsonObject): Boolean =
            ReplayJsonBytes.countUpTo(body, byteLimit) <= byteLimit && body.toString().encodeToByteArray().size <= byteLimit

        while (!countOnly && end < matched.total && records.size < limit) {
            val index = matched.indexes[end - offset]
            val row = array[index]
            records += buildJsonObject {
                put("source_pointer", "$path/$index")
                put("complete_record", selected.isEmpty())
                if (selected.isEmpty()) {
                    put("record", row)
                } else {
                    val fields = selected.mapNotNull { pointer -> at(row, requireNotNull(selectedSegments[pointer]))?.let { pointer to it } }.toMap()
                    put("fields", JsonObject(fields))
                    put("missing_fields", JsonArray(selected.filter { it !in fields }.map(::JsonPrimitive)))
                }
            }
            end++
            if (!fits(envelope())) {
                records.removeAt(records.lastIndex)
                end--
                break
            }
        }
        val result = envelope()
        if ((!countOnly && end < matched.total && records.isEmpty()) || !fits(result)) {
            return error("SAVED_QUERY_RECORD_TOO_LARGE", "A whole selected record and its provenance do not fit the current result allowance. Narrow select or use the original saved page; no record cursor advanced.", "SAVED_VIEW_PAGE_CAPACITY")
        }
        return Result(result)
    }

    private fun segments(pointer: String): List<String>? {
        if (pointer.length > MAX_POINTER_CHARACTERS || pointer.any(Char::isISOControl)) return null
        if (pointer.isEmpty()) return emptyList()
        if (!pointer.startsWith('/')) return null
        val parts = pointer.substring(1).split('/')
        if (parts.size > 32) return null
        return parts.map { part ->
            if (invalidEscape.containsMatchIn(part)) return null
            part.replace("~1", "/").replace("~0", "~")
        }
    }

    private fun at(root: JsonElement, parts: List<String>): JsonElement? {
        var value = root
        for (part in parts) {
            value = when (val parent = value) {
                is JsonObject -> parent[part]
                is JsonArray -> part.takeIf { it == "0" || arrayIndex.matches(it) }?.toIntOrNull()?.let(parent::getOrNull)
                is JsonPrimitive -> null
            } ?: return null
        }
        return value
    }
}
