package dev.chungjungsoo.gptmobile.presentation.ui.chat

import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One URL within one run. A later page read may replace its preview, never another URL's text. */
internal data class ReviewedSource(
    val id: String,
    val url: String,
    val title: String,
    val publisher: String,
    val group: String,
    val groupReason: String,
    val published: String?,
    val retrieved: Long?,
    val engines: List<String>,
    val ranks: Map<String, Int>,
    val passage: String,
    val opened: Boolean,
    val sent: Boolean,
    val exactSpan: Boolean,
    val cited: Boolean,
    val page: Int? = null,
    val failure: String? = null
) {
    val timestamp: String get() = retrieved?.let { Instant.ofEpochMilli(it).toString() }.orEmpty()
    val providers: String get() = engines.joinToString { engine ->
        ranks[engine]?.let { "$engine #$it" } ?: engine
    }
    val inspectionUrl: String get() = if (page == null) url else "${url.substringBefore('#')}#page=$page"

    fun combine(next: ReviewedSource): ReviewedSource {
        require(id == next.id)
        val preferred = when {
            opened != next.opened -> if (opened) this else next
            exactSpan != next.exactSpan -> if (exactSpan) this else next
            passage.isBlank() != next.passage.isBlank() -> if (passage.isNotBlank()) this else next
            (next.retrieved ?: 0) > (retrieved ?: 0) -> next
            else -> this
        }
        val owner = if (groupReason.isNotBlank()) this else next
        return preferred.copy(
            title = title.ifBlank { next.title },
            group = owner.group,
            groupReason = owner.groupReason,
            published = preferred.published ?: published ?: next.published,
            engines = (engines + next.engines).distinct(),
            ranks = ranks + next.ranks,
            opened = opened || next.opened,
            sent = sent || next.sent,
            cited = cited || next.cited,
            failure = failure ?: next.failure
        )
    }
}

internal data class SourceRun(
    val label: String,
    val records: List<ReviewedSource>,
    val found: Int?,
    val filtered: Int?,
    val deliveryObserved: Boolean,
    val limited: Boolean
) {
    val opened: Int get() = records.count { it.opened }
    val sent: Int? get() = if (deliveryObserved) records.count { it.sent } else null
    val cited: Int get() = records.count { it.cited }
}

internal data class SourceReview(val runs: List<SourceRun>) {
    val records = runs.flatMap { it.records }
    val groups = records.groupBy { it.group }
    val difference = possibleDifference(records)
}

internal data class SourceDifference(val left: ReviewedSource, val right: ReviewedSource, val topic: String)

private val sentenceBoundary = Regex("""(?<=[.!?])\s+|[\r\n]+""")
private val factWord = Regex("""[\p{L}]{3,}""")
private val quantity = Regex("""(?<!\w)[+-]?\d+(?:[.,]\d+)?%?""")
private val negative = setOf("not", "never", "without", "cannot")
private val stop = setOf("and", "the", "was", "were", "that", "are", "for", "from", "this", "has", "had")
private val whitespace = Regex("""\s+""")

/** Candidate differences only. Shared terms and competing values or polarity do not prove a contradiction. */
internal fun possibleDifference(records: List<ReviewedSource>): SourceDifference? {
    data class Claim(val source: ReviewedSource, val terms: Set<String>, val numbers: List<String>, val negated: Boolean)
    val claims = mutableListOf<Claim>()
    for (source in records.take(60)) {
        for (sentence in source.passage.split(sentenceBoundary, limit = 6).take(5)) {
            if (sentence.length !in 20..500) continue
            val words = factWord.findAll(sentence.lowercase()).map { it.value }.toSet()
            val terms = words - stop - negative
            if (terms.size < 3) continue
            val numbers = quantity.findAll(sentence).map { it.value }.toList()
            val negated = words.any { it in negative }
            val other = claims.firstOrNull { prior ->
                prior.source.id != source.id &&
                    prior.source.group != source.group &&
                    (prior.negated != negated || numbers.isNotEmpty() && prior.numbers.isNotEmpty() && numbers != prior.numbers) &&
                    terms.intersect(prior.terms).size * 5 >= maxOf(terms.size, prior.terms.size) * 4
            }
            if (other != null) {
                return SourceDifference(
                    other.source,
                    source.copy(passage = sentence),
                    terms.intersect(other.terms).take(7).joinToString(" ")
                )
            }
            claims += Claim(source.copy(passage = sentence), terms, numbers, negated)
        }
    }
    return null
}

internal data class PassageChanges(val removed: List<String>, val added: List<String>)

