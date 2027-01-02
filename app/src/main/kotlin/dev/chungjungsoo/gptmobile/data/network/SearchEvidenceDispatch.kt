package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Immutable, turn-local source identity. Raw source bytes never enter its diagnostic receipt. */
internal data class SearchEvidenceSource private constructor(
    val citationId: String,
    val sourceId: String,
    val contentSha256: String,
    val kind: String,
    val complete: Boolean,
    val previewComplete: Boolean?,
    val fetchedBodyComplete: Boolean?,
    val selectionCoversRetainedText: Boolean,
    val spanIdentityComplete: Boolean,
    val spans: List<Span>,
    val renderedRecord: String,
    // Keep these in memory only. Receipts expose source and passage digests.
    val url: String,
    val excerpt: String,
    val report: Boolean
) {
    /** Only page labels created by the document reader qualify. Ignore OCR and arbitrary web text. */
    fun pageCitations(): Map<String, String> {
        if (!report || !spanIdentityComplete || kind != "PAGE_EXCERPT" || '#' in url) return emptyMap()
        return excerpt.lineSequence().mapNotNull { pageLabel.matchEntire(it) }.take(160)
            .groupBy({ "$url#page=${it.groupValues[1]}" }, { it.groupValues[2] })
            .mapValues { it.value.joinToString("\n") }
    }

    data class Span(val start: Int, val end: Int, val sha256: String)

    fun receipt(included: Boolean): JsonObject = buildJsonObject {
        put("citation_id", citationId)
        put("source_id", sourceId)
        put("content_sha256", contentSha256)
        put("content_scope", "RETAINED_SOURCE_TEXT")
        put("record_sha256", researchHash(renderedRecord))
        put("kind", kind)
        put("captured_text_complete", complete)
        put("preview_complete", previewComplete)
        put("fetched_body_complete", fetchedBodyComplete)
        put("selection_covers_retained_text", selectionCoversRetainedText)
        put("selected_span_identity_complete", spanIdentityComplete)
        put("supporting_passages_delivered", included && spanIdentityComplete)
        put("state", if (included) "MATCHED_COMPLETE_RECORD" else "RECORD_OMITTED_OR_CHANGED")
        put("span_offsets", "UTF16_CODE_UNITS")
        put(
            "spans",
            JsonArray(
                spans.map { span ->
                    buildJsonObject {
                        put("start", span.start)
                        put("end", span.end)
                        put("sha256", span.sha256)
                    }
                }
            )
        )
    }

    companion object {
        private val pageLabel = Regex("""\[PDF p\. ([1-9]\d{0,4})] (.+)""")

        fun capture(citationId: String, url: String, body: String, excerpt: String, kind: String, complete: Boolean, renderedRecord: String, previewComplete: Boolean? = null, fetchedBodyComplete: Boolean? = null, report: Boolean = false): SearchEvidenceSource {
            var from = 0
            val selected = excerpt.split("\n[…]\n").filter(String::isNotEmpty)
            val spans = if (kind == "DISCOVERY_ONLY") {
                emptyList()
            } else {
                selected.mapNotNull { part ->
                    val start = body.indexOf(part, from)
                    if (start < 0) return@mapNotNull null
                    from = start + part.length
                    Span(start, from, researchHash(part))
                }
            }
            return SearchEvidenceSource(
                citationId, researchHash(url), researchHash(body), kind, complete,
                previewComplete, fetchedBodyComplete,
                body.isNotBlank() && excerpt == body,
                kind != "DISCOVERY_ONLY" && selected.isNotEmpty() && spans.size == selected.size,
                spans, renderedRecord, url, excerpt, report
            )
        }
    }
}

/** Inspect the exact admitted serializer output, never an earlier prompt estimate or arbitrary metadata. */
internal class SearchEvidenceDispatch(sources: List<SearchEvidenceSource>) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SearchEvidenceDispatch>
    val sources: List<SearchEvidenceSource> = sources.toList()

    /** Fast qualification uses the same decoded prompt fields as the
     * diagnostic receipt, without computing request or record digests. */
    fun includesEveryRecord(root: JsonObject?): Boolean {
        if (sources.isEmpty() || root == null) return false
        val texts = promptTexts(root)
        return sources.all { source -> texts.any { it.contains(source.renderedRecord) } }
    }

    private fun promptTexts(root: JsonObject?): List<String> {
        val texts = mutableListOf<String>()
        fun visit(value: JsonElement?, depth: Int = 0) {
            if (depth > 16) return
            when (value) {
                is JsonPrimitive -> if (value.isString) texts += value.content
                is JsonArray -> value.forEach { visit(it, depth + 1) }
                is JsonObject -> {
                    // Tool schemas, URLs, metadata, identifiers and model settings are not prompt text.
                    listOf("content", "text", "parts").forEach { key -> visit(value[key], depth + 1) }
                }
                else -> Unit
            }
        }
        listOf("messages", "input", "contents", "system", "system_instruction", "systemInstruction", "prompt").forEach { key -> visit(root?.get(key)) }
        return texts
    }

    fun compare(payload: String): JsonObject = compare(
        payload,
        runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
    )

    fun compare(payload: String, root: JsonObject?): JsonObject {
        val texts = promptTexts(root)
        val included = sources.map { source -> texts.any { it.contains(source.renderedRecord) } }
        return buildJsonObject {
            put("scope", "APP_SEARCH_FINAL_SERIALIZED_PROMPT")
            put("request_sha256", researchHash(payload))
            put("manifest_sha256", researchHash(sources.joinToString("\n") { researchHash(it.renderedRecord) }))
            put("prepared_sources", sources.size)
            put("matched_sources", included.count { it })
            put("matched_supporting_sources", sources.indices.count { included[it] && sources[it].spanIdentityComplete })
            put("serialized_evidence_complete", sources.isNotEmpty() && included.all { it })
            put("factual_verification", "NOT_ESTABLISHED_BY_SERIALIZATION")
            put("sources", JsonArray(sources.mapIndexed { index, source -> source.receipt(included[index]) }))
        }
    }
}
