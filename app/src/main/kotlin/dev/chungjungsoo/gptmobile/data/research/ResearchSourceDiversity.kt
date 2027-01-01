package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import java.time.Year
import java.util.Locale

/** Distinct hosts are not proof of independent reporting. Keep captures; group only observed dependence. */
internal object ResearchSourceDiversity {
    private val words = Regex("[\\p{L}\\p{N}]+")
    private val urlTitle = Regex("(?i)^https?://\\S+$")

    private fun topicalTitle(source: ResearchSource): String =
        source.title.takeUnless { urlTitle.matches(it.trim()) }.orEmpty()
    data class Group(val sourceIds: List<String>, val reasons: Set<String>)
    data class Observation(val groups: List<Group>, val captureCount: Int) {
        val distinctEvidenceCount: Int get() = groups.size
        val publisherIndependenceVerified: Boolean get() = false
    }

    data class Identity(val id: String, val aliases: Set<String>, val textIdentity: String?)

    fun identity(source: ResearchSource): Identity = Identity(source.id, workAliases(source), source.diversityTextIdentity)

    fun observe(sources: Collection<ResearchSource>): Observation =
        observeIdentities(sources.filter { it.readable && it.isRetracted != true }.map(::identity))

    fun observeIdentities(captures: List<Identity>): Observation {
        val parents = IntArray(captures.size) { it }
        fun root(index: Int): Int {
            var current = index
            while (parents[current] != current) {
                parents[current] = parents[parents[current]]
                current = parents[current]
            }
            return current
        }
        val edges = mutableListOf<Triple<Int, Int, String>>()
        fun join(first: Int, second: Int, reason: String) {
            val left = root(first)
            val right = root(second)
            if (left != right) parents[right] = left
            edges += Triple(first, second, reason)
        }
        val work = mutableMapOf<String, Int>()
        val text = mutableMapOf<String, Int>()
        captures.forEachIndexed { index, source ->
            source.aliases.forEach { key -> work.putIfAbsent(key, index)?.let { join(index, it, "SAME_IDENTIFIED_WORK") } }
            source.textIdentity?.let { key -> text.putIfAbsent(key, index)?.let { join(index, it, "SHARED_CAPTURED_TEXT") } }
        }
        val reasons = mutableMapOf<Int, MutableSet<String>>()
        edges.forEach { (first, _, reason) -> reasons.getOrPut(root(first)) { linkedSetOf() } += reason }
        return Observation(
            captures.indices.groupBy(::root).map { (key, indices) ->
                Group(indices.map { captures[it].id }.distinct(), reasons[key].orEmpty())
            },
            captures.size
        )
    }

    /** Stable relevance order within novelty bands; no source or original capture is discarded. */
    fun prioritize(candidates: List<ResearchSource>, observed: Collection<ResearchSource>, preferPrimary: Boolean = false): List<ResearchSource> {
        val readable = observed.filter { it.readable }
        val knownWorks = readable.flatMap(::workAliases).toHashSet()
        val knownHosts = readable.map { it.host.lowercase(Locale.ROOT).removePrefix("www.") }.filter { it.isNotBlank() }.toHashSet()
        return candidates.sortedWith(
            compareBy<ResearchSource> { workAliases(it).any(knownWorks::contains) }
                .thenBy {
                    if (!preferPrimary) {
                        0
                    } else {
                        when (it.sourceRole()) {
                            ResearchSourceRole.DECLARED_PRIMARY -> 0
                            ResearchSourceRole.UNKNOWN, ResearchSourceRole.INFERRED_PRIMARY, ResearchSourceRole.INFERRED_SECONDARY -> 1
                            ResearchSourceRole.DECLARED_SECONDARY -> 2
                        }
                    }
                }
                .thenBy { it.host.lowercase(Locale.ROOT).removePrefix("www.") in knownHosts }
        )
    }

