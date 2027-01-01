package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceRelevance
import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Builds a bounded replay view of tool exchanges for subsequent model rounds.
 *
 * Raw results remain in-memory for diagnostics/UI. Only the provider replay is compacted,
 * preventing every tool round from re-sending the complete accumulated payload.
 */
internal object ToolExchangeCompactor {
    private const val MAX_DUPLICATE_IDENTITY_BYTES = 256 * 1024
    private const val MIN_RESULT_TOKENS = 64
    private const val CHARS_PER_TOKEN = 3
    private const val OMITTED_RESULT = "[Tool result omitted from primary replay to fit its budget.]"
    private const val CONSUMED_RESULT = "[Earlier tool result already consumed by the model; durable evidence retained.]"
    private const val DUPLICATE_RESULT = "[Duplicate tool result omitted; identical observation retained.]"
    private const val SHORTENED_TEXT = "\n\n[Tool result shortened to fit the replay budget.]\n\n"

    internal fun isReplayPlaceholder(content: ToolResultContent): Boolean = (content as? ToolResultContent.Text)?.text in setOf(OMITTED_RESULT, CONSUMED_RESULT, DUPLICATE_RESULT, GitHubReplayRecovery.OMITTED_SAVED_RESULT)

    /** Excerpts can prove delivery of their displayed text, never the omitted source. */
    internal fun isTextExcerpt(content: ToolResultContent): Boolean =
        (content as? ToolResultContent.Text)?.text?.let { text ->
            SHORTENED_TEXT in text || ToolObservationRetention.TEXT_EXCERPT_MARKER in text
        } == true

    /** Per-run identity cache: immutable result bodies are serialized once across rounds.
     * Bounded in both entries and characters; never shared between chats/accounts. */
    class RenderCache(private val maxCharacters: Int = 2 * 1024 * 1024, private val maxEntries: Int = 256) : dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryOwner {
        private val values = java.util.IdentityHashMap<ToolResultContent, String>()
        private val collected = java.lang.ref.ReferenceQueue<ToolResultContent>()
        private val measurements = linkedMapOf<ContentIdentity, Measurement>()
        private var characters = 0
        init {
            require(maxCharacters >= 0 && maxEntries > 0)
            dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.register(this)
        }

        // The small digest/count must not pin an oversized body after the runner
        // replaces it with a compacted observation. Equality remains identity-only;
        // structural JSON/string equality would repeat the expensive body scan.
        private class ContentIdentity(content: ToolResultContent, queue: java.lang.ref.ReferenceQueue<ToolResultContent>? = null) : java.lang.ref.WeakReference<ToolResultContent>(content, queue) {
            private val identity = System.identityHashCode(content)
            override fun hashCode(): Int = identity
            override fun equals(other: Any?): Boolean = this === other || other is ContentIdentity && get()?.let { it === other.get() } == true
        }

        private fun releaseCollected() {
            while (true) measurements.remove(collected.poll() ?: break)
        }

        @Synchronized internal fun measure(content: ToolResultContent): Measurement {
            releaseCollected()
            measurements[ContentIdentity(content)]?.let { return it }
            val measurement = measurement(render(content))
            if (measurements.size >= maxEntries) measurements.remove(measurements.keys.iterator().next())
            measurements[ContentIdentity(content, collected)] = measurement
            return measurement
        }

        @Synchronized internal fun render(content: ToolResultContent): String {
            values[content]?.let { return it }
            val rendered = ToolExchangeCompactor.render(content)
            if (rendered.length > maxCharacters / 2) return rendered
            while (values.isNotEmpty() && (characters + rendered.length > maxCharacters || values.size >= maxEntries)) {
                val entry = values.entries.iterator()
                characters -= entry.next().value.length
                entry.remove()
            }
            values[content] = rendered
            characters += rendered.length
            return rendered
        }

        @Synchronized internal fun retainedCharacters(): Int = characters

        @Synchronized internal fun retainedMeasurements(): Int {
            releaseCollected()
            return measurements.size
        }

        @Synchronized fun clear() {
            values.clear()
            measurements.clear()
            releaseCollected()
            characters = 0
        }

        @Synchronized override fun releaseOptionalMemory(): Long {
            val weight = characters.toLong() * 2
            clear()
            return weight
        }
    }

