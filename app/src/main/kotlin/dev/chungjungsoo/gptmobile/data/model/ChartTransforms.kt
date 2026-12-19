package dev.chungjungsoo.gptmobile.data.model

import java.math.BigDecimal
import java.math.RoundingMode

/** Display-only transformations never replace the stored observations. */
internal object ChartTransforms {
    fun relativeToFirst(data: AnswerDataset): AnswerDataset? {
        if (!data.supportsSeriesChart || data.type in setOf("stacked-bar", "stacked-area", "heatmap", "radar", "histogram", "waterfall")) return null
        val baseline = data.columns.indices.drop(1).map { column ->
            AnswerDataset.number(data.rows.first()[column])?.takeIf { it.signum() != 0 } ?: return null
        }
        val rows = data.rows.map { row ->
            listOf(row[0]) + baseline.mapIndexed { index, base ->
                AnswerDataset.number(row[index + 1])?.let {
                    ((it - base) * BigDecimal(100)).divide(base.abs(), 6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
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
