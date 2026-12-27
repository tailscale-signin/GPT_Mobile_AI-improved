package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.VisualPreferences
import kotlin.math.roundToInt

/** OHLC observations and target comparisons retain their original values. */
@Composable
internal fun FinancialAnswerChart(data: AnswerDataset) {
    val store = chartPreferences()
    val colors = ChartAppearance.colors(store.getString("theme", "Adaptive").orEmpty(), true)
    val scale = remember(data) { data.statisticalScale(listOf(1, 2, 3, 4)) }
    val points = remember(data) { data.rows.map { row -> row.drop(1).map { requireNotNull(AnswerDataset.number(it)) } } }
    var selected by rememberSaveable(data) { mutableIntStateOf(0) }
    val candle = data.type == "candlestick"
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Scale: ${scale.minimum.toPlainString()} to ${scale.maximum.toPlainString()}", rememberAnswerTextSweep(), style = MaterialTheme.typography.labelSmall)
        Canvas(
            Modifier.fillMaxWidth().height(200.dp)
                .semantics { contentDescription = "${data.type} chart. Use the slider to select an observation." }
                .pointerInput(data) {
                    if (VisualPreferences.enabled(store, "gestures")) {
                        detectTapGestures { tap ->
                            selected = (if (candle) tap.x / size.width else tap.y / size.height)
                                .times(points.size).toInt().coerceIn(points.indices)
                        }
                    }
                }
        ) {
            fun y(column: Int, row: Int) = size.height * (1f - scale.position(points[row][column]))
            if (candle) {
                val cell = size.width / points.size
                points.forEachIndexed { i, point ->
                    val x = cell * (i + .5f)
                    val color = if (point[3] >= point[0]) colors[2] else colors[4]
                    drawLine(color, Offset(x, y(1, i)), Offset(x, y(2, i)), 2.dp.toPx())
                    val top = minOf(y(0, i), y(3, i))
                    val height = kotlin.math.abs(y(0, i) - y(3, i)).coerceAtLeast(1f)
                    drawRect(color, Offset(x - cell * .3f, top), Size(cell * .6f, height))
                    if (i == selected) drawLine(colors[0], Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }
            } else {
                val cell = size.height / points.size
                points.forEachIndexed { i, _ ->
                    val center = cell * (i + .5f)
                    fun x(column: Int) = size.width * scale.position(points[i][column])
                    drawRect(colors[0].copy(alpha = .2f), Offset(x(2), center - cell * .3f), Size((x(3) - x(2)).coerceAtLeast(0f), cell * .6f))
                    drawRect(colors[if (i == selected) 4 else 0], Offset(x(2), center - cell * .12f), Size((x(0) - x(2)).coerceAtLeast(0f), cell * .24f))
                    drawLine(colors[4], Offset(x(1), center - cell * .3f), Offset(x(1), center + cell * .3f), 2.dp.toPx())
                }
            }
        }
        if (points.size > 1) {
            Slider(
                selected.toFloat(),
                { selected = it.roundToInt() },
                valueRange = 0f..points.lastIndex.toFloat(),
                steps = (points.size - 2).coerceAtLeast(0)
            )
        }
        data.columns.forEachIndexed { i, label -> Text("$label: ${data.rows[selected][i]}", rememberAnswerTextSweep()) }
        AskAboutChartPoint(data, selected)
        DatasetRowNote(data, selected)
    }
}
