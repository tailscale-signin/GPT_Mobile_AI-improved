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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.VisualPreferences
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Five-number summaries, reported intervals and paired observations with size. */
@Composable
internal fun SpecializedAnswerChart(data: AnswerDataset) {
    val store = chartPreferences()
    val values = remember(data) { data.rows.map { row -> row.map { AnswerDataset.number(it)?.toDouble() } } }
    var selected by rememberSaveable(data) { mutableIntStateOf(0) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val palette = ChartAppearance.colors(store.getString("theme", "Adaptive").orEmpty(), dark)
    val bubble = data.type == "bubble"
    val forest = data.type == "forest"
    val xScale = remember(data) {
        data.statisticalScale(
            if (bubble) {
                listOf(0)
            } else if (forest) {
                listOf(1, 2, 3)
            } else {
                (1..5).toList()
            }
        )
    }
    val yScale = remember(data) { if (bubble) data.statisticalScale(listOf(1)) else null }
    val maxSize = if (bubble) values.maxOf { requireNotNull(it[2]) } else 1.0
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (forest) Text(data.intervalLabel, rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium)
        Canvas(
            Modifier.fillMaxWidth().height(220.dp)
                .semantics { contentDescription = "${data.type} plot. Select a row with the observation slider." }
                .pointerInput(data) {
                    if (VisualPreferences.enabled(store, "gestures")) {
                        detectTapGestures { tap ->
                            selected = if (bubble) {
                                values.indices.minByOrNull { index ->
                                    val x = xScale.position(requireNotNull(AnswerDataset.number(data.rows[index][0]))) * size.width
                                    val y = (1f - requireNotNull(yScale).position(requireNotNull(AnswerDataset.number(data.rows[index][1])))) * size.height
                                    val dx = x - tap.x
                                    val dy = y - tap.y
                                    dx * dx + dy * dy
                                } ?: 0
                            } else {
                                (tap.y / size.height * values.size).toInt().coerceIn(values.indices)
                            }
                        }
                    }
                }
        ) {
            fun x(value: String) = xScale.position(requireNotNull(AnswerDataset.number(value))) * size.width
            if (bubble) {
                values.forEachIndexed { i, row ->
                    val px = x(data.rows[i][0])
                    val py = (1f - requireNotNull(yScale).position(requireNotNull(AnswerDataset.number(data.rows[i][1])))) * size.height
                    val radius = (4 + 12 * sqrt(requireNotNull(row[2]) / maxSize)).dp.toPx()
                    drawCircle(if (i == selected) palette[4] else palette[0], radius, Offset(px.coerceIn(radius, size.width - radius), py.coerceIn(radius, size.height - radius)))
                }
            } else {
                val cell = size.height / values.size
                values.forEachIndexed { i, _ ->
                    val row = data.rows[i]
                    val y = cell * (i + .5f)
                    val color = if (i == selected) palette[4] else palette[0]
                    if (forest) {
                        drawLine(color, Offset(x(row[2]), y), Offset(x(row[3]), y), 2.dp.toPx())
                        drawCircle(color, 4.dp.toPx(), Offset(x(row[1]), y))
                    } else {
                        drawLine(color, Offset(x(row[1]), y), Offset(x(row[5]), y), 1.5.dp.toPx())
                        drawRect(color.copy(alpha = .5f), Offset(x(row[2]), y - cell * .3f), Size((x(row[4]) - x(row[2])).coerceAtLeast(0f), cell * .6f))
                        drawLine(color, Offset(x(row[3]), y - cell * .3f), Offset(x(row[3]), y + cell * .3f), 2.dp.toPx())
                    }
                }
            }
        }
        if (values.size > 1) Slider(selected.toFloat(), { selected = it.roundToInt() }, valueRange = 0f..values.lastIndex.toFloat(), steps = (values.size - 2).coerceAtLeast(0))
        Text("Observation ${selected + 1} of ${values.size}", rememberAnswerTextSweep(), style = MaterialTheme.typography.titleSmall)
        data.columns.forEachIndexed { index, label -> Text("$label: ${data.rows[selected][index]}", rememberAnswerTextSweep()) }
        AskAboutChartPoint(data, selected)
        DatasetRowNote(data, selected)
    }
}
