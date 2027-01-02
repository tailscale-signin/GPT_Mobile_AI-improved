package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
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

    @Test fun comparisonsFavorDescriptiveColumnsAndLineUpQuantitiesWithoutCountingLinkTargets() {
        val rows = listOf(
            listOf("Model", "Latency", "Change"),
            listOf("Long descriptive model name", "[**1.2 s**](https://example.org/" + "report/".repeat(80) + ")", "−12.5%"),
            listOf("Small", "980 ms", "—")
        )
        val columns = MarkdownPresentationPolicy.comparisonColumns(rows, rows.map { it.size })
        assertEquals(listOf(false, true, true), columns.map { it.numeric })
        assertEquals(listOf(2f, 1f, 1f), columns.map { it.weight })
        assertTrue(MarkdownPresentationPolicy.comparisonColumns(rows, listOf(3, 3, 3, 2)).isEmpty())
        assertTrue(MarkdownPresentationPolicy.comparisonColumns(rows.dropLast(2), listOf(3)).isEmpty())
    }

    @Test fun comparisonsKeepMixedValuesAndEmptyColumnsReadable() {
        val rows = listOf(
            listOf("Product", "Cost", "Availability", "Sales"),
            listOf("Larger model with a long name", "$1,234.50", "2027-01-01", "—"),
            listOf("Mini", "€20", "In stock", "N/A")
        )
        val columns = MarkdownPresentationPolicy.comparisonColumns(rows, rows.map { it.size })
        assertEquals(listOf(false, true, false, false), columns.map { it.numeric })
        assertTrue(columns.all { it.weight in 1f..1.5f })
        assertTrue(MarkdownPresentationPolicy.comparisonColumns(List(2) { List(7) { "x" } }, listOf(7, 7)).isEmpty())
    }

    @Test fun realMarkdownProducesStackableFactAndTimelineCellsWithIntactLinkOffsets() {
        for (header in listOf("Fact | Detail", "Date | Event")) {
            val source = "| $header |\n|---|---|\n| July 24 | See the [published account](https://example.org/article). |"
            val table = parse(source).children.single()
            val rows = table.children.map { row ->
                row.children.filter { it.type == GFMTokenTypes.CELL }.map { source.substring(it.startOffset, it.endOffset) }
            }.filter { it.isNotEmpty() }
            assertEquals(source.trim().lines().size - 1, rows.size)
            assertTrue(MarkdownPresentationPolicy.stackFacts(rows, 328f, 1.25f, editorial = false))
            assertTrue(rows.last().last().contains("[published account](https://example.org/article)"))
        }
    }

    @Test fun formattedEventDatesAndSourceColumnsStackWithoutChangingMetricTables() {
        val header = listOf(" **Date:** ", "_Event_", "Source")
        val row = listOf("July 24, 2025", "Report published", "[News](https://example.org/news)")
        assertTrue(MarkdownPresentationPolicy.timelineHeader(header.first()))
        assertTrue(MarkdownPresentationPolicy.stackFacts(listOf(header, row), 340f, 1f, true))
        assertFalse(MarkdownPresentationPolicy.stackFacts(listOf(header, row), 760f, 1f, false))
        assertFalse(MarkdownPresentationPolicy.stackFacts(listOf(listOf("Date", "Price", "Source"), row), 340f, 1f, true))
    }

    @Test fun narrativeFactsAreDetectedWithoutEnglishHeadersOrCountingLongUrlsAsProse() {
        val translated = listOf(listOf("Fait", "Précisions"), listOf("Rapport", "Le rapport publié présente les conclusions de cette enquête avec les observations recueillies et les sources consultées pendant son déroulement."))
        assertTrue(MarkdownPresentationPolicy.stackFacts(translated, 340f, 1f, editorial = false))
        val linkedNumber = listOf(listOf("Item", "Result"), listOf("Small", "[1.2 s](https://example.org/" + "report/".repeat(60) + ")"))
        assertFalse(MarkdownPresentationPolicy.stackFacts(linkedNumber, 340f, 1f, editorial = false))
        assertFalse(MarkdownPresentationPolicy.stackFacts(facts + listOf(listOf("Incomplete")), 340f, 1f, editorial = false))
        assertFalse(MarkdownPresentationPolicy.stackFacts(facts, Float.NaN, 1f, editorial = false))
    }

    @Test fun commonHeadingsAndLocalizedTimelinesStackOnPhonesWithoutChangingComparisons() {
        for ((date, event, credit) in listOf(
            Triple("**Date / Time**", "Key event", "Reference"),
            Triple("Date", "Événement", "Source"),
            Triple("Fecha", "Evento", "Fuente"),
            Triple("Data", "Acontecimento", "Fonte"),
            Triple("日付", "出来事", "出典")
        )) {
            val rows = listOf(listOf(date, event, credit), listOf("2026", "A", "B"))
            assertTrue(date, MarkdownPresentationPolicy.timelineHeader(date))
            assertTrue(date, MarkdownPresentationPolicy.stackFacts(rows, 320f, 1.2f, editorial = false))
            assertFalse(date, MarkdownPresentationPolicy.stackFacts(rows, 800f, 1f, editorial = false))
        }
        val short = listOf("Age", "71")
        assertTrue(MarkdownPresentationPolicy.stackFacts(listOf(listOf("Key", "Value"), short), 320f, 1f, false))
        val dense = listOf("概要", "発表された報告書には調査の経緯や確認された事実に関する詳しい説明が記載されており、追加の資料も公開されています。")
        assertTrue(MarkdownPresentationPolicy.stackFacts(listOf(listOf("主題", "概要"), dense), 320f, 1f, false))
        assertFalse(MarkdownPresentationPolicy.stackFacts(listOf(listOf("Product", "Summary"), dense), 320f, 1f, true))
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
