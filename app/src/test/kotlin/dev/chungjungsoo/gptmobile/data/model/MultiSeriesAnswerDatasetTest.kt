package dev.chungjungsoo.gptmobile.data.model

import java.math.BigDecimal
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiSeriesAnswerDatasetTest {
    private val chart = AnswerDataset(
        2,
        "line",
        "Trends",
        listOf("Month", "A", "B"),
        listOf(listOf("Jan", "-2", "5"), listOf("Feb", "", "8")),
        valueUnit = "%",
        dataStatus = "illustrative"
    )

    @Test fun acceptsNewChartsAndPreservesMissingValues() {
        for (type in listOf("line", "area", "grouped-bar")) {
            val data = chart.copy(type = type)
            assertEquals(data, AnswerDataset.parse(Json.encodeToString(data)))
        }
        assertEquals("Not available", chart.seriesValue(1, 1))
        assertEquals("8%", chart.seriesValue(1, 2))
        assertEquals(BigDecimal("-2"), chart.seriesScale().minimum)
        assertEquals(BigDecimal("8"), chart.seriesScale().maximum)
        assertTrue(chart.markdown().contains("illustrative"))
        assertTrue(chart.csvWithDetails(listOf(0, 1)).contains("B (%)"))
    }

    @Test fun rejectsInvalidSeriesAndLegacyMetadata() {
        listOf(
            chart.copy(version = 1),
            chart.copy(valueUnit = "x".repeat(25)),
            chart.copy(dataStatus = "verified"),
            chart.copy(units = listOf("s", "ms")),
            chart.copy(rows = listOf(listOf("Jan", "NaN", "1"))),
            chart.copy(rows = listOf(listOf("Jan", "", "1"))),
            chart.copy(rows = listOf(listOf("Jan", "1", "2"), listOf("Jan", "3", "4")))
        ).forEach {
            assertNull(AnswerDataset.parse(Json.encodeToString(it)))
        }
    }

    @Test fun explicitGraphPromptUsesNativeGraphEvenAtSmallerCapacity() {
        val instruction = AnswerDataset.instruction("Show a graph of the results", 2048)
        assertTrue(instruction.contains("version\":2"))
        assertTrue(instruction.contains("rather than only a table"))
        assertTrue(instruction.contains("blank means unknown, never zero"))
        assertEquals("", AnswerDataset.instruction("Show results without graphs", 32768))
    }
}
