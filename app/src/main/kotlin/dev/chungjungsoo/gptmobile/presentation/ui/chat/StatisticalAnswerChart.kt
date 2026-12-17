package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import kotlin.math.roundToInt

/** Numeric scatter axes and source-reported intervals; no imputed points or fitted lines. */
@Composable
internal fun StatisticalAnswerChart(data: AnswerDataset) {
    val scatter = data.type == "scatter"
    val xScale = remember(data) { if (scatter) data.statisticalScale(listOf(0)) else null }
    val yScale = remember(data) { data.statisticalScale(if (scatter) listOf(1) else listOf(1, 2, 3)) }
    val points = remember(data, xScale, yScale) {
        data.rows.mapIndexed { index, row ->
            val x = if (scatter) requireNotNull(xScale).position(requireNotNull(AnswerDataset.number(row[0])))
            else (index + 0.5f) / data.rows.size
            Offset(x, 1f - yScale.position(requireNotNull(AnswerDataset.number(row[1]))))
        }
    }
    var selected by rememberSaveable(data) { mutableIntStateOf(0) }
    val index = selected.coerceIn(data.rows.indices)
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val color = if (dark) Color(0xFFA78BFA) else Color(0xFF7043BB)
    val highlight = if (dark) Color(0xFF34D399) else Color(0xFF087F5B)
    val grid = MaterialTheme.colorScheme.outlineVariant
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!scatter) Text(data.intervalLabel, style = MaterialTheme.typography.labelMedium)
        Text("${data.columns[1]}: ${yScale.minimum.stripTrailingZeros().toPlainString()} to ${yScale.maximum.stripTrailingZeros().toPlainString()} ${data.valueUnit}".trimEnd(),
            style = MaterialTheme.typography.labelSmall)
        Canvas(Modifier.fillMaxWidth().height(210.dp)
            .semantics { contentDescription = if (scatter) "Scatter plot. Select observations with the slider." else "Interval plot. Select observations with the slider." }
            .pointerInput(points) {
                detectTapGestures { touch ->
                    val inset = 12.dp.toPx()
                    val width = (size.width - 2 * inset).coerceAtLeast(1f)
                    val height = (size.height - 2 * inset).coerceAtLeast(1f)
                    selected = points.indices.minByOrNull { i ->
                        val dx = inset + points[i].x * width - touch.x
                        val dy = inset + points[i].y * height - touch.y
                        dx * dx + if (scatter) dy * dy else 0f
                    } ?: 0
                }
            }) {
            val inset = 12.dp.toPx()
            val width = (size.width - 2 * inset).coerceAtLeast(1f)
            val height = (size.height - 2 * inset).coerceAtLeast(1f)
            fun px(x: Float) = inset + x * width
            fun py(y: Float) = inset + y * height
            for (tick in 0..4) {
                val f = tick / 4f
                drawLine(grid, Offset(px(0f), py(f)), Offset(px(1f), py(f)))
                if (scatter) drawLine(grid, Offset(px(f), py(0f)), Offset(px(f), py(1f)))
            }
            points.forEachIndexed { i, point ->
                val tint = if (i == index) highlight else color
                val x = px(point.x)
                if (!scatter) {
                    val row = data.rows[i]
                    val low = py(1f - yScale.position(requireNotNull(AnswerDataset.number(row[2]))))
                    val high = py(1f - yScale.position(requireNotNull(AnswerDataset.number(row[3]))))
                    val cap = (width / data.rows.size * 0.2f).coerceAtMost(5.dp.toPx())
                    drawLine(tint, Offset(x, low), Offset(x, high), strokeWidth = 2.dp.toPx())
                    drawLine(tint, Offset(x - cap, low), Offset(x + cap, low), strokeWidth = 1.5.dp.toPx())
                    drawLine(tint, Offset(x - cap, high), Offset(x + cap, high), strokeWidth = 1.5.dp.toPx())
                }
                drawCircle(tint, if (i == index) 5.dp.toPx() else 3.dp.toPx(), Offset(x, py(point.y)))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (scatter) requireNotNull(xScale).minimum.stripTrailingZeros().toPlainString() else data.rows.first()[0], Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, maxLines = 2)
            Text(if (scatter) requireNotNull(xScale).maximum.stripTrailingZeros().toPlainString() else data.rows.last()[0], Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, maxLines = 2)
        }
        if (scatter) Text("${data.columns[0]} ${data.xUnit}".trimEnd(), style = MaterialTheme.typography.labelSmall)
        if (data.rows.size > 1) Slider(value = index.toFloat(), onValueChange = { selected = it.roundToInt() },
            valueRange = 0f..data.rows.lastIndex.toFloat(), steps = (data.rows.size - 2).coerceAtLeast(0),
            modifier = Modifier.semantics { contentDescription = "Select statistical observation" })
        Text("Observation ${index + 1} of ${data.rows.size}", style = MaterialTheme.typography.titleSmall)
        data.columns.forEachIndexed { column, label ->
            Text("$label: ${data.statisticalValue(index, column)}", style = MaterialTheme.typography.bodyMedium)
        }
        DatasetRowNote(data, index)
    }
}
