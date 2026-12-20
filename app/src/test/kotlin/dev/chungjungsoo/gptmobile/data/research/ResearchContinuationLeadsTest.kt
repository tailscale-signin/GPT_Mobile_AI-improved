package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchContinuationLeadsTest {
    private val source = ResearchSource(
        "S1", "https://example.org/a", "Forest observations",
        status = "Read",
        passage = "The study examined changes in forest ecosystems following a windstorm. " +
            "The research group mapped the damaged canopy, measured the growth of newly established trees, and compared the survey to measurements from the previous summer. " +
            "Field observations confirmed that several older trees had survived at the edge of the valley. " +
            "Four seasons of observations revealed substantial differences between shaded and exposed plots. " +
            "The team reported confidence intervals for all measurements and identified the limitations of the short sampling period.",
        publicCapture = true,
        retrievalReceipt = "read:source",
        accessUrl = "private endpoint",
        bodyChunks = listOf("private location")
    )
    private val paper = source.copy(id = "P1", url = "https://example.org/p", paperId = "doi:10.1234/a", equivalenceGroup = "paper")
    private val original = ResearchSnapshot(
        "Forest effects",
        sources = listOf(source, source.copy(id = "mirror"), paper, source.copy(id = "private", publicCapture = false, equivalenceGroup = "private"))
    )

    @Test fun onlyDistinctEligibleLeadsSurviveAndNoneCountBeforeRefresh() {
        val leads = original.continuationLeads("Forest effects", ResearchContentScope.WEB_AND_PAPERS, 10) { true }
        assertEquals(listOf(source.url, paper.url), leads.map { it.url })
        assertEquals(0, leads.readableWorkCount())
        leads.forEach {
            assertFalse(it.readable)
            assertTrue(it.passage.isEmpty() && it.accessUrl.isEmpty() && it.bodyChunks.isEmpty() && it.retrievalReceipt.isEmpty())
        }
        assertTrue(source.readable)
    }

    @Test fun changedQuestionsPermissionsScopeAndLimitsAreRechecked() {
        fun leads(scope: ResearchContentScope, limit: Int = 10) = original.continuationLeads("Forest effects", scope, limit) { true }
        assertEquals(listOf(source.url), leads(ResearchContentScope.WEB_ONLY).map { it.url })
        assertEquals(listOf(paper.url), leads(ResearchContentScope.PAPERS_ONLY).map { it.url })
        assertEquals(1, leads(ResearchContentScope.WEB_AND_PAPERS, 1).size)
        assertTrue(original.continuationLeads("New question", ResearchContentScope.WEB_AND_PAPERS, 10) { true }.isEmpty())
        assertTrue(original.continuationLeads(original.task, ResearchContentScope.WEB_AND_PAPERS, 10) { false }.isEmpty())
    }
}
