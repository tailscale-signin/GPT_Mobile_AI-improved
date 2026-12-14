package dev.chungjungsoo.gptmobile.data.research

import java.util.Locale

/** Distinct hosts are not proof of independent reporting. Keep captures; group only observed dependence. */
internal object ResearchSourceDiversity {
    private val words = Regex("[\\p{L}\\p{N}]+")
    data class Group(val sourceIds: List<String>, val reasons: Set<String>)
    data class Observation(val groups: List<Group>, val captureCount: Int) {
        val distinctEvidenceCount: Int get() = groups.size
        val publisherIndependenceVerified: Boolean get() = false
    }

    fun observe(sources: Collection<ResearchSource>): Observation {
        val captures = sources.filter { it.readable }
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
            workAliases(source).forEach { key -> work.putIfAbsent(key, index)?.let { join(index, it, "SAME_IDENTIFIED_WORK") } }
            source.diversityTextIdentity?.let { key -> text.putIfAbsent(key, index)?.let { join(index, it, "SHARED_CAPTURED_TEXT") } }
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
