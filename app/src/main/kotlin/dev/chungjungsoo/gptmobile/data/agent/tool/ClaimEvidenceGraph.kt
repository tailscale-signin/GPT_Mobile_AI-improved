package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Bounded passage clusters for acquisition and ordering. Similarity is never a truth verdict. */
internal class ClaimEvidenceGraph(task: String) {
    data class Support(val url: String, val publisher: String, val published: String, val passage: String, val page: Boolean, val concepts: Set<String>)
    data class Finding(
        val terms: Set<String>,
        val qualifiers: List<String>,
        val mentions: List<String>,
        val relevance: Double,
        val support: MutableList<Support>,
        val newTermShare: Double,
        var disputed: Boolean = false
    ) {
        // A second publisher and different prose are both necessary. A translated
        // or reordered copy of the same normalized assertion adds no coverage.
        val distinctSupport: List<Support>
            get() {
                val seen = mutableSetOf<Set<String>>()
                return support.sortedByDescending { it.page }.filter { seen.add(it.concepts) }.distinctBy { it.publisher }
            }

        val score: Double
            get() {
                val quality = if (support.any { it.page }) 1.0 else 0.35
                val origins = distinctSupport.size
                // Syndication must not dilute a corroborated finding or manufacture novelty.
                val novelty = if (disputed) 0.0 else newTermShare
                return 0.30 * relevance + 0.25 * quality + 0.25 * novelty +
                    0.10 * (origins.coerceAtMost(2) / 2.0) + if (mentions.isEmpty()) 0.0 else 0.10
            }
    }

    private val subject = termsOf(task.take(1200))
    private val vocabulary = mutableSetOf<String>()
    val findings = mutableListOf<Finding>()
    val conflicts get() = findings.count { it.disputed }

    // A source number ("study 2") is not itself a disputed measurement.
    // Preserve the wider similarity warnings, but escalate comparable, material claims only.
    val materialConflict: Boolean
        get() {
            val bySubject = findings.filter { it.disputed }.groupBy { it.terms }
            return bySubject.values.any { group ->
                if (group.size < 2) return@any false
                val assertions = group.flatMap { finding ->
                    val qualified = finding.qualifiers.any { polarity.matches(it) || it.endsWith('%') || unit.matches(it) }
                    finding.support.filter { it.page }.map { it.url to (qualified || measured.containsMatchIn(it.passage)) }
                }
                assertions.any { it.second } && assertions.distinctBy { it.first }.size >= 2
            }
        }
    val pageFindings get() = findings.count { finding -> finding.support.any { it.page } }

    // Classify only passages that survived compaction. A second domain
    // repeating the same text cannot promote a claim to corroborated.
    data class DeliveredPassage(val citation: String, val text: String, val page: Boolean)

    fun citationNotes(delivered: Map<String, DeliveredPassage>, capacity: Int): String {
        val limit = capacity.coerceIn(0, 900)
        if (limit < 120 || delivered.isEmpty()) return ""
        val notes = StringBuilder()
        for (finding in findings.sortedByDescending { if (it.disputed) 2.0 else it.score }) {
            val visible = finding.support.filter { source ->
                val record = delivered[source.url] ?: return@filter false
                source.page == record.page && source.passage.isNotBlank() && source.passage in record.text
            }
            if (visible.isEmpty()) continue
            val pages = visible.filter { it.page }.distinctBy { it.concepts }.distinctBy { it.publisher }
            val selected = pages.ifEmpty { visible.take(1) }
            val status = when {
                finding.disputed -> "check for disagreement"
                pages.size >= 2 -> "multiple page sources"
                pages.size == 1 -> "one page source"
                else -> "preview only"
            }
            val ids = selected.take(3).joinToString(", ") { delivered.getValue(it.url).citation }
            val passage = selected.first().passage
            if (passage.length > 280) continue
            val line = "\n$ids ($status) " + JsonPrimitive(passage).toString()
            if (notes.length + line.length <= limit) notes.append(line)
            if (limit - notes.length < 40) break
        }
        return notes.toString()
    }

    fun coverageReceipt() = dev.chungjungsoo.gptmobile.data.diagnostics.SearchClaimCoverage(
        candidateClusters = findings.size,
        clustersWithPage = pageFindings,
        clustersWithMultiplePublishers = findings.count { it.distinctSupport.size > 1 },
        potentiallyConflictingClusters = conflicts
    )

