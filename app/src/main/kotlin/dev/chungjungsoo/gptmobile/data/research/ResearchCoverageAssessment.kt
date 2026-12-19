package dev.chungjungsoo.gptmobile.data.research

data class ResearchCoverageAssessment(
    val coveredQuestionIds: Set<String>,
    val missingQuestionIds: Set<String>,
    val relevantClaims: List<ResearchClaim>,
    val metadataRequiredQuestionIds: Set<String> = emptySet(),
    val independentReviewRequiredQuestionIds: Set<String> = emptySet(),
    val verificationByClaimId: Map<String, ResearchClaimVerification> = emptyMap()
) {
    val complete: Boolean get() = coveredQuestionIds.isNotEmpty() && missingQuestionIds.isEmpty()
}

/** Readability, passage support, question relevance and publication suitability are separate gates. */
fun assessResearchCoverage(questions: List<ResearchQuestion>, claims: List<ResearchClaim>, sources: List<ResearchSource>, requireIndependentReview: Boolean = false): ResearchCoverageAssessment {
    val accepted = claims.filter { claim ->
        val source = sources.firstOrNull { researchClaimMatchesCapture(claim, it) }
        val question = questions.firstOrNull { it.id == claim.questionId }
        claim.verdict == "Supported" &&
            claim.relevance == "Relevant" &&
            claim.exactQuoteVerified &&
            source != null &&
            question != null &&
            source.readable &&
            source.isRetracted != true &&
            researchSourceCanAnswer(question, source)
    }
    val contentCovered = accepted.map { it.questionId }.toSet()
    val covered = accepted.filter { !requireIndependentReview || researchIndependentReviewStatus(it) == ResearchVerificationState.VERIFIED }.map { it.questionId }.toSet()
    return ResearchCoverageAssessment(
        coveredQuestionIds = covered,
        missingQuestionIds = questions.map { it.id }.toSet() - covered,
        relevantClaims = accepted,
        metadataRequiredQuestionIds = questions.filter { question -> sources.any { it.readable && assessResearchRequirement(question, it) == ResearchRequirementResult.METADATA_REQUIRED } }.map { it.id }.toSet(),
        independentReviewRequiredQuestionIds = if (requireIndependentReview) contentCovered - covered else emptySet(),
        verificationByClaimId = claims.associate { claim ->
            ResearchBatchReview.id(claim) to researchClaimVerification(claim, sources.firstOrNull { researchClaimMatchesCapture(claim, it) }, questions.firstOrNull { it.id == claim.questionId })
        }
    )
}

/** Typed alternatives distinguish unknown metadata from an incompatible study. */
fun researchSourceCanAnswer(question: ResearchQuestion, source: ResearchSource): Boolean = assessResearchRequirement(question, source) == ResearchRequirementResult.SATISFIED
