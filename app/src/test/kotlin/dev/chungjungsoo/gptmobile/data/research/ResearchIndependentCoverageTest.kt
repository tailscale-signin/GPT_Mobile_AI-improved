package dev.chungjungsoo.gptmobile.data.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchIndependentCoverageTest {
    private val passage = "The retained source explicitly reports this measured outcome."
    private val source = ResearchSource("S1", "https://example.org/study", "Study", "Read", passage, versionId = "v1")
    private val question = ResearchQuestion("Q1", "What outcome was reported?")
    private val claim = ResearchClaim(
        "A measured outcome was reported.", "S1", passage,
        verdict = "Supported", questionId = "Q1", relevance = "Relevant", exactQuoteVerified = true,
        extractedBy = "openai/gpt-4.1", extractionInvocationId = "extract-1",
        reviewedBy = "anthropic/claude-sonnet-4", reviewInvocationId = "review-1",
        independentReview = true, reviewedSourceVersion = "v1", sourceVersion = "v1", passageHash = researchHash(passage)
    )

    @Test fun requiredIndependentReviewCannotBeWaivedBySupportedPassage() {
        val primaryOnly = claim.copy(independentReview = false)
        val preferred = assessResearchCoverage(listOf(question), listOf(primaryOnly), listOf(source))
        val required = assessResearchCoverage(listOf(question), listOf(primaryOnly), listOf(source), requireIndependentReview = true)
        assertTrue(preferred.complete)
        assertFalse(required.complete)
        assertEquals(setOf("Q1"), required.independentReviewRequiredQuestionIds)
        assertEquals(listOf(primaryOnly), required.relevantClaims)
        assertTrue(assessResearchCoverage(listOf(question), listOf(claim), listOf(source), requireIndependentReview = true).complete)
    }

    @Test fun aliasesMissingReceiptsAndChangedCaptureNeverProveIndependence() {
        val unknown = listOf(
            claim.copy(extractedBy = ""),
            claim.copy(reviewedBy = "named-reviewer-profile"),
            claim.copy(extractionInvocationId = ""),
            claim.copy(reviewInvocationId = ""),
            claim.copy(sourceVersion = ""),
            claim.copy(reviewedSourceVersion = "")
        )
        for (candidate in unknown) {
            assertEquals(ResearchVerificationState.UNKNOWN, researchIndependentReviewStatus(candidate))
            assertFalse(assessResearchCoverage(listOf(question), listOf(candidate), listOf(source), true).complete)
        }
        for (candidate in listOf(claim.copy(reviewedBy = claim.extractedBy), claim.copy(reviewInvocationId = claim.extractionInvocationId), claim.copy(reviewedSourceVersion = "v2"))) {
            assertEquals(ResearchVerificationState.FAILED, researchIndependentReviewStatus(candidate))
            assertFalse(assessResearchCoverage(listOf(question), listOf(candidate), listOf(source), true).complete)
        }
        assertFalse(assessResearchCoverage(listOf(question), listOf(claim), listOf(source.copy(passage = "$passage Changed.")), true).complete)
    }

    @Test fun legacyProvenanceRemainsUnknownAcrossSerializationAndFacetsStaySeparate() {
        val legacy = claim.copy(extractedBy = "", extractionInvocationId = "", reviewedBy = "", reviewInvocationId = "")
        val snapshot = ResearchSnapshot("Task", sources = listOf(source), claims = listOf(legacy), questionPlan = listOf(question))
        val restored = requireNotNull(ResearchSnapshot.parse(snapshot.json())).claims.single()
        assertEquals("", restored.extractedBy)
        assertEquals("", restored.reviewedBy)
        assertEquals("", restored.extractionProfileUid)
        assertEquals("", restored.reviewProfileUid)
        assertEquals("UNKNOWN", restored.json().text("producerProfileStatus"))
        assertEquals("UNKNOWN", restored.json().text("reviewerProfileStatus"))
        assertFalse(assessResearchCoverage(listOf(question), listOf(restored), listOf(source), true).complete)
        val facets = researchClaimVerification(claim.copy(verdict = "Insufficient", relevance = "Background"), source, question)
        assertEquals(ResearchVerificationState.VERIFIED, facets.quoteAnchoring)
        assertEquals("Insufficient", facets.support)
        assertEquals("Background", facets.relevance)
        assertEquals(ResearchVerificationState.VERIFIED, facets.independentReview)
    }

    @Test fun exactCaptureSpanAndSelectedProducerProfilesSurviveRestoration() {
        val attributed = claim.copy(extractionProfileUid = "accepted-extractor", reviewProfileUid = "accepted-reviewer", locator = "body; characters 0-${passage.length}")
        val snapshot = ResearchSnapshot("Task", sources = listOf(source), claims = listOf(attributed), questionPlan = listOf(question))
        val restored = requireNotNull(ResearchSnapshot.parse(snapshot.json())).claims.single()
        assertEquals(attributed, restored)
        assertEquals("KNOWN", restored.json().text("producerProfileStatus"))
        assertEquals("KNOWN", restored.json().text("reviewerProfileStatus"))
        assertTrue(assessResearchCoverage(listOf(question), listOf(restored), listOf(source), true).complete)
    }
}