    /**
     * Rank leads using observable metadata and bounded lexical evidence. This is a
     * retrieval heuristic, not a verification of novelty, quality or independence.
     * Original captures and stable input order are retained.
     */
    fun prioritizeForQuestions(
        candidates: List<ResearchSource>,
        observed: Collection<ResearchSource>,
        questions: List<ResearchQuestion>,
        missingQuestionIds: Set<String>,
        preferPrimary: Boolean,
        task: String,
        effort: IntelligenceEffort?,
        currentYear: Int = Year.now().value
    ): List<ResearchSource> {
        if (effort == null) return prioritize(candidates, observed, preferPrimary)
        val readable = observed.filter { it.readable }
        val knownWorks = readable.flatMap(::workAliases).toHashSet()
        // Cheap levels rank discovery metadata. Deeper levels inspect bounded
        // captures and reserve phrase comparison for likely repetitive material.
        val captureLimit = when (effort) {
            IntelligenceEffort.INSTANT, IntelligenceEffort.FAST -> 0
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> 20
            IntelligenceEffort.DEEP -> 45
            IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> 100
        }
        val analyzed = readable.takeLast(captureLimit)
        val knownTerms = if (captureLimit == 0) {
            readable.takeLast(100).flatMap { researchTerms(topicalTitle(it)) }.toHashSet()
        } else {
            analyzed.flatMap { researchTerms(it.passage.take(6000)) }.toHashSet()
        }
        val comparePhrases = effort == IntelligenceEffort.DEEP || effort.isProOrUltra
        val knownPhrases = if (comparePhrases) analyzed.flatMap { phraseKeys(it.passage) }.toHashSet() else emptySet()
        val questionTerms = questions.flatMap { researchTerms(ResearchSubject.of(it.text)) }.toSet()
        val subjectTerms = researchTerms(task)
        val priorPublishers = readable.mapTo(hashSetOf()) { it.host.lowercase(Locale.ROOT).removePrefix("www.") }
        val priorTitles = readable.takeLast(100).map { headline(topicalTitle(it)) }.filter { it.size >= 6 }
        // A repeated report can contain a changed number or negation. Keep
        // these topical sentences eligible for inspection even when most of
        // the surrounding text is syndicated.
        val observedQualifiers = if (comparePhrases) {
            analyzed.flatMap { qualifiedSentences(it.passage, questionTerms) }
                .groupBy({ it.first }, { it.second })
        } else {
            emptyMap()
        }
        val gaps = questions.filter { it.id in missingQuestionIds }.associate { it.id to researchTerms(ResearchSubject.of(it.text)) }
        val gapTerms = gaps.values.flatten().toSet()
        val spread = if (comparePhrases && gaps.size > 1) ResearchQuestionSpread(gaps) else null
        val fresh = Regex("(?i)\\b(latest|current|today|recent|up[ -]to[ -]date|now)\\b").containsMatchIn(task)
        val requestedYear = Regex("\\b(?:18|19|20)[0-9]{2}\\b").find(task)?.value?.toIntOrNull()
        fun overlap(terms: Set<String>, target: Set<String>): Double =
            if (target.isEmpty()) 0.0 else terms.count { it in target }.toDouble() / target.size
        data class Ranked(val source: ResearchSource, val score: Double, val questions: Set<String>)
        fun score(source: ResearchSource): Ranked {
            val capture = if (captureLimit > 0) source.passage.take(6000) else ""
            // URL identity is useful for deduplication, not topical evidence.
            val terms = researchTerms((topicalTitle(source) + " " + capture).take(8000))
            val relevant = overlap(terms, questionTerms)
            val duplicate = workAliases(source).any(knownWorks::contains)
            // Shared word order catches lightly edited syndicated copies while
            // retaining each capture for verification and citation.
            val phrases = if (comparePhrases && source.readable) phraseKeys(source.passage) else emptySet()
            val phraseOverlap = if (phrases.size >= 24 && knownPhrases.isNotEmpty()) {
                phrases.count { it in knownPhrases }.toDouble() / phrases.size
            } else {
                0.0
            }
            val changedQualifier = if (comparePhrases && source.readable) {
                qualifiedSentences(capture, questionTerms).any { (subject, qualifiers) ->
                    observedQualifiers[subject]?.none { it == qualifiers } == true
                }
            } else {
                false
            }
            // A title match lowers a lead's priority only. It must not merge distinct papers
            // or erase results with different years, numbers or negative findings.
            val titleWords = headline(topicalTitle(source))
            val repeatedTitle = !source.readable && titleWords.size >= 6 && priorTitles.any { similarHeadline(titleWords, it) }
            val nearDuplicate = phraseOverlap >= 0.80 && !changedQualifier || repeatedTitle
            val wordNovelty = when {
                terms.isEmpty() -> 0.0
                knownTerms.isEmpty() -> 1.0
                else -> terms.count { it !in knownTerms }.toDouble() / terms.size
            }
            val novelty = when {
                questionTerms.isNotEmpty() && relevant == 0.0 -> 0.0
                changedQualifier -> 0.8
                duplicate || nearDuplicate -> 0.0
                phrases.size >= 24 && knownPhrases.isNotEmpty() -> (wordNovelty + 1.0 - phraseOverlap) / 2.0
                else -> wordNovelty
            }
            val quality = when {
                source.isRetracted == true -> 0.0
                source.sourceRole() == ResearchSourceRole.DECLARED_PRIMARY -> 1.0
                source.reviewStatus.equals("peer_reviewed", true) && source.isPreprint != true -> 0.85
                source.sourceRole() == ResearchSourceRole.DECLARED_SECONDARY -> 0.65
                else -> 0.4
            }
            val gap = overlap(terms, gapTerms)
            val freshness = when {
                requestedYear != null -> source.publicationYear?.let { if (it == requestedYear) 1.0 else 0.0 } ?: 0.5
                fresh -> source.publicationYear?.let { (1.0 - (currentYear - it).coerceAtLeast(0) / 10.0).coerceIn(0.0, 1.0) } ?: 0.5
                else -> 0.5
            }
            val primaryBonus = if (preferPrimary && source.sourceRole() == ResearchSourceRole.DECLARED_PRIMARY) 0.05 else 0.0
            val duplicatePenalty = when {
                duplicate && changedQualifier -> 0.25
                duplicate -> 1.0
                nearDuplicate -> 0.6
                else -> 0.0
            }
            val accessible = source.pmcid.isNotBlank() || source.accessUrl.startsWith("https://")
            val accessBonus = if (accessible && relevant > 0 && !duplicate) 0.12 else 0.0
            // Read titles about the whole subject before titles that share one word with it.
            val focus = overlap(researchTerms(topicalTitle(source)), subjectTerms)
            val value = accessBonus + 0.20 * focus + 0.30 * relevant + 0.25 * novelty + 0.20 * quality + 0.15 * gap + 0.10 * freshness +
                primaryBonus - duplicatePenalty - (if (source.isRetracted == true) 1.0 else 0.0) -
                (if (relevant > 0 && source.host.isNotBlank() && source.host.lowercase(Locale.ROOT).removePrefix("www.") in priorPublishers) 0.08 else 0.0) -
                (if (source.isPreprint == true && source.reviewStatus != "peer_reviewed") 0.03 else 0.0)
            val matches = if (spread != null && source.isRetracted != true && !duplicate && !nearDuplicate) {
                spread.matches(terms)
            } else {
                emptySet()
            }
            return Ranked(source, value, matches)
        }
        val ranked = candidates.map(::score).sortedByDescending { it.score }
        return (spread?.prioritize(ranked) { it.questions } ?: ranked).map { it.source }
    }

