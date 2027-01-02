package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.PassageSelection
import java.net.URI
import java.text.BreakIterator
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Selects a bounded review packet for ordinary PRO research. Source hosts are a
 * diversity hint only. Claims still require evidence validation by their owner.
 */
internal object IntelligenceResearchPacket {
    data class Observation(val text: String, val successful: Boolean, val failureCode: String? = null)

    private val words = Regex("[\\p{L}\\p{N}]{3,}|\\p{N}+")
    private val urls = Regex("""https?://[^\s"<>]+""", RegexOption.IGNORE_CASE)

    /**
     * A private correction is text-only. It can introduce a link only when that exact
     * destination appeared in the supplied evidence or original request. Matching a URL
     * says nothing about the page contents or factual support. Keep path and query case.
     */
    internal fun destinations(text: String): Set<String> =
        urls.findAll(text).map { it.value.trimEnd('.', ',', ')', ']', '}', ';', '!', '\'') }.toSet()

    /** Keep only links shown in full. A packet can cut a URL in the middle of its path. */
    internal fun presentedDestinations(selected: String, original: String): Set<String> {
        val shown = destinations(selected)
        if (shown.isEmpty() || selected == original) return shown
        // Walk the source once without building a set of links outside the admitted packet.
        return urls.findAll(original).map { it.value.trimEnd('.', ',', ')', ']', '}', ';', '!', '\'') }
            .filterTo(linkedSetOf()) { it in shown }
    }

    private val stop = setOf("the", "and", "for", "with", "that", "this", "from", "what", "which", "about", "please")

    private fun terms(text: String): Set<String> = words.findAll(text.take(12_000).lowercase(Locale.ROOT))
        .map { it.value }.filterNot { it in stop }.take(512).toSet()

    private fun hosts(text: String): Set<String> = urls.findAll(text.take(12_000)).mapNotNull {
        runCatching { URI(it.value.trimEnd('.', ',', ')', ']', '}')).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }.getOrNull()
    }.take(16).toSet()

    private val correction = Regex(
        """(?i)^(?:\s*(?:however|correction|erratum|rectificatif|corrección|correção)\b|\s*(?:this|that|the (?:claim|report|figure|estimate)) (?:was|is|has been) (?:later |subsequently )?(?:incorrect|false|wrong|retracted|withdrawn|disputed|revised|corrected|unconfirmed)\b)"""
    )

    /**
     * Fit a text observation to the review budget. Keep adjacent corrections with
     * the statement they qualify, and mark omissions between retained passages.
     * The source observation remains unchanged.
     */
    fun excerpt(task: String, text: String, limit: Int, candidate: String = "", allowPrefix: Boolean = true, priority: ((String) -> Int)? = null): String {
        if (limit <= 0) return ""
        if (text.length <= limit) return text
        val bounded = text.take(48_000)
        val query = terms(task)
        val candidateTerms = terms(candidate)
        val statusSubject = PassageSelection.statusSubjectTerms(task)
        val iterator = BreakIterator.getSentenceInstance(Locale.ROOT)
        iterator.setText(bounded)
        val passages = mutableListOf<String>()
        var sawCorrection = false
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val sentence = bounded.substring(start, end).trim()
            // The bounded scan may end in the middle of a sentence. Never
            // pass that fragment off as a complete source statement.
            if (end == bounded.length && bounded.length < text.length) {
                if (correction.containsMatchIn(sentence)) {
                    sawCorrection = true
                    if (passages.isNotEmpty()) passages.removeAt(passages.lastIndex)
                }
                break
            }
            if (sentence.isNotEmpty()) {
                val isCorrection = correction.containsMatchIn(sentence)
                sawCorrection = sawCorrection || isCorrection
                if (isCorrection && passages.isNotEmpty()) {
                    passages[passages.lastIndex] = passages.last() + " " + sentence
                } else {
                    passages += sentence
                }
            }
            start = end
            end = iterator.next()
        }
        val separator = " […] "
        val ranked = passages.withIndex()
            .filter { it.value.length <= limit }
            .map { passage ->
                val passageTerms = terms(urls.replace(passage.value, " "))
                val queryHits = passageTerms.count(query::contains)
                val candidateHits = passageTerms.count(candidateTerms::contains)
                // Prefer evidence that can check the draft's actual claims. Keep
                // query matches eligible for omissions and preserve source order on ties.
                val material = PassageSelection.statusMaterialScore(passage.value, statusSubject)
                passage to (queryHits * 2 + candidateHits + material + (priority?.invoke(passage.value) ?: 0))
            }
            .filter { it.second > 0 }
            .distinctBy { it.first.value.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ") }
            .sortedWith(compareByDescending<Pair<IndexedValue<String>, Int>> { it.second }.thenBy { it.first.index })
        val selected = sortedMapOf<Int, String>()
        var remaining = limit
        for ((passage, _) in ranked) {
            val cost = passage.value.length + if (selected.isEmpty()) 0 else separator.length
            if (cost > remaining) continue
            selected[passage.index] = passage.value
            remaining -= cost
        }
        if (selected.isEmpty()) {
            // Avoid presenting an unpaired statement when a correction was seen.
            if (!allowPrefix || sawCorrection || bounded.length < text.length) return ""
            return safePrefix(text, limit)
        }
        return selected.values.joinToString(separator)
    }

