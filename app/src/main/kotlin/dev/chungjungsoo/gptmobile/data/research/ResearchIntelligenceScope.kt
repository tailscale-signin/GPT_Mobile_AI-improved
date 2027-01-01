package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResearchIntelligenceGuidance

/** Guidance derived from the accepted effort and source ceiling for a research run. */
data class ResearchIntelligenceScope(
    val effort: IntelligenceEffort?,
    val sourceGoal: Int,
    val automatic: Boolean
) {
    init {
        require(sourceGoal >= 0)
        require(!automatic || effort != null)
    }

    val desiredWorksPerQuestion: Int
        get() = when (effort) {
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> 2
            IntelligenceEffort.DEEP -> 3
            IntelligenceEffort.PRO -> 4
            IntelligenceEffort.ULTRA -> 5
            else -> 1
        }

    val queryBatchSize: Int
        get() = when (effort) {
            IntelligenceEffort.INSTANT -> 1
            IntelligenceEffort.FAST -> 2
            IntelligenceEffort.DEEP -> 4
            IntelligenceEffort.PRO -> 6
            IntelligenceEffort.ULTRA -> 8
            else -> 3
        }

    /** Fixed goals still steer discovery toward weak questions. Targets never create extra read permission. */
    internal fun weakQuestions(
        questions: List<ResearchQuestion>,
        coverage: ResearchCoverageAssessment,
        sources: Collection<ResearchSource>,
        independent: Boolean
    ): Set<String> {
        val byId = sources.groupBy { it.id }
        val support = coverage.relevantClaims.groupBy { it.questionId }
        val target = minOf(desiredWorksPerQuestion, (sourceGoal / questions.size.coerceAtLeast(1)).coerceAtLeast(1))
        return questions.mapNotNullTo(linkedSetOf()) { question ->
            val works = support[question.id].orEmpty().mapNotNull { claim ->
                if (independent && researchIndependentReviewStatus(claim) != ResearchVerificationState.VERIFIED) {
                    null
                } else {
                    byId[claim.sourceId]?.firstOrNull { researchClaimMatchesCapture(claim, it) }
                }
            }
            question.id.takeIf { it in coverage.missingQuestionIds || works.readableWorkCount() < target }
        }
    }

    /** Counts only supported, capture-bound claims and distinct identified works. */
    fun desiredCoverageMet(questions: List<ResearchQuestion>, claims: List<ResearchClaim>, sources: List<ResearchSource>, independent: Boolean): Boolean {
        val coverage = assessResearchCoverage(questions, claims, sources, independent)
        if (!coverage.complete) return false
        if (!automatic) return sources.readableWorkCount() >= sourceGoal.coerceAtLeast(1)
        val byId = sources.groupBy { it.id }
        return questions.all { question ->
            val works = coverage.relevantClaims.filter { it.questionId == question.id }.mapNotNull { claim ->
                if (independent && researchIndependentReviewStatus(claim) != ResearchVerificationState.VERIFIED) {
                    null
                } else {
                    byId[claim.sourceId]?.firstOrNull { researchClaimMatchesCapture(claim, it) }
                }
            }
            works.readableWorkCount() >= desiredWorksPerQuestion
        }
    }

    companion object {
        fun resolve(effort: IntelligenceEffort?, explicitGoal: Int?, legacyGoal: Int): ResearchIntelligenceScope {
            val automatic = effort != null && explicitGoal == null
            val goal = explicitGoal ?: effort?.let { ResearchIntelligenceGuidance.forEffort(it).suggestedSources.last } ?: legacyGoal
            return ResearchIntelligenceScope(effort, goal.coerceAtLeast(0), automatic)
        }
    }
}
