package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.research.ResearchClaim
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchProgressCountsTest {
    private val passage = "The study describes its registered comparison, reported outcomes and explicit limitations. Participants completed the planned assessment and the authors retained the full methods and results. Findings were limited to the observed cohort and do not establish causality outside this design."
    private fun source(index: Int, readable: Boolean) = ResearchSource("S$index", "https://example.org/article-$index", "Article $index", if (readable) "Read" else "Discovered", if (readable) passage + " Record $index." else "", versionId = "capture-$index")

    @Test fun discoveriesCapturesAndRelevantEvidenceRemainDifferentCounts() {
        val sources = (1..20).map { source(it, it <= 8) }
        val claims = sources.take(4).map { source -> ResearchClaim("Reported findings", source.id, passage.take(90), relevance = "Relevant", exactQuoteVerified = true, sourceVersion = source.versionId, passageHash = researchHash(source.passage)) }
        val counts = researchProgressCounts(ResearchSnapshot("Question", sources = sources, claims = claims))
        assertEquals(20, counts.discovered)
        assertEquals(8, counts.captured)
        assertEquals(4, counts.relevantSources)
        assertEquals(0, counts.reviewedClaims)
        assertEquals(0, counts.independentClaims)
    }

    @Test fun legacyFlagWithoutIdentitiesCannotBecomeIndependentReview() {
        val source = source(1, true)
        val legacy = ResearchClaim("Reported findings", source.id, passage.take(90), verdict = "Supported", relevance = "Relevant", exactQuoteVerified = true, sourceVersion = source.versionId, passageHash = researchHash(source.passage), reviewedSourceVersion = source.versionId, independentReview = true, reviewInvocationId = "review")
        val snapshot = ResearchSnapshot("Question", sources = listOf(source), claims = listOf(legacy))
        assertEquals(1, researchProgressCounts(snapshot).reviewedClaims)
        assertEquals(0, researchProgressCounts(snapshot).independentClaims)
        val verified = legacy.copy(extractedBy = "openai/gpt-4.1", extractionInvocationId = "extract", reviewedBy = "anthropic/claude-sonnet-4")
        assertEquals(1, researchProgressCounts(snapshot.copy(claims = listOf(verified))).independentClaims)
        assertEquals(0, researchProgressCounts(snapshot.copy(sources = listOf(source.copy(passage = source.passage + " changed")), claims = listOf(verified))).independentClaims)
    }

    @Test fun contextAndGatewayFailuresDescribeNextActionWithoutExposingRawPayload() {
        val context = requireNotNull(researchFailureAction("CONTEXT_CAPACITY_EXCEEDED {\"claims\": [\"secret\"]}"))
        assertTrue(context.contains("Narrow the questions"))
        assertFalse(context.contains("secret"))
        assertTrue(requireNotNull(researchFailureAction("RESEARCH_GATEWAY_UNAVAILABLE")).contains("Reconnect"))
    }

    @Test fun separateCapturesAndDifferentClaimsDoNotCollapseIntoUnderlyingWorkCount() {
        val first = source(1, true).copy(equivalenceGroup = "same-work")
        val second = source(2, true).copy(equivalenceGroup = "same-work")
        fun claim(text: String) = ResearchClaim(text, first.id, passage.take(90), verdict = "Supported", relevance = "Relevant", exactQuoteVerified = true, sourceVersion = first.versionId, passageHash = researchHash(first.passage), reviewedSourceVersion = first.versionId, reviewInvocationId = "review")
        val counts = researchProgressCounts(ResearchSnapshot("Question", sources = listOf(first, second), claims = listOf(claim("One finding"), claim("A different finding"))))
        assertEquals(1, counts.discovered)
        assertEquals(2, counts.captured)
        assertEquals(1, counts.relevantSources)
        assertEquals(2, counts.reviewedClaims)
    }
}
