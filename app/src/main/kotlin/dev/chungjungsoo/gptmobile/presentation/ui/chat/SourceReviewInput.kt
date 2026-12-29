package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.agent.recoveryResult
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchUrlIdentity
import dev.chungjungsoo.gptmobile.data.agent.tool.normalizedSearchSources
import dev.chungjungsoo.gptmobile.data.agent.tool.parseSearchPayload
import dev.chungjungsoo.gptmobile.data.agent.tool.searchProviderPayload
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchArchiveIngestor
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

internal data class SourceReviewInput(val answer: String, val events: List<ToolEvent>, val invocations: List<ModelInvocation>)

private val readers = setOf("crawler", "crawl", "read_url", "read_web", "open_url", "fetch_url", "web_crawl")
private val searchTools = setOf(
    "web_search", "web_search_multi", "multi_search", "multi_web_search", "search_engine_batch",
    "brave_search", "brave_news_search", "news_search", "bing_search", "google_search",
    "tavily-search", "exa_search", "duckduckgo_search", "firecrawl_search", "free_search__search"
)
private fun ToolEvent.isReader() = modelToolName.lowercase() in readers || toolName.lowercase() in readers
private fun ToolEvent.isWebEvent() = isReader() ||
    listOf(modelToolName, toolName).any {
        it.lowercase() in searchTools || it.endsWith("_web_search", ignoreCase = true)
    }

internal fun sourceReviewInput(answer: String, events: List<ToolEvent>, invocations: List<ModelInvocation>): SourceReviewInput? {
    val web = events.filter { it.isWebEvent() && it.status in setOf(ToolEventStatus.COMPLETED, ToolEventStatus.FAILED, ToolEventStatus.CANCELED) }
    return if (web.isEmpty()) null else SourceReviewInput(answer, web, invocations)
}