    private val sentenceBreak = Regex("""(?<=[.!?])\s+|[\r\n]+""")
    private val negations = setOf("no", "not", "never", "without", "neither", "cannot", "denied", "false")

    private fun headline(text: String): Set<String> =
        words.findAll(text.lowercase(Locale.ROOT)).map { it.value }.take(60).toSet()

    private fun similarHeadline(first: Set<String>, second: Set<String>): Boolean {
        fun qualifiers(tokens: Set<String>) = tokens.filterTo(hashSetOf()) { token -> token in negations || token.any(Char::isDigit) }
        val shared = first.count { it in second }
        return shared * 10 >= 9 * maxOf(first.size, second.size) && qualifiers(first) == qualifiers(second)
    }

    /** Lexical matches are leads for review, never evidence of a contradiction. */
    private fun qualifiedSentences(passage: String, query: Set<String>): List<Pair<String, String>> =
        passage.take(6000).split(sentenceBreak).take(80).mapNotNull { sentence ->
            val tokens = words.findAll(sentence.lowercase(Locale.ROOT)).map { it.value }.take(100).toList()
            if (tokens.size < 6 || query.isNotEmpty() && tokens.none { it in query }) return@mapNotNull null
            val (qualifiers, subject) = tokens.partition { token -> token.any(Char::isDigit) || token in negations }
            if (qualifiers.isEmpty() || subject.size < 5) return@mapNotNull null
            subject.joinToString(" ") to qualifiers.joinToString(" ")
        }

    /** Bounded three-word sequences from captured text, used only for ranking. */
    private fun phraseKeys(passage: String): Set<String> =
        words.findAll(passage.take(6000).lowercase(Locale.ROOT)).map { it.value }
            .take(600).toList().windowed(3).mapTo(hashSetOf()) { it.joinToString(" ") }

    internal fun workAliases(source: ResearchSource): Set<String> = buildSet {
        addAll(SourceIdentity.create(source.url, source.title, doi = source.doi, pmid = source.pmid, pmcid = source.pmcid, publicationYear = source.publicationYear).workAliases)
        SourceIdentity.canonicalResearchUrl(source.canonicalUrl).takeIf(String::isNotBlank)?.let { add("url:$it") }
        if (source.paperId.startsWith("arxiv:")) add(source.paperId.replace(Regex("v[0-9]+$"), ""))
        // A historical equivalence key is an alias, not permission to rewrite a capture.
        source.equivalenceGroup.takeIf { it.isNotBlank() }?.let(::add)
    }

    /** Exact normalized substantial captures only; shared short quotes and boilerplate are insufficient. */
    internal fun textKey(passage: String): String? {
        // Full middle text participates in the hash. Sampling only a lead/footer could
        // silently combine articles with different decisive evidence in their bodies.
        val tokens = words.findAll(passage.lowercase(Locale.ROOT)).map { it.value }
        val normalized = StringBuilder()
        val vocabulary = hashSetOf<String>()
        var count = 0
        tokens.forEach { word ->
            if (count++ > 0) normalized.append(' ')
            normalized.append(word)
            if (vocabulary.size < 32) vocabulary += word
        }
        if (count < 80 || vocabulary.size < 32 || normalized.length < 400) return null
        return researchHash(normalized.toString())
    }
}
