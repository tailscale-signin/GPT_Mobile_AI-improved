package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import java.math.BigDecimal

internal enum class ChartView(val label: String) {
    OVERVIEW("Overview"),
    SPOTLIGHT("Spotlight"),
    HEAD_TO_HEAD("Head to head")
}

internal enum class ChartOrder(val label: String) {
    ORIGINAL("Original order"),
    HIGH("Highest first"),
    LOW("Lowest first")
}

/** Row IDs always address the original observations, even after a sort or pan. */
internal data class ChartSelection(
    val view: ChartView = ChartView.OVERVIEW,
    val first: Int = 0,
    val second: Int = 1,
    val column: Int = 1,
    val order: ChartOrder = ChartOrder.ORIGINAL,
    val start: Int = 0,
    val count: Int = PAGE_SIZE
) {
    fun bounded(data: AnswerDataset): ChartSelection {
        val a = first.coerceIn(data.rows.indices)
        val b = second.takeIf { it in data.rows.indices && it != a }
            ?: data.rows.indices.firstOrNull { it != a } ?: a
        val size = count.coerceIn(1, data.rows.size)
        return copy(
            first = a,
            second = b,
            column = column.coerceIn(1, data.columns.lastIndex),
            count = size,
            start = start.coerceIn(maxOf(0, a - size + 1), minOf(a, data.rows.size - size))
        )
    }

    fun select(index: Int): ChartSelection = copy(first = index, second = if (index == second) first else second)

    fun swap(): ChartSelection = copy(first = second, second = first)

    fun pair(): List<Int> = listOf(first, second).distinct()

    fun orderedRows(data: AnswerDataset): List<Int> = when (order) {
        ChartOrder.ORIGINAL -> data.rows.indices.toList()
        ChartOrder.HIGH -> data.orderedIndices(column, descending = true)
        ChartOrder.LOW -> data.orderedIndices(column, descending = false)
    }

    fun visibleRows(ordered: List<Int>): List<Int> = when (view) {
        ChartView.OVERVIEW -> {
            val offset = ordered.indexOf(first).coerceAtLeast(0) / PAGE_SIZE * PAGE_SIZE
            ordered.drop(offset).take(PAGE_SIZE)
        }
        ChartView.SPOTLIGHT -> (start until start + count).toList()
        ChartView.HEAD_TO_HEAD -> pair()
    }

    fun difference(data: AnswerDataset): BigDecimal? {
        if (first == second) return null
        val a = AnswerDataset.number(data.rows[first][column]) ?: return null
        val b = AnswerDataset.number(data.rows[second][column]) ?: return null
        return (a - b).abs().stripTrailingZeros()
    }

    companion object {
        const val PAGE_SIZE = 12
    }
}

internal fun AnswerDataset.chartUnit(): String = valueUnit.ifBlank { units.firstOrNull().orEmpty() }

internal fun AnswerDataset.chartValue(row: Int, column: Int): String = if (units.isNotEmpty()) displayedValue(row) else seriesValue(row, column)

internal fun AnswerDataset.chartContext(indices: List<Int>, measures: List<Int>): String = indices.joinToString("\n\n") { index ->
    val row = rows[index]
    (listOf(0) + measures).joinToString("\n") { column ->
        val value = when {
            supportsStatisticalChart -> statisticalValue(index, column)
            column == 0 -> row.first()
            else -> chartValue(index, column)
        }
        "${columns[column]}: $value"
    }
}
