package dev.chungjungsoo.gptmobile.data.agent

/** Ranking and review hints only. No match here establishes the truth of a claim. */
internal object EditorialEvidence {
    private val findings = mapOf(
        "cause" to Regex("""(?i)\b(?:cause of death|died (?:of|from)|heart attack|myocardial infarction|medical examiner|autopsy)\b"""),
        "outcome" to Regex("""(?i)\b(?:natural causes|no foul play|final report|investigation (?:closed|concluded)|(?:closed|concluded|closing|concluding) (?:its |the |their )?investigation)\b"""),
        "confirmation" to Regex("""(?i)\b(?:confirmed|announced|passed away|official statement)\b"""),
        "revision" to Regex("""(?i)\b(?:correction|retracted|revised|superseded|updated findings)\b""")
    )
    private val uncertain = Regex("""(?i)\b(?:cannot|can't|could not|unable to|not (?:include|establish|confirm|available|known)|unconfirmed|unknown|unclear|no (?:official|confirmed|evidence))\b""")
    private val subjectWords = Regex("""[\p{L}\p{N}]{2,}""")
    private val followUp = Regex("""(?i)\b(?:official|primary|investigation|corrections?|findings|representative|statement)\b""")

    fun preserveOrigins(topic: String) = followUp.containsMatchIn(topic)

    fun topics(text: String): Set<String> = findings.filterValues { it.containsMatchIn(text) }.keys

    // Keep an explicit user objective in view even when the top-ranked articles
    // all repeat the same part of a comparison or multi-part question.
    private val generic = setOf("and", "are", "can", "compare", "describe", "explain", "from", "give", "how", "into", "more", "show", "than", "their", "these", "they", "which", "why", "would", "your")
    fun objectives(terms: Set<String>, text: String): Set<String> {
        if (terms.isEmpty()) return emptySet()
        return subjectWords.findAll(text.lowercase()).map { it.value }
            .filter { it in terms && it !in generic }.distinct().take(32).toSet()
    }

    data class Page(val index: Int, val publisher: String, val topics: Set<String>, val body: String, val objectives: Set<String> = emptySet())

    /** Reserve the lead and representative findings before repeated coverage from one site. */
    fun priority(pages: List<Page>): List<Int> {
        val publishers = mutableSetOf<String>()
        val bodies = mutableSetOf<String>()
        val selected = mutableSetOf<Int>()
        val covered = mutableSetOf<String>()
        fun add(page: Page) {
            if (bodies.add(page.body)) {
                publishers += page.publisher
                selected += page.index
                covered.addAll(page.objectives)
            }
        }
        pages.firstOrNull()?.let(::add)
        for (topic in findings.keys) {
            if (pages.any { it.index in selected && topic in it.topics }) continue
            val options = pages.filter { topic in it.topics && it.body !in bodies }
            (options.firstOrNull { it.publisher !in publishers } ?: options.firstOrNull())?.let(::add)
        }
        // Keep the lead stable. Gain counts only new query terms, with the
        // existing relevance order deciding ties within a publisher tier.
        val eligible = pages.filter { it.objectives.isNotEmpty() }
        while (selected.size < 8) {
            val next = eligible.asSequence().filter { it.body !in bodies }.maxByOrNull { page ->
                page.objectives.count { it !in covered } * 2 + if (page.publisher in publishers) 0 else 1
            } ?: break
            if (next.objectives.all { it in covered }) break
            add(next)
        }
        for (page in eligible) if (page.publisher !in publishers) add(page)
        eligible.forEach(::add)
        for (page in pages) if (page.publisher !in publishers) add(page)
        pages.forEach(::add)
        return selected.toList()
    }

    /** Combine related work when there are fewer review slots than assignments. */
    fun allocate(assignments: Map<String, String>, slots: Int): Map<String, String> {
        if (slots <= 0) return emptyMap()
        if (assignments.size <= slots) return assignments
        val buckets = List(slots) { mutableListOf<Map.Entry<String, String>>() }
        assignments.entries.forEachIndexed { index, entry -> buckets[index % slots] += entry }
        return buckets.associate { group ->
            group.joinToString("-") { it.key } to group.joinToString(" ") { it.value }
        }
    }

    fun reviewSignals(subject: String, answer: String, passages: List<String>): Set<String> {
        val names = subjectWords.findAll(subject.lowercase()).map { it.value }.toSet()
        if (names.isEmpty()) return emptySet()
        val relevant = passages.filter { passage ->
            val words = subjectWords.findAll(passage.lowercase()).map { it.value }.toSet()
            words.containsAll(names)
        }
        val available = relevant.flatMap { topics(it) }.toSet()
        val limits = answer.lineSequence().filter { uncertain.containsMatchIn(it) }.joinToString(" ")
        return buildSet {
            if ("cause" in available && Regex("""(?i)\b(?:cause|medical|autopsy)\b""").containsMatchIn(limits)) add("RECHECK_CAUSE_LIMITATION")
            if ("outcome" in available && Regex("""(?i)\b(?:investigation|police|findings)\b""").containsMatchIn(limits)) add("RECHECK_INVESTIGATION_LIMITATION")
        }
    }
}
