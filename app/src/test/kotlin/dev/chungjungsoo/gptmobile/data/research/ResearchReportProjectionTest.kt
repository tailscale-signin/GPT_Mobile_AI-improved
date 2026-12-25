package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchReportProjectionTest {
    private val text = "A finding [S1]."
    private val quote = "Evidence supports the first finding."
    private val source = ResearchSource(
        "S1",
        "https://example.org/paper",
        "Paper",
        "Read",
        quote + " This study compared several independent approaches using the same dataset and repeated the analysis across a separate test sample. The appendix explains limitations in measurement and sample size.",
        versionId = "version-1"
    )
    private val claim = ResearchClaim(
        "First finding", source.id, quote, "Supported", exactQuoteVerified = true,
        sourceVersion = source.versionId, passageHash = researchHash(source.passage),
        reviewedSourceVersion = source.versionId, independentReview = true,
        extractedBy = "openai/model-a", reviewedBy = "google/model-b",
        extractionInvocationId = "a", reviewInvocationId = "b"
    )
    private val snapshot = ResearchSnapshot(
        "Question",
        complete = true,
        sources = listOf(source),
        claims = listOf(claim),
        targetSources = 2,
        taskChatId = 1,
        rootWorkId = "root"
    )
    private val receipt = ResearchDeliveryReceipt(
        ResearchReportValidity.ACCEPTED,
        true,
        "packet",
        researchHash(text),
        sourceIds = listOf(source.id),
        claimIds = listOf(researchHash(claim.sourceId + claim.text + claim.quote))
    )
    private val report = SavedResearchReport("Question", "root", 1, "run", 4L, snapshot, text, receipt, 8L, complete = true)

    @Test
    fun activeRevisionBindsPassagesAndDisclosesIncompleteSourceGoal() {
        val document = report.document()
        assertTrue(document.status.contains("Partial report · v4 · 1 of 2"))
        assertEquals(quote, document.checks.single().quote)
        assertTrue(document.checks.single().independent)
        assertEquals("Supported", document.checks.single().result)
        assertThrows(IllegalArgumentException::class.java) { report.copy(text = "$text ").document() }
        assertThrows(IllegalArgumentException::class.java) { report.copy(rootWorkId = "wrong-root").document() }
        assertThrows(IllegalArgumentException::class.java) { report.copy(chatId = 2).document() }
    }

    @Test
    fun oldPassageOrUnknownReviewerCannotInheritIndependentCredit() {
        val changed = source.copy(passage = source.passage + " New material.", url = "https://example.org/?token=never-export-this")
        val stale = report.copy(snapshot = snapshot.copy(sources = listOf(changed))).document()
        assertEquals("Unchecked", stale.checks.single().result)
        assertFalse(stale.checks.single().independent)
        assertNull(stale.checks.single().quote)
        assertNull(stale.sources.single().url)
        val same = claim.copy(reviewedBy = claim.extractedBy)
        assertFalse(report.copy(snapshot = snapshot.copy(claims = listOf(same))).document().checks.single().independent)
        val unrelated = claim.copy(text = "Not in this revision")
        assertTrue(report.copy(snapshot = snapshot.copy(claims = listOf(unrelated))).document().checks.isEmpty())
    }
}