    // Count a new cluster, a first full passage or a second independent publisher
    // once each. More copies, title-only hits and unresolved conflicts earn no gain.
    val coverage: Int
        get() = findings.filterNot { it.disputed }.sumOf { finding ->
            val passages = finding.support
            1 + (if (passages.any { it.page }) 1 else 0) +
                (if (finding.distinctSupport.size > 1) 1 else 0)
        }

    fun add(sources: List<JsonObject>): Int {
        val before = findings.size
        for (source in sources.take(100)) {
            fun field(key: String) = (source[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val publisher = SearchEvidenceContract.publisher(source) ?: continue
            if (field("url").isBlank()) continue
            val page = field("pageText")
            val text = page.ifBlank { field("snippet") }
            val titleMatch = termsOf(field("title").take(300)).count { it in subject }
            var relatedWindow = if (titleMatch >= 2) 3 else 0
            for (sentence in PassageSelection.sentences(text.take(20000)).take(96)) {
                val words = termsOf(sentence)
                val hits = words.count { it in subject }
                // Nearby sentences often use pronouns for the subject. Admit
                // contextual details only within a short subject-linked window.
                if (hits > 0) relatedWindow = 3 else relatedWindow = (relatedWindow - 1).coerceAtLeast(0)
                val contextual = page.isNotEmpty() && relatedWindow > 0 && contextTopics(sentence).isNotEmpty()
                if (words.size < 3 || hits == 0 && !contextual && (page.isEmpty() || titleMatch < 2)) continue
                val keys = words.filterNot { polarity.matches(it) || unit.matches(it) || it.all(Char::isDigit) }.toSet()
                if (keys.size < 3) continue
                // Retain order and multiplicity. "From 20 to 30" is not "from 30 to 20".
                val qualifiers = qualifier.findAll(sentence.lowercase()).map { aliases[it.value] ?: it.value }.toList()
                val support = Support(field("url"), publisher, field("publishedDate"), sentence, page.isNotBlank(), words)
                val matching = findings.filter { prior ->
                    val larger = maxOf(keys.size, prior.terms.size)
                    minOf(keys.size, prior.terms.size) >= larger * 0.82 &&
                        keys.count { it in prior.terms } >= larger * 0.82
                }
                val near = matching.firstOrNull { it.qualifiers == qualifiers } ?: matching.firstOrNull { addsDetailOnly(it.qualifiers, qualifiers) }
                if (near != null) {
                    if (near.support.size < 12 && near.support.none { it.url == support.url && it.page == support.page }) near.support += support
                } else if (findings.size < if (page.isNotEmpty()) 512 else 128) {
                    matching.forEach { it.disputed = true }
                    findings += Finding(
                        keys,
                        qualifiers,
                        dates.findAll(sentence).map { it.value }.toList(),
                        hits.toDouble() / subject.size.coerceAtLeast(1),
                        mutableListOf(support),
                        keys.count { it !in vocabulary }.toDouble() / keys.size,
                        matching.isNotEmpty() || PassageSelection.hasRevision(sentence)
                    )
                    vocabulary.addAll(keys)
                }
            }
        }
        return findings.size - before
    }

    /** A reader may supply more than the writer can accept. Keep complete
     * statements bound to this exact URL, including both sides of a dispute. */
    fun excerpt(url: String, body: String, limit: Int): String? {
        val selected = sortedMapOf<Int, String>()
        fun render(values: Map<Int, String>): String = buildString {
            var previousEnd: Int? = null
            for ((offset, passage) in values.toSortedMap()) {
                previousEnd?.let { end ->
                    if (offset >= end && body.substring(end, offset).isBlank()) {
                        append(body, end, offset)
                    } else {
                        append("\n[…]\n")
                    }
                }
                append(passage)
                previousEnd = offset + passage.length
            }
        }
        val covered = mutableSetOf<String>()
        val available = findings.mapNotNull { finding ->
            val passage = finding.support.firstOrNull { it.page && it.url == url }?.passage ?: return@mapNotNull null
            val offset = body.indexOf(passage)
            if (offset < 0) null else Triple(finding, passage, offset)
        }.toMutableList()
        val topics = available.associate {
            it.second to (contextTopics(it.second) + dev.chungjungsoo.gptmobile.data.agent.EditorialEvidence.topics(it.second))
        }
        while (available.isNotEmpty() && limit > 0) {
            val best = available.maxByOrNull { (finding, passage, _) ->
                finding.score + (if (finding.disputed) 2.0 else 0.0) +
                    (if ("outcome" in topics[passage].orEmpty() || "cause" in topics[passage].orEmpty()) 0.35 else 0.0) +
                    (topics[passage].orEmpty() - covered).size.coerceAtMost(2) * 0.15
            } ?: break
            available.remove(best)
            val (_, passage, offset) = best
            if (offset in selected || render(selected + (offset to passage)).length > limit) continue
            selected[offset] = passage
            covered.addAll(topics[passage].orEmpty())
        }
        return render(selected).ifBlank { null }
    }

    fun priorities(): Map<String, Double> {
        val scores = mutableMapOf<String, Double>()
        for (finding in findings) {
            for ((rank, item) in finding.distinctSupport.take(2).withIndex()) {
                val weight = if (rank == 0) 1.0 else 0.5
                scores[item.url] = (scores[item.url] ?: 0.0) + weight * finding.score + if (finding.disputed) 1.0 else 0.0
            }
        }
        return scores
    }

    companion object {
        private val contextPatterns = mapOf(
            "history" to Regex("""(?i)\b(?:history of|previously|earlier|prior|years before|longstanding|diagnosed|had been)\b"""),
            "health" to Regex("""(?i)\b(?:heart|cardiac|atrial fibrillation|surgery|surgical|diagnosis|symptoms|hospital|treatment|medical|health|therapy|chemotherapy|dialysis)\b"""),
            "chronology" to Regex("""(?i)\b(?:weeks? (?:before|after|earlier)|months? (?:before|after|earlier)|days? (?:before|after)|in (?:19|20)\d{2}|on [a-z]+ \d{1,2}|later|subsequently)\b"""),
            "findings" to Regex("""(?i)\b(?:investigators?|investigation|report concluded|official report|medical examiner|confirmed|ruled|findings|autopsy)\b"""),
            "uncertainty" to Regex("""(?i)\b(?:unconfirmed|denied|disputed|alleged|speculation|uncertain|no evidence|could not|did not establish|correction|retracted)\b"""),
            "impact" to Regex("""(?i)\b(?:consequences|impact|led to|resulted in|affected|in response|subsequent|changed)\b"""),
            "quantities" to Regex("""\b\d+(?:\.\d+)?\s*(?:%|million|billion|years|months|days|percent)""", RegexOption.IGNORE_CASE)
        )

        fun contextTopics(text: String): Set<String> = contextPatterns.filterValues { it.containsMatchIn(text) }.keys

        // Deliberately narrow concepts. Keep original passages, dates and publisher
        // lineage for inspection. Unknown terminology stays in the source language.
        private val aliases = mapOf(
            "participants" to "subjects", "participantes" to "subjects", "sujets" to "subjects",
            "étude" to "study", "estudio" to "study", "estudo" to "study",
            "enrolled" to "recruited", "recruté" to "recruited", "reclutó" to "recruited", "recrutou" to "recruited",
            "volontaires" to "volunteers", "voluntarios" to "volunteers", "voluntários" to "volunteers",
            "investigation" to "inquiry", "enquête" to "inquiry", "investigación" to "inquiry", "investigação" to "inquiry",
            "reported" to "announced", "annoncé" to "announced", "anunció" to "announced", "anunciou" to "announced",
            "fatalities" to "deaths", "décès" to "deaths", "muertes" to "deaths", "mortes" to "deaths",
            "approximately" to "roughly", "environ" to "roughly", "aproximadamente" to "roughly",
            "pas" to "not", "não" to "not", "jamais" to "never", "nunca" to "never",
            "sans" to "without", "sin" to "without", "sem" to "without"
        )
        private val contraction = Regex("""(?i)\b(?:did|does|do|has|have|had|is|are|was|were|could|would|should|ca)n['’]t\b""")
        private val articles = setOf("el", "la", "le", "les", "los", "las", "de", "du", "des", "en", "em", "in", "ne", "has")
        private fun termsOf(text: String) = PassageSelection.words(contraction.replace(text, "not")).asSequence()
            .filterNot { it in articles }.map { aliases[it] ?: it }.toSet()

        private val measured = Regex("""(?i)\b\d+(?:[.,]\d+)?\s*(?:percent|million|billion|participants|subjects|patients|people|cases|days|years|hours|votes|deaths)\b""")
        private val unit = Regex("""kg|mg|ml|km|usd|cad|eur""")
        private val polarity = Regex("""not|no|never|denied|false|without|unconfirmed|may|might|could|possible|possibly|allegedly|roughly""")
        private val qualifier = Regex("""\b(?:not|no|never|denied|false|without|unconfirmed|pas|não|jamais|nunca|sans|sin|sem|may|might|could|possible|possibly|allegedly|roughly|approximately|environ|aproximadamente|at least|at most|more than|less than|up to|kg|mg|ml|km|usd|cad|eur)\b|n['’]t\b|[<>≤≥+−$€£-]?\d+(?:[.,]\d+)*%?""")

        /** One report can give a date or figure that the other leaves out. That is more detail, not a
         * dispute, as long as every shared value keeps its order and no negation or doubt is added. */
        private fun addsDetailOnly(first: List<String>, second: List<String>): Boolean {
            val (shorter, longer) = if (first.size <= second.size) first to second else second to first
            if (shorter.none { it.any(Char::isDigit) }) return false
            val extra = mutableListOf<String>()
            var next = 0
            for (value in longer) {
                if (next < shorter.size && shorter[next] == value) next++ else extra += value
            }
            return next == shorter.size && extra.all { value -> value.any(Char::isDigit) }
        }

        private val dates = Regex("""\b(?:19|20)\d{2}(?:-\d\d-\d\d)?\b""")
        private val french = Regex("""(?i)\b(?:comparer|recherche|étude|enquête|analyse (?:de|du|les|la|le)|chronologie)\b""")
        private val spanish = Regex("""(?i)\b(?:comparar|investigación|estudio|análisis|cronología)\b""")
        private val portuguese = Regex("""(?i)\b(?:pesquisa|investigação|estudo|análise|cronologia)\b""")
        private val broad = Regex("""(?i)\b(?:compare|comparison|research|investigate|analysis|analy[sz]e|alternatives|comprehensive|impact|pros and cons|versus|trade-offs|evidence for|systematic review|causes|timeline)\b""")
        private val event = Regex("""(?i)\b(?:died|death|die|dead|passed away|incident|event)\b""")
        private val compact = Regex("""(?i)\b(?:briefly|only|brièvement|brevemente|concise|yes or no|short answer)\b""")

        /** A brief answer or a single live value needs no extra angles. */
        fun researchable(task: String): Boolean = !compact.containsMatchIn(task) && !AuthoritativeSearchEvidence.focusedLookup(task) && PassageSelection.words(task).size >= 2

        fun directions(task: String): List<String> = when {
            compact.containsMatchIn(task) -> emptyList()
            french.containsMatchIn(task) -> listOf("sources primaires", "méthodes et résultats", "limites", "données contradictoires", "évolutions récentes")
            portuguese.containsMatchIn(task) -> listOf("fontes primárias", "métodos e resultados", "limitações", "evidências conflitantes", "desenvolvimentos recentes")
            spanish.containsMatchIn(task) -> listOf("fuentes primarias", "métodos y resultados", "limitaciones", "evidencia contradictoria", "avances recientes")
            event.containsMatchIn(task) -> listOf(
                "official confirmation date timeline",
                "documented prior history and events",
                "reported health history medical examiner findings",
                "later investigation findings corrections",
                "timeline preceding the event",
                "independent reporting disputed accounts",
                "relevant background and consequences"
            )
            broad.containsMatchIn(task) -> listOf("primary data methods", "independent comparison limitations", "conflicting evidence corrections", "historical trends", "practical implications", "replication results", "systematic review uncertainty", "recent developments")
            AuthoritativeSearchEvidence.focusedLookup(task) -> emptyList()
            Regex("""(?i)\b(?:what|who|why|how|explain|describe|history|background)\b""").containsMatchIn(task) ->
                listOf("primary source details", "relevant background and timeline", "latest findings limitations")
            else -> emptyList()
        }
    }
}