private fun JsonObject.text(vararg names: String): String? =
    names.firstNotNullOfOrNull { (this[it] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
private fun JsonObject.int(name: String) = (this[name] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
private fun JsonObject.rows(name: String) = (this[name] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
private fun JsonObject.strings(name: String) = (this[name] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
private fun String.asObject(): JsonObject? = runCatching { Json.parseToJsonElement(this) as? JsonObject }.getOrNull()

/** Only transport-confirmed, complete records count. Never infer transmission from a tool result. */
private class SourceDeliveries(invocations: List<ModelInvocation>) {
    val attempts = invocations.flatMap {
        val delivery = it.usageEvidenceJson?.asObject()?.get("search_source_delivery") as? JsonObject
        delivery?.rows("attempts").orEmpty()
    }.filter { it.text("transport") == "REQUEST_BODY_SENT" }
    val receipts = attempts.flatMap { it.rows("sources") }.filter { it.text("state") == "MATCHED_COMPLETE_RECORD" }
        .groupBy { it.text("source_id") }

    fun excerpt(receipts: List<JsonObject>, body: String): String? {
        if (body.isEmpty() || receipts.isEmpty()) return null
        val hash = researchHash(body)
        for (receipt in receipts) {
            if (receipt["supporting_passages_delivered"] != JsonPrimitive(true) || receipt.text("content_sha256") != hash) continue
            val spans = receipt.rows("spans")
            if (spans.isEmpty()) continue
            val matched = spans.mapNotNull { span ->
                val start = span.int("start") ?: return@mapNotNull null
                val end = span.int("end") ?: return@mapNotNull null
                if (start >= end || end > body.length) return@mapNotNull null
                body.substring(start, end).takeIf { researchHash(it) == span.text("sha256") }
            }
            if (matched.size == spans.size) return matched.joinToString("\n[…]\n")
        }
        return null
    }
}

internal fun SourceReviewInput.collectReview(): SourceReview {
    val cited = collectChatSources(answer, emptyList()).sources.mapNotNull { SearchUrlIdentity.parse(it.url)?.key }.toSet()
    val runs = events.distinctBy { it.runId to it.eventId }.groupBy { it.runId }
    return SourceReview(
        runs.map { (run, events) ->
            val models = invocations.filter { it.parentRunId == run }
            val delivery = SourceDeliveries(models)
            val citedIds = if (runs.size == 1) {
                val labels = Regex("""\[([Ss]\d+)]""").findAll(answer).map { it.groupValues[1].uppercase() }.toSet()
                delivery.receipts.flatMap { (id, rows) -> rows.mapNotNull { it.text("citation_id")?.let { tag -> tag to id } } }
                    .filter { it.first in labels }.groupBy({ it.first }, { it.second }).values.mapNotNull { it.distinct().singleOrNull() }.toSet()
            } else {
                emptySet()
            }
            val records = linkedMapOf<String, ReviewedSource>()
            val metrics = mutableListOf<JsonObject?>()
            var limited = false
            for (event in events.sortedBy { it.sequence }) {
                val payload = event.recoveryResult().orEmpty()
                if (payload.length > 2_000_000 || records.size >= 250) {
                    limited = true
                    if (!event.isReader()) metrics += null
                    continue
                }
                val reader = event.isReader()
                val args = event.arguments.asObject()
                val value = if (reader) payload.asObject() else parseSearchPayload(payload)
                val envelope = searchProviderPayload(value) ?: value as? JsonObject
                if (!reader) metrics += (envelope?.get("metrics") ?: envelope?.get("merge")) as? JsonObject
                val failed = event.isError || event.status != ToolEventStatus.COMPLETED

                fun add(row: JsonObject, pageRead: Boolean, problem: String? = null, owner: String? = null) {
                    if (records.size >= 250) {
                        limited = true
                        return
                    }
                    val rawUrl = row.text("url", "link", "uri") ?: if (pageRead) args?.text("url") else null
                    val identity = rawUrl?.takeIf { it.length <= 4096 && ResearchArchiveIngestor.publicUrl(it) }?.let(SearchUrlIdentity::parse)
                    if (identity == null && problem == null) return
                    val url = identity?.navigationUrl.orEmpty()
                    val id = researchHash(identity?.key ?: event.eventId).take(16)
                    val metadata = row["citationMetadata"] as? JsonObject ?: JsonObject(emptyMap())
                    val providerRanks = (metadata["providerRanks"] ?: row["providerRanks"]) as? JsonObject
                    val engine = row.text("engine")
                    val ranks = buildMap<String, Int> {
                        providerRanks?.forEach { (name, rank) -> (rank as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }?.let { put(name, it) } }
                        row.int("providerRank")?.takeIf { engine != null && it > 0 }?.let { put(requireNotNull(engine), it) }
                    }
                    val engines = (
                        metadata.strings("foundBy") + row.strings("foundBy") + row.strings("engines") +
                            listOfNotNull(engine) + ranks.keys
                        ).filter { it.isNotBlank() && it.length <= 100 }.distinct().take(24)
                        .ifEmpty { listOfNotNull(row.text("reader") ?: event.connectionNameSnapshot) }
                    val host = identity?.let { URI(it.key).host }.orEmpty()
                    val publisher = row.text("publisher")?.take(150) ?: host
                    val group = owner ?: SearchEvidenceContract.publisher(JsonObject(metadata + row)) ?: host.ifBlank { "Access issues" }
                    val reason = when {
                        owner != null -> if (row.text("duplicateReason") == "similar_content") "Similar content" else "Matching URL"
                        row.text("syndicatedFrom", "originalUrl") != null -> "Attributed original publisher"
                        row.text("canonicalUrl") != null -> "Declared canonical URL"
                        else -> ""
                    }
                    val date = metadata.text("publishedDate") ?: row.text("publishedDate", "published_at", "published_date", "date")
                    val publication = date?.let {
                        runCatching {
                            if (it.length == 10) LocalDate.parse(it).toString() else Instant.parse(it).atZone(ZoneOffset.UTC).toLocalDate().toString()
                        }.getOrNull()
                    }
                    val retrieved = (row["retrievedAt"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: event.completedAt
                    val error = problem ?: when {
                        row.text("status")?.lowercase() in setOf("unavailable", "failed", "error", "skipped", "cancelled", "canceled") -> "Access unsuccessful"
                        row["isError"] == JsonPrimitive(true) || row["success"] == JsonPrimitive(false) -> "Access unsuccessful"
                        else -> null
                    }
                    val body = when {
                        error != null -> ""
                        pageRead -> row.text("pageText", "content", "text", "passage").orEmpty()
                        else -> row.text("pageText", "snippet", "description", "passage").orEmpty()
                    }
                    val digest = researchHash(url)
                    val receipts = delivery.receipts[digest].orEmpty()
                    val excerpt = delivery.excerpt(receipts, body)
                    val page = (row.int("page") ?: row.int("pageNumber") ?: metadata.int("page") ?: args?.int("documentPageStart"))?.takeIf { it > 0 }
                    val record = ReviewedSource(
                        id, url, row.text("title", "name")?.takeUnless { it == url }?.take(400).orEmpty(),
                        publisher, group, reason, publication, retrieved, engines, ranks,
                        (excerpt ?: body).take(4096), body.isNotEmpty() && (pageRead || row.text("pageText") != null),
                        receipts.isNotEmpty(), excerpt != null, identity?.key in cited || digest in citedIds, page, error
                    )
                    records[id] = records[id]?.combine(record) ?: record
                    if (owner == null) row.rows("similarSources").take(30).forEach { add(it, false, owner = group) }
                }

                if (failed) {
                    add(JsonObject(emptyMap()), reader, if (reader) "Page access failed or cancelled" else "Search failed or cancelled")
                    continue
                }
                if (reader) {
                    when {
                        envelope?.get("results") is JsonArray -> envelope.rows("results").forEach { add(it, true) }
                        envelope != null -> add(envelope, true)
                        payload.isNotBlank() -> add(JsonObject(mapOf("content" to JsonPrimitive(payload))), true)
                    }
                } else {
                    normalizedSearchSources(envelope ?: value).forEach { add(it, false) }
                    (envelope?.get("pages") as? JsonObject)?.rows("results")?.forEach { add(it, true) }
                    envelope?.rows("results")?.filter { it.text("status") in setOf("failed", "error", "unavailable") }?.forEach { add(it, false) }
                }
                envelope?.rows("failures")?.forEach { add(it, reader, "Access unsuccessful") }
            }
            fun count(key: String): Int? {
                if (metrics.isEmpty()) return null
                return metrics.sumOf { it?.int(key) ?: return null }
            }
            val label = listOfNotNull(models.lastOrNull()?.model, run.takeLast(8)).joinToString(" · ")
            SourceRun(label, records.values.toList(), count("foundCount"), count("filteredCount"), delivery.attempts.isNotEmpty(), limited)
        }
    )
}