/** Ignore sentence order and whitespace. Compare retained excerpts only, not the entire site. */
internal fun passageChanges(baseline: ReviewedSource, fresh: ReviewedSource): PassageChanges? {
    if (baseline.id != fresh.id ||
        !baseline.opened ||
        !fresh.opened ||
        fresh.passage.isBlank() ||
        baseline.passage.isBlank() ||
        baseline.page != fresh.page ||
        baseline.exactSpan != fresh.exactSpan ||
        (fresh.retrieved ?: return null) <= (baseline.retrieved ?: return null)
    ) {
        return null
    }
    fun parts(text: String) = text.split(sentenceBoundary).map { it.trim().replace(whitespace, " ") }.filter { it.isNotBlank() }.toSet()
    val before = parts(baseline.passage)
    val after = parts(fresh.passage)
    return PassageChanges((before - after).take(3), (after - before).take(3))
}

private val controlCharacters = Regex("""[\p{Cc}\p{Cf}]""")
private fun csvField(raw: String): String {
    val clean = raw.replace(controlCharacters, " ")
    val protected = if (clean.trimStart().firstOrNull() in listOf('=', '+', '-', '@', '＝', '＋', '－', '＠')) "'$clean" else clean
    return "\"${protected.replace("\"", "\"\"")}\""
}

private fun markdownField(raw: String): String = raw.replace(whitespace, " ").replace("&", "&amp;")
    .replace("<", "&lt;").replace(">", "&gt;").replace("\\", "\\\\").replace("|", "\\|")
    .replace("[", "\\[").replace("]", "\\]").replace("\u0060", "\\\u0060").replace("*", "\\*")

internal fun SourceReview.export(markdown: Boolean): String = buildString {
    fun row(values: List<String>) {
        if (markdown) {
            appendLine(values.joinToString(" | ", "| ", " |", transform = ::markdownField))
        } else {
            append(values.joinToString(",", transform = ::csvField)).append("\r\n")
        }
    }
    val header = listOf("Run", "Source ID", "URL", "Title", "Publisher", "Published", "Retrieved UTC", "Providers", "Page", "Evidence", "Excerpt", "Access issue", "Group", "Grouping signal", "Sent (verified)", "Cited")
    row(header)
    if (markdown) appendLine(header.joinToString("|", "|", "|") { "---" })
    runs.forEach { run ->
        run.records.forEach { source ->
            with(source) {
                val evidence = when {
                    exactSpan -> "Matched request excerpt"
                    opened -> "Page"
                    passage.isNotBlank() -> "Preview"
                    else -> "No excerpt"
                }
                row(
                    listOf(
                        run.label, id, url, title, publisher, published.orEmpty(), timestamp, providers,
                        page?.toString().orEmpty(), evidence, passage.take(600), failure.orEmpty(), group, groupReason,
                        if (sent) {
                            "yes"
                        } else if (run.deliveryObserved) {
                            "unconfirmed"
                        } else {
                            "unknown"
                        },
                        if (cited) "yes" else "no"
                    )
                )
            }
        }
    }
}

/** Portable project, with separate run counters. Never include raw tool arguments or request bodies. */
internal fun SourceReview.projectJson(): String = buildJsonObject {
    put("schema", "web-source-review/v1")
    put(
        "runs",
        JsonArray(
            runs.map { run ->
                buildJsonObject {
                    put("run", run.label)
                    put("found", run.found)
                    put("filtered", run.filtered)
                    put("opened", run.opened)
                    put("confirmedSent", run.sent)
                    put("cited", run.cited)
                    put("limited", run.limited)
                    put(
                        "sources",
                        JsonArray(
                            run.records.map { source ->
                                buildJsonObject {
                                    put("id", source.id)
                                    put("url", source.url)
                                    put("title", source.title)
                                    put("publisher", source.publisher)
                                    put("published", source.published)
                                    put("retrieved", source.timestamp)
                                    put("engines", JsonArray(source.engines.map(::JsonPrimitive)))
                                    put("providerRanks", buildJsonObject { source.ranks.forEach { (engine, rank) -> put(engine, rank) } })
                                    put("page", source.page)
                                    put("excerpt", source.passage.take(600))
                                    put("matchedSpan", source.exactSpan)
                                    put("opened", source.opened)
                                    put("confirmedSent", source.sent)
                                    put("cited", source.cited)
                                    put("failure", source.failure)
                                    put("group", source.group)
                                    put("reason", source.groupReason)
                                }
                            }
                        )
                    )
                }
            }
        )
    )
}.toString()
