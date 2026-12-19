package dev.chungjungsoo.gptmobile.data.agent

import java.net.URI
import java.text.BreakIterator
import java.util.Locale

/**
 * Selects a bounded review packet for ordinary PRO research. Source hosts are a
 * diversity hint only. Claims still require evidence validation by their owner.
 */
internal object IntelligenceResearchPacket {
    data class Observation(val text: String, val successful: Boolean)

    private val words = Regex("[\\p{L}\\p{N}]{3,}|\\p{N}+")
    private val urls = Regex("""https?://[^\s"<>]+""", RegexOption.IGNORE_CASE)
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
    fun excerpt(task: String, text: String, limit: Int, candidate: String = ""): String {
        if (limit <= 0) return ""
        if (text.length <= limit) return text
        val bounded = text.take(48_000)
        val query = terms(task)
        val candidateTerms = terms(candidate)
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
                passage to (queryHits * 2 + candidateHits)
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
            if (sawCorrection || bounded.length < text.length) return ""
            return safePrefix(text, limit)
        }
        return selected.values.joinToString(separator)
    }

    private fun safePrefix(text: String, limit: Int): String {
        val end = minOf(text.length, limit)
        val safeEnd = if (end > 0 && Character.isHighSurrogate(text[end - 1])) end - 1 else end
        return text.substring(0, safeEnd)
    }

    /** Return indices in priority order. Input order is newest first. */
    fun select(task: String, observations: List<Observation>, limit: Int = 12): List<Int> {
        if (limit <= 0 || observations.isEmpty()) return emptyList()
        val query = terms(task)
        data class Candidate(val index: Int, val relevant: Set<String>, val details: Set<String>, val hosts: Set<String>)
        val candidates = observations.take(96).mapIndexed { index, item ->
            // URL paths and hostnames are provenance hints, not novel factual content.
            val contentTerms = terms(urls.replace(item.text.take(12_000), " "))
            Candidate(index, contentTerms.intersect(query), contentTerms - query, hosts(item.text))
        }
        // When query-matching evidence exists, do not fill the packet with
        // unrelated pages. Keep the fallback for paraphrases when no page
        // shares query terms. Identical reports from the same host add no evidence.
        val hasRelevant = candidates.any { observations[it.index].successful && it.relevant.isNotEmpty() }
        val seenReports = mutableSetOf<Pair<Set<String>, String>>()
        val eligible = candidates.filter { candidate ->
            if (!observations[candidate.index].successful) {
                false
            } else if (hasRelevant && candidate.relevant.isEmpty()) {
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
        fun add(index: Int) {
            val candidate = candidates[index]
            chosen += index
            // Failed acquisition is a limitation, never coverage of a topic or publisher.
            if (!observations[index].successful) return
            covered += candidate.relevant
            seenDetails += candidate.details
            seenHosts += candidate.hosts
        }
        // Preserve bounded limitation receipts, but reserve capacity for actual
        // evidence whenever it exists. A one-slot packet must not be all failure.
        val capacity = minOf(limit, candidates.size)
        val hasEvidence = eligible.isNotEmpty()
        val failureSlots = minOf(2, if (hasEvidence) capacity / 2 else capacity)
        candidates.filter { !observations[it.index].successful }.take(failureSlots).forEach { add(it.index) }
        while (chosen.size < capacity) {
            val next = candidates.asSequence()
                .filter { it.index !in chosen && it.index in eligible }.maxWithOrNull(
                    compareBy<Candidate> {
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
}
