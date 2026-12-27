package dev.chungjungsoo.gptmobile.data.model

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartTransformsTest {
    private val trend = AnswerDataset(
        2,
        "line",
        "Population trend",
        listOf("Year", "Population"),
        listOf(listOf("2080", "10.28"), listOf("2085", "10.27"), listOf("2090", "10.25"), listOf("2095", "10.22"), listOf("2100", "10.19")),
        valueUnit = "billion people"
    )

    @Test fun relativeChangeNeverTurnsValidNumbersIntoMissingObservations() {
        val tiny = trend.copy(rows = listOf(listOf("A", "0.000000000001"), listOf("B", "1000000000000")))
        assertNull(ChartTransforms.relativeToFirst(tiny))
        val representable = tiny.copy(rows = listOf(tiny.rows.first(), listOf("B", "1")))
        val relative = requireNotNull(ChartTransforms.relativeToFirst(representable))
        assertTrue(relative.supportsSeriesChart)
        assertEquals("99999999999900", relative.rows.last()[1])
    }

    @Test fun irregularYearsAndDatesPreserveElapsedTimeWithoutRescalingCategories() {
        val years = trend.copy(rows = listOf(listOf("2020", "10"), listOf("2025", "11"), listOf("2040", "14")))
        val days = years.copy(rows = listOf(listOf("2020-02-28", "1"), listOf("2020-02-29", "2"), listOf("2020-03-03", "3")))
        val indices = listOf(0, 1, 2)
        for (data in listOf(years, days)) {
            val positions = ChartTransforms.xPositions(data, "line", indices)
            assertEquals(0.25f, (positions[1] - positions[0]) / (positions[2] - positions[0]), 0.00001f)
            assertEquals(0.5f, ChartTransforms.xPositions(data, "grouped-bar", indices)[1], 0.00001f)
        }
        assertEquals(0.5f, ChartTransforms.xPositions(years.copy(columns = listOf("ID", "Count")), "line", indices)[1], 0.00001f)
        assertEquals(0.5f, ChartTransforms.xPositions(years, "line", listOf(1, 0, 2))[1], 0.00001f)
    }

    @Test fun narrowLinesShowAPaddedRangeWithoutImplyingAZeroBaseline() {
        for (mode in listOf("line", "step", "sparkline")) {
            val scale = ChartTransforms.linearScale(trend, mode)
            assertEquals(AnswerBarScale(BigDecimal("10.18"), BigDecimal("10.29")), scale)
            assertFalse(ChartTransforms.includesZero(scale))
            assertTrue(ChartTransforms.scaleLabel(scale, trend.valueUnit).contains("10.18 to 10.29 billion people · zero excluded"))
            val positions = trend.rows.map { scale.position(BigDecimal(it[1])) }
            assertTrue(positions.all { it > 0f && it < 1f })
            assertTrue(positions.first() - positions.last() > .75f)
        }
    }

    @Test fun zeroBasedViewsWideOrConstantRangesAndExplicitBoundsKeepContext() {
        for (mode in listOf("grouped-bar", "area", "lollipop")) {
            assertEquals(trend.seriesScale(), ChartTransforms.linearScale(trend, mode))
        }
        val wide = trend.copy(rows = listOf(listOf("1950", "2.49")) + trend.rows)
        val flat = trend.copy(rows = trend.rows.map { listOf(it[0], "10.19") })
        val bounded = trend.copy(yMin = 9.5, yMax = 11.0)
        val negative = trend.copy(rows = trend.rows.map { listOf(it[0], "-${it[1]}") })
        assertEquals(wide.seriesScale(), ChartTransforms.linearScale(wide, "line"))
        assertEquals(flat.seriesScale(), ChartTransforms.linearScale(flat, "line"))
        assertEquals(bounded.seriesScale(), ChartTransforms.linearScale(bounded, "line"))
        assertTrue(ChartTransforms.includesZero(ChartTransforms.linearScale(bounded, "grouped-bar")))
        assertFalse(ChartTransforms.includesZero(ChartTransforms.linearScale(negative, "line")))
    }

    @Test fun summaryUsesVisibleEndpointsAndPreservesSourceUnits() {
        val summary = requireNotNull(ChartTransforms.trendSummary(trend, "line", 0, 4))
        assertEquals("Population · 2080 → 2100", summary.interval)
        assertEquals("10.28 → 10.19 billion people", summary.values)
        assertEquals("Change -0.09 billion people (-0.88%)", summary.change)
        assertTrue(summary.description.contains("from 10.28 billion people at 2080 to 10.19 billion people at 2100"))
        assertEquals("Change -0.02 billion people (-0.19%)", ChartTransforms.trendSummary(trend, "step", 1, 2)?.change)
    }

    @Test fun summaryAvoidsMissingEndpointsZeroDivisorsAndAmbiguousPercentages() {
        val gap = trend.copy(rows = listOf(listOf("A", "0"), listOf("B", ""), listOf("C", "1")))
        assertNull(ChartTransforms.trendSummary(gap, "line", 1, 2))
        assertNull(ChartTransforms.trendSummary(gap, "line", 0, 1))
        assertNull(ChartTransforms.trendSummary(gap, "line", 2, 2))
        assertNull(ChartTransforms.trendSummary(gap, "grouped-bar", 0, 2))
        assertNull(ChartTransforms.trendSummary(gap.copy(columns = listOf("Year", "A", "B")), "line", 0, 2))
        assertEquals("Change +1 billion people", ChartTransforms.trendSummary(gap, "line", 0, 2)?.change)
        assertEquals("Change +1 percentage point", ChartTransforms.trendSummary(gap.copy(valueUnit = "%"), "line", 0, 2)?.change)
        assertEquals("Change -0.09 percentage points", ChartTransforms.trendSummary(trend.copy(valueUnit = "%"), "sparkline", 0, 4)?.change)
    }
}
