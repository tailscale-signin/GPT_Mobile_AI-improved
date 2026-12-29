package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import java.math.BigDecimal
import java.math.RoundingMode

internal enum class ChartView(val label: String) {
    OVERVIEW("Overview"),
    SPOTLIGHT("Spotlight"),
    HEAD_TO_HEAD("Compare")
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
    val count: Int = PAGE_SIZE,
    val showAll: Boolean = false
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
            // Keep an off-page selection in view after a sort, or when returning from Spotlight.
            if (showAll) {
                ordered
            } else {
                val startOfPage = ordered.indexOf(first).coerceAtLeast(0) / PREVIEW_COUNT * PREVIEW_COUNT
                ordered.drop(startOfPage).take(PREVIEW_COUNT)
            }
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

    fun relativeDifference(data: AnswerDataset): BigDecimal? {
        if (first == second || !data.allowsRatio()) return null
        val a = AnswerDataset.number(data.rows[first][column]) ?: return null
        val b = AnswerDataset.number(data.rows[second][column]) ?: return null
        if (a.signum() < 0 || b.signum() <= 0) return null
        return (a - b).movePointRight(2).divide(b, 12, RoundingMode.HALF_UP).stripTrailingZeros()
    }

    companion object {
        const val PAGE_SIZE = 12
        const val PREVIEW_COUNT = 5
    }
}

internal fun AnswerDataset.chartUnit(): String = valueUnit.ifBlank { units.firstOrNull().orEmpty() }

private fun AnswerDataset.allowsRatio() = units.distinct().size <= 1 && chartUnit() != "%" && !chartUnit().startsWith("°")

internal fun AnswerDataset.chartValue(row: Int, column: Int): String = if (units.isNotEmpty()) displayedValue(row) else seriesValue(row, column)

internal fun AnswerDataset.chartContext(indices: List<Int>, measures: List<Int>): String = indices.joinToString("\n\n") { index ->
    val row = rows[index]
    val values = (listOf(0) + measures).joinToString("\n") { column ->
        val value = when {
            supportsStatisticalChart -> statisticalValue(index, column)
            column == 0 -> row.first()
            else -> chartValue(index, column)
        }
        "${columns[column]}: $value"
    }
    val status = statusAt(index)
    if (status.isBlank()) values else "$values\nData status: $status"
}

/** Derived display values and exports share a denominator. Source observations are never replaced. */
internal fun AnswerDataset.gapFromHighest(): AnswerDataset? {
    if (columns.size != 2 || type !in setOf("bars", "table", "grouped-bar", "lollipop")) return null
    if (!allowsRatio() || rowStatus.distinct().size > 1) return null
    val values = rows.mapNotNull { AnswerDataset.number(it[1]) }
    if (values.size < 2 || values.any { it.signum() < 0 }) return null
    val highest = values.maxOrNull()?.takeIf { it.signum() > 0 } ?: return null
    val leader = rows.indexOfFirst { AnswerDataset.number(it[1]) == highest }
    val gaps = rows.map { row ->
        val percent = AnswerDataset.number(row[1])?.let { value ->
            (highest - value).movePointRight(2).divide(highest, 12, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
        listOf(row.first(), percent.orEmpty())
    }
    return copy(
        version = 2,
        type = "grouped-bar",
        title = title.take(100) + " · Gap from highest",
        columns = listOf(columns.first(), "Gap below highest " + columns[1].take(62)),
        rows = gaps,
        units = emptyList(),
        valueUnit = "%",
        yLabel = "Gap from highest (%)",
        yMin = null,
        yMax = null,
        dataStatus = "calculated",
        rowStatus = emptyList(),
        rowSources = rowSources.map { (it + rowSources[leader]).distinct() }
    )
}

internal fun BigDecimal.chartPercent(): String {
    val rounded = setScale(2, RoundingMode.HALF_UP)
    if (signum() != 0 && rounded.signum() == 0) return if (signum() < 0) ">−0.01%" else "<0.01%"
    return rounded.toPlainString() + "%"
}

private val rankingWord = Regex("""(?i)\b(?:rank(?:s|ing|ings)?|top\s*\d+|benchmarks?|scores?|points?)\b""")

internal fun AnswerDataset.isScoreRanking(): Boolean {
    if (columns.size != 2 || type !in setOf("bars", "table", "grouped-bar", "lollipop")) return false
    if (!rankingWord.containsMatchIn("$title ${columns[1]} ${chartUnit()}")) return false
    val values = rows.map { AnswerDataset.number(it[1]) ?: return false }
    return values.size > 1 && values.zipWithNext().all { (a, b) -> a >= b }
}

// A tie gets the same rank, independent of whether the reader sorts by score or displays gaps.
internal fun AnswerDataset.scoreRank(index: Int): Int {
    val score = AnswerDataset.number(rows[index][1]) ?: return index + 1
    return rows.indexOfFirst { AnswerDataset.number(it[1])?.compareTo(score) == 0 } + 1
}

internal fun AnswerDataset.displayChartValue(row: Int, column: Int): String {
    val value = chartValue(row, column)
    val raw = rows[row][column]
    val whole = raw.substringBefore('.').removePrefix("-")
    if (whole.length < 4 || !whole.all(Char::isDigit)) return value
    val grouped = whole.reversed().chunked(3).joinToString(",").reversed()
    return value.replaceFirst(whole, grouped)
}
