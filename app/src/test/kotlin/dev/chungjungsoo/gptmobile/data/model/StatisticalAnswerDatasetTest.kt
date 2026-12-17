package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatisticalAnswerDatasetTest {
    private val scatter = AnswerDataset(2, "scatter", "Pair observations", listOf("Time", "Distance"),
        listOf(listOf("1", "4"), listOf("1", "9"), listOf("3", "2")), xUnit = "s", valueUnit = "m")
    private val interval = AnswerDataset(2, "interval", "Reported estimates", listOf("Group", "Estimate", "Lower", "Upper"),
        listOf(listOf("A", "5", "3", "7"), listOf("B", "-2", "-4", "0")), valueUnit = "%", intervalLabel = "Reported 95% CI")

    @Test fun scatterPreservesRepeatedXAndIndependentUnits() {
        assertEquals(scatter, AnswerDataset.parse(Json.encodeToString(scatter)))
        assertEquals("1 s", scatter.statisticalValue(0, 0))
        assertEquals("4 m", scatter.statisticalValue(0, 1))
        assertTrue(scatter.markdown().contains("Time (s)"))
        assertNull(AnswerDataset.parse(Json.encodeToString(scatter.copy(rows = listOf(listOf("1", ""))))))
    }

    @Test fun intervalsRequireOrderedBoundsAndExplicitDescription() {
        assertEquals(interval, AnswerDataset.parse(Json.encodeToString(interval)))
        assertTrue(interval.markdown().contains("Reported 95% CI"))
        listOf(interval.copy(intervalLabel = ""), interval.copy(rows = listOf(listOf("A", "5", "6", "7"))),
            interval.copy(rows = listOf(listOf("A", "5", "", "7")))).forEach {
            assertNull(AnswerDataset.parse(Json.encodeToString(it)))
        }
    }

    @Test fun constantAxisUsesFiniteCenteredScale() {
        val scale = scatter.statisticalScale(listOf(0))
        assertEquals(0f, scale.position(AnswerDataset.number("1")!!), 0.00001f)
        val constant = scatter.copy(rows = listOf(listOf("1", "4"))).statisticalScale(listOf(0))
        assertEquals(0.5f, constant.position(AnswerDataset.number("1")!!), 0.00001f)
    }
}
