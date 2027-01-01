package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes
import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubExecutionJournal
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** An authorized local cursor delivers every record before advancing a remote page. */
internal class GitHubResultViews(
    private val now: () -> Long = System::currentTimeMillis,
    private val pageBytes: Int = 8 * 1024,
    private val capacityBytes: Int = 4 * 1024 * 1024
) {
    init {
        require(pageBytes >= 2048)
    }
    private data class Entry(val scope: String, val operation: String, val modelName: String, val fragments: List<JsonObject>, val metadata: JsonObject, val continuations: List<JsonObject>, val expires: Long, val bytes: Int, val originalError: Boolean, val originalErrorCode: String?, val pageBytes: Int, val context: JsonObject, val sourceRecovery: JsonObject?, val issuedCursors: MutableSet<String> = mutableSetOf(), val failedPersistenceCursors: MutableSet<String> = mutableSetOf(), val compressedSource: ByteArray? = null, val sourceCharacters: Int = 0, val sourceSha256: String? = null, val sourceCallId: String? = null, val compactProjection: Boolean = false, val payloadSha256: String? = null, val querySource: ByteArray? = null, val queryCharacters: Int = 0, var pendingLocalPage: Boolean = false) {
        val fragmentCount: Int get() = if (compressedSource == null) fragments.size else (sourceCharacters + SOURCE_FRAGMENT_CHARACTERS - 1) / SOURCE_FRAGMENT_CHARACTERS
    }
    private data class EvictedView(
        val scope: String,
        val operation: String,
        val modelName: String,
        val reason: String,
        val recovery: JsonObject?,
        val cursors: Set<String>,
        val expires: Long,
        val context: JsonObject,
        val sourceSha256: String?
    )
    private val entries = LinkedHashMap<String, Entry>()
    private val evicted = LinkedHashMap<String, EvictedView>()
    private var retainedBytes = 0
    private class FragmentCapacity : RuntimeException()
    private class FragmentBuffer(private val limit: Int) {
        val records = mutableListOf<JsonObject>()
        var bytes = 0L
            private set

        operator fun plusAssign(record: JsonObject) {
            val cost = record.toString().toByteArray().size * 2L + 256
            if (bytes + cost > limit) throw FragmentCapacity()
            bytes += cost
            records += record
        }
    }

    fun present(scope: String, operation: String, modelName: String, upstream: AgentToolResult, request: JsonObject = JsonObject(emptyMap()), maxPageBytes: Int = pageBytes, firstPageBytes: Int? = null, sourceCorrection: JsonObject? = null, capture: ((Pair<String, JsonObject>) -> Unit)? = null): AgentToolResult {
        val pageBytes = minOf(this.pageBytes, maxPageBytes.coerceAtLeast(2048))
        // Only the first look may be larger. Every cursor keeps the page size that recovery and replay accept.
        val firstBytes = maxOf(pageBytes, minOf(firstPageBytes ?: 0, MAX_FIRST_PAGE_BYTES))
        fun value(content: ToolResultContent): JsonElement? = when (content) {
            is ToolResultContent.Json -> content.value
            is ToolResultContent.Text -> runCatching { Json.parseToJsonElement(content.text) }.getOrNull() ?: JsonPrimitive(content.text)
            is ToolResultContent.ResourceLinks -> null
        }
        val display = value(upstream.content) ?: return upstream
        val value = upstream.retainedContent?.let(::value) ?: display
        val bytes = ReplayJsonBytes.countUpTo(value, MAX_SERIALIZED_SOURCE_BYTES)
        if (bytes > MAX_SERIALIZED_SOURCE_BYTES) return overflow(upstream, operation, modelName, value, request)
        val sourcePages = operation == "github_read" &&
            !upstream.isError &&
            bytes > pageBytes / 2 &&
            GitHubSourcePages.supports(value)
        // Full source ranges still use code-first pages. The complete original
        // envelope remains in the same immutable view; response_detail must not
        // force callers through schema/metadata fragments before their source.
        if (sourcePages) {
            val recipes = mutableListOf<JsonObject>()
            retainContinuations(value, "", operation, modelName, request, recipes)
            if (recipes.toString().encodeToByteArray().size <= pageBytes / 4) {
                return compressed(scope, upstream, operation, modelName, value, request, pageBytes, firstBytes, display, capture, sourcePages = true)
            }
        }
        val continuations = mutableListOf<JsonObject>()
        val body = retainContinuations(value, "", operation, modelName, request, continuations)
        val summary = (value as? JsonObject)?.let { dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary.from(operation, request, it) }
        val displayBody = if (display == value) body else retainContinuations(display, "", operation, modelName, request, mutableListOf())
        if (upstream.isError &&
            display == value &&
            continuations.isEmpty() &&
            (
                upstream.errorCode in dev.chungjungsoo.gptmobile.data.github.GitHubTransportRecovery.codes ||
                    upstream.errorCode == "OUTPUT_LIMIT" ||
                    rejectedSourceRead(operation, value)
                )
        ) {
            val visible = buildJsonObject {
                put("schema", SCHEMA)
                put("operation", operation)
                put("local_page_complete", true)
                put("data", displayBody)
            }
            if (visible.toString().encodeToByteArray().size <= pageBytes) {
                return upstream.copy(content = ToolResultContent.Json(visible))
            }
        }
        val id = UUID.randomUUID().toString()
        val sourceRecovery = immutableRecovery(operation, modelName, request, value)
        val envelope = buildJsonObject {
            put("schema", SCHEMA)
            put("operation", operation)
            put("local_page_complete", true)
            put("saved_query_available", operation in QUERY_OPERATIONS)
            put("data", displayBody)
            summary?.let { put("semantic_summary", it) }
            if (display != value) put("original_available_via_recovery", true)
            put("recovery_call", savedCall(modelName, "$id:0:${recoveryPageBytes(pageBytes)}"))
            put("recovery_options", savedOptions(modelName, id, 0, pageBytes, MIN_RECOVERY_PAGE_BYTES))
            sourceRecovery?.let { put("source_recovery_call", it) }
            if (continuations.isNotEmpty()) {
                put("remote_continuations", JsonArray(continuations))
                if (continuations.size == 1) put("continuation_call", continuations.single().getValue("call"))
            }
        }
        val small = if (operation == "github_issue" && displayBody is JsonObject && display != value) {
            // Account for the complete wire envelope. The outer tool budget may
            // exceed this view's page size, especially on explicit full requests.
            val full = if (request["response_detail"] == JsonPrimitive("full")) {
                JsonObject(envelope - "original_available_via_recovery" + ("data" to body))
            } else {
                null
            }
            full?.takeIf { ReplayJsonBytes.countUpTo(it, firstBytes) <= firstBytes } ?: fitIssuePage(envelope, displayBody, firstBytes)
        } else {
            envelope
        }
        val compactOverflow = display != value && !upstream.isError && ReplayJsonBytes.countUpTo(small, firstBytes) > firstBytes
        if (bytes > MAX_SOURCE_BYTES) return compressed(scope, upstream, operation, modelName, value, request, pageBytes, firstBytes, display, capture, compactProjection = compactOverflow)
        var metadataBytes = 0
        val metadata = JsonObject(
            (value as? JsonObject).orEmpty().filter { (key, item) ->
                if (key !in METADATA) {
                    false
                } else {
                    val cost = key.length + ReplayJsonBytes.countUpTo(item, 256).toInt()
                    (cost <= 256 && metadataBytes + cost <= minOf(768, pageBytes / 8)).also { if (it) metadataBytes += cost }
                }
            }
        )
        val buffer = FragmentBuffer(capacityBytes)
        // Continuations too large for the final envelope remain exact, retrievable records.
        // They are appended only after every data fragment; no remote record is discarded.
        val lastContinuations = if (keepFinalCalls(operation, continuations, pageBytes)) continuations else emptyList()
        try {
            // Overflow must not expand the requested semantic projection back into signatures and raw metadata.
            fragment("", if (compactOverflow) displayBody else body, buffer, minOf(pageBytes, MIN_RECOVERY_PAGE_BYTES))
            if (lastContinuations.isEmpty()) {
                continuations.forEach { continuation ->
                    buffer += buildJsonObject {
                        put("kind", "remote_continuation")
                        put("continuation", continuation)
                    }
                }
            }
            if (lastContinuations.isNotEmpty()) buffer += buildJsonObject { put("kind", "continuation_boundary") }
        } catch (_: FragmentCapacity) {
            return compressed(scope, upstream, operation, modelName, value, request, pageBytes, firstBytes, display, capture, compactProjection = compactOverflow)
        }
        val fragments = buffer.records
        if (fragments.any { it.toString().toByteArray().size > pageBytes / 3 } || fragments.isEmpty()) return overflow(upstream, operation, modelName, value, request)
        // Keep the issued fragment layout stable, plus bounded compressed exact source
        // for record queries. Account for both; a second parsed source tree is not kept.
        val defaults = if (operation in setOf("github_context", "github_ci", "github_pr")) mapOf("response_detail" to JsonPrimitive("compact")) else emptyMap()
        val context = JsonObject((defaults + (value as? JsonObject).orEmpty() + request).filterKeys { it in SAVED_CONTEXT_KEYS })
        val queryText = if (operation in QUERY_OPERATIONS) value.toString() else null
        val querySource = queryText?.let(::encodeSource)
        val retained = buffer.bytes + (querySource?.size ?: 0) + metadata.toString().toByteArray().size * 2L + lastContinuations.sumOf { it.toString().toByteArray().size * 2L + 256 } + context.toString().toByteArray().size * 2L + sourceRecovery.toString().toByteArray().size * 2L + 1024
        if (retained > capacityBytes) return compressed(scope, upstream, operation, modelName, value, request, pageBytes, firstBytes, display, capture, compactProjection = compactOverflow)
        val entry = Entry(scope, operation, modelName, fragments, metadata, lastContinuations, now() + 10 * 60_000, retained.toInt(), upstream.isError, upstream.errorCode, pageBytes, context, sourceRecovery, sourceSha256 = GitHubRepositoryStateStore.digest(value.toString()), sourceCallId = upstream.callId, compactProjection = compactOverflow, querySource = querySource, queryCharacters = queryText?.length ?: 0)
        if (ReplayJsonBytes.countUpTo(small, firstBytes) <= firstBytes) {
            val visible = sourceCorrection?.let { JsonObject(small + mapOf("correction_call" to it, "recovery_action" to JsonPrimitive("RECOVER_SOURCE_EVIDENCE"))) }
                ?.takeIf { it.toString().encodeToByteArray().size <= firstBytes }
                ?: if (operation == "github_issue" && display != value) issueBodyContinuation(id, entry, small, value, firstBytes) else small
            authorize(entry, visible)
            store(id, entry, capture)
            return upstream.copy(
                content = ToolResultContent.Json(visible),
                executionReceipt = JsonObject(
                    upstream.executionReceipt.orEmpty() + sourceIdentity(entry, visible) + buildJsonObject {
                        summary?.let { put("semantic_summary", it) }
                        if (upstream.retainedContent != null) {
                            put("retained_original_complete", true)
                            put("retained_remote_continuations", JsonArray(continuations))
                        }
                    }
                )
            )
        }
        val first = page(id, entry, 0, modelName, firstBytes)
        authorize(entry, first)
        store(id, entry, capture)
        // The verifier consumes the complete durable source, not each display fragment.
        // Keep its exact remote recipes outside the model-visible page. If those
        // recipes are themselves too large, preserve the existing paged fallback.
        val retainedRecipes = JsonArray(continuations)
        val completeRecipes = continuations.size <= 128 && retainedRecipes.toString().encodeToByteArray().size <= 64 * 1024
        val receipt = JsonObject(
            upstream.executionReceipt.orEmpty() + sourceIdentity(entry, first) + buildJsonObject {
                summary?.let { put("semantic_summary", it) }
                put("retained_original_complete", completeRecipes)
                if (completeRecipes) put("retained_remote_continuations", retainedRecipes)
            }
        )
        return upstream.copy(
            content = ToolResultContent.Json(first),
            retainedContent = upstream.retainedContent ?: upstream.content,
            executionReceipt = receipt
        )
    }

    /** A body preview can end in the middle of a stored string fragment.
     * Align it with the nearest exact boundary so the next local page begins
     * with the first unread character. Recovery still opens the whole original. */
    private fun issueBodyContinuation(id: String, entry: Entry, page: JsonObject, original: JsonElement, limit: Int): JsonObject {
        val data = page["data"] as? JsonObject ?: return page
        if (data["body_truncated"] != JsonPrimitive(true) || entry.originalError || entry.compactProjection) return page
        val preview = (data["body_preview"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return page
        val issue = (original as? JsonObject)?.get("issue") as? JsonObject ?: return page
        val body = (issue["body"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return page
        if (issue["number"] != entry.context["issue_number"] || !body.startsWith(preview) || body.length <= preview.length) return page
        for (index in entry.fragments.indices.reversed()) {
            val fragment = entry.fragments[index]
            if (fragment["pointer"] != JsonPrimitive("/issue/body") || fragment["total_characters"] != JsonPrimitive(body.length)) continue
            val start = (fragment["offset"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..preview.length } ?: continue
            val aligned = JsonObject(
                data + buildJsonObject {
                    put("body_preview", preview.take(start))
                    put("body_preview_end", start)
                    put("body_recovery", "Follow continuation_call for /issue/body from this UTF-16 offset. Stop when body_characters is reached.")
                }
            )
            val candidate = JsonObject(
                page + buildJsonObject {
                    put("data", aligned)
                    put("local_page_complete", false)
                    put("continuation_call", savedCall(entry.modelName, "$id:$index:${entry.pageBytes}"))
                    put("continuation_options", savedOptions(entry.modelName, id, index, entry.pageBytes, entry.pageBytes))
                }
            )
            if (ReplayJsonBytes.countUpTo(candidate, limit) <= limit) return candidate
        }
        return page
    }

    /** Fit optional recipes after rows and pagination. Only shorten a body when
     * the entire compact issue and its exact recovery controls cannot fit. */
    private fun fitIssuePage(envelope: JsonObject, data: JsonObject, limit: Int): JsonObject {
        if (ReplayJsonBytes.countUpTo(envelope, limit) <= limit) return envelope
        fun withData(body: JsonObject) = JsonObject(envelope + ("data" to body))
        val calls = data["issue_context_calls"] as? JsonArray
        if (calls != null) {
            fun withCalls(selected: List<JsonElement>) = withData(JsonObject(data + ("issue_context_calls" to JsonArray(selected))))
            var remaining = limit - ReplayJsonBytes.countUpTo(withCalls(emptyList()), limit)
            return withCalls(
                calls.takeWhile {
                    remaining -= ReplayJsonBytes.countUpTo(it, limit) + 1
                    remaining >= 0
                }
            )
        }
        val issue = data["issue"] as? JsonObject ?: return envelope
        val text = (issue["body"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return envelope
        val frame = JsonObject(
            data + buildJsonObject {
                put("issue", JsonObject(issue - "body"))
                put("body_truncated", true)
                put("body_characters", text.length)
                put("body_recovery", "Open recovery_call or a larger issued recovery_options page and follow continuation_call for the original /issue/body.")
            }
        )
        fun preview(prefix: String) = withData(JsonObject(frame + ("body_preview" to JsonPrimitive(prefix))))
        val available = (limit - ReplayJsonBytes.countUpTo(preview(""), limit)).toInt()
        if (available <= 0) return envelope
        // Account for escaped controls and quotes as well as UTF-8 width.
        var low = 0
        var high = available
        while (low < high) {
            val candidate = (low + high + 1) / 2
            val prefix = dev.chungjungsoo.gptmobile.data.github.GitHubRepositorySession.utf8Prefix(text, candidate)
            if (ReplayJsonBytes.countUpTo(JsonPrimitive(prefix), available + 2) <= available + 2) low = candidate else high = candidate - 1
        }
        return preview(dev.chungjungsoo.gptmobile.data.github.GitHubRepositorySession.utf8Prefix(text, low))
    }

    @Synchronized
    fun read(scope: String, operation: String, modelName: String, cursor: String, callId: String, context: JsonObject = JsonObject(emptyMap()), query: JsonObject? = null, queryAllowance: Int = pageBytes): AgentToolResult {
        purge()
        val parts = cursor.split(':')
        val entry = parts.firstOrNull()?.let(entries::get)
        val offset = parts.getOrNull(1)?.toIntOrNull()
        val requestedBytes = if (parts.size == 3) parts[2].toIntOrNull() else entry?.pageBytes
        // A model sometimes drops the issued recovery page size. Do not authorize
        // that invented handle, but return the exact issued call for that offset.
        if (entry != null &&
            entry.scope == scope &&
            cursor !in entry.issuedCursors &&
            parts.size in 2..3 &&
            offset != null &&
            (parts.size == 2 || requestedBytes != null && requestedBytes in 1024..entry.pageBytes)
        ) {
            // A malformed page size must never arbitrarily select between multiple
            // issued alternatives. Prefer the unique same-offset candidate, or
            // the smallest already-issued window for a missing/altered size.
            val issued = entry.issuedCursors.filter { it.split(':').getOrNull(1)?.toIntOrNull() == offset }
                .minByOrNull { it.split(':').getOrNull(2)?.toIntOrNull() ?: entry.pageBytes }
            if (issued != null) {
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("schema", "github.arguments.v1")
                            put("reason", "CURSOR_ALTERED")
                            put("message", "Use the exact issued cursor and originating tool in correction_call. Nothing was dispatched.")
                            put("correction_call", savedCall(entry.modelName, issued))
                            entry.sourceRecovery?.let { put("source_recovery_call", it) }
                        }
                    ),
                    true,
                    errorCode = "SAVED_VIEW_CURSOR_ALTERED",
                    dispatched = false,
                    executionReceipt = JsonObject(
                        savedViewDiagnostics(scope, cursor, entry.operation, false, false, entry.sourceSha256) + buildJsonObject {
                            put("reason_code", "SAVED_VIEW_CURSOR_ALTERED")
                            put("saved_view_correction_cursor_hash", GitHubRepositoryStateStore.digest("github.saved-view.cursor.v1\u0000$issued"))
                        }
                    )
                )
            }
        }
        if (parts.size !in 2..3 || entry == null || offset == null || requestedBytes == null || requestedBytes !in 1024..entry.pageBytes || entry.scope != scope || (offset !in 0 until entry.fragmentCount && !(operation == "github_read" && entry.compressedSource != null && offset >= GitHubSourcePages.FIRST)) || cursor !in entry.issuedCursors) {
            // An exact issued cursor proves the authorized view even when the
            // caller selected the wrong operation after eviction. Preserve the
            // original and requested operation identities in the recovery object;
            // never make recovery depend on guessing the old tool route.
            val known = evicted[parts.firstOrNull()]?.takeIf { it.scope == scope && cursor in it.cursors }
            val scopedEntry = entry?.takeIf { it.scope == scope }
            // A fabricated or rewritten cursor is not a recoverable saved-page
            // handle. Do not imply that an unavailable source-recovery recipe
            // exists or publish a route/selector from an unissued handle.
            val unissued = known == null && scopedEntry != null && cursor !in scopedEntry.issuedCursors
            return AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("schema", "github.arguments.v1")
                        put("reason", if (unissued) "UNISSUED_CURSOR" else known?.reason ?: "UNAVAILABLE_IN_AUTHORIZED_SCOPE")
                        put("recovery_action", if (known?.recovery != null) "REOPEN_ORIGINAL_SOURCE" else "START_FRESH_SCOPED_READ")
                        put("mutation_replay_allowed", false)
                        put(
                            "message",
                            if (unissued) {
                                "This view_cursor was never issued. Do not retry or alter it. Start a fresh authorized source read with observed selectors; do not repeat a mutation."
                            } else if (known?.recovery != null) {
                                "Reopen the same immutable source with the exact source_recovery_call."
                            } else {
                                "The saved page is unavailable. Start a fresh authorized read using selectors from a successful result. Do not guess another cursor or repeat a mutation."
                            }
                        )
                        known?.let { view ->
                            put(
                                "recovery_identity",
                                recoveryIdentity(
                                    scope = scope,
                                    cursor = cursor,
                                    originalOperation = view.operation,
                                    originalModelName = view.modelName,
                                    requestedOperation = operation,
                                    requestedModelName = modelName,
                                    reason = view.reason,
                                    sourceRecoveryAvailable = view.recovery != null
                                )
                            )
                            view.recovery?.let {
                                // Keep the legacy key for old callers while naming the
                                // exact immutable-source recipe unambiguously.
                                put("recovery_call", it)
                                put("source_recovery_call", it)
                            }
                            scopedRecovery(view)?.let { put("scoped_recovery_call", it) }
                        }
                    }
                ),
                true,
                errorCode = "SAVED_VIEW_UNAVAILABLE",
                dispatched = false,
                executionReceipt = JsonObject(
                    savedViewDiagnostics(
                        scope,
                        cursor,
                        known?.operation ?: scopedEntry?.operation,
                        if (known != null) true else scopedEntry?.let { cursor in it.issuedCursors },
                        if (known != null) known.reason == "EXPIRED" else scopedEntry?.let { false },
                        known?.sourceSha256 ?: scopedEntry?.sourceSha256
                    ) + buildJsonObject {
                        // Keep the native-issued recipe with its exact cursor,
                        // source and scope proof when the body is compacted.
                        known?.recovery?.let { put("source_recovery_call", it) }
                    }
                )
            )
        }
        val conflictingFields = context.filter { (key, value) ->
            val expected = entry.context[key]
            if (key in setOf("owner", "repo")) {
                expected !is JsonPrimitive || value !is JsonPrimitive || !expected.isString || !value.isString || !expected.content.equals(value.content, true)
            } else {
                expected != value
            }
        }
        if (entry.operation == operation && conflictingFields.isNotEmpty()) {
            return AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("schema", "github.arguments.v1")
                        put("operation", operation)
                        put("reason", "SAVED_VIEW_CONTEXT_MISMATCH")
                        put("conflicting_fields", JsonArray(conflictingFields.keys.sorted().map(::JsonPrimitive)))
                        put("message", "Saved-page context differs from the retained request. Use only the exact view_cursor; a saved read cannot change repository, revision, action or read selectors. Nothing was dispatched.")
                        // The cursor was issued by the retained view, which can use a
                        // different model-visible connection alias from this request.
                        // A correction on the requesting alias would repeat the mismatch.
                        put("correction_call", savedCall(entry.modelName, cursor))
                        put(
                            "recovery_identity",
                            recoveryIdentity(
                                scope = scope,
                                cursor = cursor,
                                originalOperation = entry.operation,
                                originalModelName = entry.modelName,
                                requestedOperation = operation,
                                requestedModelName = modelName,
                                reason = "SAVED_VIEW_CONTEXT_MISMATCH",
                                sourceRecoveryAvailable = entry.sourceRecovery != null
                            )
                        )
                    }
                ),
                true,
                errorCode = "INVALID_ARGUMENTS",
                dispatched = false,
                executionReceipt = JsonObject(
                    savedViewDiagnostics(scope, cursor, entry.operation, true, false, entry.sourceSha256) + buildJsonObject {
                        put("reason_code", "SAVED_VIEW_CONTEXT_MISMATCH")
                        put("validation_field_names", JsonArray(conflictingFields.keys.sorted().map(::JsonPrimitive)))
                    }
                )
            )
        }
        // Reveal a correction only for a cursor already issued in this authorized scope.
        if (entry.operation != operation || entry.modelName != modelName) {
            return AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("schema", "github.arguments.v1")
                        put("reason", "WRONG_OPERATION")
                        put("message", "This cursor belongs to another tool. Use the exact correction_call; no operation was dispatched.")
                        put("correction_call", savedCall(entry.modelName, cursor))
                        put(
                            "recovery_identity",
                            recoveryIdentity(
                                scope = scope,
                                cursor = cursor,
                                originalOperation = entry.operation,
                                originalModelName = entry.modelName,
                                requestedOperation = operation,
                                requestedModelName = modelName,
                                reason = "WRONG_OPERATION",
                                sourceRecoveryAvailable = entry.sourceRecovery != null
                            )
                        )
                        entry.sourceRecovery?.let { put("source_recovery_call", it) }
                    }
                ),
                true,
                errorCode = "SAVED_VIEW_WRONG_OPERATION",
                dispatched = false,
                executionReceipt = savedViewDiagnostics(scope, cursor, entry.operation, true, false, entry.sourceSha256)
            )
        }
        // Active readers can take longer than ten minutes to consume a large result.
        // Inactive views still expire and the existing byte/entry bounds still apply.
        val refreshed = entry.copy(expires = now() + 10 * 60_000)
        entries.remove(parts[0])
        entries[parts[0]] = refreshed
        val queried = query?.let { querySaved(refreshed, operation, modelName, cursor, it, requestedBytes, queryAllowance) }
        // A continuation can outlive the round that selected its size. Fit an
        // issue read to an already issued smaller window at the exact same offset.
        // Queries retain their own allowance and never advance a fragment cursor.
        val window = if (query == null && operation == "github_issue" && queryAllowance < requestedBytes) {
            val target = queryAllowance.coerceAtLeast(MIN_RECOVERY_PAGE_BYTES)
            listOf(4096, 2048, MIN_RECOVERY_PAGE_BYTES).firstOrNull { bytes ->
                bytes < requestedBytes && bytes <= target && "${parts[0]}:$offset:$bytes" in refreshed.issuedCursors
            } ?: requestedBytes
        } else {
            requestedBytes
        }
        val page = queried?.body ?: page(parts[0], refreshed, offset, modelName, window)
        authorize(refreshed, page)
        if (page["page_capacity_exceeded"] == JsonPrimitive(true)) {
            return AgentToolResult(
                callId,
                ToolResultContent.Json(page),
                true,
                errorCode = "SAVED_VIEW_PAGE_CAPACITY",
                sharedResult = true,
                dispatched = false,
                executionReceipt = JsonObject(
                    sourceIdentity(entry) + savedViewDiagnostics(scope, cursor, entry.operation, true, false, entry.sourceSha256) + buildJsonObject {
                        page["recovery_call"]?.let { put("saved_view_recovery_call", it) }
                        page["recovery_options"]?.let { put("saved_view_recovery_options", it) }
                    }
                )
            )
        }
        return AgentToolResult(
            callId,
            ToolResultContent.Json(page),
            queried?.errorCode != null || entry.originalError,
            errorCode = queried?.errorCode ?: entry.originalErrorCode,
            sharedResult = true,
            dispatched = false,
            executionReceipt = JsonObject(
                sourceIdentity(entry) + savedViewDiagnostics(scope, cursor, entry.operation, true, false, entry.sourceSha256) + buildJsonObject {
                    queried?.recovery?.let { put("saved_query_recovery", it) }
                    put("saved_view_body_bytes", page.toString().encodeToByteArray().size)
                    // Bind the native page separately from later replay/control annotations.
                    put("saved_view_body_sha256", GitHubRepositoryStateStore.digest(page.toString()))
                    // Preserve the native interval and issued smaller recipes across
                    // replay compaction. Child deliveries can cover this source range
                    // without pretending this original body was sent to a provider.
                    dev.chungjungsoo.gptmobile.data.agent.GitHubSavedPageRange.fromPage(page)?.let { put("saved_view_page_range", it.receipt()) }
                    page["recovery_call"]?.let { put("saved_view_recovery_call", it) }
                    page["recovery_options"]?.let { put("saved_view_recovery_options", it) }
                    page["continuation_call"]?.let { put("saved_view_continuation_call", it) }
                    page["continuation_options"]?.let { put("saved_view_continuation_options", it) }
                    if (entry.originalError) entry.originalErrorCode?.let { put("saved_view_original_error_code", it) }
                    if (context.isNotEmpty()) put("saved_view_selectors_hash", selectorsHash(cursor, context))
                }
            )
        )
    }

    /** Query the exact saved source without consuming or advancing its legacy fragment cursor. */
    private fun querySaved(entry: Entry, operation: String, modelName: String, cursor: String, query: JsonObject, requestedBytes: Int, allowance: Int): GitHubSavedEvidenceQuery.Result {
        val bytes = entry.querySource ?: entry.compressedSource?.takeUnless { entry.compactProjection }
        val characters = if (entry.querySource != null) entry.queryCharacters else entry.sourceCharacters
        val source = if (bytes != null && entry.sourceSha256 != null) {
            runCatching { Json.parseToJsonElement(decodeSource(bytes, characters, entry.sourceSha256)) }.getOrNull()
        } else {
            null
        }
        if (source == null) {
            return GitHubSavedEvidenceQuery.Result(
                buildJsonObject {
                    put("schema", SCHEMA)
                    put("operation", operation)
                    put("query_error", "EXACT_SAVED_QUERY_BODY_UNAVAILABLE")
                    put("message", "This saved view has no complete integrity-checked query body. Its original issued pages remain available; do not repeat the originating operation.")
                    put("remote_dispatched", false)
                    put("source_coverage_advanced", false)
                    put("recovery_call", savedCall(modelName, cursor))
                },
                "SAVED_VIEW_UNAVAILABLE"
            )
        }
        val identity = buildJsonObject {
            put("scope_sha256", GitHubRepositoryStateStore.digest("github.saved-view.scope.v1\u0000${entry.scope}"))
            put("owner", entry.context["owner"] ?: entry.metadata["owner"] ?: JsonNull)
            put("repo", entry.context["repo"] ?: entry.metadata["repo"] ?: JsonNull)
            val revision = buildJsonObject {
                for (key in listOf("commit_sha", "expected_head_sha", "expected_base_sha", "base_sha", "head_sha", "branch", "ref")) {
                    (entry.context[key] ?: entry.metadata[key])?.let { put(key, it) }
                }
            }
            put("revision", revision)
            put("revision_observed", revision.isNotEmpty())
            put("selectors_sha256", GitHubRepositoryStateStore.digest(GitHubExecutionJournal.canonical(entry.context).toString()))
            entry.sourceCallId?.let { put("source_call_id", it) }
        }
        // The default 1536-byte fragment handle can be smaller than the query
        // provenance alone. Only use a sibling issued for this exact view/offset.
        val prefix = cursor.split(':').take(2).joinToString(":") + ":"
        val admitted = minOf(entry.pageBytes, allowance)
        val selected = entry.issuedCursors.mapNotNull { issued ->
            if (!issued.startsWith(prefix)) return@mapNotNull null
            val size = issued.removePrefix(prefix).toIntOrNull()?.takeIf { it in 1024..admitted } ?: return@mapNotNull null
            issued to size
        }.maxByOrNull { it.second }
        val effectiveCursor = selected?.first ?: cursor
        val byteLimit = selected?.second ?: minOf(requestedBytes, admitted)
        val result = GitHubSavedEvidenceQuery.execute(source, requireNotNull(entry.sourceSha256), identity, operation, modelName, effectiveCursor, query, byteLimit)
        // A query over an object cannot silently select one of its arrays. Give the caller
        // the original, already authorized page at the same offset instead of repeating the API read.
        val originalPage = result.body["query_error"] in setOf(
            JsonPrimitive("SAVED_QUERY_RECORD_TOO_LARGE"),
            JsonPrimitive("SAVED_QUERY_ARRAY_REQUIRED")
        )
        if (!originalPage && (result.errorCode != null || effectiveCursor == cursor)) return result
        val recovery = buildJsonObject {
            put("action", if (originalPage) "READ_ORIGINAL_PAGE" else "USE_ISSUED_QUERY_PAGE")
            put("requested_bytes", requestedBytes)
            put("effective_bytes", byteLimit)
            put("remote_dispatched", false)
            put("source_coverage_advanced", false)
        }
        val returned = if (originalPage) {
            JsonObject(
                result.body + buildJsonObject {
                    put("recovery_action", "READ_ORIGINAL_PAGE")
                    put("recovery_call", savedCall(modelName, cursor))
                }
            )
        } else {
            result.body
        }
        return result.copy(body = returned, recovery = recovery)
    }

    /** A fragment links to its original observation; opening it cannot refresh that observation. */
    private fun sourceIdentity(entry: Entry, initialPage: JsonObject? = null): JsonObject = buildJsonObject {
        entry.sourceSha256?.let { put("saved_view_source_sha256", it) }
        entry.sourceCallId?.let { put("saved_view_source_call_id", it) }
        val sourceAction = (entry.context["action"] as? JsonPrimitive)?.content.orEmpty().ifBlank { if (entry.operation == "github_read") "read" else "" }
        if (sourceAction.isNotBlank()) {
            put("saved_view_source_action", sourceAction)
            put("saved_view_evidence_kind", dev.chungjungsoo.gptmobile.data.agent.GitHubSavedEvidence.kind(entry.operation, sourceAction).name)
            put("saved_view_source_arguments", JsonObject(entry.context.filterKeys { it in setOf("action", "owner", "repo", "ref", "branch", "commit_sha", "head_sha", "expected_head_sha", "run_id", "run_attempt", "job_id", "issue_number", "page", "per_page", "start_line", "end_line", "start_offset") } + ("action" to JsonPrimitive(sourceAction))))
        }
        if (entry.operation == "github_context" &&
            (
                entry.context["action"] == JsonPrimitive("organization_repositories") ||
                    entry.metadata["schema"] == JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubOrganizationDiscovery.SCHEMA)
                )
        ) {
            put("saved_view_source_action", dev.chungjungsoo.gptmobile.data.github.GitHubOrganizationDiscovery.ACTION)
            // This is the captured source binding, never a caller-supplied continuation value.
            entry.metadata["account_binding"]?.let { put("saved_view_account_binding", it) }
        }
        // A first source response has no view_cursor invocation yet. Retain its
        // exact native identity so replay can prefer its bounded body to old
        // history without treating allocation as proof of model delivery.
        if (entry.operation == "github_read" &&
            !entry.originalError &&
            initialPage != null &&
            !entry.sourceCallId.isNullOrBlank() &&
            entry.sourceSha256 != null &&
            (initialPage["source_page"] == JsonPrimitive(true) || initialPage["data"]?.let(GitHubSourcePages::supports) == true)
        ) {
            val serialized = initialPage.toString()
            val bytes = serialized.encodeToByteArray().size
            if (bytes in 1..MAX_FIRST_PAGE_BYTES) {
                put(
                    "initial_source_page",
                    buildJsonObject {
                        put("schema", "github.initial-source-page.v1")
                        put("call_id", entry.sourceCallId)
                        put("tool", entry.modelName)
                        put("scope_sha256", GitHubRepositoryStateStore.digest("github.saved-view.scope.v1\u0000${entry.scope}"))
                        put("source_sha256", entry.sourceSha256)
                        put("body_sha256", GitHubRepositoryStateStore.digest(serialized))
                        put("body_bytes", bytes)
                    }
                )
            }
        }
    }

    /** Durable bodies and issued handles are stored separately to avoid rewriting source on every page. */
    @Synchronized
    fun checkpoint(scope: String, result: AgentToolResult): Pair<String, JsonObject>? {
        val content = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return null
        val cursor = savedCursors(content).firstOrNull { handle ->
            entries[handle.substringBefore(':')]?.let { it.scope == scope && handle in it.issuedCursors } == true
        } ?: return null
        val id = cursor.substringBefore(':')
        return checkpoint(id, entries.getValue(id))
    }

    private fun checkpoint(id: String, entry: Entry): Pair<String, JsonObject> =
        id to buildJsonObject {
            put("schema", "github.saved-view.v1")
            put("scope", entry.scope)
            put("operation", entry.operation)
            put("model_name", entry.modelName)
            put("fragments", JsonArray(entry.fragments))
            entry.sourceSha256?.let { put("source_sha256", it) }
            entry.payloadSha256?.let { put("payload_sha256", it) }
            entry.sourceCallId?.let { put("source_call_id", it) }
            entry.compressedSource?.let {
                put("source_gzip_base64", Base64.getEncoder().encodeToString(it))
                put("source_characters", entry.sourceCharacters)
            }
            entry.querySource?.let {
                put("query_source_gzip_base64", Base64.getEncoder().encodeToString(it))
                put("query_source_characters", entry.queryCharacters)
            }
            put("compact_projection", entry.compactProjection)
            put("metadata", entry.metadata)
            put("continuations", JsonArray(entry.continuations))
            put("original_error", entry.originalError)
            entry.originalErrorCode?.let { put("original_error_code", it) }
            put("page_bytes", entry.pageBytes)
            put("context", entry.context)
            entry.sourceRecovery?.let { put("source_recovery", it) }
            put("issued_cursors", JsonArray(entry.issuedCursors.map(::JsonPrimitive)))
            put("failed_persistence_cursors", JsonArray(entry.failedPersistenceCursors.map(::JsonPrimitive)))
        }

    @Synchronized
    fun markPersistenceUnavailable(scope: String, id: String, cursors: List<JsonPrimitive>) {
        val entry = entries[id]?.takeIf { it.scope == scope } ?: return
        entry.failedPersistenceCursors += cursors.map { it.content }.filter { it in entry.issuedCursors }
    }

    /** Rehydrate only exact issued handles from the authorized durable store; this never calls a backend. */
    @Synchronized
    fun restore(scope: String, operation: String, modelName: String, cursor: String, snapshot: JsonObject): Boolean {
        fun text(key: String) = (snapshot[key] as? JsonPrimitive)?.contentOrNull
        if (text("schema") != "github.saved-view.v1" || text("scope") != scope || text("operation") != operation || text("model_name") != modelName) return false
        val id = cursor.substringBefore(':')
        if (runCatching { UUID.fromString(id) }.isFailure) return false
        val issued = (snapshot["issued_cursors"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet() ?: return false
        if (cursor !in issued || issued.size > 16_384 || issued.any { it.substringBefore(':') != id }) return false
        val failed = (snapshot["failed_persistence_cursors"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
        if (failed.any { it !in issued }) return false
        val fragments = (snapshot["fragments"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: return false
        val encoded = text("source_gzip_base64")
        val compressed = encoded?.takeIf { it.length <= capacityBytes * 4L / 3 + 4 }?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        if (encoded != null && compressed == null || fragments.isEmpty() && compressed == null || fragments.size != (snapshot["fragments"] as JsonArray).size) return false
        val queryEncoded = text("query_source_gzip_base64")
        val querySource = queryEncoded?.takeIf { it.length <= capacityBytes * 4L / 3 + 4 }?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        val queryCharacters = (snapshot["query_source_characters"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: 0
        if (queryEncoded != null && (querySource == null || queryCharacters !in 1..MAX_SERIALIZED_SOURCE_BYTES || compressed != null)) return false
        val sourceCharacters = (snapshot["source_characters"] as? JsonPrimitive)?.intOrNull ?: 0
        val sourceHash = text("source_sha256")
        val payloadHash = text("payload_sha256")
        val compactProjection = snapshot["compact_projection"] == JsonPrimitive(true)
        val sourceCallId = text("source_call_id")
        if (sourceHash != null && !sourceHash.matches(Regex("[a-f0-9]{64}"))) return false
        if (payloadHash != null && !payloadHash.matches(Regex("[a-f0-9]{64}"))) return false
        if (payloadHash != null && (!compactProjection || compressed == null)) return false
        if (sourceCallId != null && (sourceCallId.isBlank() || sourceCallId.length > 512)) return false
        if (compressed != null && (fragments.isNotEmpty() || sourceCharacters !in 1..MAX_SERIALIZED_SOURCE_BYTES || sourceHash?.matches(Regex("[a-f0-9]{64}")) != true)) return false
        if (compressed != null && compactProjection && payloadHash == null) return false
        if (compressed != null &&
            runCatching {
                SavedJsonTextWindow.read(compressed, sourceCharacters, payloadHash ?: requireNotNull(sourceHash), 0, 0, MAX_SERIALIZED_SOURCE_BYTES)
            }.isFailure
        ) {
            return false
        }
        if (querySource != null &&
            (
                sourceHash == null ||
                    runCatching {
                        SavedJsonTextWindow.read(querySource, queryCharacters, sourceHash, 0, 0, MAX_SERIALIZED_SOURCE_BYTES)
                    }.isFailure
                )
        ) {
            return false
        }
        val pageSize = (snapshot["page_bytes"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 2048..pageBytes } ?: return false
        val metadata = snapshot["metadata"] as? JsonObject ?: return false
        val continuations = (snapshot["continuations"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: return false
        val context = snapshot["context"] as? JsonObject ?: return false
        val recovery = snapshot["source_recovery"] as? JsonObject
        val originalError = (snapshot["original_error"] as? JsonPrimitive)?.booleanOrNull ?: return false
        val size = (compressed?.size?.toLong() ?: fragments.sumOf { it.toString().encodeToByteArray().size * 2L + 256 }) + (querySource?.size ?: 0) + metadata.toString().encodeToByteArray().size * 2L +
            continuations.sumOf { it.toString().encodeToByteArray().size * 2L + 256 } + context.toString().encodeToByteArray().size * 2L + recovery.toString().encodeToByteArray().size * 2L + 1024
        if (size > capacityBytes || fragments.any { it.toString().encodeToByteArray().size > pageSize / 3 }) return false
        purge()
        entries.remove(id)?.let { retainedBytes -= it.bytes }
        while (entries.isNotEmpty() && (entries.size >= 32 || retainedBytes + size > capacityBytes)) evictForCapacity()
        val entry = Entry(
            scope, operation, modelName, fragments, metadata, continuations, now() + 10 * 60_000, size.toInt(),
            originalError, text("original_error_code"), pageSize, context, recovery, issued.toMutableSet(), failed.toMutableSet(), compressed, sourceCharacters, sourceHash, sourceCallId, compactProjection, payloadHash, querySource, queryCharacters
        )
        entries[id] = entry
        retainedBytes += entry.bytes
        evicted.remove(id)
        return true
    }

    private fun authorize(entry: Entry, page: JsonObject) {
        // Only cursors actually emitted by this view may advance it. Source evidence
        // and a guessed fragment offset never grant pagination access.
        entry.issuedCursors.addAll(savedCursors(page))
        if (page["schema"] == JsonPrimitive(SCHEMA) && page["page_capacity_exceeded"] != JsonPrimitive(true)) {
            entry.pendingLocalPage = page["local_page_complete"] == JsonPrimitive(false)
        }
    }

    private fun savedCursors(page: JsonObject): List<String> {
        val recipes = listOfNotNull(page["recovery_call"] as? JsonObject, page["continuation_call"] as? JsonObject, page["original_call"] as? JsonObject) +
            listOf("recovery_options", "continuation_options").flatMap { key -> (page[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
        val rangeCalls = (page["range_calls"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { it["call"] as? JsonObject }
        return (recipes + rangeCalls).mapNotNull { recipe ->
            val arguments = recipe["arguments"] as? JsonObject
            (arguments?.get("view_cursor") as? JsonPrimitive)?.takeIf { it.isString }?.content
        }
    }

    private fun savedCall(modelName: String, cursor: String) = buildJsonObject {
        put("tool", modelName)
        put("arguments", buildJsonObject { put("view_cursor", cursor) })
    }

    private fun savedOptions(modelName: String, id: String, offset: Int, maximum: Int, primary: Int) = JsonArray(
        listOf(MIN_RECOVERY_PAGE_BYTES, 4096, 8192).filter { it <= maximum && it != primary }.map { bytes ->
            savedCall(modelName, "$id:$offset:$bytes")
        }
    )

    private fun page(id: String, entry: Entry, offset: Int, modelName: String, pageBytes: Int = entry.pageBytes): JsonObject {
        val compressed = entry.compressedSource
        if (offset >= GitHubSourcePages.FIRST && compressed != null && entry.operation == "github_read") {
            val source = decodeSource(compressed, entry.sourceCharacters, entry.payloadSha256 ?: requireNotNull(entry.sourceSha256))
            val root = Json.parseToJsonElement(source) as JsonObject
            return sourcePage(id, modelName, root, offset, pageBytes, entry.continuations, entry.pageBytes) ?: buildJsonObject {
                put("schema", SCHEMA)
                put("operation", entry.operation)
                put("page_capacity_exceeded", true)
                put("requested_page_bytes", pageBytes)
                put("recovery_call", savedCall(modelName, "$id:$offset:${entry.pageBytes}"))
                put("recovery_options", largerSavedOptions(modelName, id, offset, pageBytes, entry.pageBytes))
                put("original_call", savedCall(modelName, "$id:0:${entry.pageBytes}"))
            }
        }
        val source = compressed?.let {
            val first = offset.toLong() * SOURCE_FRAGMENT_CHARACTERS
            // Adjacent json_text records share one digest, so a page holds fewer
            // characters than bytes. Admit one failed candidate plus a lookahead
            // unit for a surrogate pair crossing the page boundary.
            val windowEnd = minOf(
                entry.sourceCharacters.toLong(),
                first + pageBytes.toLong() + 2L * SOURCE_FRAGMENT_CHARACTERS + 1
            ).toInt()
            SavedJsonTextWindow.read(
                it,
                entry.sourceCharacters,
                entry.payloadSha256 ?: requireNotNull(entry.sourceSha256),
                (first - 1).coerceAtLeast(0).toInt(),
                windowEnd,
                MAX_SERIALIZED_SOURCE_BYTES
            )
        }
        var metadataBytes = 0
        val metadata = if (pageBytes < 2048) {
            JsonObject(
                entry.metadata.filter { (key, value) ->
                    val bytes = key.length + value.toString().toByteArray().size
                    (metadataBytes + bytes <= 128).also { if (it) metadataBytes += bytes }
                }
            )
        } else {
            entry.metadata
        }
        val records = mutableListOf<JsonObject>()
        var next = offset
        var compact = false
        var smallContinuationOptions = pageBytes < 2048
        var compactIssueCalls = false
        fun envelope(): JsonObject = buildJsonObject {
            val complete = next == entry.fragmentCount
            // Compressed views finish with a hashed text fragment instead of a
            // short continuation boundary. Keep the fragment, recovery cursor
            // and exact calls ahead of repeated hints on a constrained final page.
            val omitHints = complete && compactIssueCalls && compact && source != null
            put("schema", SCHEMA)
            put("operation", entry.operation)
            put("local_page_complete", complete)
            if (entry.compactProjection) put("projection", "COMPACT")
            if (!omitHints) put("saved_query_available", entry.operation in QUERY_OPERATIONS && (entry.querySource != null || entry.compressedSource != null && !entry.compactProjection))
            if (entry.originalError) {
                put("source_operation_failed", true)
                entry.originalErrorCode?.let { put("source_error_code", it) }
            }
            if (!omitHints) put("metadata", if (compact) JsonObject(emptyMap()) else metadata)
            put("fragments", JsonArray(records))
            put("fragment_offset", offset)
            put("fragment_end", next)
            put("total_fragments", entry.fragmentCount)
            if (!omitHints) {
                put(
                    "reconstruction",
                    if (entry.compactProjection) {
                        "Compact projection fragments; source_sha256 identifies retained original evidence. Use response_detail=full for raw fields."
                    } else if (compact) {
                        "Use fragment offsets to reconstruct the original result."
                    } else if (source != null) {
                        "Join json_text values by UTF-16 offset, verify each chunk and the source SHA-256, then parse JSON. Finish local pages before remote continuation."
                    } else if (pageBytes < 2048) {
                        "JSON pointers; UTF-16 string offsets. Read every local page before remote continuation."
                    } else {
                        "JSON pointers refer to the original result; string offsets count UTF-16 characters. Finish all local pages before executing any remote continuation."
                    }
                )
            }
            entry.sourceSha256?.let { put("source_sha256", it) }
            put("recovery_call", savedCall(modelName, "$id:$offset:${recoveryPageBytes(pageBytes)}"))
            // Recovery stays bounded by the current page; continuation options
            // allow a later round to grow only through handles actually issued here.
            if (!compact && pageBytes >= 2048) put("recovery_options", savedOptions(modelName, id, offset, entry.pageBytes, MIN_RECOVERY_PAGE_BYTES))
            entry.sourceRecovery?.takeIf { !compact && it.toString().toByteArray().size <= pageBytes / 4 }?.let { put("source_recovery_call", it) }
            if (!complete) {
                put(
                    "continuation_call",
                    savedCall(modelName, "$id:$next:${minOf(pageBytes, entry.pageBytes)}")
                )
                if ((!compact && pageBytes >= 2048) || smallContinuationOptions) {
                    put("continuation_options", savedOptions(modelName, id, next, entry.pageBytes, pageBytes))
                }
            } else if (entry.continuations.isNotEmpty()) {
                // Issue detail repeats the selectors for comments and history in
                // both native and callable forms. The checkpoint keeps both. A
                // constrained final page needs each exact executable call only once.
                if (!compactIssueCalls) {
                    put("remote_continuations", JsonArray(entry.continuations))
                } else if (entry.continuations.size > 1) {
                    put("remote_continuations", JsonArray(entry.continuations.map { JsonObject(it - "native") }))
                }
                if (entry.continuations.size == 1) put("continuation_call", entry.continuations.single().getValue("call"))
            }
        }
        while (next < entry.fragmentCount) {
            val fragment = if (source == null) entry.fragments[next] else sourceFragment(source, next)
            val previous = records.lastOrNull()
            val combined = GitHubSavedFragments.combine(previous, fragment)
            if (combined == null) records += fragment else records[records.lastIndex] = combined
            next++
            if (envelope().toString().toByteArray().size > pageBytes) {
                // Retry a blocked first record without optional metadata. Small-page
                // continuation handles survive only when the measured envelope fits.
                // The primary cursor and any final remote continuations stay exact.
                if (next == offset + 1 && !compact) {
                    compact = true
                    if (envelope().toString().toByteArray().size <= pageBytes) continue
                }
                if (next == offset + 1 && smallContinuationOptions) {
                    smallContinuationOptions = false
                    if (envelope().toString().toByteArray().size <= pageBytes) continue
                }
                if (next == entry.fragmentCount && entry.operation == "github_issue" && entry.continuations.isNotEmpty()) {
                    compactIssueCalls = true
                    if (envelope().toString().toByteArray().size <= pageBytes) continue
                }
                if (combined == null) records.removeAt(records.lastIndex) else records[records.lastIndex] = requireNotNull(previous)
                next--
                break
            }
        }
        if (records.isEmpty()) {
            return buildJsonObject {
                put("schema", SCHEMA)
                put("operation", entry.operation)
                put("local_page_complete", false)
                put("page_capacity_exceeded", true)
                put("requested_page_bytes", pageBytes)
                put("fragment_offset", offset)
                if (pageBytes < entry.pageBytes) {
                    put("recovery_call", savedCall(modelName, "$id:$offset:${entry.pageBytes}"))
                    put("recovery_options", largerSavedOptions(modelName, id, offset, pageBytes, entry.pageBytes))
                }
                entry.sourceRecovery?.takeIf { it.toString().toByteArray().size <= pageBytes / 4 }?.let { put("source_recovery_call", it) }
                put("message", "This saved record exceeds the admitted page allowance. Increase the result/context allowance or narrow the immutable read; no cursor advanced and no upstream action was repeated.")
            }
        }
        return envelope()
    }

    private fun largerSavedOptions(modelName: String, id: String, offset: Int, requested: Int, maximum: Int): JsonArray =
        JsonArray(listOf(2048, 4096, 8192).filter { it > requested && it < maximum }.map { bytes -> savedCall(modelName, "$id:$offset:$bytes") })

    private fun keepFinalCalls(operation: String, continuations: List<JsonObject>, pageBytes: Int): Boolean {
        // A smaller initial page must not turn the issue list cursor or the pair
        // of comments/history calls into opaque fragments. Retain at most the
        // normal 8 KiB view's recipe budget. page() measures the actual envelope
        // and can omit duplicate native selectors, even during 1536-byte replay.
        val limit = if (operation == "github_issue" && continuations.size in 1..2) maxOf(pageBytes / 4, 2048) else pageBytes / 4
        return ReplayJsonBytes.countUpTo(JsonArray(continuations), limit) <= limit
    }

    private fun retainContinuations(value: JsonElement, pointer: String, operation: String, modelName: String, request: JsonObject, target: MutableList<JsonObject>): JsonElement = when (value) {
        is JsonObject -> JsonObject(
            value.mapNotNull { (key, child) ->
                if ((key == "continuation" || key.endsWith("_continuation")) && child is JsonObject) {
                    // A tag inspection embeds a pinned commit page, not another tag page.
                    // Preserve the authorized connection suffix while selecting the correct contract.
                    val targetOperation = if (operation == "github_release" && child["action"] == JsonPrimitive("get_commit_detail")) "github_context" else operation
                    val targetName = targetOperation + modelName.removePrefix(operation)
                    val args = continuationArguments(targetOperation, request, child)
                    target += buildJsonObject {
                        put("pointer", pointer + "/" + key.replace("~", "~0").replace("/", "~1"))
                        put("native", child)
                        put(
                            "call",
                            buildJsonObject {
                                put("tool", targetName)
                                put("arguments", args)
                            }
                        )
                    }
                    null
                } else {
                    key to retainContinuations(child, pointer + "/" + key.replace("~", "~0").replace("/", "~1"), operation, modelName, request, target)
                }
            }.toMap()
        )
        is JsonArray -> JsonArray(value.mapIndexed { index, child -> retainContinuations(child, "$pointer/$index", operation, modelName, request, target) })
        else -> value
    }

    private fun continuationArguments(operation: String, request: JsonObject, continuation: JsonObject): JsonObject {
        val properties = (GitHubOperationTool.definition(operation).inputSchema["properties"] as JsonObject).keys
        val nextAction = continuation["action"]
        // Pagination keeps its query. A follow-up to a different operation starts with its own
        // selectors, so write fields or old filters cannot contaminate the next read.
        val changesAction = nextAction != null && GitHubOperationTool.nativeArguments(operation, request)?.get("action") != nextAction
        val inherited = if (changesAction) request.filterKeys { it in setOf("owner", "repo", "verify_live", "response_detail") } else request
        val values = (inherited - "view_cursor").toMutableMap()
        continuation.filterKeys { it in properties && it != "action" }.forEach { (key, value) -> values[key] = value }
        if (operation == "github_context") {
            val native = (continuation["action"] as? JsonPrimitive)?.content
            val action = mapOf("changed_since" to "changes", "list_branches" to "branches", "branch_context" to "branch", "branch_dependencies" to "branch_dependencies", "list_commits" to "commits", "get_commit_detail" to "commit", "search_commits" to "commit_search", "recovery_context" to "recovery", "get_commit_status_summary" to "checks", "search_repositories" to "repositories", "list_organization_repositories" to "organization_repositories")[native]
            if (action != null) values["action"] = JsonPrimitive(action)
            continuation["base"]?.let { values["base_sha"] = it }
        }
        if (operation == "github_pr") {
            values["action"] = JsonPrimitive(
                when ((continuation["action"] as? JsonPrimitive)?.content) {
                    "list_pull_requests" -> "list"
                    "get_pull_request_comments" -> "comments"
                    "pull_request_reviews" -> "reviews"
                    "copilot_tasks" -> "copilot_tasks"
                    "pr_threads" -> "threads"
                    else -> "context"
                }
            )
            continuation["expected_head"]?.let { values["expected_head_sha"] = it }
        }
        if (operation == "github_issue") {
            val action = (
                mapOf("list_issues" to "list", "issue_context" to "context", "issue_comments" to "comments", "issue_events" to "history") +
                    dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement.nativeActions.entries.associate { it.value to it.key }
                )[(continuation["action"] as? JsonPrimitive)?.content]
            if (action != null) values["action"] = JsonPrimitive(action)
        }
        if (operation == "github_repository" && nextAction == JsonPrimitive("repository_lifecycle_status")) values["action"] = JsonPrimitive("status")
        if (operation == "github_release") {
            val action = mapOf("tag_context" to "tag", "list_tags" to "tags", "list_releases" to "list", "get_release_by_tag" to "detail", "get_release" to "detail")[(continuation["action"] as? JsonPrimitive)?.content]
            if (action != null) values["action"] = JsonPrimitive(action)
        }
        if (operation == "github_ci") {
            val action = mapOf(
                "workflow_catalog" to "definitions", "list_workflows" to "workflows",
                "list_workflow_runs" to "runs", "get_workflow_run" to "run",
                "list_workflow_jobs" to "jobs", "get_workflow_job" to "job",
                "list_workflow_artifacts" to "artifacts", "get_job_logs" to "logs",
                "ci_failure_digest" to "failure", "get_commit_status_summary" to "status"
            )[(continuation["action"] as? JsonPrimitive)?.content]
            if (action != null) values["action"] = JsonPrimitive(action)
        }
        if (operation == "github_read" && "path" in continuation) {
            val start = (continuation["start_line"] as? JsonPrimitive)?.intOrNull ?: 1
            values["ranges"] = JsonArray(
                listOf(
                    buildJsonObject {
                        put("path", continuation.getValue("path"))
                        put("start_line", start)
                        continuation["end_line"]?.let { put("end_line", it) }
                        continuation["max_lines"]?.let { put("max_lines", it) }
                        continuation["start_offset"]?.let { put("start_offset", it) }
                    }
                )
            )
        }
        if (dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.ignoresWorkspaceRef(operation, (values["action"] as? JsonPrimitive)?.content)) {
            values.remove("ref")
        }
        return JsonObject(values.filterKeys { it in properties })
    }

    private fun fragment(pointer: String, value: JsonElement, target: FragmentBuffer, pageBytes: Int) {
        val whole = buildJsonObject {
            put("pointer", pointer)
            put("value", value)
        }
        if (whole.toString().encodeToByteArray().size <= minOf(384, pageBytes / 4)) {
            target += whole
            return
        }
        when (value) {
            is JsonObject -> value.forEach { (key, child) -> fragment(pointer + "/" + key.replace("~", "~0").replace("/", "~1"), child, target, pageBytes) }
            is JsonArray -> value.forEachIndexed { index, child -> fragment("$pointer/$index", child, target, pageBytes) }
            is JsonPrimitive -> {
                // Splitting a number into quoted chunks changes its JSON type. Preserve it
                // as one scalar; the normal capacity guard rejects an oversized scalar.
                if (!value.isString) {
                    target += buildJsonObject {
                        put("pointer", pointer)
                        put("value", value)
                    }
                    return
                }
                val text = value.content
                var start = 0
                while (start < text.length) {
                    var end = minOf(start + minOf(96, (pageBytes / 24).coerceAtLeast(1)), text.length)
                    if (end < text.length && text[end].isLowSurrogate()) end--
                    if (end == start) end = minOf(start + 2, text.length)
                    fun record() = buildJsonObject {
                        put("pointer", pointer)
                        put("value", text.substring(start, end))
                        put("offset", start)
                        put("total_characters", text.length)
                    }
                    // A long pointer still needs room for useful string content.
                    // Bound the complete record against the smaller recovery page.
                    while (record().toString().toByteArray().size > pageBytes / 3 && end - start > 2) {
                        end = start + (end - start) / 2
                        if (end < text.length && text[end].isLowSurrogate()) end--
                        if (end == start) end = minOf(start + 2, text.length)
                    }
                    target += record()
                    start = end
                }
            }
        }
    }

    private fun sourcePage(id: String, modelName: String, root: JsonObject, offset: Int, bytes: Int, continuations: List<JsonObject>, maximumBytes: Int = bytes): JsonObject? =
        GitHubSourcePages.page(root, offset, bytes, continuations, maximumBytes) { position, allowance ->
            savedCall(modelName, "$id:$position:${minOf(allowance, maximumBytes)}")
        }

    private fun encodeSource(source: String): ByteArray {
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { stream -> ReplayUtf8.forEachEncodedChunk(source) { stream.write(it) } }
        return output.toByteArray()
    }

    /** Large notes/logs stay compressed once, instead of multiplying thousands of JSON objects. */
    private fun compressed(scope: String, upstream: AgentToolResult, operation: String, modelName: String, value: JsonElement, request: JsonObject, pageBytes: Int, firstBytes: Int, display: JsonElement, capture: ((Pair<String, JsonObject>) -> Unit)?, sourcePages: Boolean = false, compactProjection: Boolean = false): AgentToolResult {
        if (ReplayJsonBytes.countUpTo(value, MAX_SERIALIZED_SOURCE_BYTES) > MAX_SERIALIZED_SOURCE_BYTES) {
            return overflow(upstream, operation, modelName, value, request)
        }
        val projection = if (compactProjection) retainContinuations(display, "", operation, modelName, request, mutableListOf()) else value
        if (ReplayJsonBytes.countUpTo(projection, MAX_SERIALIZED_SOURCE_BYTES) > MAX_SERIALIZED_SOURCE_BYTES) {
            return overflow(upstream, operation, modelName, value, request)
        }
        val original = value.toString()
        val source = if (compactProjection) projection.toString() else original
        if (ReplayUtf8.byteCount(source) > MAX_SERIALIZED_SOURCE_BYTES) return overflow(upstream, operation, modelName, value, request)
        val compressed = encodeSource(source)
        val continuations = mutableListOf<JsonObject>()
        retainContinuations(value, "", operation, modelName, request, continuations)
        // This fallback is for large bodies. Oversized continuation graphs still
        // fail explicitly, with the original operation receipt intact.
        if (!keepFinalCalls(operation, continuations, pageBytes)) return overflow(upstream, operation, modelName, value, request)
        val metadata = JsonObject((value as? JsonObject).orEmpty().filter { (key, item) -> key in METADATA && ReplayJsonBytes.countUpTo(item, 128) <= 128 }.entries.take(8).associate { it.toPair() })
        val context = JsonObject(request.filterKeys { it in SAVED_CONTEXT_KEYS })
        val recovery = immutableRecovery(operation, modelName, request, value)
        val cost = compressed.size.toLong() + metadata.toString().encodeToByteArray().size * 2L +
            continuations.sumOf { it.toString().encodeToByteArray().size * 2L + 256 } + context.toString().encodeToByteArray().size * 2L + recovery.toString().encodeToByteArray().size * 2L + 1024
        if (cost > capacityBytes) return overflow(upstream, operation, modelName, value, request)
        val id = UUID.randomUUID().toString()
        val entry = Entry(
            scope, operation, modelName, emptyList(), metadata, continuations, now() + 10 * 60_000, cost.toInt(),
            upstream.isError, upstream.errorCode, pageBytes, context, recovery,
            compressedSource = compressed, sourceCharacters = source.length, sourceSha256 = ReplayUtf8.observe(original).sha256, sourceCallId = upstream.callId,
            compactProjection = compactProjection, payloadSha256 = if (compactProjection) ReplayUtf8.observe(source).sha256 else null
        )
        val summary = if (display == value || compactProjection) {
            null
        } else {
            buildJsonObject {
                put("schema", SCHEMA)
                put("operation", operation)
                put("local_page_complete", true)
                put("original_available_via_recovery", true)
                put("data", retainContinuations(display, "", operation, modelName, request, mutableListOf()))
                put("recovery_call", savedCall(modelName, "$id:0:${recoveryPageBytes(pageBytes)}"))
                put("recovery_options", savedOptions(modelName, id, 0, pageBytes, MIN_RECOVERY_PAGE_BYTES))
                if (continuations.isNotEmpty()) {
                    put("remote_continuations", JsonArray(continuations))
                    if (continuations.size == 1) put("continuation_call", continuations.single().getValue("call"))
                }
            }
        }
        val rangePage = if (sourcePages && value is JsonObject) sourcePage(id, modelName, value, GitHubSourcePages.FIRST, firstBytes, continuations, pageBytes) else null
        val visible = if (operation == "github_issue" && summary != null && summary["data"] is JsonObject) {
            fitIssuePage(summary, summary.getValue("data") as JsonObject, firstBytes)
        } else {
            summary
        }
        val first = rangePage ?: visible?.takeIf { it.toString().encodeToByteArray().size <= firstBytes } ?: page(id, entry, 0, modelName, firstBytes)
        authorize(entry, first)
        store(id, entry, capture)
        return upstream.copy(
            content = ToolResultContent.Json(first),
            retainedContent = upstream.retainedContent ?: upstream.content,
            executionReceipt = JsonObject(
                upstream.executionReceipt.orEmpty() + sourceIdentity(entry, first) + buildJsonObject {
                    put("retained_original_complete", true)
                    put("retained_remote_continuations", JsonArray(continuations))
                    put("saved_result_encoding", "GZIP_JSON_UTF8")
                    put("saved_result_sha256", entry.sourceSha256)
                    entry.payloadSha256?.let { put("saved_result_payload_sha256", it) }
                }
            )
        )
    }

    private fun decodeSource(compressed: ByteArray, characters: Int, hash: String): String =
        SavedJsonTextWindow.readAll(compressed, characters, hash, MAX_SERIALIZED_SOURCE_BYTES)

    private fun sourceFragment(source: SavedJsonTextWindow.Window, index: Int): JsonObject {
        var start = index * SOURCE_FRAGMENT_CHARACTERS
        var end = minOf(start + SOURCE_FRAGMENT_CHARACTERS, source.totalCharacters)
        if (start > 0 && source.charAt(start).isLowSurrogate()) start--
        if (end < source.totalCharacters && source.charAt(end).isLowSurrogate()) end--
        val text = source.substring(start, end)
        return buildJsonObject {
            put("kind", "json_text")
            put("offset", start)
            put("total_characters", source.totalCharacters)
            put("value", text)
            put("sha256", GitHubRepositoryStateStore.digest(text))
        }
    }

    private fun overflow(upstream: AgentToolResult, operation: String, modelName: String, value: JsonElement, request: JsonObject): AgentToolResult = upstream.copy(
        content = ToolResultContent.Json(
            buildJsonObject {
                put("schema", SCHEMA)
                put("operation", operation)
                put("local_page_complete", false)
                put("error", "RETAINED_RESULT_CAPACITY")
                put("upstream_completed", !upstream.isError)
                put("upstream_dispatched", upstream.dispatched)
                upstream.errorCode?.let { put("upstream_error_code", it) }
                var receiptBytes = 0
                put(
                    "receipt",
                    JsonObject(
                        (value as? JsonObject).orEmpty().filter { (key, item) ->
                            if (key !in METADATA && key !in RECEIPTS) {
                                false
                            } else {
                                val size = ReplayJsonBytes.countUpTo(item, 1024).toInt()
                                (size <= 1024 && receiptBytes + size <= 2048).also { if (it) receiptBytes += size }
                            }
                        }
                    )
                )
                val sha = ((value as? JsonObject)?.get("sha") as? JsonPrimitive)?.content
                val firstFilePage = (((request["page"] as? JsonPrimitive)?.intOrNull ?: 1).toLong() - 1) *
                    ((request["per_page"] as? JsonPrimitive)?.intOrNull ?: 30) + 1
                if (operation == "github_context" &&
                    request["action"] == JsonPrimitive("commit") &&
                    sha?.matches(Regex("[a-fA-F0-9]{40}")) == true &&
                    firstFilePage in 1..1000 &&
                    (request["per_page"] != JsonPrimitive(1) || request["include_patches"] == JsonPrimitive(true))
                ) {
                    put(
                        "recovery_call",
                        buildJsonObject {
                            put("tool", modelName)
                            put(
                                "arguments",
                                buildJsonObject {
                                    request.filterKeys { it in setOf("owner", "repo") }.forEach { (key, item) -> put(key, item) }
                                    put("action", "commit")
                                    put("commit_sha", sha)
                                    put("per_page", 1)
                                    put("page", firstFilePage)
                                    put("include_patches", false)
                                }
                            )
                        }
                    )
                }
                put("next_step", "The upstream operation already returned. Reconcile its commit, stage, PR, run or release receipt with a read; never repeat a mutation to recover its output. Immutable reads can request a smaller range or page.")
            }
        ),
        // Presentation capacity cannot change a returned write into a failed
        // dispatch. The complete primary source still reaches the evidence book.
        retainedContent = upstream.retainedContent ?: upstream.content,
        executionReceipt = JsonObject(
            upstream.executionReceipt.orEmpty() + buildJsonObject {
                put("presentation_error_code", "RETAINED_RESULT_CAPACITY")
                put("saved_view_id", "unavailable_" + ReplayUtf8.observe(value.toString()).sha256.take(24))
                put("saved_view_persistence", "UNAVAILABLE")
                put("upstream_completed", !upstream.isError)
                put("presentation_state", "CAPACITY_REJECTED")
                put("original_available_for_retention", true)
                // This is execution evidence, not proof that the view or the task was delivered.
                put("upstream_execution_state", if (upstream.isError) "FAILED" else "COMPLETED")
                upstream.errorCode?.let { put("upstream_error_code", it) }
            }
        )
    )

    // Validation is guidance, not an immutable file observation. Keep its scoped
    // corrective_actions and never recommend replaying the rejected source call.
    private fun rejectedSourceRead(operation: String, value: JsonElement): Boolean = operation == "github_read" &&
        value is JsonObject &&
        value["schema"] == JsonPrimitive("github.read_validation.v1") &&
        value["status"] == JsonPrimitive("PRECHECK_REJECTED") &&
        value["read_dispatched"] == JsonPrimitive(false) &&
        value["retry_unchanged"] == JsonPrimitive(false)

    /** Persisted result/checkpoint envelopes carry this recipe beyond the in-memory cache. */
    private fun immutableRecovery(operation: String, name: String, request: JsonObject, value: JsonElement): JsonObject? {
        val root = value as? JsonObject ?: return null
        if (rejectedSourceRead(operation, root)) return null
        val allowed = operation in setOf("github_read", "github_search") || operation == "github_ci" && request["action"] == JsonPrimitive("definitions") || operation == "github_context" && request["action"] == JsonPrimitive("commit")
        if (!allowed) return null
        val sha = (root["commit_sha"] ?: request["commit_sha"] ?: root["sha"].takeIf { operation == "github_context" }) as? JsonPrimitive ?: return null
        if (!sha.content.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}"))) return null
        val values = request.filterKeys { it !in setOf("view_cursor", "evidence_id", "ref", "branch") }.toMutableMap()
        values["commit_sha"] = sha
        if (operation == "github_read" && "ranges" !in values) values["ranges"] = root["ranges"] ?: return null
        val args = JsonObject(values)
        if (operation == "github_search" && !GitHubOperationTool.immutableRead(name, args)) return null
        if (args["owner"] == null || args["repo"] == null || args.toString().toByteArray().size > 4096) return null
        return buildJsonObject {
            put("tool", name)
            put("arguments", args)
        }
    }

    @Synchronized
    private fun store(id: String, entry: Entry, capture: ((Pair<String, JsonObject>) -> Unit)?) {
        purge()
        while (entries.isNotEmpty() && (entries.size >= 32 || retainedBytes + entry.bytes > capacityBytes)) {
            evictForCapacity()
        }
        entries[id] = entry
        retainedBytes += entry.bytes
        capture?.invoke(checkpoint(id, entry))
    }

    // A burst of complete results should not discard the only in-memory copy
    // of an unfinished page when durable retention is unavailable. Keep LRU
    // order within each group and enforce the original count, byte and TTL caps.
    private fun evictForCapacity() {
        evict(entries.entries.firstOrNull { !it.value.pendingLocalPage }?.key ?: entries.keys.first())
    }

    private fun purge() {
        entries.filterValues { it.expires <= now() }.keys.toList().forEach { evict(it, "EXPIRED") }
        evicted.entries.removeAll { it.value.expires <= now() }
    }
    private fun evict(id: String, reason: String = "CAPACITY_EVICTED") {
        entries.remove(id)?.let {
            retainedBytes -= it.bytes
            val issueRead = it.operation == "github_issue" && !it.originalError && it.context["action"] == JsonPrimitive("context")
            evicted[id] = EvictedView(
                scope = it.scope,
                operation = it.operation,
                modelName = it.modelName,
                reason = reason,
                recovery = it.sourceRecovery,
                cursors = it.issuedCursors.toList().takeLast(128).toSet(),
                expires = now() + 24 * 60 * 60_000,
                context = JsonObject(it.context.filterKeys { key -> key in setOf("owner", "repo") || issueRead && key == "issue_number" }),
                sourceSha256 = it.sourceSha256
            )
            while (evicted.size > 64) evicted.remove(evicted.keys.first())
        }
    }

    /** Suggest a separately authorized read without replaying the lost operation. */
    private fun scopedRecovery(view: EvictedView): JsonObject? {
        if (view.context["owner"] !is JsonPrimitive || view.context["repo"] !is JsonPrimitive) return null
        // A missing issue body can only be replaced by a new observation. Offer
        // its read selectors on the issuing connection, never a write or a replay.
        val number = (view.context["issue_number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        if (view.operation == "github_issue" && number != null && number > 0) {
            return buildJsonObject {
                put("tool", view.modelName)
                put("arguments", JsonObject(view.context + mapOf("action" to JsonPrimitive("context"), "verify_live" to JsonPrimitive(true))))
            }
        }
        val suffix = view.modelName.removePrefix(view.operation)
        return buildJsonObject {
            put("tool", "github_context$suffix")
            put(
                "arguments",
                buildJsonObject {
                    put("action", "recovery")
                    put("owner", requireNotNull(view.context["owner"]))
                    put("repo", requireNotNull(view.context["repo"]))
                }
            )
        }
    }

    /**
     * Preserve the complete authorized handle identity in typed fields. Log and UI
     * previews may be truncated, so recovery must never depend on parsing prose.
     */
    private fun recoveryIdentity(
        scope: String,
        cursor: String,
        originalOperation: String,
        originalModelName: String,
        requestedOperation: String,
        requestedModelName: String,
        reason: String,
        sourceRecoveryAvailable: Boolean
    ): JsonObject = buildJsonObject {
        put("schema", "github.saved-view-recovery.v1")
        put("view_id", cursor.substringBefore(':'))
        put("view_cursor", cursor)
        put("cursor_sha256", GitHubRepositoryStateStore.digest(cursor))
        put("scope_sha256", GitHubRepositoryStateStore.digest(scope))
        // Keep operation/model_tool for readers of the original v1 projection.
        put("operation", originalOperation)
        put("model_tool", originalModelName)
        put("original_operation", originalOperation)
        put("original_model_tool", originalModelName)
        put("requested_operation", requestedOperation)
        put("requested_model_tool", requestedModelName)
        put("reason", reason)
        put("source_recovery_available", sourceRecoveryAvailable)
        put("mutation_replay_allowed", false)
    }

    private fun savedViewDiagnostics(scope: String, cursor: String, ownerOperation: String?, issued: Boolean?, expired: Boolean?, sourceHash: String?): JsonObject = buildJsonObject {
        put("saved_view_scope_hash", GitHubRepositoryStateStore.digest("github.saved-view.scope.v1\u0000$scope"))
        put("saved_view_cursor_hash", GitHubRepositoryStateStore.digest("github.saved-view.cursor.v1\u0000$cursor"))
        ownerOperation?.let { put("saved_view_owner_operation", it) }
        issued?.let { put("saved_view_cursor_issued", it) }
        expired?.let { put("saved_view_expired", it) }
        sourceHash?.let { put("saved_view_source_hash", it) }
    }

    companion object {
        val QUERY_OPERATIONS = setOf("github_context", "github_ci", "github_pr", "github_issue", "github_read", "github_search")

        // Only read selectors can accompany a cursor, and read() compares every
        // supplied value with the retained request. Never retain write payloads.
        val SAVED_CONTEXT_KEYS = setOf(
            "owner", "repo", "commit_sha", "action", "query", "mode", "path_prefix",
            "file_extension", "path_suffix", "case_sensitive", "fuzzy_match", "fuzzy_threshold",
            "min_lines", "max_lines", "context_lines", "max_new_blobs", "batch_size",
            "index_cursor", "search_id", "path", "ranges", "start_line", "end_line", "pull_number", "issue_number",
            "response_detail", "page", "per_page", "ref", "branch", "head_sha", "base_sha", "expected_head_sha", "expected_base_sha",
            "workflow_id", "run_id", "run_attempt", "job_id"
        )

        fun selectorsHash(cursor: String, selectors: JsonObject): String = GitHubRepositoryStateStore.digest(
            "github.saved-view.selectors.v1\u0000$cursor\u0000${GitHubExecutionJournal.canonical(selectors)}"
        )

        /** Saved pages only deliver captured bytes; backend mutations keep their task-specific receipts. */
        fun scope(authorizationIdentity: String, connectionUid: String, conversationId: String, taskId: String, repository: String = ""): String =
            dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(listOf(authorizationIdentity, connectionUid, conversationId, taskId.takeIf { conversationId.isBlank() }.orEmpty(), repository.lowercase(java.util.Locale.ROOT)).joinToString("\u0000"))

        const val SCHEMA = "github.operation.v1"
        private const val MAX_SOURCE_BYTES = 1024 * 1024
        private const val MAX_SERIALIZED_SOURCE_BYTES = 4 * 1024 * 1024
        private const val SOURCE_FRAGMENT_CHARACTERS = 48

        // The default remains safe for the 512-token replay slice. Larger pages
        // require an exact issued alternative selected against the actual budget.
        private const val MIN_RECOVERY_PAGE_BYTES = 1536

        /** The first look at a result. Saved pages after it stay at 8 KB. */
        const val MAX_FIRST_PAGE_BYTES = 48 * 1024
        private fun recoveryPageBytes(pageBytes: Int): Int = minOf(pageBytes, MIN_RECOVERY_PAGE_BYTES)
        private val METADATA = setOf("schema", "account_binding", "owner", "repo", "ref", "commit_sha", "tree_sha", "head_sha", "base_sha", "evidence_id", "complete", "status", "stage_id", "task_id", "execution_id", "id", "number", "sha", "html_url", "url", "run_id", "release_id", "pull_number")
        private val RECEIPTS = setOf("commit", "pull_request", "release", "workflow_run", "receipt", "expected_head_sha")
        val shared = GitHubResultViews()
    }
}