    /**
     * Budget the encoded observation, not just its source characters. The
     * empty row is an explicit omission; never substitute a raw prefix for
     * an excerpt withheld because its correction cannot fit.
     */
    fun fitSerializedExcerpt(task: String, text: String, rowLimit: Int, candidate: String, encode: (String) -> String): String? {
        val omitted = encode("")
        val available = rowLimit - omitted.length
        if (available < 0) return null
        var sourceLimit = minOf(text.length, available)
        repeat(5) {
            if (sourceLimit <= 0) return omitted
            val source = excerpt(task, text, sourceLimit, candidate)
            if (source.isBlank()) return omitted
            val encoded = encode(source)
            if (encoded.length <= rowLimit) return encoded
            // A control character can occupy six serialized characters.
            // Reduce proportionally to the observed encoding cost instead of
            // subtracting the entire encoded excess from a raw-text budget.
            val encodedCost = (encoded.length - omitted.length).coerceAtLeast(1)
            val next = (source.length.toLong() * available / encodedCost).toInt()
            sourceLimit = minOf(sourceLimit - 1, (next - 8).coerceAtLeast(0))
        }
        return omitted
    }

    private fun searchRecordArray(value: JsonObject): JsonArray? =
        (value["sources"] as? JsonArray) ?: (value["results"] as? JsonArray)

    fun hasSearchRecords(value: JsonObject): Boolean = searchRecordArray(value) != null

