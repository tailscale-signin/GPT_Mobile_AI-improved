package dev.chungjungsoo.gptmobile.data.research

/** Existing supported passages satisfy questions; the explicit distinct-source target remains binding. */
internal fun remainingResearchQueries(plan: ResearchPlanContract, claims: List<ResearchClaim>, sources: List<ResearchSource>, targetSources: Int): List<ResearchQuery> {
    require(targetSources > 0)
    val coverage = assessResearchCoverage(plan.questions, claims, sources)
    if (coverage.complete && sources.readableWorkCount() >= targetSources) return emptyList()
    if (coverage.missingQuestionIds.isEmpty()) return plan.queries
    return plan.queries.filter { query -> query.questionIds.any { it in coverage.missingQuestionIds } }
}

private val queryWhitespace = Regex("\\s+")

private fun researchQueryKey(value: String): String =
    value.trim().replace(queryWhitespace, " ").lowercase(java.util.Locale.ROOT)

/** Filter proposals before applying the batch limit so duplicates do not displace new work. */
internal fun unusedResearchQueries(proposals: List<String>, previousQueries: Collection<String>, limit: Int): List<String> {
    val seen = previousQueries.map(::researchQueryKey).toMutableSet()
    return proposals.asSequence()
        .map(String::trim)
        .filter { it.length in 3..500 && seen.add(researchQueryKey(it)) }
        .take(limit)
        .toList()
}

/** One broader web query from a previously dispatched plain query, never from private task text. */
internal fun broadenEmptyResearch(previousQueries: Collection<String>): List<String> {
    val plain = Regex("""[\p{L}\p{N}\s]+""")
    val optional = setOf("please", "explain", "describe", "find", "show", "give", "what", "which", "where", "how", "is", "are", "the", "a", "an", "of", "about", "me")
    for (query in previousQueries) {
        if (query.length !in 3..500 || !plain.matches(query)) continue
        val words = query.trim().split(queryWhitespace)
        if (words.any { it in setOf("AND", "OR", "NOT") }) continue
        val terms = words.filterNot { it.lowercase(java.util.Locale.ROOT) in optional }
        if (terms.size < 2 || terms.size == words.size) continue
        val next = unusedResearchQueries(listOf(terms.joinToString(" ")), previousQueries, 1)
        if (next.isNotEmpty()) return next
    }
    return emptyList()
}

/** Deterministic recovery when optional planning is unavailable or returns no queries. */
internal fun researchGapQueries(
    questions: List<ResearchQuestion>,
    missingIds: Set<String>,
    claims: List<ResearchClaim>,
    previousQueries: Collection<String>
): List<String> {
    val used = previousQueries.map(::researchQueryKey).toMutableSet()
    val conflicts = claims.filter { it.verdict == "Contradicted" && it.exactQuoteVerified }.map { it.questionId }.toSet()
    val ordered = questions.sortedWith(
        compareByDescending<ResearchQuestion> { it.id in missingIds }.thenByDescending { it.id in conflicts }
    )
    val queries = mutableListOf<String>()
    for (question in ordered) {
        val suffixes = if (question.id in conflicts) {
            listOf("contradictory evidence", "primary sources", "limitations")
        } else {
            listOf("primary evidence", "research findings", "limitations")
        }
        val base = question.text.trim().take(440)
        if (base.length < 3) continue
        val query = suffixes.asSequence().map { "$base $it".take(500) }.firstOrNull { used.add(researchQueryKey(it)) } ?: continue
        queries += query
        if (queries.size == 2) break
    }
    return queries
}
