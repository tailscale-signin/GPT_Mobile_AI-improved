package dev.chungjungsoo.gptmobile.data.research

/** Existing supported passages satisfy questions; the explicit distinct-source target remains binding. */
internal fun remainingResearchQueries(plan: ResearchPlanContract, claims: List<ResearchClaim>, sources: List<ResearchSource>, targetSources: Int): List<ResearchQuery> {
    require(targetSources > 0)
    val coverage = assessResearchCoverage(plan.questions, claims, sources)
    if (coverage.complete && sources.readableWorkCount() >= targetSources) return emptyList()
    if (coverage.missingQuestionIds.isEmpty()) return plan.queries
    return plan.queries.filter { query -> query.questionIds.any { it in coverage.missingQuestionIds } }
}
