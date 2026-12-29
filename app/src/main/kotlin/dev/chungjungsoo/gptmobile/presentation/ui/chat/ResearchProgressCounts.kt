package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.ResearchSourceDiversity
import dev.chungjungsoo.gptmobile.data.research.ResearchVerificationState
import dev.chungjungsoo.gptmobile.data.research.assessResearchCoverage
import dev.chungjungsoo.gptmobile.data.research.capturedResearchVersion
import dev.chungjungsoo.gptmobile.data.research.researchClaimMatchesCapture
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.data.research.researchIndependentReviewStatus

internal data class ResearchProgressCounts(val discovered: Int, val captured: Int, val relevantSources: Int, val reviewedClaims: Int, val independentClaims: Int) {
    val summary: String get() = "$discovered discovered · $captured captured · $relevantSources relevant sources · $reviewedClaims reviewed claims · $independentClaims independently reviewed"
}

/** A discovery, capture, support verdict and independent review describe different observations. */
internal fun researchProgressCounts(snapshot: ResearchSnapshot): ResearchProgressCounts {
    val grounded = snapshot.claims.mapNotNull { claim ->
        snapshot.sources.firstOrNull { it.readable && researchClaimMatchesCapture(claim, it) }?.let { claim to it }
    }
    val reviewed = grounded.filter { (claim, source) ->
        claim.exactQuoteVerified &&
            claim.quote.isNotBlank() &&
            claim.quote in source.passage &&
            claim.reviewInvocationId.isNotBlank() &&
            claim.reviewedSourceVersion == capturedResearchVersion(source) &&
            claim.verdict in setOf("Supported", "Contradicted", "Insufficient")
    }
    return ResearchProgressCounts(
        discovered = snapshot.sources.distinctBy { it.equivalenceGroup.ifBlank { it.id } }.size,
        captured = snapshot.sources.filter { it.readable }.distinctBy { listOf(it.id, capturedResearchVersion(it), researchHash(it.passage)) }.size,
        relevantSources = grounded.filter { it.first.relevance == "Relevant" }.map { it.second.equivalenceGroup.ifBlank { it.second.id } }.distinct().size,
        reviewedClaims = reviewed.map { listOf(it.first.sourceId, it.first.sourceVersion, it.first.text, it.first.quote, it.first.questionId) }.distinct().size,
        independentClaims = reviewed.filter { researchIndependentReviewStatus(it.first) == ResearchVerificationState.VERIFIED }.map { listOf(it.first.sourceId, it.first.sourceVersion, it.first.text, it.first.quote, it.first.questionId) }.distinct().size
    )
}

internal const val RESEARCH_GENERAL_ACTION = "Research needs attention. Review the retained activity and available recovery action."

/** Technical identifiers stay in deliberate diagnostics; this projection supplies a useful next action. */
internal fun researchFailureAction(reason: String?): String? {
    val code = reason?.uppercase(java.util.Locale.ROOT) ?: return null
    return when {
        code.contains("INDEPENDENT_REVIEW") || code.contains("REVIEWER_UNAVAILABLE") -> "Independent review is still required. Choose a distinct permitted reviewer, or finish with this missing criterion disclosed."
        code.contains("GATEWAY") || code.contains("MODEL_CAPABILITY_UNAVAILABLE") -> "The saved Gateway is unavailable. Reconnect it and verify the selected model before resuming."
        code.contains("PROFILE") || code.contains("EXAMINER_UNSELECTED") -> "A selected Research profile is unavailable. Review the saved profile selection; another model will not be selected automatically."
        code.contains("CONTEXT") || code.contains("ENVELOPE") -> "The selected model cannot fit this stage. Narrow the questions or choose a model with a larger verified context. Captured evidence is retained."
        code.contains("PRICE_UNKNOWN") -> "The model price is unknown. Update its price information or choose an admitted local route before resuming."
        code.contains("BUDGET") || code.contains("ALLOWANCE") || code.contains("UNFUNDED") -> "The accepted allowance cannot fund the next stage. Review the remaining work and explicitly revise the task limits if needed."
        code.contains("PERMISSION") || code.contains("REVOKED") -> "Research permission changed. Review the current permissions before resuming the saved task."
        code.contains("STORAGE") || code.contains("DISK") -> "There is not enough storage to retain the next result. Free space and resume the saved task."
        code.contains("DEADLINE") -> "The accepted deadline has elapsed. Review the retained evidence before authorizing more work."
        code.contains("PRESENTATION") -> "The report is saved and is waiting to appear in this conversation."
        else -> RESEARCH_GENERAL_ACTION
    }
}

/** Coverage is based on accepted question and capture receipts, never model estimates. */
internal data class ResearchEvidenceOverview(
    val distinctWorks: Int,
    val duplicateCaptures: Int,
    val unread: Int,
    val supportedFindings: Int,
    val contradictedFindings: Int,
    val coveredQuestions: Int,
    val totalQuestions: Int,
    val latestFinding: String?
)

internal fun researchEvidenceOverview(snapshot: ResearchSnapshot): ResearchEvidenceOverview {
    val diversity = ResearchSourceDiversity.observe(snapshot.sources)
    val coverage = assessResearchCoverage(snapshot.questionPlan, snapshot.claims, snapshot.sources)
    val supported = coverage.relevantClaims.distinctBy { it.text.trim().lowercase() }
    val contradicted = snapshot.claims.filter { claim ->
        claim.verdict == "Contradicted" &&
            claim.exactQuoteVerified &&
            claim.reviewInvocationId.isNotBlank() &&
            snapshot.sources.any { it.readable && researchClaimMatchesCapture(claim, it) && claim.quote.isNotBlank() && claim.quote in it.passage && claim.reviewedSourceVersion == capturedResearchVersion(it) }
    }.distinctBy { it.text.trim().lowercase() }
    return ResearchEvidenceOverview(
        diversity.distinctEvidenceCount,
        (diversity.captureCount - diversity.distinctEvidenceCount).coerceAtLeast(0),
        snapshot.sources.count { !it.readable },
        supported.size,
        contradicted.size,
        coverage.coveredQuestionIds.size,
        snapshot.questionPlan.size,
        supported.lastOrNull()?.text?.take(400)
    )
}

/** Inspect only recent candidates for the live preview. The full overview remains available on demand. */
internal fun latestResearchFinding(snapshot: ResearchSnapshot): String? {
    val questions = snapshot.questionPlan.associateBy { it.id }
    val sources = snapshot.sources.groupBy { it.id }
    for (claim in snapshot.claims.takeLast(50).asReversed()) {
        if (claim.verdict != "Supported" || claim.relevance != "Relevant" || !claim.exactQuoteVerified) continue
        val question = questions[claim.questionId] ?: continue
        for (source in sources[claim.sourceId].orEmpty()) {
            if (assessResearchCoverage(listOf(question), listOf(claim), listOf(source)).complete) return claim.text.take(400)
        }
    }
    return null
}
