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

    private val words = Regex("[\\p{L}\\p{N}]{3,}")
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
                val passageTerms = terms(passage.value)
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
            if (sawCorrection) return ""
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
        val candidates = observations.take(96).mapIndexed { index, item ->
            Triple(index, terms(item.text).intersect(query), hosts(item.text))
        }
        val chosen = mutableListOf<Int>()
        val covered = mutableSetOf<String>()
        val seenHosts = mutableSetOf<String>()
        fun add(index: Int) {
            val candidate = candidates[index]
            chosen += index
            covered += candidate.second
            seenHosts += candidate.third
        }
        // Preserve recent failures so a review cannot mistake missing acquisition for evidence.
        candidates.filter { !observations[it.first].successful }.take(minOf(2, limit)).forEach { add(it.first) }
        while (chosen.size < minOf(limit, candidates.size)) {
            val next = candidates.asSequence().filter { it.first !in chosen }.maxWithOrNull(
                compareBy<Triple<Int, Set<String>, Set<String>>> {
                    val newTerms = it.second.count { term -> term !in covered }
                    val newHosts = it.third.count { host -> host !in seenHosts }
                    newTerms * 4 + it.second.size * 2 + minOf(newHosts, 2) * 3
                }.thenBy { -it.first }
            ) ?: break
            add(next.first)
        }
        return chosen
    }
}