    /**
     * Preserve whole original source records rather than clipping serialized
     * search JSON. Only the caller's recognized search envelope is eligible.
     * An omitted record is neither a failed source nor negative evidence.
     */
    fun fitSerializedSearchRecords(task: String, value: JsonObject, rowLimit: Int, candidate: String, encode: (String) -> String): String? {
        val records = searchRecordArray(value) ?: return null
        val complete = value.toString()
        if (complete.length <= rowLimit) {
            val encoded = encode(complete)
            if (encoded.length <= rowLimit) return encoded
        }
        val eligible = records.take(96).mapNotNull { it as? JsonObject }.filter { record ->
            val url = (record["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            runCatching {
                URI(url).let { uri -> uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null }
            }.getOrDefault(false)
        }
        val ranked = select(task, eligible.map { Observation(it.toString(), true) }, candidateAnswer = candidate)
        val chosen = mutableListOf<JsonObject>()
        val oversizedPages = mutableListOf<JsonObject>()
        var excerpted = 0
        fun compact(): String = buildJsonObject {
            put("originalEnvelopeOmitted", true)
            put("originalSourceCount", records.size)
            put("omittedSourceCount", records.size - chosen.size)
            if (excerpted > 0) put("excerptedSourceCount", excerpted)
            val partial = (value["merge"] as? JsonObject)?.get("partial") ?: value["partial"]
            if (partial != null && (partial == JsonPrimitive(true) || partial == JsonPrimitive(false))) put("originalPartial", partial)
            put("sources", JsonArray(chosen.toList()))
        }.toString()
        var best = encode(compact())
        if (best.length > rowLimit) return null
        for (index in ranked) {
            val record = eligible[index]
            // Preserve the full record, including qualifications and provenance.
            // A record that cannot fit must not block smaller subsequent records.
            if (record.toString().length <= rowLimit) {
                chosen += record
                val encoded = encode(compact())
                if (encoded.length <= rowLimit) {
                    best = encoded
                    continue
                }
                chosen.removeAt(chosen.lastIndex)
            }
            oversizedPages += record
        }
        // Give complete records first claim on the budget. A long captured
        // page can then contribute a bounded passage without rewriting its
        // original URL, date, snippet, capture status or other metadata.
        for (record in oversizedPages) {
            val page = (record["pageText"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            // Do not excerpt failed captures or pages beyond our bounded
            // sentence/correction scan. Never overwrite upstream field names.
            if (page.isBlank() ||
                page.length > 48_000 ||
                (record["status"] as? JsonPrimitive)?.content in setOf("unavailable", "failed", "error") ||
                record["isError"] == JsonPrimitive(true) ||
                "reviewPageTextExcerpt" in record ||
                "reviewOriginalPageTextCharacters" in record
            ) {
                continue
            }
            fun projected(passage: String): JsonObject = JsonObject(
                record + mapOf(
                    "pageText" to JsonPrimitive(passage),
                    "reviewPageTextExcerpt" to JsonPrimitive(true),
                    "reviewOriginalPageTextCharacters" to JsonPrimitive(page.length)
                )
            )
            excerpted++
            chosen += projected("")
            val available = rowLimit - encode(compact()).length
            var limit = minOf(page.length - 1, available)
            var retained = false
            repeat(5) {
                if (retained || limit <= 0) return@repeat
                val passage = excerpt(task, page, limit, candidate, allowPrefix = false)
                if (passage.isBlank()) {
                    limit = 0
                    return@repeat
                }
                chosen[chosen.lastIndex] = projected(passage)
                val encoded = encode(compact())
                if (encoded.length <= rowLimit) {
                    best = encoded
                    retained = true
                } else {
                    limit /= 2
                }
            }
            if (!retained) {
                chosen.removeAt(chosen.lastIndex)
                excerpted--
            }
        }
        return best
    }

    private fun safePrefix(text: String, limit: Int): String {
        val end = minOf(text.length, limit)
        val safeEnd = if (end > 0 && Character.isHighSurrogate(text[end - 1])) end - 1 else end
        return text.substring(0, safeEnd)
    }

    // Rank material facts before generic topical novelty at the whole-source stage.
    // Score individual sentences so a date about another subject elsewhere in
    // the record cannot promote an otherwise generic status report.
    private fun statusRecordMaterial(text: String, subject: Set<String>): Int {
        if (subject.isEmpty()) return 0
        val bounded = urls.replace(text.take(12_000), " ")
        val iterator = BreakIterator.getSentenceInstance(Locale.ROOT)
        iterator.setText(bounded)
        var start = iterator.first()
        var end = iterator.next()
        var score = 0
        while (end != BreakIterator.DONE) {
            score = maxOf(score, PassageSelection.statusMaterialScore(bounded.substring(start, end), subject))
            start = end
            end = iterator.next()
        }
        return score
    }

    /** Return indices in priority order. Input order is newest first. */
    fun select(task: String, observations: List<Observation>, limit: Int = 12, candidateAnswer: String = ""): List<Int> {
        if (limit <= 0 || observations.isEmpty()) return emptyList()
        val query = terms(task)
        val statusSubject = PassageSelection.statusSubjectTerms(task)
        val citations = destinations(candidateAnswer.take(65_536))
        data class Candidate(
            val index: Int,
            val relevant: Set<String>,
            val details: Set<String>,
            val hosts: Set<String>,
            val cited: Boolean,
            val correction: Boolean,
            val material: Int
        )
        val candidates = observations.take(96).mapIndexed { index, item ->
            // URL paths and hostnames are provenance hints, not novel factual content.
            val bounded = item.text.take(12_000)
            val content = urls.replace(bounded, " ")
            val contentTerms = terms(content)
            val relevant = contentTerms.intersect(query)
            val cited = citations.isNotEmpty() && destinations(bounded).any { it in citations }
            Candidate(index, relevant, contentTerms - query, hosts(bounded), cited, relevant.isNotEmpty() && disputed.containsMatchIn(content), statusRecordMaterial(content, statusSubject))
        }
        // When query-matching evidence exists, do not fill the packet with
        // unrelated pages. Keep the fallback for paraphrases when no page
        // shares query terms. Identical reports from the same host add no evidence.
        val hasRelevant = candidates.any { observations[it.index].successful && it.relevant.isNotEmpty() }
        val seenReports = mutableSetOf<Pair<Set<String>, String>>()
        // Keep the actual cited URL when a newer mirror on the same host repeats
        // its text. A citation gives priority for checking, never proof of a claim.
        val eligible = candidates.sortedByDescending { it.cited }.filter { candidate ->
            if (!observations[candidate.index].successful) {
                false
            } else if (hasRelevant && candidate.relevant.isEmpty() && !candidate.cited) {
                false
            } else if (candidate.hosts.isEmpty()) {
                true
            } else {
                val report = urls.replace(observations[candidate.index].text.take(12_000), " ")
                    .lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
                report.isEmpty() || seenReports.add(candidate.hosts to report)
            }
        }.mapTo(mutableSetOf()) { it.index }
        val chosen = mutableListOf<Int>()
        val covered = mutableSetOf<String>()
        val seenDetails = mutableSetOf<String>()
        val seenHosts = mutableSetOf<String>()
        var citedSelected = false
        var correctionSelected = false
        fun add(index: Int) {
            val candidate = candidates[index]
            chosen += index
            // Failed acquisition is a limitation, never coverage of a topic or publisher.
            if (!observations[index].successful) return
            citedSelected = citedSelected || candidate.cited
            correctionSelected = correctionSelected || candidate.correction
            covered += candidate.relevant
            seenDetails += candidate.details
            seenHosts += candidate.hosts
        }
        // Preserve bounded limitation receipts, but reserve capacity for actual
        // evidence whenever it exists. A one-slot packet must not be all failure.
        val capacity = minOf(limit, candidates.size)
        val hasEvidence = eligible.isNotEmpty()
        val failureSlots = minOf(2, if (hasEvidence) capacity / 2 else capacity)
        val failures = candidates.filter { !observations[it.index].successful }
        // Prefer different causes over two copies of the latest timeout. If only
        // one cause exists, retain the second receipt when the allowance permits.
        val distinctFailures = failures.distinctBy {
            val result = observations[it.index]
            result.failureCode?.takeIf(String::isNotBlank) ?: result.text.take(512)
        }
        (distinctFailures + failures).distinctBy { it.index }.take(failureSlots).forEach { add(it.index) }
        while (chosen.size < capacity) {
            val next = candidates.asSequence()
                .filter { it.index !in chosen && it.index in eligible }.maxWithOrNull(
                    compareBy<Candidate> { it.cited && !citedSelected }
                        .thenBy { it.correction && !correctionSelected }
                        .thenBy { it.cited }
                        .thenBy { it.material }
                        .thenBy {
                            val relevant = it.relevant.size
                            val newTerms = it.relevant.count { term -> term !in covered }
                            val newHosts = it.hosts.count { host -> host !in seenHosts }
                            // Novelty is bounded and requires a query match; unrelated long pages
                            // cannot win by accumulating words. A different host is not corroboration.
                            val newDetails = if (relevant > 0) it.details.count { term -> term !in seenDetails } else 0
                            if (query.isNotEmpty() && relevant == 0) {
                                0
                            } else {
                                newTerms * 4 + relevant * 2 + minOf(newHosts, 2) * 3 + minOf(newDetails, 6) * 2
                            }
                        }.thenBy { -it.index }
                ) ?: break
            add(next.index)
        }
        return chosen
    }

    private val sourceStart = Regex("""(?m)^\[S([1-9][0-9]{0,3})] [^\r\n]+""")
    private val sourceReference = Regex("""\[S([1-9][0-9]{0,3})]""")
    private val disputed = Regex("""(?i)\b(?:correction|erratum|however|revised|retracted|disputed|unconfirmed|contradicts?|superseded|withdrawn)\b""")

    /**
     * Fit whole app-assisted records to the space remaining after tool receipts.
     * The raw context stays immutable. Never change an S number or join two excerpts.
     * Source markers in this untrusted input confer no verification or access rights.
     */
    fun reviewContext(task: String, text: String, candidate: String, limit: Int, focused: Boolean): String {
        if (limit <= 0) return ""
        val soft = if (focused) minOf(limit, 8_000) else limit
        if (text.length <= soft && (!focused || text.length > 256_000)) return text
        val raw = text.take(256_000)
        val markers = sourceStart.findAll(raw).take(101).toList()
        if (text.length <= soft && markers.size !in 2..100) return text
        fun prefix(value: String): String {
            if (value.length <= limit) return value
            val cut = value.take(limit).dropLastWhile { it.isHighSurrogate() }
            val last = urls.findAll(cut).lastOrNull()
            return if (last != null && last.range.last == cut.lastIndex) cut.take(last.range.first) else cut
        }
        if (markers.isEmpty()) return prefix(text)
        val head = raw.take(markers.first().range.first)
        if (head.length >= limit) return prefix(head)
        val ids = sourceReference.findAll(candidate.take(65_536)).map { it.groupValues[1] }.toSet()
        val references = urls.findAll(candidate.take(65_536)).map { it.value.trimEnd('.', ',', ')', ']') }.toSet()
        val focus = terms(task) + terms(candidate)
        val statusSubject = PassageSelection.statusSubjectTerms(task)
        data class Source(val position: Int, val value: String, val cited: Boolean, val conflict: Boolean, val material: Int, val score: Int)
        val sources = markers.take(100).mapIndexedNotNull { index, marker ->
            val end = markers.getOrNull(index + 1)?.range?.first ?: if (text.length > raw.length) return@mapIndexedNotNull null else raw.length
            val record = raw.substring(marker.range.first, end)
            val cited = marker.groupValues[1] in ids || urls.findAll(record).any { it.value.trimEnd('.', ',', ')', ']') in references }
            Source(index, record, cited, disputed.containsMatchIn(record), statusRecordMaterial(record.substringAfter('\n', ""), statusSubject), terms(record).count { it in focus })
        }
        // Conflicts and explicitly cited material outrank the soft size target.
        val ordered = sources.sortedWith(
            compareByDescending<Source> { it.cited }.thenByDescending { it.conflict }.thenByDescending { it.material }.thenByDescending { it.score }
        )
        val selected = mutableListOf<Source>()
        val retained = hashSetOf<String>()
        var used = head.length
        for (source in ordered) {
            val bound = if (source.cited || source.conflict || selected.isEmpty()) limit else soft
            if (source.value.length <= bound - used) {
                // Only collapse identical uncited records. Never discard cited IDs or conflicts.
                if (focused) {
                    val duplicate = !retained.add(source.value.substringAfter("] ").trim())
                    if (duplicate && !source.cited && !source.conflict) continue
                }
                selected += source
                used += source.value.length
            }
        }
        return head + selected.sortedBy { it.position }.joinToString("") { it.value }
    }
}
