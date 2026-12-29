package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartSelectionTest {
    private val data = AnswerDataset(
        2,
        "line",
        "Durations",
        listOf("Phase", "Latency", "Runtime"),
        listOf(listOf("Cold", "0", "-0.001"), listOf("Warm", "2.3", "10.10"), listOf("Hot", "", "0")),
        valueUnit = "ms"
    )

    @Test fun everyLayoutPreservesTheSelectedOriginalRowAcrossSortsAndColumnChanges() {
        val initial = ChartSelection().bounded(data)
        assertEquals(ChartView.OVERVIEW, initial.view)
        val sorted = initial.copy(order = ChartOrder.HIGH)
        assertEquals(listOf(1, 0, 2), sorted.orderedRows(data))
        val selected = sorted.select(1).copy(column = 2)
        assertEquals(listOf(1, 2, 0), selected.orderedRows(data))
        assertEquals(listOf(1, 0), selected.pair())
        ChartView.entries.forEach { view ->
            val state = selected.copy(view = view)
            assertTrue(state.first in state.visibleRows(state.orderedRows(data)))
            assertEquals("Warm", data.rows[state.first][0])
        }
    }

    @Test fun exactSignedDifferencesDoNotInventZeroForMissingValues() {
        val pair = ChartSelection(column = 2)
        assertEquals(BigDecimal("10.101"), pair.difference(data))
        assertEquals(pair.difference(data), pair.swap().difference(data))
        assertEquals(pair, pair.swap().swap())
        assertNull(ChartSelection(second = 2).difference(data))
        val single = data.copy(rows = data.rows.take(1))
        val one = pair.bounded(single)
        assertEquals(listOf(0), one.pair())
        assertNull(one.difference(single))
        val zeros = data.copy(rows = listOf(listOf("Cold", "0", "4"), listOf("Warm", "0.00", "3")))
        assertEquals(BigDecimal.ZERO, ChartSelection().difference(zeros))
    }

    @Test fun selectionIsSafeWhenRestoredAgainstShorterDataOrMovingThroughAll64Rows() {
        val large = data.copy(rows = List(64) { listOf("R$it", it.toString(), "") })
        val saved = ChartSelection(ChartView.SPOTLIGHT, first = 63, second = 62, column = 2, count = 1, start = 63)
        val restored = saved.bounded(data)
        assertEquals(listOf(2), restored.visibleRows(restored.orderedRows(data)))
        assertEquals(listOf(2, 0), restored.pair())
        for (i in large.rows.indices) {
            ChartView.entries.forEach { view ->
                val s = saved.select(i).copy(view = view, count = 12, order = ChartOrder.HIGH, column = 1).bounded(large)
                val shown = s.visibleRows(s.orderedRows(large))
                assertTrue(i in shown)
                assertTrue(shown.size in 1..12)
                assertTrue(shown.all { it in large.rows.indices })
                assertEquals(2, s.pair().size)
            }
        }
    }

    @Test fun draftUsesOnlyChosenRowsAndVisibleMeasuresWithTheirUnits() {
        assertEquals(
            "Phase: Hot\nLatency: Not available\n\nPhase: Cold\nLatency: 0 ms",
            data.chartContext(listOf(2, 0), listOf(1))
        )
        val legacy = AnswerDataset(1, "bars", "Load", listOf("Device", "Usage"), listOf(listOf("Phone", "30")), units = listOf("%"))
        assertEquals("Device: Phone\nUsage: 30%", legacy.chartContext(listOf(0), listOf(1)))
    }

    @Test fun followUpPreservesEachSelectedStatusAndFallsBackToTheDatasetStatus() {
        val mixed = data.copy(rowStatus = listOf("observed", "estimated", "projected"))
        assertEquals(
            "Phase: Hot\nRuntime: 0 ms\nData status: projected\n\nPhase: Cold\nRuntime: -0.001 ms\nData status: observed",
            mixed.chartContext(listOf(2, 0), listOf(2))
        )
        assertEquals(
            "Phase: Warm\nLatency: 2.3 ms\nData status: estimated",
            data.copy(dataStatus = "estimated").chartContext(listOf(1), listOf(1))
        )
    }

    private val scores = AnswerDataset(
        2,
        "grouped-bar",
        "Benchmark scores",
        listOf("Device", "Score"),
        listOf("10000", "9500", "9000", "8500", "8000", "7500", "7000").mapIndexed { i, n -> listOf("Model $i", n) },
        valueUnit = "points"
    )

    @Test fun overviewOpensWithFiveRowsAndKeepsAnOffPageSelectionAfterSorting() {
        val state = ChartSelection().bounded(scores)
        val order = state.orderedRows(scores)
        assertEquals((0..4).toList(), state.visibleRows(order))
        assertEquals(order, state.copy(showAll = true).visibleRows(order))
        val selected = state.select(6)
        assertEquals(listOf(5, 6), selected.visibleRows(order))
        val sorted = selected.copy(order = ChartOrder.LOW)
        assertEquals(listOf(6, 5, 4, 3, 2), sorted.visibleRows(sorted.orderedRows(scores)))
        assertEquals("10,000 points", scores.displayChartValue(0, 1))
        assertEquals("10000 points", scores.chartValue(0, 1))
    }

    @Test fun gapsUseTheHighestCompleteValueAndRetainTheEvidenceForBothOperands() {
        val input = scores.copy(
            rows = listOf(listOf("A", "9500"), listOf("B", "10000"), listOf("C", ""), listOf("D", "0")),
            rowSources = listOf(listOf(1), listOf(0), listOf(2), listOf(1))
        )
        val gaps = requireNotNull(input.gapFromHighest())
        assertEquals(listOf("5", "0", "", "100"), gaps.rows.map { it.last() })
        assertEquals("Not available", gaps.chartValue(2, 1))
        assertEquals("%", gaps.valueUnit)
        assertEquals("calculated", gaps.dataStatus)
        assertEquals(listOf(1, 0), gaps.rowSources.first())
        assertEquals("9500", input.rows.first().last())
        assertEquals("5.00%", BigDecimal("5").chartPercent())
        assertEquals("<0.01%", BigDecimal("0.002").chartPercent())
    }

    @Test fun rankingDoesNotInventOrderingOrBreakTies() {
        assertTrue(scores.isScoreRanking())
        val tie = scores.copy(rows = listOf(listOf("A", "100.0"), listOf("B", "100"), listOf("C", "10")))
        assertEquals(listOf(1, 1, 3), tie.rows.indices.map(tie::scoreRank))
        assertTrue(!scores.copy(rows = scores.rows.reversed()).isScoreRanking())
        assertTrue(!scores.copy(rows = scores.rows + listOf(listOf("D", ""))).isScoreRanking())
        assertTrue(!scores.copy(type = "line").isScoreRanking())
    }

    @Test fun relativeDifferenceUsesTheSecondPickerAsBaselineAndHandlesUndefinedRatios() {
        val pair = ChartSelection()
        assertEquals("5.26%", pair.relativeDifference(scores)?.chartPercent())
        assertEquals("-5.00%", pair.swap().relativeDifference(scores)?.chartPercent())
        val zero = scores.copy(rows = listOf(listOf("A", "10"), listOf("B", "0")))
        assertNull(pair.relativeDifference(zero))
        assertEquals("-100.00%", pair.swap().relativeDifference(zero)?.chartPercent())
        val unusable = listOf(
            scores.copy(valueUnit = "°C"),
            scores.copy(valueUnit = "%"),
            zero.copy(rows = listOf(listOf("A", "0"), listOf("B", "0"))),
            zero.copy(rows = listOf(listOf("A", "-2"), listOf("B", "3"))),
            zero.copy(rows = listOf(listOf("A", ""), listOf("B", "3")))
        )
        unusable.forEach {
            assertNull(pair.relativeDifference(it))
            assertNull(it.gapFromHighest())
        }
        assertNull(scores.copy(rowStatus = listOf("estimated") + List(6) { "projected" }).gapFromHighest())
    }
}
