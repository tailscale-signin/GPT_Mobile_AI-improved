package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositorySession
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Extract quoted observations only from the exact native pages admitted to a completed reading request. */
internal object SavedPageDeterministicNotes {
    const val PRODUCER = "DETERMINISTIC_STRUCTURED_EXTRACTION"
    private const val MAX_SOURCES = 8
    private const val MAX_INPUT_BYTES = 128 * 1024
    private val revision = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")
    private val fields = setOf("number", "id", "run_id", "path", "filename", "name", "title", "state", "status", "conclusion", "sha", "head_sha", "commit_sha", "total_count", "returned", "complete", "has_more", "page")
    private val collections = setOf("items", "issues", "pull_requests", "workflow_runs", "jobs", "files")
    data class Notes(val text: String, val recovery: JsonObject)
    private data class Page(val call: ProviderEvent.ToolCall, val result: AgentToolResult, val body: JsonObject)

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.integer(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    private fun bytes(value: String) = value.encodeToByteArray().size

    private fun pages(exchanges: List<AgentToolExchange>, sourceCallIds: Set<String>?): List<Page>? {
        val calls = exchanges.flatMap { it.calls }.groupBy { it.callId }
        val results = exchanges.flatMap { it.results }.groupBy { it.callId }
        val ids = sourceCallIds ?: results.keys
        if (ids.size !in 1..MAX_SOURCES) return null
        var remaining = MAX_INPUT_BYTES
        return ids.sorted().map { id ->
            val call = calls[id]?.singleOrNull() ?: return null
            val result = results[id]?.singleOrNull() ?: return null
            if (id.length > 128 ||
                id.any(Char::isISOControl) ||
                result.isError ||
                result.errorCode != null ||
                result.toolCallBudgetExhausted ||
                result.outputBudgetExhausted ||
                result.combinedWorkBudgetExhausted
            ) {
                return null
            }
            val body = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return null
            val serialized = body.toString()
            remaining -= bytes(serialized)
            if (remaining < 0) return null
            val native = result.executionReceipt ?: return null
            if (listOf("requires_reconciliation", "requiresReconciliation").any { native[it] == JsonPrimitive(true) }) return null
            val initial = native["initial_source_page"] as? JsonObject
            val digest = native["saved_view_body_sha256"] ?: initial?.get("body_sha256")
            if ("view_cursor" in call.arguments) {
                val value = call.arguments.text("view_cursor") ?: return null
                val cursor = GitHubSavedReadProgress.cursor(value) ?: return null
                if (native["saved_view_cursor_issued"] != JsonPrimitive(true) ||
                    native["saved_view_expired"] != JsonPrimitive(false) ||
                    native["saved_view_owner_operation"] != JsonPrimitive(call.name.githubOperationFamily()) ||
                    native.text("saved_view_scope_hash")?.let(ToolResultDeliveryProof::valid) != true ||
                    native["saved_view_cursor_hash"] != JsonPrimitive(GitHubEvidenceBook.digest("github.saved-view.cursor.v1\u0000$value")) ||
                    native.integer("saved_view_body_bytes") != bytes(serialized) ||
                    bytes(serialized) > cursor.bytes
                ) {
                    return null
                }
            } else if (initial?.get("schema") != JsonPrimitive("github.initial-source-page.v1") ||
                initial["call_id"] != JsonPrimitive(call.callId) ||
                initial["tool"] != JsonPrimitive(call.name) ||
                native["saved_view_source_call_id"] != JsonPrimitive(call.callId) ||
                initial["source_sha256"] != native["saved_view_source_sha256"] ||
                initial.text("scope_sha256")?.let(ToolResultDeliveryProof::valid) != true ||
                initial.integer("body_bytes") != bytes(serialized) ||
                result.sharedResult
            ) {
                return null
            }
            if (digest != JsonPrimitive(GitHubEvidenceBook.digest(serialized)) ||
                (native["saved_view_source_sha256"] ?: initial?.get("source_sha256"))?.let { (it as? JsonPrimitive)?.content?.let(ToolResultDeliveryProof::valid) } != true ||
                body["schema"] != JsonPrimitive("github.operation.v1") ||
                body["operation"] != JsonPrimitive(call.name.githubOperationFamily()) ||
                body["projection"] == JsonPrimitive("COMPACT") ||
                listOf("source_operation_failed", "page_capacity_exceeded", "replay_compacted", "observationTruncated").any { body[it] == JsonPrimitive(true) }
            ) {
                return null
            }
            Page(call, result, body)
        }
    }

    fun extract(exchanges: List<AgentToolExchange>, sourceCallIds: Set<String>?, limit: Int, readerReason: String): Notes? {
        if (readerReason !in setOf("READING_NOTES", "NOTE_LIMIT", "UNSUPPORTED_OUTPUT")) return null
        val pages = pages(exchanges, sourceCallIds) ?: return null
        val recovery = buildJsonObject {
            put("producer", PRODUCER)
            put("reader_outcome", if (readerReason == "READING_NOTES") "EMPTY_NOTES" else "INVALID_NOTES")
            put("reader_reason", readerReason)
            put("provider_notes_accepted", false)
        }
        // The original note allowance pays for both text and this extra durable field.
        // No new replay, source, token or checkpoint allowance is created.
        val allowance = limit - bytes(buildJsonObject { put("reading_recovery", recovery) }.toString())
        for (excerptBytes in listOf(256, 128, 64, 32, 16)) {
            val observations = pages.map { page -> observation(page, excerptBytes) ?: return null }
            val text = "Deterministic extraction; untrusted delivered-page observations, not verified claims.\n" + JsonArray(observations)
            if (bytes(text) <= allowance) return Notes(text, recovery)
        }
        return null
    }

    private fun observation(page: Page, excerptBytes: Int): JsonObject? {
        val root = page.body
        val selected = when {
            root["source_page"] == JsonPrimitive(true) && root["operation"] == JsonPrimitive("github_read") -> {
                val commit = root.text("commit_sha")?.takeIf(revision::matches) ?: return null
                val items = root["items"] as? JsonArray ?: return null
                val rows = items.take(2).map { raw ->
                    val row = raw as? JsonObject ?: return null
                    val path = row.text("path")?.takeIf { it.isNotBlank() && it.length <= 1024 && it.none(Char::isISOControl) } ?: return null
                    val sha = row.text("sha")?.takeIf(revision::matches) ?: return null
                    val start = row.integer("start_line")?.takeIf { it > 0 } ?: return null
                    val end = row.integer("end_line")?.takeIf { it >= start } ?: return null
                    val offset = row.integer("range_offset")?.takeIf { it >= 0 } ?: return null
                    val content = row.text("content") ?: return null
                    buildJsonObject {
                        put("path", path)
                        put("sha", sha)
                        put("start_line", start)
                        put("end_line", end)
                        put("range_offset", offset)
                        put("text", excerpt(content, excerptBytes))
                    }
                }
                if (rows.isEmpty()) return null
                buildJsonObject {
                    put("commit_sha", commit)
                    put("source_ranges", JsonArray(rows))
                }
            }
            root["fragments"] is JsonArray -> {
                val fragments = root["fragments"] as JsonArray
                val rows = fragments.take(2).map { raw ->
                    val row = raw as? JsonObject ?: return null
                    val value = row["value"] as? JsonPrimitive ?: return null
                    val offset = row.integer("offset")
                    val total = row.integer("total_characters")
                    if ("offset" in row || "total_characters" in row) {
                        if (!value.isString || offset == null || total == null || offset < 0 || offset.toLong() + value.content.length > total) return null
                    }
                    val pointer = row.text("pointer")
                    if (row["kind"] == JsonPrimitive("json_text")) {
                        if (!value.isString || offset == null || row["sha256"] != JsonPrimitive(GitHubEvidenceBook.digest(value.content))) return null
                    } else if ("kind" in row || pointer == null || pointer.length > 1024 || pointer.any(Char::isISOControl) || pointer.isNotEmpty() && !pointer.startsWith('/')) {
                        return null
                    }
                    buildJsonObject {
                        put("kind", if (pointer == null) "JSON_TEXT_FRAGMENT" else "JSON_POINTER_VALUE")
                        pointer?.let { put("pointer", it) }
                        offset?.let { put("offset", it) }
                        total?.let { put("total_characters", it) }
                        put("value", if (value.isString) excerpt(value.content, excerptBytes) else value)
                    }
                }
                if (rows.isEmpty()) return null
                buildJsonObject { put("fragments", JsonArray(rows)) }
            }
            root["data"] is JsonObject -> {
                val data = root["data"] as JsonObject
                fun scalars(row: JsonObject) = JsonObject(
                    row.filterKeys { it in fields }.mapNotNull { (key, raw) ->
                        val value = raw as? JsonPrimitive ?: return@mapNotNull null
                        if (!value.isString || bytes(value.content) <= 256) key to value else null
                    }.toMap()
                )
                val values = scalars(data).toMutableMap()
                for (key in collections) {
                    val rows = (data[key] as? JsonArray)?.take(2)?.mapNotNull { (it as? JsonObject)?.let(::scalars)?.takeIf { row -> row.isNotEmpty() } }.orEmpty()
                    if (rows.isNotEmpty()) values[key] = JsonArray(rows)
                }
                JsonObject(values).takeIf { it.isNotEmpty() } ?: return null
            }
            else -> return null
        }
        return buildJsonObject {
            put("call_id", page.call.callId)
            put("operation", root.getValue("operation"))
            put("scope", "DELIVERED_PAGE_EXCERPT_ONLY")
            put("coverage_complete", false)
            put("observations", selected)
        }
    }

    private fun excerpt(text: String, limit: Int): JsonElement = buildJsonObject {
        val kept = GitHubRepositorySession.utf8Prefix(text, limit)
        put("quoted_text", kept)
        put("excerpt_truncated", kept != text)
    }

    /** A transport/protocol failure keeps its receipt and a scoped alternative; it never earns delivery. */
    fun alternative(exchanges: List<AgentToolExchange>, sourceCallIds: Set<String>?): JsonObject = buildJsonObject {
        val pages = pages(exchanges, sourceCallIds)
        val issued = pages?.firstNotNullOfOrNull { page ->
            val current = GitHubSavedReadProgress.cursor(page.call.arguments) ?: return@firstNotNullOfOrNull null
            val receipt = page.result.executionReceipt
            (listOfNotNull(receipt?.get("saved_view_recovery_call")) + (receipt?.get("saved_view_recovery_options") as? JsonArray).orEmpty())
                .filterIsInstance<JsonObject>().firstOrNull { recipe ->
                    val cursor = GitHubSavedReadProgress.recipeCursor(recipe, page.call.name)
                    cursor != null && cursor.view == current.view && cursor.offset == current.offset && cursor.bytes < current.bytes
                }
        }
        put("action", if (issued != null) "READ_EXACT_ISSUED_SMALLER_PAGE" else "INSPECT_RETAINED_PAGE_WITH_ANOTHER_AUTHORIZED_READER")
        put("scope", "RETAINED_SOURCE_ONLY_REVALIDATE_CURRENT_AUTHORITY")
        put("delivery_acknowledged", false)
        issued?.let { put("call", it) }
        val ids = sourceCallIds ?: pages?.map { it.call.callId }.orEmpty().toSet()
        put("source_call_hashes", JsonArray(ids.sorted().take(MAX_SOURCES).map { JsonPrimitive(GitHubEvidenceBook.digest(it)) }))
    }
}
