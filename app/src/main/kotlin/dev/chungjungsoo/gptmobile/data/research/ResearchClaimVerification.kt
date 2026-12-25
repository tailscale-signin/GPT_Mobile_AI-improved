package dev.chungjungsoo.gptmobile.data.research

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class ResearchVerificationState { VERIFIED, UNVERIFIED, FAILED, UNKNOWN, NOT_REQUIRED }

/** Distinct observations: a literal quote is not an entailment or an independence verdict. */
data class ResearchClaimVerification(
    val captureBinding: ResearchVerificationState,
    val quoteAnchoring: ResearchVerificationState,
    val support: String,
    val relevance: String,
    val sourceSuitability: ResearchRequirementResult?,
    val producerIdentity: ResearchVerificationState,
    val reviewerIdentity: ResearchVerificationState,
    val independentReview: ResearchVerificationState
) {
    /** Ordinal strength of the captured support. Independent review improves
     * confidence only for an anchored claim with qualifying source metadata. */
    val supportScore: Int get() = when {
        captureBinding != ResearchVerificationState.VERIFIED ||
            quoteAnchoring != ResearchVerificationState.VERIFIED ||
            support != "Supported" ||
            relevance == "Irrelevant" ||
            sourceSuitability == ResearchRequirementResult.UNSUITABLE -> 0
        relevance != "Relevant" || sourceSuitability != ResearchRequirementResult.SATISFIED -> 1
        independentReview == ResearchVerificationState.VERIFIED -> 3
        else -> 2
    }

    fun json() = buildJsonObject {
        put("supportScore", supportScore)
        put("captureBinding", captureBinding.name)
        put("quoteAnchoring", quoteAnchoring.name)
        put("support", support)
        put("relevance", relevance)
        put("sourceSuitability", sourceSuitability?.name ?: "UNKNOWN")
        put("producerIdentity", producerIdentity.name)
        put("reviewerIdentity", reviewerIdentity.name)
        put("independentReview", independentReview.name)
    }
}

/** These are stored canonical keys, never current profiles inferred for a historic artifact. */
internal fun researchCanonicalModelKnown(value: String): Boolean {
    if (value != value.trim() || value != value.lowercase(java.util.Locale.ROOT)) return false
    val provider = value.substringBefore('/', "")
    val model = value.substringAfter('/', "")
    return provider in setOf("openai", "anthropic", "google", "meta-llama", "qwen", "deepseek", "mistralai") &&
        model.isNotBlank() &&
        model.none(Char::isWhitespace)
}

fun researchIndependentReviewStatus(claim: ResearchClaim): ResearchVerificationState {
    if (!claim.independentReview) return ResearchVerificationState.UNVERIFIED
    if (!researchCanonicalModelKnown(claim.extractedBy) ||
        !researchCanonicalModelKnown(claim.reviewedBy) ||
        claim.extractionInvocationId.isBlank() ||
        claim.reviewInvocationId.isBlank()
    ) {
        return ResearchVerificationState.UNKNOWN
    }
    if (claim.extractedBy == claim.reviewedBy || claim.extractionInvocationId == claim.reviewInvocationId) return ResearchVerificationState.FAILED
    if (claim.sourceVersion.isBlank() || claim.passageHash.isBlank() || claim.reviewedSourceVersion.isBlank()) return ResearchVerificationState.UNKNOWN
    return if (claim.sourceVersion == claim.reviewedSourceVersion) ResearchVerificationState.VERIFIED else ResearchVerificationState.FAILED
}

fun researchClaimVerification(claim: ResearchClaim, source: ResearchSource?, question: ResearchQuestion?): ResearchClaimVerification {
    val bound = source != null && researchClaimMatchesCapture(claim, source)
    return ResearchClaimVerification(
        captureBinding = if (source == null) {
            ResearchVerificationState.UNKNOWN
        } else if (bound) {
            ResearchVerificationState.VERIFIED
        } else {
            ResearchVerificationState.FAILED
        },
        quoteAnchoring = if (!bound) {
            ResearchVerificationState.FAILED
        } else if (claim.exactQuoteVerified) {
            ResearchVerificationState.VERIFIED
        } else {
            ResearchVerificationState.UNVERIFIED
        },
        support = claim.verdict,
        relevance = claim.relevance,
        sourceSuitability = if (source != null && question != null) assessResearchRequirement(question, source) else null,
        producerIdentity = if (researchCanonicalModelKnown(claim.extractedBy) && claim.extractionInvocationId.isNotBlank()) ResearchVerificationState.VERIFIED else ResearchVerificationState.UNKNOWN,
        reviewerIdentity = if (researchCanonicalModelKnown(claim.reviewedBy) && claim.reviewInvocationId.isNotBlank()) ResearchVerificationState.VERIFIED else ResearchVerificationState.UNKNOWN,
        independentReview = researchIndependentReviewStatus(claim).let { if (it == ResearchVerificationState.VERIFIED && !bound) ResearchVerificationState.FAILED else it }
    )
}
