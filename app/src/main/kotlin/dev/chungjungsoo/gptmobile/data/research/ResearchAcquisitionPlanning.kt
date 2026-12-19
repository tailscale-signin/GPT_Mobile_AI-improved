package dev.chungjungsoo.gptmobile.data.research

/** Existing supported passages satisfy questions; the explicit distinct-source target remains binding. */
internal fun remainingResearchQueries(plan: ResearchPlanContract, claims: List<ResearchClaim>, sources: List<ResearchSource>, targetSources: Int): List<ResearchQuery> {
    require(targetSources > 0)
    val coverage = assessResearchCoverage(plan.questions, claims, sources)
    if (coverage.complete && sources.readableWorkCount() >= targetSources) return emptyList()
    if (coverage.missingQuestionIds.isEmpty()) return plan.queries
    return plan.queries.filter { query -> query.questionIds.any { it in coverage.missingQuestionIds } }
}

/** Deterministic recovery when optional planning is unavailable or returns no queries. */
internal fun researchGapQueries(
    questions: List<ResearchQuestion>,
    missingIds: Set<String>,
    claims: List<ResearchClaim>,
    previousQueries: Collection<String>
): List<String> {
    fun normalize(value: String) = value.trim().replace(Regex("\\s+"), " ").lowercase(java.util.Locale.ROOT)
    val used = previousQueries.map(::normalize).toMutableSet()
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
        val query = suffixes.asSequence().map { "$base $it".take(500) }.firstOrNull { used.add(normalize(it)) } ?: continue
        queries += query
        if (queries.size == 2) break
    }
    return queries
}
