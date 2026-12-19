package dev.chungjungsoo.gptmobile.data.research.feature

import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Test

class IndependentAppraisalDispositionTest {
    private val text = "The exact source sections contain the stated methods and limitations."
    private val source = ResearchWorkVersion("v1", "work", researchHash(text), sourceUrl = "https://example.org/study", retrievedAt = 1, coverage = ArticleCoverage.FULL_TEXT_CAPTURED, authority = "authority", publicSource = true)
    private val appraisal = EvidenceAppraisal("A1", "v1", "batch:0", 1, "policy", StudyDesign.RANDOMIZED_TRIAL, "AI_APPRAISED_UNVERIFIED", "[]", createdAt = 1).let { it.copy(reviewedRevision = independentAppraisalArtifactHash(it)) }
    private val report = IndependentAppraisalReport("A1", requireNotNull(appraisal.reviewedRevision), "reviewer", "claude-sonnet-4", "passed", listOf("Grounded"), listOf("review-invocation"), "openai/gpt-4.1", "anthropic/claude-sonnet-4", source.versionId, source.contentHash, 0, text.length, researchHash(text))
    private fun assess(required: Boolean, expected: List<EvidenceAppraisal>, reports: List<IndependentAppraisalReport>, source: ResearchWorkVersion = this.source, text: String = this.text) = independentAppraisalDisposition(required, expected, reports, source, text)

    @Test fun negativeAndIncompleteReviewsAreDistinctCompletedOutcomes() {
        assertEquals(IndependentAppraisalDisposition.PASSED, assess(true, listOf(appraisal), listOf(report)))
        assertEquals(IndependentAppraisalDisposition.REJECTED, assess(true, listOf(appraisal), listOf(report.copy(verdict = "rejected"))))
        assertEquals(IndependentAppraisalDisposition.INCOMPLETE, assess(true, listOf(appraisal), listOf(report.copy(verdict = "incomplete"))))
        assertEquals(IndependentAppraisalDisposition.NOT_REQUESTED, assess(false, listOf(appraisal), emptyList()))
        assertEquals(IndependentAppraisalDisposition.UNAVAILABLE, assess(true, listOf(appraisal), emptyList()))
    }

    @Test fun editedArtifactsMissingInvocationsAndDuplicateReportsCannotCertifyCompletion() {
        for (reports in listOf(listOf(report.copy(artifactHash = "other")), listOf(report.copy(invocationIds = emptyList())), listOf(report.copy(producerCanonicalModel = null, reviewerCanonicalModel = null)), listOf(report.copy(reviewerCanonicalModel = report.producerCanonicalModel)), listOf(report.copy(sourceVersionId = null, sourceContentHash = null)), listOf(report.copy(chunkHash = null)), listOf(report, report))) {
            assertEquals(IndependentAppraisalDisposition.UNAVAILABLE, assess(true, listOf(appraisal), reports))
        }
        assertEquals(IndependentAppraisalDisposition.UNAVAILABLE, assess(true, listOf(appraisal.copy(reviewedRevision = null)), listOf(report)))
        assertEquals(IndependentAppraisalDisposition.UNAVAILABLE, assess(true, listOf(appraisal, appraisal.copy(appraisalId = "A2")), listOf(report)))
        assertEquals(IndependentAppraisalDisposition.UNAVAILABLE, assess(true, listOf(appraisal.copy(judgmentsJson = "[{\"altered\":true}]")), listOf(report)))
        assertEquals(IndependentAppraisalDisposition.UNAVAILABLE, assess(true, listOf(appraisal), listOf(report), source.copy(contentHash = "changed")))
        assertEquals(IndependentAppraisalDisposition.UNAVAILABLE, assess(true, listOf(appraisal), listOf(report), text = "Changed exact source sections contain different methods and limitations."))
        val firstSection = report.copy(chunkEnd = 10, chunkHash = researchHash(text.take(10)))
        assertEquals(IndependentAppraisalDisposition.PASSED, assess(true, listOf(appraisal), listOf(firstSection)))
        assertEquals(IndependentAppraisalDisposition.UNAVAILABLE, assess(true, listOf(appraisal), listOf(firstSection), text = text + " Changed outside the inspected section."))
    }
}
