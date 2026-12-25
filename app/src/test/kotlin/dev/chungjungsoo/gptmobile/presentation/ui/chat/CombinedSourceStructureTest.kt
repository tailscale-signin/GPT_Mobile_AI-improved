package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.CombinedPassageRecord
import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedSourceStructureTest {
    @Test fun separateCitationRowBelongsOnlyToPrecedingParagraph() {
        val body = "First finding.\n\n[1](https://example.org/a) [2](https://github.com/test)\n\nAnother finding. PMID 34319514"
        val refs = featuredReferences(body, body, null, null)
        fun hosts(start: Int, end: Int) = paragraphSources(refs, FeaturedSourceIndex(), start, end).map { it.host }
        assertEquals(listOf("example.org", "github.com"), hosts(0, body.indexOf('\n')))
        assertTrue(hosts(body.indexOf('\n'), body.indexOf("Another")).isEmpty())
        assertEquals(listOf("pubmed.ncbi.nlm.nih.gov"), hosts(body.indexOf("Another"), body.length))
    }

    @Test fun prefersTheSiteAndUsesOnlyRecordedEngineFallbacks() {
        val item = ChatSource("https://github.com/a", "a", "github.com", listOf("Bing"))
        assertEquals(listOf("github"), featuredBrands(item).map { it.id })
        assertEquals(listOf("bing"), featuredBrands(item.copy(host = "unknown.example")).map { it.id })
        assertTrue(featuredBrands(item.copy(host = "unknown.example", engines = emptyList())).isEmpty())
    }

    @Test fun savedPassageRequiresMatchingTextAndResolvableSource() {
        val index = featuredSourceIndex(emptyList(), listOf("https://example.org/article"))
        val text = "One documented claim."
        val record = CombinedPassageRecord(0, text.length, researchHash(text), emptySet(), index.byEvidence.keys + "unavailable")
        val wording = CombinedWordingPresentation(emptyList(), emptyMap(), listOf(record), text)
        val map = MarkdownSourceMap(researchHash(text), researchHash(text), listOf(MarkdownSourceRun(0, 0, text.length, 0)))
        val refs = featuredReferences(text, text, map, wording)
        assertEquals("example.org", paragraphSources(refs, index, 0, text.length).single().host)
        assertTrue(featuredReferences(text, text, map, wording.copy(passages = listOf(record.copy(digest = "invalid")))).isEmpty())
    }
}
