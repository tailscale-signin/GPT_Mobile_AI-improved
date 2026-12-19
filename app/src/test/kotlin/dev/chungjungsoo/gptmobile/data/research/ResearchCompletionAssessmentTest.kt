package dev.chungjungsoo.gptmobile.data.research

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchCompletionAssessmentTest {
    private val passage = "The retained source explicitly reports this measured outcome with stated limitations."
    private val source = ResearchSource("S1", "https://example.org/study", "Study", "Read", passage, versionId = "v1")
    private val claim = ResearchClaim(
        "A measured outcome was reported.", "S1", passage,
        verdict = "Supported", questionId = "Q1", relevance = "Relevant", exactQuoteVerified = true,
        extractedBy = "openai/gpt-4.1", extractionInvocationId = "extract-1",
        reviewedBy = "anthropic/claude-sonnet-4", reviewInvocationId = "review-1",
        independentReview = true, reviewedSourceVersion = "v1", sourceVersion = "v1", passageHash = researchHash(passage)
    )
    private fun evidence() = ResearchSnapshot("Report the measured outcome", sources = listOf(source), claims = listOf(claim), questionPlan = listOf(ResearchQuestion("Q1", "What outcome was measured?")), complete = true)
    private fun assess(snapshot: ResearchSnapshot? = evidence(), goal: Int = 1, accepted: Boolean = true, attached: Boolean = true) = assessResearchCompletion(snapshot, goal, true, accepted, attached)

    @Test fun reportAcceptanceCannotWaiveAcquisitionCoverageReviewOrAttachment() {
        assertTrue(assess().complete)
        assertFalse(assess(null).complete)
        assertFalse(assess(goal = 2).complete)
        assertFalse(assess(evidence().copy(questionPlan = evidence().questionPlan + ResearchQuestion("Q2", "What remains unknown?"))).complete)
        val primaryOnly = assess(evidence().copy(claims = listOf(claim.copy(independentReview = false))))
        assertFalse(primaryOnly.independentReviewMet)
        assertFalse(primaryOnly.complete)
        assertFalse(assess(evidence().copy(complete = false)).complete)
        assertFalse(assess(accepted = false).complete)
        assertFalse(assess(attached = false).complete)
    }

    @Test fun automaticTargetsYieldToCoverageButPreserveAllCompletionGates() {
        fun automatic(snapshot: ResearchSnapshot? = evidence(), accepted: Boolean = true, attached: Boolean = true) =
            assessResearchCompletion(snapshot, 50, true, accepted, attached, automaticSourceGoal = true)
        assertTrue(automatic().complete)
        assertFalse(assess(goal = 50).complete)
        assertFalse(automatic(null).complete)
        assertFalse(automatic(evidence().copy(sources = emptyList())).complete)
        assertFalse(automatic(evidence().copy(questionPlan = evidence().questionPlan + ResearchQuestion("Q2", "Unknown outcome?"))).complete)
        assertFalse(automatic(evidence().copy(claims = listOf(claim.copy(independentReview = false)))).complete)
        assertFalse(automatic(evidence().copy(complete = false)).complete)
        assertFalse(automatic(accepted = false).complete)
        assertFalse(automatic(attached = false).complete)
    }

    @Test fun duplicateRepresentationsAndChangedCaptureCannotCompleteTheTask() {
        val html = source.copy(doi = "10.1234/same-work", url = "https://publisher.example/paper")
        val pdf = source.copy(id = "S2", doi = "10.1234/same-work", url = "https://publisher.example/paper.pdf", versionId = "v2")
        val duplicated = assess(evidence().copy(sources = listOf(html, pdf)), goal = 2)
        assertFalse(duplicated.sourceGoalMet)
        assertFalse(duplicated.complete)
        val changed = assess(evidence().copy(sources = listOf(source.copy(passage = "$passage Changed."))))
        assertFalse(changed.questionsCovered)
        assertFalse(changed.independentReviewMet)
        assertFalse(changed.complete)
        assertFalse(assess(evidence().copy(questionPlan = emptyList(), questions = emptyList())).complete)
    }
}
