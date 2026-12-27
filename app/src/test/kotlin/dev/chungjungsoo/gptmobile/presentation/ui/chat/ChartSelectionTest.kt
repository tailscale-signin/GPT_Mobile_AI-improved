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
}
