package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportCitationTest {
    private val url = "https://city.example.gov/record.pdf"
    private val excerpt = "[PDF p. 2] The examiner reported a heart attack.\n[PDF p. 72] The investigation found no evidence of wrongdoing.\n[Unverified OCR p. 3] Some evidence."
    private fun report(flag: Boolean = true) = SearchEvidenceSource.capture("S1", url, excerpt, excerpt, "PAGE_EXCERPT", false, excerpt, report = flag)

    @Test fun theSameDocumentCannotSupportAFindingOnTheWrongPage() {
        val sources = listOf(report())
        fun gaps(page: Int) = ClaimCitationCheck.inspect("The investigation found no evidence of wrongdoing. [p. $page]($url#page=$page)", sources)
        assertTrue(gaps(72).isEmpty())
        assertEquals("CLAIM_PASSAGE_MISMATCH", gaps(2).single().reason)
        assertEquals("CLAIM_SOURCE_UNKNOWN", gaps(71).single().reason)
    }

    @Test fun aPageNumberIsNeverFuzzyMatchedOrInventedFromOcr() {
        val links = report().pageCitations().keys
        assertEquals(setOf("$url#page=2", "$url#page=72"), links)
        assertTrue(report(false).pageCitations().isEmpty())
        assertEquals("p. 73", CitationLinks.check("[p. 73]($url#page=73)", links + url))
        val valid = "[p. 72]($url#page=72)"
        assertEquals(valid, CitationLinks.check(valid, links + url))
    }
}