    internal data class Measurement(val tokens: Int, val digest: String)

    private fun measurement(rendered: String): Measurement {
        val observation = ReplayUtf8.observe(rendered)
        return Measurement(((observation.bytes + 2) / 3).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), observation.sha256)
    }

    /**
     * Project result bodies for a Gateway handoff without evicting any call/result
     * row or rewriting original invocation identity. Owed raw saved pages must be
     * admitted separately; a summary is never proof of their delivery.
     */
    fun compactProtocol(exchanges: List<AgentToolExchange>, maxReplayTokens: Int, maxResultTokens: Int): List<AgentToolExchange> {
        if (exchanges.isEmpty()) return exchanges
        require(protocolPairOwnershipValid(exchanges.map { exchange -> exchange.calls.map { it.callId } to exchange.results.map { it.callId } })) {
            "Pending protocol must contain unique, nonblank calls and results paired within their original exchange."
        }
        val calls = exchanges.flatMap { it.calls }
        val results = exchanges.flatMap { it.results }
        if (estimateTokens(exchanges) <= maxReplayTokens) return exchanges
        val grouped = compact(listOf(AgentToolExchange(calls, results)), maxReplayTokens, maxResultTokens).single()
        val projected = grouped.results.associateBy { it.callId }
        return exchanges.map { exchange ->
            exchange.copy(
                results = exchange.results.map { original ->
                    val result = projected.getValue(original.callId)
                    if (!original.isError && original.executionReceipt?.get("saved_view_cursor_issued") == JsonPrimitive(true) && original.executionReceipt["saved_view_body_bytes"] != null) {
                        // This native page may still be owed to the model. A protocol
                        // projection is never a delivery acknowledgement; admission
                        // must refuse or privately read an oversized exact page.
                        original
                    } else if (result.content == original.content) {
                        result
                    } else {
                        result.copy(
                            content = ToolResultContent.Json(
                                buildJsonObject {
                                    put("schema", JsonPrimitive("github.protocol-result.v1"))
                                    put("receipt_reference", JsonPrimitive("tool-batch/${result.callId}"))
                                    put("is_error", JsonPrimitive(result.isError))
                                    result.errorCode?.let { put("error_code", JsonPrimitive(it)) }
                                    val sourceDigest = (original.executionReceipt?.get("source_result_sha256") as? JsonPrimitive)?.content?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
                                    put("source_result_sha256", JsonPrimitive(sourceDigest ?: measurement(render(original.content)).digest))
                                    put("projection_only", JsonPrimitive(true))
                                    put("content", (result.content as? ToolResultContent.Json)?.value ?: JsonPrimitive(render(result.content)))
                                }
                            )
                        )
                    }
                }
            )
        }
    }

    fun compact(
        exchanges: List<AgentToolExchange>,
        maxReplayTokens: Int,
        maxResultTokens: Int,
        consumedCallIds: Set<String> = emptySet(),
        renderCache: RenderCache? = null,
        resultTokenAllowances: Map<String, Int> = emptyMap(),
        taskRequest: String? = null,
        priorityCallIds: Set<String> = emptySet(),
        requiredSavedPageDigests: Map<String, String?> = emptyMap(),
        indexed: ToolReplayIndex.Snapshot? = null
    ): List<AgentToolExchange> {
        if (exchanges.isEmpty() || maxReplayTokens == Int.MAX_VALUE) return exchanges

        val hardBudget = maxReplayTokens.coerceAtLeast(1)
        val perResultBudget = maxResultTokens.coerceAtLeast(MIN_RESULT_TOKENS)
        val flattenedResults = indexed?.rows?.map { it.result } ?: exchanges.flatMap { it.results }
        // Counts and digests survive projections; render only results that receive
        // space in this round. The cache is private to this runner and bounded.
        val measurements = indexed?.rows?.map { it.measurement } ?: flattenedResults.map { renderCache?.measure(it.content) ?: measurement(render(it.content)) }
        // A different call can return identical bytes. Delivery still needs the admitted call's own body.
        val requiredBodies = if (requiredSavedPageDigests.isEmpty()) {
            emptySet()
        } else {
            flattenedResults.indices.filterTo(mutableSetOf()) { index ->
                val result = flattenedResults[index]
                // Native page estimates are advisory. A matching retained body
                // may fit after exact call framing even without a 512-token reserve.
                !result.isError && requiredSavedPageDigests[result.callId] == measurements[index].digest
            }
        }
        val metadataCost = indexed?.metadataTokens ?: exchanges.sumOf { exchange ->
            exchange.calls.sumOf { call -> callMetadataTokens(call) }
        }
        val needsRanking = metadataCost + measurements.sumOf { it.tokens.toLong() + 24 } > hardBudget
        val relevance = taskRequest?.takeIf { needsRanking && it.isNotBlank() }?.let(::GitHubEvidenceRelevance)
        val scores = mutableMapOf<String, Int>()
        val pendingIndex = exchanges.indexOfLast { !SavedViewRecoveryBatch.isComplete(it) }.takeIf { it >= 0 } ?: exchanges.lastIndex
        val pendingIds = exchanges[pendingIndex].calls.mapTo(mutableSetOf()) { it.callId }
        var fingerprintIndex = 0
        val fingerprints = exchanges.flatMap { exchange ->
            val calls = exchange.calls.associateBy { it.callId }
            exchange.results.map { result ->
                val call = calls[result.callId]
                if (relevance != null) {
                    val projected = (result.content as? ToolResultContent.Json)?.value as? JsonObject
                    fun score(): Int = relevance.score(call?.arguments, retainedSummary(result, call, projected, taskRequest))
                    scores[result.callId] = indexed?.rows?.get(fingerprintIndex)?.score(requireNotNull(taskRequest), ::score) ?: score()
                }
                // hardBound reorders complete call/result pairs after result allocation.
                // Carry the same priority into that pass when only one saved page fits.
                when {
                    fingerprintIndex in requiredBodies -> scores[result.callId] = Int.MAX_VALUE
                    result.callId in resultTokenAllowances -> scores[result.callId] = Int.MAX_VALUE - 1
                    result.callId in priorityCallIds -> scores[result.callId] = Int.MAX_VALUE - 2
                    GitHubContinuationMemory.control(result) != null -> scores[result.callId] = Int.MAX_VALUE - 3
                }
                // An unqualified identity must never collapse two observations.
                val index = fingerprintIndex++
                val row = indexed?.rows?.get(index)
                val identity = if (row == null) duplicateFingerprint(call, result, measurements[index].digest) else row.fingerprint
                identity ?: "unqualified:$index"
            }
        }

        // Prefer the pending handoff, a reserved saved page, or a specifically cited original.
        // Otherwise retain the most recent identical call as before.
        fun retentionPriority(index: Int) = if (index in requiredBodies) {
            4
        } else {
            when (flattenedResults[index].callId) {
                in pendingIds -> 3
                in resultTokenAllowances -> 2
                in priorityCallIds -> 1
                else -> 0
            }
        }
        val retainedOccurrence = mutableMapOf<String, Int>()
        for ((index, key) in fingerprints.withIndex()) {
            val previous = retainedOccurrence[key]
            if (previous == null || retentionPriority(index) >= retentionPriority(previous)) {
                retainedOccurrence[key] = index
            }
        }
        // A completed provider round proves that these exact bodies were already
        // delivered. Keep their call/result boundary, error metadata, and any
        // bounded semantic summary, but do not keep paying for a large raw body on
        // every later round. Keep complete pages until delivery is proven and a
        // native semantic summary and complete retained original are both available.
        val consumedPayloads = BooleanArray(flattenedResults.size) { index ->
            val result = flattenedResults[index]
            result.callId in consumedCallIds &&
                index !in requiredBodies &&
                result.callId !in priorityCallIds &&
                measurements[index].tokens > MIN_RESULT_TOKENS &&
                (
                    GitHubReplayRecovery.envelope(result.content)?.get("local_page_complete") != JsonPrimitive(true) ||
                        result.callId !in pendingIds &&
                        result.callId !in resultTokenAllowances &&
                        !result.isError &&
                        result.executionReceipt?.get("retained_original_complete") == JsonPrimitive(true) &&
                        (result.executionReceipt["semantic_summary"] as? JsonObject)?.get("schema") == JsonPrimitive("github.semantic-summary.v1")
                    )
        }
        var resultIndex = 0
        var remaining = hardBudget

        // Old call arguments must not consume every token before the newest
        // result is admitted. hardBound removes older complete pairs when needed.
        val largestAdmittedResult = flattenedResults.indices
            .filter { it in requiredBodies || flattenedResults[it].callId !in consumedCallIds }
            .maxOfOrNull { index ->
                val advisory = resultTokenAllowances[flattenedResults[index].callId]?.coerceIn(0, hardBudget) ?: 0
                if (index in requiredBodies) maxOf(advisory, measurements[index].tokens.coerceAtMost(hardBudget)) else advisory
            } ?: 0
        val metadataReserve = if (largestAdmittedResult == 0) hardBudget / 2L else minOf(hardBudget / 2L, (hardBudget.toLong() - largestAdmittedResult - 24).coerceAtLeast(0))
        remaining = (remaining - minOf(metadataCost, metadataReserve).toInt()).coerceAtLeast(0)

        // Keep saved-page reservations and the active handoff first. Among historical
        // observations, spend the same fixed budget on task matches, with recency breaking ties.
        val resultBudgets = IntArray(fingerprints.size)
        val newestFirst = fingerprints.indices.reversed()
        val order = if (scores.isEmpty() && resultTokenAllowances.isEmpty() && priorityCallIds.isEmpty()) {
            newestFirst.toList()
        } else {
            newestFirst.sortedWith(
                compareByDescending<Int> { it in requiredBodies }
                    .thenByDescending { flattenedResults[it].callId in resultTokenAllowances }
                    .thenByDescending { flattenedResults[it].callId in pendingIds }
                    .thenByDescending { scores[flattenedResults[it].callId] ?: 0 }
            )
        }
        for (index in order) {
            val duplicate = index !in requiredBodies && retainedOccurrence[fingerprints[index]] != index
            if (duplicate || consumedPayloads[index] || remaining < MIN_RESULT_TOKENS) continue
            val actualCost = measurements[index].tokens.coerceAtLeast(1)
            val admittedResult = resultTokenAllowances[flattenedResults[index].callId]?.coerceIn(0, hardBudget) ?: perResultBudget
            // Never spend the only exact-page allowance on a partial required
            // body. A smaller complete page may still fit in the same round.
            if (index in requiredBodies && actualCost > remaining - 24) continue
            // Charge this result's framing before filling its body. Otherwise a
            // nearly full result crosses the hard bound and loses its entire body.
            val desired = if (index in requiredBodies) actualCost else maxOf(perResultBudget, admittedResult)
            val allowance = minOf(desired, (remaining - 24).coerceAtLeast(0), actualCost)
            resultBudgets[index] = allowance
            // Small successful results no longer reserve an entire 512/800-token slice.
            remaining = (remaining - allowance - 24).coerceAtLeast(0)
        }

        val compacted = exchanges.mapIndexed { exchangeIndex, exchange ->
            val compactedResults = exchange.results.map { result ->
                val index = resultIndex++
                val duplicate = index !in requiredBodies && retainedOccurrence[fingerprints[index]] != index
                val maxChars = resultBudgets[index] * CHARS_PER_TOKEN
                val raw by lazy(LazyThreadSafetyMode.NONE) { renderCache?.render(result.content) ?: render(result.content) }
                val semantic by lazy(LazyThreadSafetyMode.NONE) { semanticContent(result, result.callId in consumedCallIds, exchange.calls.firstOrNull { it.callId == result.callId }, taskRequest) }
                val summaryProjection = ((result.content as? ToolResultContent.Json)?.value as? JsonObject)?.get("schema") == JsonPrimitive("github.evidence-summary.v1")
                when {
                    index in requiredBodies && resultBudgets[index] >= measurements[index].tokens -> result
                    duplicate -> result.copy(
                        content = semanticContent(result, result.callId in consumedCallIds, exchange.calls.firstOrNull { it.callId == result.callId }, taskRequest, allowStructuralSummary = true)
                            ?: ToolResultContent.Text(DUPLICATE_RESULT)
                    )
                    summaryProjection && semantic != null -> result.copy(content = requireNotNull(semantic))
                    consumedPayloads[index] -> result.copy(content = semantic ?: ToolResultContent.Text(CONSUMED_RESULT))
                    resultBudgets[index] == 0 -> result.copy(content = semantic ?: ToolResultContent.Text(OMITTED_RESULT))
                    (result.executionReceipt?.get("retained_original_complete") == JsonPrimitive(true) || exchange.calls.any { it.callId == result.callId && it.name.substringBefore("__") == "repository_graph" }) && raw.length > maxChars && semantic != null && render(requireNotNull(semantic)).length <= maxChars ->
                        result.copy(content = requireNotNull(semantic))
                    // Preserve structured host validation controls when they fit
                    // instead of truncating their JSON into unusable prose.
                    result.errorCode == "INVALID_ARGUMENTS" &&
                        !result.dispatched &&
                        semantic != null &&
                        render(requireNotNull(semantic)).length <= maxChars &&
                        (raw.length > maxChars || exchangeIndex < exchanges.lastIndex) ->
                        result.copy(content = requireNotNull(semantic))
                    GitHubReplayRecovery.envelope(result.content) != null ->
                        if (raw.length <= maxChars) result else result.copy(content = GitHubReplayRecovery.compact(result.content, maxChars, result.callId in consumedCallIds) ?: result.content)
                    result.isError && exchangeIndex < exchanges.lastIndex ->
                        result.copy(content = ToolResultContent.Text(compactText(raw, minOf(maxChars, 480))))
                    recoveryPage(result.content) != null -> result.copy(content = compactRecoveryPage(requireNotNull(recoveryPage(result.content)), maxChars))
                    raw.length <= maxChars -> result
                    else -> result.copy(content = ToolResultContent.Text(compactText(raw, maxChars)))
                }
            }
            exchange.copy(results = compactedResults)
        }

        // Result compaction alone cannot bound replay when dozens of tool-call argument
        // objects accumulate. If metadata still exceeds the hard budget, retain complete
        // call/result pairs in relevance order. The latest real handoff
        // remains exact; an irreducible pending batch must fail replay admission instead
        // of changing its arguments or losing a terminal result.
        return if (estimateTokens(compacted, renderCache) <= hardBudget) compacted else hardBound(compacted, hardBudget, consumedCallIds, renderCache, pendingIndex, scores, taskRequest)
    }

    /** Small immutable facts survive projection; the hard bound below still governs replay size. */
    private fun semanticContent(result: AgentToolResult, consumed: Boolean, call: ProviderEvent.ToolCall?, taskRequest: String? = null, allowStructuralSummary: Boolean = consumed): ToolResultContent? {
        GitHubContinuationMemory.control(result)?.let { return ToolResultContent.Json(it) }
        val source = GitHubReplayRecovery.envelope(result.content) ?: (result.content as? ToolResultContent.Json)?.value as? JsonObject
        val summary = retainedSummary(result, call, source, taskRequest)
            ?: (if (allowStructuralSummary) structuralSummary(result, call, source) else null)
            ?: return null
        // Retaining a source or rendering its summary is not proof of model delivery.
        // The runner checkpoints consumption only after a successful provider round
        // received the exact body. A delivered summary must not become a full-source
        // delivery claim on a later projection or after process restoration.
        val deliveryScope = when {
            !consumed -> "UNCONFIRMED"
            isReplayPlaceholder(result.content) ||
                isTextExcerpt(result.content) ||
                source?.get("replay_compacted") == JsonPrimitive(true) ||
                source?.get("observationTruncated") == JsonPrimitive(true) ||
                source?.get("projection_only") == JsonPrimitive(true) ||
                source?.get("schema") == JsonPrimitive("github.repeat.v1") ||
                source?.get("projection") == JsonPrimitive("COMPACT") ||
                source?.get("original_available_via_recovery") == JsonPrimitive(true) -> "REPLAY_PROJECTION"
            source?.get("schema") != JsonPrimitive("github.evidence-summary.v1") -> "FULL_RESULT"
            source["prior_delivery_scope"] == JsonPrimitive("FULL_RESULT") -> "FULL_RESULT"
            source["prior_delivery_scope"] == JsonPrimitive("REPLAY_PROJECTION") -> "REPLAY_PROJECTION"
            else -> "SEMANTIC_SUMMARY"
        }
        return ToolResultContent.Json(
            buildJsonObject {
                put("schema", JsonPrimitive("github.evidence-summary.v1"))
                put("semantic_summary", GitHubSemanticSummary.bounded(summary))
                put("receipt_reference", JsonPrimitive("tool-batch/${result.callId}"))
                put("previously_delivered", JsonPrimitive(consumed))
                put("prior_delivery_scope", JsonPrimitive(deliveryScope))
                (result.executionReceipt?.get("retained_original_complete") ?: source?.get("retained_original_complete"))?.let { put("retained_original_complete", it) }
                // Keep issued handles useful after a delivered page is replaced
                // by its digest. These are retained recipes, never invented offsets.
                for (key in listOf("recovery_call", "continuation_call")) {
                    (source?.get(key) as? JsonObject)?.takeIf { it.toString().length <= 768 }?.let { put(key, it) }
                }
            }
        )
    }

    /** A consumed observation remains identifiable even without a native semantic summary. */
    private fun structuralSummary(result: AgentToolResult, call: ProviderEvent.ToolCall?, source: JsonObject?): JsonObject? {
        val operation = call?.name?.substringBefore("__") ?: return null
        if (!operation.startsWith("github_") && operation != "github" && operation != "repository_graph") return null
        val rendered = render(result.content)
        val data = (source?.get("data") as? JsonObject) ?: source
        val originalHash = (result.executionReceipt?.get("saved_view_source_sha256") as? JsonPrimitive)
            ?.takeIf { it.isString && ToolResultDeliveryProof.valid(it.content) }
        return buildJsonObject {
            put("schema", "github.semantic-summary.v1")
            put("operation", operation)
            put("structural_only", true)
            put("source_read_verified", false)
            put("captured_body_available", !isReplayPlaceholder(result.content))
            put("result_body_sha256", fingerprint(rendered))
            put("original_source_identity_known", originalHash != null)
            originalHash?.let { put("source_result_sha256", it) }
            put("hash_scope", if (originalHash != null) "RETAINED_IMMUTABLE_SOURCE" else "CAPTURED_RESULT_BODY_ONLY")
            put("source_bytes", ReplayUtf8.byteCount(rendered))
            put("success", !result.isError)
            result.errorCode?.let { put("error_code", it.take(96)) }
            put("scope", "Captured result structure only; reopen the issued saved view for source text and complete records.")
            val selectors = call.arguments.filter { (key, value) ->
                key in setOf("action", "path", "commit_sha", "pull_number", "issue_number", "run_id", "job_id", "tag") &&
                    value is JsonPrimitive &&
                    value.toString().length <= 256
            }
            if (selectors.isNotEmpty()) put("request_selectors", JsonObject(selectors))
            val captured = data.orEmpty().filter { (key, value) ->
                key in setOf("commit_sha", "head_sha", "status", "state", "total_count", "has_more", "local_page_complete", "source_view_offset", "source_view_end", "source_view_total") &&
                    value is JsonPrimitive &&
                    value.toString().length <= 128
            }
            if (captured.isNotEmpty()) put("captured", JsonObject(captured))
            val rows = (data?.get("items") as? JsonArray).orEmpty().take(4).filterIsInstance<JsonObject>().mapNotNull { row ->
                val path = (row["path"] as? JsonPrimitive)?.takeIf { it.isString && it.content.length <= 256 } ?: return@mapNotNull null
                buildJsonObject {
                    put("path", path)
                    for (key in listOf("sha", "start_line", "end_line", "range_offset", "range_end")) {
                        (row[key] as? JsonPrimitive)?.takeIf { it.toString().length <= 128 }?.let { put(key, it) }
                    }
                }
            }
            if (rows.isNotEmpty()) put("source_ranges", JsonArray(rows))
        }
    }

    /** Old authorized graph observations can hydrate a new request without another remote operation. */
    private fun retainedSummary(result: AgentToolResult, call: ProviderEvent.ToolCall?, source: JsonObject?, taskRequest: String? = null): JsonObject? {
        val retained = (result.executionReceipt?.get("semantic_summary") ?: source?.get("semantic_summary")) as? JsonObject
        if (retained != null && (taskRequest.isNullOrBlank() || call?.name?.substringBefore("__") != "repository_graph" || source == null || source["schema"] == JsonPrimitive("github.evidence-summary.v1"))) return retained
        if (result.isError || call?.name?.substringBefore("__") != "repository_graph" || source == null || source["schema"] == JsonPrimitive("github.evidence-summary.v1")) return null
        return dev.chungjungsoo.gptmobile.data.github.RepositoryGraphSummary.from(call.arguments, source, (retained?.get("captured_at_epoch_ms") as? JsonPrimitive)?.content?.toLongOrNull(), taskRequest)
    }

    private fun recoveryPage(content: ToolResultContent): JsonObject? =
        (content as? ToolResultContent.Json)?.value?.let { it as? JsonObject }?.takeIf {
            it["saved_work"] is JsonPrimitive && it["corpus_revision"] != null && it["next_offset"] != null
        }

    /** Keep the exact unread offset when compacting a saved page; never skip its omitted tail. */
    private fun compactRecoveryPage(page: JsonObject, maxCharacters: Int): ToolResultContent {
        if (page.toString().length <= maxCharacters) return ToolResultContent.Json(page)
        val text = (page["saved_work"] as JsonPrimitive).content
        val offset = (page["offset"] as? JsonPrimitive)?.intOrNull ?: return ToolResultContent.Json(page)
        val metadata = page - "saved_work"
        var length = minOf(text.length, (maxCharacters - JsonObject(metadata).toString().length - 100).coerceAtLeast(0))
        while (true) {
            if (length in 1 until text.length && text[length - 1].isHighSurrogate() && text[length].isLowSurrogate()) length--
            val compact = JsonObject(
                metadata + mapOf(
                    "saved_work" to JsonPrimitive(text.take(length)),
                    "next_offset" to JsonPrimitive(offset + length),
                    "complete" to JsonPrimitive(false),
                    "replay_truncated" to JsonPrimitive(true)
                )
            )
            if (compact.toString().length <= maxCharacters || length == 0) return ToolResultContent.Json(compact)
            length /= 2
        }
    }

    private fun hardBound(exchanges: List<AgentToolExchange>, hardBudget: Int, consumedCallIds: Set<String>, renderCache: RenderCache?, pendingIndex: Int, scores: Map<String, Int>, taskRequest: String? = null): List<AgentToolExchange> {
        // Automatic saved-view reads may follow a still-pending provider batch.
        // Preserve that whole batch before spending space on local or older history.
        var pending = exchanges[pendingIndex]
        if (estimateTokens(listOf(pending), renderCache) > hardBudget) {
            pending = pending.copy(results = pending.results.map { result -> result.copy(content = semanticContent(result, result.callId in consumedCallIds, pending.calls.firstOrNull { it.callId == result.callId }, taskRequest) ?: ToolResultContent.Text(OMITTED_RESULT)) })
        }
        if (estimateTokens(listOf(pending), renderCache) > hardBudget) {
            pending = pending.copy(results = pending.results.map { it.copy(content = ToolResultContent.Text(OMITTED_RESULT)) })
        }
        val pendingCost = estimateTokens(listOf(pending), renderCache)
        if (pendingCost > hardBudget) return listOf(pending)
        var remaining = hardBudget - pendingCost
        val retained = mutableMapOf(pendingIndex to pending)
        val historicalCalls = exchanges.indices.reversed().filter { it != pendingIndex }.flatMap { index ->
            val results = exchanges[index].results.associateBy { it.callId }
            exchanges[index].calls.asReversed().mapNotNull { call -> results[call.callId]?.let { Triple(index, call, it) } }
        }
        val kept = mutableMapOf<Int, MutableMap<String, AgentToolResult>>()
        val orderedCalls = if (scores.isEmpty()) historicalCalls else historicalCalls.sortedByDescending { scores[it.second.callId] ?: 0 }
        for ((index, call, result) in orderedCalls) {
            var keptResult = result
            var cost = estimateTokens(listOf(AgentToolExchange(listOf(call), listOf(keptResult))), renderCache)
            if (cost > remaining) {
                // A fingerprint field does not replace the original wire arguments.
                // Shrink result bodies or evict whole historical pairs instead.
                keptResult = result.copy(content = semanticContent(result, result.callId in consumedCallIds, call, taskRequest) ?: ToolResultContent.Text(OMITTED_RESULT))
                cost = estimateTokens(listOf(AgentToolExchange(listOf(call), listOf(keptResult))), renderCache)
                if (cost > remaining) {
                    keptResult = result.copy(content = ToolResultContent.Text(OMITTED_RESULT))
                    cost = estimateTokens(listOf(AgentToolExchange(listOf(call), listOf(keptResult))), renderCache)
                }
            }
            if (cost <= remaining) {
                kept.getOrPut(index) { mutableMapOf() }[call.callId] = keptResult
                remaining -= cost
            }
            if (remaining <= 0) break
        }
        for ((index, results) in kept) {
            val calls = exchanges[index].calls.filter { it.callId in results }
            retained[index] = AgentToolExchange(calls, calls.map { results.getValue(it.callId) })
        }
        return retained.toSortedMap().values.toList()
    }

    /**
     * Count the exact original wire metadata without materializing a second JSON string.
     * Excessive JSON nesting or byte overflow must not be mistaken for a fitting call.
     */
    internal fun callMetadataTokens(call: ProviderEvent.ToolCall): Long {
        val name = call.originalInvocation?.name ?: call.name
        val arguments = call.originalInvocation?.arguments ?: call.arguments
        val argumentBytes = ReplayJsonBytes.countUpTo(arguments, Int.MAX_VALUE)
        if (argumentBytes > Int.MAX_VALUE.toLong()) return Int.MAX_VALUE.toLong() + 24
        // A JSON object begins with '{', so no UTF-16 surrogate can join across this boundary.
        val bytes = ReplayUtf8.byteCount(name) + argumentBytes
        return ((bytes + 2) / 3).coerceAtMost(Int.MAX_VALUE.toLong()) + 24
    }

    internal fun framingTokens(exchange: AgentToolExchange): Long =
        exchange.calls.sumOf { callMetadataTokens(it) } + exchange.results.size * 24L

    fun estimateTokens(exchanges: List<AgentToolExchange>, renderCache: RenderCache? = null): Int =
        exchanges.sumOf { exchange ->
            framingTokens(exchange) +
                exchange.results.sumOf { (renderCache?.measure(it.content)?.tokens ?: ContextTokenEstimate.estimate(render(it.content))).toLong() }
        }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    private fun compactText(value: String, maxChars: Int): String {
        if (value.length <= maxChars) return value
        val marker = SHORTENED_TEXT
        val available = (maxChars - marker.length).coerceAtLeast(64)
        val head = available * 2 / 3
        val tail = available - head
        return value.take(head) + marker + value.takeLast(tail)
    }

    private fun render(content: ToolResultContent): String = when (content) {
        is ToolResultContent.Text -> content.text
        is ToolResultContent.Json -> Json.encodeToString(content.value)
        is ToolResultContent.ResourceLinks -> Json.encodeToString(content.links.map { it.uri })
    }

    /**
     * Optional deduplication must not serialize unbounded call arguments, or
     * conflate different original invocations. Unqualified rows stay distinct.
     */
    internal fun duplicateFingerprint(call: ProviderEvent.ToolCall?, result: AgentToolResult, bodyDigest: String): String? {
        if (call == null) return null
        val identity = buildJsonObject {
            put("name", call.name)
            put("arguments", call.arguments)
            call.originalInvocation?.let { original ->
                put("original_name", original.name)
                put("original_arguments", original.arguments)
            }
            put("error", result.isError)
            result.errorCode?.let { put("error_code", it) }
            put("body_sha256", bodyDigest)
        }
        if (ReplayJsonBytes.countUpTo(identity, MAX_DUPLICATE_IDENTITY_BYTES) > MAX_DUPLICATE_IDENTITY_BYTES) return null
        return fingerprint(identity.toString())
    }

    private fun fingerprint(value: String): String = ReplayUtf8.observe(value).sha256
}

internal object ContextTokenEstimate {
    fun estimate(text: String): Int = ReplayUtf8.estimate(text)
}
