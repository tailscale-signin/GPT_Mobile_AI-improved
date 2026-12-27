package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.agent.CombinedMarkdownPaging
import dev.chungjungsoo.gptmobile.data.agent.CombinedPayload
import dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedDocumentVisualsTest {
    private val payload = """{"type":"bar","title":"Saved chart","labels":["North","South"],${" ".repeat(17000)}"values":[10,-20]}"""
    private val chart = "```json\n$payload\n```\n"

    private fun pages(text: String, size: Int = CombinedPayload.PAGE_CHARACTERS) =
        CombinedMarkdownPaging.frames(text, size).mapIndexed { index, frame ->
            val part = text.substring(frame.start, frame.end)
            CombinedDocumentBlock(index, frame.start, part, researchHash(part), emptyList(), frame.openingFence, frame.closingFence, frame.tableHeader)
        }.toList()

    @Test fun aPagedDemoMountsOnceAndAnInterruptedDemoNeverMounts() = runBlocking {
        val json = """{"version":1,"type":"nexus-ui","title":"Sound","summary":"Try this.","theme":"mint","elements":[
            {"type":"switch","id":"music","label":"Music","initial":false}],"dialogs":[]}"""
        val text = "```nexus-ui\n$json\n```\n"
        val blocks = pages(text, 100)
        assertTrue(blocks.size > 1)
        val views = blocks.map { combinedDocumentVisuals(it, blocks.size) { index -> blocks[index] } }
        assertEquals("Sound", views.mapNotNull { it.trailingDemo }.single().title)
        assertTrue(views.drop(1).all { it.skipLeading })
        val partial = pages(text.dropLast(4), 100)
        partial.forEach {
            assertEquals(CombinedDocumentVisuals(), combinedDocumentVisuals(it, partial.size) { index -> partial[index] })
        }
    }

    @Test fun realStorageBoundariesProduceOneChartEvenWhenTheLastBlockOpensFirst() = runBlocking {
        val text = "Before\n\n$chart\nAfter"
        val blocks = pages(text)
        assertTrue(blocks.size >= 3)
        val cache = CombinedDocumentPageCache { first, requested -> blocks.drop(first).take(requested) }
        val seen = mutableListOf<String>()
        blocks.reversed().forEach { block ->
            val visuals = combinedDocumentVisuals(block, blocks.size, cache::get)
            val display = block.openingFence + block.text + block.closingFence
            val tree = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(display)
            val fence = tree.children.single { it.type == MarkdownElementTypes.CODE_FENCE }
            val code = visuals.codeFor("fragment", fence.startOffset, fence.endOffset, display.length)
            if (block.sequence == 0) seen.add(requireNotNull(code)) else assertNull(code)
            assertEquals(block, cache.get(block.sequence))
        }
        assertEquals(listOf(payload), seen)
        assertEquals(listOf("North", "10"), VisualFenceAdapter.parse("json", seen.single())?.rows?.first())
        assertEquals(text, blocks.joinToString("") { it.text })
    }

    @Test fun oneBlockCanFinishAChartAndStartTheNextOneWithoutChangingAnOrdinaryFence() = runBlocking {
        val compact = payload.replace(" ".repeat(17000), " ".repeat(150))
        val fence = "~~~gptmobile-visual\r\n$compact\r\n~~~\r\n"
        val blocks = pages(fence + "```kotlin\nval answer = 42\n```\n" + fence, 210)
        val pages = blocks.map { combinedDocumentVisuals(it, blocks.size) { index -> blocks[index] } }
        assertEquals(listOf(compact, compact), pages.mapNotNull { it.trailingPayload })
        val middle = pages.single { it.skipLeading && it.trailingPayload != null }
        assertEquals("val answer = 42", middle.codeFor("val answer = 42", 50, 100, 200))
    }

    @Test fun ordinaryCodeDoesNotLoadNeighborsAndMalformedOrQuotedChartsAreNeverHidden() = runBlocking {
        val ordinary = pages("```kotlin\n" + "println(42)\n".repeat(2000) + "```")
        ordinary.forEach { assertEquals(CombinedDocumentVisuals(), combinedDocumentVisuals(it, ordinary.size) { throw AssertionError("Unexpected read") }) }
        for (text in listOf("````markdown\n$chart````", chart.dropLast(4), chart.replace("bar", "broken"))) {
            val blocks = pages(text)
            blocks.forEach { assertEquals(CombinedDocumentVisuals(), combinedDocumentVisuals(it, blocks.size) { index -> blocks[index] }) }
        }
    }

    @Test fun damagedOrOversizedNeighborsLeaveTheCurrentPageReadableAndLoadingRemainsBounded() = runBlocking {
        val blocks = pages(chart)
        assertEquals(CombinedDocumentVisuals(), combinedDocumentVisuals(blocks.first(), blocks.size) { error("Missing") })
        assertEquals(CombinedDocumentVisuals(), combinedDocumentVisuals(blocks.first(), blocks.size) { blocks[it].copy(start = 0) })
        val huge = pages(chart.replace(" ".repeat(17000), " ".repeat(90000)))
        var loads = 0
        val visuals = combinedDocumentVisuals(huge.first(), huge.size) {
            loads++
            huge[it]
        }
        assertEquals(CombinedDocumentVisuals(), visuals)
        assertTrue(loads in 1..9)
        assertThrows(CancellationException::class.java) {
            runBlocking { combinedDocumentVisuals(blocks.first(), blocks.size) { throw CancellationException() } }
        }
        Unit
    }
}
