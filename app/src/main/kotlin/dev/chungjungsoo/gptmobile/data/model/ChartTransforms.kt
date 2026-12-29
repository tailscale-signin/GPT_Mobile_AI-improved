package dev.chungjungsoo.gptmobile.data.model

import java.math.BigDecimal
import java.math.RoundingMode

/** Display-only transformations never replace the stored observations. */
internal object ChartTransforms {
    private val trendModes = setOf("line", "step", "sparkline")

    /** Ordered calendar years and ISO dates use elapsed time. Category charts keep equal cells. */
    fun xPositions(data: AnswerDataset, mode: String, indices: List<Int>): List<Float> {
        val n = indices.size
        val uniform = List(n) { (it + 0.5f) / n }
        if (n < 3 || (mode !in trendModes && mode != "area")) return uniform
        val labels = indices.map { data.rows[it][0] }
        val times = when {
            data.columns.first().equals("Year", ignoreCase = true) && labels.all { it.length == 4 && it.all(Char::isDigit) } ->
                labels.map { it.toLong() }
            labels.all { it.length == 10 && it[4] == '-' && it[7] == '-' } ->
                try {
                    labels.map { java.time.LocalDate.parse(it).toEpochDay() }
                } catch (_: java.time.format.DateTimeParseException) {
                    return uniform
                }
            else -> return uniform
        }
        if (!times.zipWithNext().all { (left, right) -> left < right }) return uniform
        val span = times.last() - times.first()
        val width = uniform.last() - uniform.first()
        return times.map { uniform.first() + width * ((it - times.first()).toDouble() / span).toFloat() }
    }

    /** Keep a stable scale when panning. Only magnify small changes on unbounded lines. */
    fun linearScale(data: AnswerDataset, mode: String): AnswerBarScale {
        if (data.version != 2) return data.barScale()
        val base = data.seriesScale()
        if (mode !in trendModes) {
            // Bars, filled areas and stems encode length from zero, even after a mode switch.
            return AnswerBarScale(minOf(base.minimum, BigDecimal.ZERO), maxOf(base.maximum, BigDecimal.ZERO))
        }
        if (data.yMin != null || data.yMax != null || data.type == "survival") return base
        val values = data.rows.flatMap { row -> row.drop(1).mapNotNull(AnswerDataset::number) }
        val low = values.minOrNull() ?: return base
        val high = values.maxOrNull() ?: return base
        val span = high - low
        if (span.signum() == 0 || span.movePointRight(1) > maxOf(low.abs(), high.abs())) return base
        // Round outwards to one significant digit of the span, leaving space beyond both ends.
        val decimals = span.scale() - span.precision() + 1
        val padding = span.movePointLeft(1)
        return AnswerBarScale((low - padding).setScale(decimals, RoundingMode.FLOOR), (high + padding).setScale(decimals, RoundingMode.CEILING))
    }

    fun includesZero(scale: AnswerBarScale) = scale.minimum.signum() <= 0 && scale.maximum.signum() >= 0

    fun scaleLabel(scale: AnswerBarScale, unit: String): String {
        fun label(value: BigDecimal) = if (value.scale() > 40) value.toString() else value.toPlainString()
        val range = "${label(scale.minimum)} to ${label(scale.maximum)}" + if (unit.isBlank()) "" else " $unit"
        return if (includesZero(scale)) "Scale: $range" else "Focused scale: $range · zero excluded"
    }

    data class TrendSummary(val interval: String, val values: String, val change: String, val description: String)

    /** Compare the two visible endpoints exactly. A missing endpoint must not silently shift the interval. */
    fun trendSummary(data: AnswerDataset, mode: String, first: Int, last: Int): TrendSummary? {
        if (mode !in trendModes || data.version != 2 || data.columns.size != 2 || last <= first) return null
        val start = data.rows.getOrNull(first) ?: return null
        val end = data.rows.getOrNull(last) ?: return null
        val a = AnswerDataset.number(start[1]) ?: return null
        val b = AnswerDataset.number(end[1]) ?: return null
        val delta = b - a
        val unit = data.valueUnit
        val values = when (unit) {
            "" -> "${start[1]} → ${end[1]}"
            "%", "°" -> "${data.seriesValue(first, 1)} → ${data.seriesValue(last, 1)}"
            else -> "${start[1]} → ${end[1]} $unit"
        }
        val change = buildString {
            append("Change ").append(signed(delta))
            if (unit == "%") {
                append(if (delta.abs().compareTo(BigDecimal.ONE) == 0) " percentage point" else " percentage points")
            } else {
                if (unit.isNotBlank()) append(" ").append(unit)
                if (a.signum() > 0 && b.signum() >= 0 && !unit.startsWith("°") && delta.signum() != 0) {
                    val percent = delta.movePointRight(2).divide(a, 2, RoundingMode.HALF_UP)
                    if (percent.signum() != 0) append(" (").append(signed(percent)).append("%)")
                }
            }
        }
        return TrendSummary(
            "${data.columns[1]} · ${start[0]} → ${end[0]}",
            values,
            change,
            "${data.columns[1]} from ${data.seriesValue(first, 1)} at ${start[0]} to ${data.seriesValue(last, 1)} at ${end[0]}. $change"
        )
    }

    private fun signed(value: BigDecimal) = (if (value.signum() > 0) "+" else "") + value.stripTrailingZeros().toPlainString()

    fun relativeToFirst(data: AnswerDataset): AnswerDataset? {
        if (!data.supportsSeriesChart || data.type in setOf("stacked-bar", "stacked-area", "heatmap", "radar", "histogram", "waterfall")) return null
        val baseline = data.columns.indices.drop(1).map { column ->
            AnswerDataset.number(data.rows.first()[column])?.takeIf { it.signum() != 0 } ?: return null
        }
        val rows = data.rows.map { row ->
            listOf(row[0]) + baseline.mapIndexed { index, base ->
                AnswerDataset.number(row[index + 1])?.let {
                    val percent = ((it - base) * BigDecimal(100)).divide(base.abs(), 6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                    // A computed percentage may exceed the chart format even when both inputs fit.
                    if (AnswerDataset.number(percent) == null) return null
                    percent
                }.orEmpty()
            }
        }
        return data.copy(
            title = "${data.title} · Change from first observation",
            rows = rows,
            valueUnit = "%",
            yLabel = "Change (%)",
            yMin = null,
            yMax = null,
            dataStatus = "calculated"
        )
    }

    fun supportsLog(data: AnswerDataset): Boolean =
        data.supportsSeriesChart &&
            data.type in setOf("line", "area", "step", "sparkline") &&
            data.rows.all { row -> row.drop(1).all { it.isBlank() || (AnswerDataset.number(it)?.signum() ?: 0) > 0 } }
}
