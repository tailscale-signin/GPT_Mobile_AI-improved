package dev.chungjungsoo.gptmobile.data.model

import java.math.BigDecimal
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerVisualDataTest {
    private val data = AnswerDataset(1, "metrics", "Observed results", listOf("Measure", "Value"), listOf(listOf("Success rate", "0"), listOf("Latency", "")))

    @Test fun cardsKeepUnitsNotesSourcesAndUnknownDistinctFromZero() {
        val rich = data.copy(
            units = listOf("%", "ms"),
            notes = listOf("Observed in this capture", "No measurement recorded"),
            caption = "Captured December 6; incomplete sample",
            sources = listOf(AnswerDatasetSource("Capture", "https://example.test/capture"))
        )
        assertEquals(rich, AnswerDataset.parse(Json.encodeToString(rich)))
        assertEquals("0%", rich.displayedValue(0))
        assertEquals("Not available", rich.displayedValue(1))
        assertTrue(rich.markdown().contains("No measurement recorded"))
        assertTrue(rich.markdown().contains("https://example.test/capture"))
    }

    @Test fun signedBarsUseOneZeroBaselineAndDoNotPlotMissingValuesAsZero() {
        val bars = data.copy(type = "bars", rows = listOf(listOf("Loss", "-5"), listOf("Flat", "0"), listOf("Gain", "10"), listOf("Unknown", "")))
        assertNotNull(AnswerDataset.parse(Json.encodeToString(bars)))
        val scale = bars.barScale()
        assertEquals(1f / 3f, scale.zero, 0.0001f)
        assertEquals(0f, scale.position(BigDecimal("-5")))
        assertEquals(1f, scale.position(BigDecimal("10")))
        assertNull(AnswerDataset.number(bars.rows.last()[1]))
        assertFalse(bars.copy(units = listOf("ms", "s", "ms", "ms")).supportsBarChart)
    }

    @Test fun zeroAndLargeFiniteValuesHaveFiniteGeometry() {
        val zeros = data.copy(type = "bars", rows = listOf(listOf("A", "0"), listOf("B", "0")))
        assertEquals(0f, zeros.barScale().zero)
        assertEquals(BigDecimal.ZERO, zeros.barScale().maximum)
        val extreme = zeros.copy(rows = listOf(listOf("A", "-999999999999999999999999"), listOf("B", "999999999999999999999999")))
        assertNotNull(AnswerDataset.parse(Json.encodeToString(extreme)))
        assertEquals(0.5f, extreme.barScale().zero)
        assertNull(AnswerDataset.parse(Json.encodeToString(zeros.copy(rows = listOf(listOf("A", ""))))))
    }

    @Test fun distributionsRequireCompleteNonnegativeComparableParts() {
        val distribution = data.copy(type = "distribution", rows = listOf(listOf("Passed", "59"), listOf("Failed", "19")))
        assertNotNull(AnswerDataset.parse(Json.encodeToString(distribution)))
        for (
        invalid in listOf(
            distribution.copy(rows = listOf(listOf("A", "-1"))),
            distribution.copy(rows = listOf(listOf("A", ""))),
            distribution.copy(units = listOf("seconds", "requests"))
        )
        ) {
            assertNull(AnswerDataset.parse(Json.encodeToString(invalid)))
        }
        assertTrue(distribution.markdown().contains("relative to the listed values"))
    }

    @Test fun sortingDuplicateRowsKeepsTheirAnnotationsByIdentity() {
        val duplicate = data.copy(type = "table", rows = listOf(listOf("Same", "2"), listOf("Same", "2"), listOf("Earlier", "1")), notes = listOf("First observation", "Second observation", "Third observation"))
        val order = duplicate.orderedIndices(1, false)
        assertEquals(listOf(2, 0, 1), order)
        assertEquals(listOf("Third observation", "First observation", "Second observation"), order.map(duplicate.notes::get))
        val csv = duplicate.csvWithDetails(order)
        assertTrue(csv.indexOf("First observation") < csv.indexOf("Second observation"))
    }

    @Test fun rejectsUnsafeSourcesOversizedMetadataAndDeepJsonWithoutExecutingContent() {
        for (url in listOf("javascript:alert(1)", "http://example.test", "https://name:secret@example.test", "https://example.test/<x>", "https://example.test/\nnext")) {
            assertNull(AnswerDataset.parse(Json.encodeToString(data.copy(sources = listOf(AnswerDatasetSource("Source", url))))))
        }
        for (invalid in listOf(data.copy(units = listOf("%")), data.copy(notes = listOf("a")), data.copy(caption = "a".repeat(401)), data.copy(sources = List(5) { AnswerDatasetSource("Source", "https://example.test") }))) {
            assertNull(AnswerDataset.parse(Json.encodeToString(invalid)))
        }
        assertNull(AnswerDataset.parse("{\"rows\":" + "[".repeat(2000) + "]".repeat(2000) + "}"))
        assertNotNull(AnswerDataset.parse(Json.encodeToString(data.copy(title = "Braces { [ are text"))))
    }

    @Test fun overviewAllowsTextAndReadableExportEscapesMarkupAndCsvFormulas() {
        val overview = data.copy(type = "overview", rows = listOf(listOf("Branch", "main"), listOf("<script>", "=formula")), notes = listOf("Observed", "[not a link](javascript:bad)"))
        assertNotNull(AnswerDataset.parse(Json.encodeToString(overview)))
        assertTrue(overview.csvWithDetails(listOf(0, 1)).contains("\"'=formula\""))
        assertTrue(overview.markdown().contains("\\<script\\>"))
        assertTrue(overview.markdown().contains("\\[not a link\\]"))
    }

    @Test fun capabilityGuidanceIsBoundedRelevantAndExplicitAboutEvidence() {
        assertEquals("", AnswerDataset.instruction("Hello", 100000))
        assertEquals("", AnswerDataset.instruction("Show benchmark results", 2048))
        val instruction = AnswerDataset.instruction("Show benchmark results", 4096)
        assertTrue(instruction.contains("gptmobile-visual"))
        assertTrue(instruction.contains("blank means unknown, never zero"))
        assertTrue(instruction.contains("Never invent", ignoreCase = true))
        assertTrue(instruction.length < 1600)
        assertTrue(AnswerDataset.isVisualFence("GPT-UI"))
        assertTrue(AnswerDataset.isVisualFence("gptmobile-visual"))
        assertFalse(AnswerDataset.isVisualFence("html"))
        assertEquals("", AnswerDataset.instruction("Compare the data in plain text only", 100000))
        assertEquals("", AnswerDataset.instruction("Report the statistics without charts", 100000))
        assertEquals("", AnswerDataset.instruction("Compare results, do not include tables", 100000))
        assertTrue(AnswerDataset.instruction("Investigate why the application stopped responding yesterday", 16384).contains("retrieved evidence"))
    }

    @Test fun graphMentionsDoNotRequireGraphsForProgrammingOrExplanations() {
        for (task in listOf("Explain how graph code works", "How to plot data in Kotlin", "Fix the chart renderer", "Show chart code")) {
            assertFalse(task, AnswerDataset.requiresGraph(task))
            assertEquals(task, "", AnswerDataset.instruction(task, 2048))
        }
        for (task in listOf("Show a graph of revenue", "A bar chart of revenue", "Plot revenue by month", "Show a graph of code errors")) {
            assertTrue(task, AnswerDataset.requiresGraph(task))
            assertTrue(task, AnswerDataset.instruction(task, 2048).contains("gptmobile-visual"))
        }
    }
}
