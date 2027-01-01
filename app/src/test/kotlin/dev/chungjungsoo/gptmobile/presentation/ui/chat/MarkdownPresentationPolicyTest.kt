package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownPresentationPolicyTest {
    private val facts = listOf(
        listOf("Fact", "Detail"),
        listOf("Date", "July 24, 2025"),
        listOf("Official finding", "The published report closes the investigation, with the supporting statement available from the [primary source](https://example.org/report).")
    )

    @Test fun phoneFactsDoNotDependOnProOrUltraStyling() {
        assertTrue(MarkdownPresentationPolicy.stackFacts(facts, 340f, 1f, editorial = false))
        assertTrue(MarkdownPresentationPolicy.stackFacts(facts, 340f, 1f, editorial = true))
        assertFalse(MarkdownPresentationPolicy.stackFacts(facts, 720f, 1f, editorial = false))
        assertTrue(MarkdownPresentationPolicy.stackFacts(facts, 720f, 1.5f, editorial = false))
        assertTrue(MarkdownPresentationPolicy.stackFacts(facts, 720f, 1f, editorial = true))
    }

    @Test fun comparisonsRetainTheirColumnsEvenWithResearchStyling() {
        val numeric = listOf(listOf("Model", "Latency"), listOf("Small", "1.2 s"), listOf("Large", "2.4 s"))
        val comparison = listOf(listOf("Feature", "Model A", "Model B"), listOf("Context", "32k", "64k"))
        val narrativeComparison = listOf(listOf("Model", "Analysis"), listOf("Large", facts.last().last()))
        val numericTimeline = listOf(listOf("Date", "Price"), listOf("2027-01-01", "12 USD"))
        listOf(false, true).forEach { editorial ->
            listOf(numeric, comparison, narrativeComparison, numericTimeline).forEach {
                assertFalse(MarkdownPresentationPolicy.stackFacts(it, 340f, 1f, editorial))
            }
        }
        val sourceFacts = facts.mapIndexed { index, row -> row + if (index == 0) "Source" else "[Report](https://example.org/report)" }
        assertTrue(MarkdownPresentationPolicy.stackFacts(sourceFacts, 340f, 1f, editorial = false))
        val timeline = listOf(listOf("Date", "Event"), listOf("2027-01-01", "Report published"))
        assertTrue(MarkdownPresentationPolicy.stackFacts(timeline, 340f, 1f, editorial = false))
    }

    @Test fun narrativeFactsAreDetectedWithoutEnglishHeadersOrCountingLongUrlsAsProse() {
        val translated = listOf(listOf("Fait", "Précisions"), listOf("Rapport", "Le rapport publié présente les conclusions de cette enquête avec les observations recueillies et les sources consultées pendant son déroulement."))
        assertTrue(MarkdownPresentationPolicy.stackFacts(translated, 340f, 1f, editorial = false))
        val linkedNumber = listOf(listOf("Item", "Result"), listOf("Small", "[1.2 s](https://example.org/" + "report/".repeat(60) + ")"))
        assertFalse(MarkdownPresentationPolicy.stackFacts(linkedNumber, 340f, 1f, editorial = false))
        assertFalse(MarkdownPresentationPolicy.stackFacts(facts + listOf(listOf("Incomplete")), 340f, 1f, editorial = false))
        assertFalse(MarkdownPresentationPolicy.stackFacts(facts, Float.NaN, 1f, editorial = false))
    }

    @Test fun laterMalformedRowsCannotBeHiddenByTheTextInspectionSample() {
        val sample = listOf(facts.first()) + List(12) { facts.last() }
        val fullWidths = List(20) { 2 }
        assertTrue(MarkdownPresentationPolicy.stackFacts(sample, 340f, 1f, false, fullWidths))
        assertFalse(MarkdownPresentationPolicy.stackFacts(sample, 340f, 1f, false, fullWidths + 3))
        assertFalse(MarkdownPresentationPolicy.stackFacts(sample, 340f, 1f, false, listOf(2)))
    }

    @Test fun trailingHeadingWaitsForItsBodyWhileTheOriginalSourceAndVisibleNodesStayIntact() {
        val source = "Verified answer with [evidence](https://example.org/source).\n\n## Background\n\n"
        val original = parse(source)
        val visible = MarkdownPresentationPolicy.visibleRoot(original, streaming = true)
        assertSame(original.children.first(), visible.children.first())
        assertEquals(original.startOffset, visible.startOffset)
        assertEquals(original.endOffset, visible.endOffset)
        assertFalse(visible.children.any { it.type == MarkdownElementTypes.ATX_2 })
        assertTrue(original.children.any { it.type == MarkdownElementTypes.ATX_2 })
        assertSame(original, MarkdownPresentationPolicy.visibleRoot(original, streaming = false))
        val withBody = parse(source + "The next supported detail.")
        assertSame(withBody, MarkdownPresentationPolicy.visibleRoot(withBody, streaming = true))
    }

    @Test fun headingOnlyAndConsecutiveHeadingsReserveNoRenderedBlock() {
        val heading = "## Background\n\n"
        assertTrue(MarkdownPresentationPolicy.headingOnly(heading))
        assertTrue(MarkdownPresentationPolicy.visibleRoot(parse(heading), streaming = true).children.isEmpty())
        val consecutive = parse("## Background\n\n### Earlier events\n\n")
        assertTrue(MarkdownPresentationPolicy.visibleRoot(consecutive, streaming = true).children.isEmpty())
        assertFalse(MarkdownPresentationPolicy.headingOnly(""))
        assertFalse(MarkdownPresentationPolicy.headingOnly("#literal"))
        assertFalse(MarkdownPresentationPolicy.headingOnly("    ## Indented code"))
    }

    @Test fun fencedQuotedAndIndentedCodeAreNeverMistakenForEmptyHeadings() {
        listOf("```markdown\n## Code heading\n```", "~~~\n## Unclosed code", "    ## Indented code", "> ## Quoted heading", "- ## Listed heading").forEach { source ->
            val original = parse(source)
            assertSame(source, original, MarkdownPresentationPolicy.visibleRoot(original, streaming = true))
            assertFalse(MarkdownPresentationPolicy.headingOnly(source))
        }
    }

    @Test fun setextHeadingsAndReferenceDefinitionsFollowTheSameBodyBoundary() {
        val setext = parse("Background\n==========\n")
        assertTrue(MarkdownPresentationPolicy.visibleRoot(setext, streaming = true).children.isEmpty())
        val source = "[Evidence][report]\n\n## Background\n\n[report]: https://example.org/report\n"
        val original = parse(source)
        val visible = MarkdownPresentationPolicy.visibleRoot(original, streaming = true)
        assertSame(original.children.first(), visible.children.first())
        assertFalse(visible.children.any { it.type == MarkdownElementTypes.ATX_2 })
    }

    private fun parse(source: String): ASTNode = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(source)
}
