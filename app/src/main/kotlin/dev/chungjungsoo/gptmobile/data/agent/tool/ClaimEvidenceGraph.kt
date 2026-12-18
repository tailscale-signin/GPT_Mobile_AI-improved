package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Bounded passage clusters for acquisition and ordering. Similarity is never a truth verdict. */
internal class ClaimEvidenceGraph(task: String) {
    data class Support(val url: String, val publisher: String, val published: String, val passage: String, val page: Boolean)
    data class Finding(
        val terms: Set<String>,
        val qualifiers: Set<String>,
        val mentions: List<String>,
        val relevance: Double,
        val support: MutableList<Support>,
        var disputed: Boolean = false
    ) {
        val score: Double
            get() {
                val quality = if (support.any { it.page }) 1.0 else 0.35
                val origins = support.map { it.publisher }.distinct().size
                val novelty = 1.0 / support.size
                return 0.30 * relevance + 0.25 * quality + 0.25 * novelty +
                    0.10 * (origins.coerceAtMost(2) / 2.0) + if (mentions.isEmpty()) 0.0 else 0.10
            }
    }

    private val subject = PassageSelection.words(task.take(1200))
    val findings = mutableListOf<Finding>()
    val conflicts get() = findings.count { it.disputed }
    val pageFindings get() = findings.count { finding -> finding.support.any { it.page } }

    fun add(sources: List<JsonObject>): Int {
        val before = findings.size
        for (source in sources.take(100)) {
            fun field(key: String) = (source[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val publisher = SearchEvidenceContract.publisher(source) ?: continue
            val page = field("pageText")
            val text = page.ifBlank { field("snippet") }
            val titleMatch = PassageSelection.words(field("title").take(300)).count { it in subject }
            for (sentence in PassageSelection.sentences(text.take(4000)).take(16)) {
                val words = PassageSelection.words(sentence)
                val hits = words.count { it in subject }
                if (words.size < 4 || hits == 0 && (page.isEmpty() || titleMatch < 2)) continue
                val keys = words.filterNot { polarity.matches(it) || it.any(Char::isDigit) }.toSet()
                if (keys.size < 3) continue
                val qualifiers = qualifier.findAll(sentence.lowercase()).map { it.value }.toSet()
                val support = Support(field("url"), publisher, field("publishedDate"), sentence, page.isNotBlank())
                val matching = findings.filter { prior ->
                    val larger = maxOf(keys.size, prior.terms.size)
                    minOf(keys.size, prior.terms.size) >= larger * 0.82 &&
                        keys.count { it in prior.terms } >= larger * 0.82
                }
                val near = matching.firstOrNull { it.qualifiers == qualifiers }
                if (near != null) {
                    if (near.support.size < 12 && near.support.none { it.url == support.url && it.page == support.page }) near.support += support
                } else if (findings.size < 128) {
                    matching.forEach { it.disputed = true }
                    findings += Finding(
                        keys,
                        qualifiers,
                        dates.findAll(sentence).map { it.value }.toList(),
                        hits.toDouble() / subject.size.coerceAtLeast(1),
                        mutableListOf(support),
                        matching.isNotEmpty()
                    )
                }
            }
        }
        return findings.size - before
    }

    fun priorities(): Map<String, Double> {
        val scores = mutableMapOf<String, Double>()
        for (finding in findings) {
            val best = finding.support.maxBy { it.page }
            scores[best.url] = (scores[best.url] ?: 0.0) + finding.score + if (finding.disputed) 1.0 else 0.0
        }
        return scores
    }

    companion object {
        private val polarity = Regex("""not|no|never|denied|false|without|unconfirmed""")
        private val qualifier = Regex("""\b(?:not|no|never|denied|false|without|unconfirmed)\b|\d+(?:[.,]\d+)*%?""")
        private val dates = Regex("""\b(?:19|20)\d{2}(?:-\d\d-\d\d)?\b""")
        private val broad = Regex("""(?i)\b(?:compare|comparison|research|investigate|analysis|analy[sz]e|alternatives|comprehensive|impact|causes|timeline)\b""")
        private val event = Regex("""(?i)\b(?:died|death|die|dead|passed away|incident|event)\b""")
        private val compact = Regex("""(?i)\b(?:briefly|only|concise|yes or no|short answer)\b""")

        fun directions(task: String): List<String> = when {
            compact.containsMatchIn(task) -> emptyList()
            event.containsMatchIn(task) -> listOf("official statement timeline", "investigation findings corrections", "background legacy impact")
            broad.containsMatchIn(task) -> listOf("primary data methods", "independent comparison limitations", "conflicting evidence corrections", "historical trends", "practical implications")
            else -> emptyList()
        }
    }
}
