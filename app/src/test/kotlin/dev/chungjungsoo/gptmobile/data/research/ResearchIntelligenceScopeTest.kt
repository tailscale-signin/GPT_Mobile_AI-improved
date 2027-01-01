package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchIntelligenceScopeTest {
    private val passage = "The retained source explicitly reports this measured outcome with stated limitations."
    private val source = ResearchSource("S1", "https://example.org/study", "Study", "Read", passage, versionId = "v1")
    private val question = ResearchQuestion("Q1", "What outcome was measured?")
    private val claim = ResearchClaim(
        "A measured outcome was reported.", "S1", passage,
        verdict = "Supported", questionId = "Q1", relevance = "Relevant", exactQuoteVerified = true,
        extractedBy = "openai/gpt-4.1", extractionInvocationId = "extract-1",
        reviewedBy = "anthropic/claude-sonnet-4", reviewInvocationId = "review-1",
        independentReview = true, reviewedSourceVersion = "v1", sourceVersion = "v1", passageHash = researchHash(passage)
    )

    @Test fun fixedTargetsSteerDiscoveryWithoutChangingTheRequiredCount() {
        val pro = ResearchIntelligenceScope.resolve(IntelligenceEffort.PRO, 100, 90)
        val ultra = ResearchIntelligenceScope.resolve(IntelligenceEffort.ULTRA, 100, 90)
        val questions = listOf(question, ResearchQuestion("Q2", "Which limits apply?"))
        val coverage = assessResearchCoverage(questions, listOf(claim), listOf(source))
        assertEquals(setOf("Q1", "Q2"), pro.weakQuestions(questions, coverage, listOf(source), false))
        assertEquals(setOf("Q2"), pro.copy(sourceGoal = 2).weakQuestions(questions, coverage, listOf(source), false))
        assertTrue(ultra.queryBatchSize > pro.queryBatchSize)
        assertTrue(ultra.desiredWorksPerQuestion > pro.desiredWorksPerQuestion)
        assertEquals(100, ultra.sourceGoal)
    }

    @Test fun automaticLevelsScaleWithoutChangingExplicitGoals() {
        val scopes = IntelligenceEffort.orderedLevels.map { ResearchIntelligenceScope.resolve(it, null, 90) }
        assertEquals(listOf(2, 4, 8, 12, 20, 40, 100), scopes.map { it.sourceGoal })
        assertEquals(listOf(1, 1, 2, 2, 3, 4, 5), scopes.map { it.desiredWorksPerQuestion })
        assertEquals(listOf(1, 2, 3, 3, 4, 6, 8), scopes.map { it.queryBatchSize })
        assertTrue(scopes.zipWithNext().all { (lower, higher) -> lower.sourceGoal <= higher.sourceGoal })
        for (effort in IntelligenceEffort.orderedLevels) {
            val explicit = ResearchIntelligenceScope.resolve(effort, 37, 90)
            assertFalse(explicit.automatic)
            assertEquals(37, explicit.sourceGoal)
        }
        assertEquals(90, ResearchIntelligenceScope.resolve(null, null, 90).sourceGoal)
    }

    @Test fun coverageRequiresDistinctCaptureBoundReviewedWorks() {
        val high = ResearchIntelligenceScope.resolve(IntelligenceEffort.BALANCED, null, 90)
        val mirror = source.copy(id = "S2", url = "https://mirror.example/study", doi = "10.1234/same")
        val original = source.copy(doi = "10.1234/same")
        val mirrorClaim = claim.copy(sourceId = "S2")
        assertFalse(high.desiredCoverageMet(listOf(question), listOf(claim, mirrorClaim), listOf(original, mirror), false))
        val otherPassage = "A separate experiment independently measured a comparable outcome in another population."
        val other = ResearchSource("S3", "https://other.example/study", "Independent experiment", "Read", otherPassage, versionId = "v3")
        val otherClaim = claim.copy(sourceId = "S3", quote = otherPassage, sourceVersion = "v3", reviewedSourceVersion = "v3", passageHash = researchHash(otherPassage))
        assertTrue(high.desiredCoverageMet(listOf(question), listOf(claim, otherClaim), listOf(source, other), true))
        assertFalse(high.desiredCoverageMet(listOf(question), listOf(claim, otherClaim.copy(independentReview = false)), listOf(source, other), true))
        assertFalse(high.desiredCoverageMet(listOf(question), listOf(claim, otherClaim), listOf(source, other.copy(passage = "Changed capture")), false))
    }

    @Test fun automaticSourceSuggestionDoesNotWaiveRequiredCoverageOrReport() {
        val snapshot = ResearchSnapshot("Report the measured outcome", sources = listOf(source), claims = listOf(claim), questionPlan = listOf(question), complete = true)
        assertTrue(assessResearchCompletion(snapshot, 100, true, true, true, automaticSourceGoal = true).complete)
        assertFalse(assessResearchCompletion(snapshot, 100, true, true, true).complete)
        assertFalse(assessResearchCompletion(snapshot.copy(claims = emptyList()), 100, true, true, true, true).complete)
        assertFalse(assessResearchCompletion(snapshot, 100, true, false, true, true).complete)
        assertFalse(assessResearchCompletion(snapshot, 100, true, true, false, true).complete)
    }
}
