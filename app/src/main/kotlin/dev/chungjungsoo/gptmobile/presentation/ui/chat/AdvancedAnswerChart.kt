package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.VisualPreferences
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Matrix, radial and cumulative views use the same validated observations as the table. */
@Composable
internal fun AdvancedAnswerChart(data: AnswerDataset) {
    val store = chartPreferences()
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val colors = ChartAppearance.colors(store.getString("theme", "Adaptive").orEmpty(), dark)
    val values = remember(data) { data.rows.map { row -> row.drop(1).map { AnswerDataset.number(it)?.toDouble() } } }
    var selected by rememberSaveable(data) { mutableIntStateOf(0) }
    val columns = data.columns.size - 1
    val count = data.rows.size
    val max = values.flatten().filterNotNull().maxOfOrNull { kotlin.math.abs(it) }?.coerceAtLeast(1e-12) ?: 1.0
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (data.type == "heatmap") {
            Text("Darker cells represent lower values; tap a cell for its value.", style = MaterialTheme.typography.labelSmall)
            val all = values.flatten().filterNotNull()
            val low = all.minOrNull() ?: 0.0
            val high = all.maxOrNull() ?: 0.0
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                Row {
                    Text("Category", Modifier.width(110.dp).padding(4.dp))
                    data.columns.drop(1).forEach { Text(it, Modifier.width(90.dp).padding(4.dp).then(rememberAnswerTextSweep()), style = MaterialTheme.typography.labelSmall) }
                }
                data.rows.forEachIndexed { row, cells ->
                    Row {
                        Text(cells[0], Modifier.width(110.dp).padding(4.dp).then(rememberAnswerTextSweep()), style = MaterialTheme.typography.labelSmall)
                        values[row].forEachIndexed { col, value ->
                            val fraction = if (value == null || high == low) 0f else ((value - low) / (high - low)).toFloat().coerceIn(0f, 1f)
                            Canvas(
                                Modifier.width(90.dp).height(36.dp).semantics {
                                    contentDescription = "${cells[0]}, ${data.columns[col + 1]}: ${cells[col + 1].ifBlank { "Not available" }}"
                                }.pointerInput(row, col) { detectTapGestures { selected = row * columns + col } }
                            ) {
                                drawRect(if (value == null) Color.Gray.copy(alpha = .2f) else colors[0].copy(alpha = .15f + .8f * fraction))
                                if (selected == row * columns + col) drawRect(Color.White.copy(alpha = .45f), size = Size(size.width, 2.dp.toPx()))
                            }
                        }
                    }
                }
            }
            val row = (selected / columns).coerceIn(0, count - 1)
            val col = selected % columns + 1
            Text("${data.rows[row][0]} · ${data.columns[col]}: ${data.seriesValue(row, col)}", rememberAnswerTextSweep())
        } else {
            val totals = remember(values) {
                var running = 0.0
                values.map { row ->
                    val before = running
                    val after = row[0]?.let {
                        running += it
                        running
                    }
                    before to after
                }
            }
            val low = if (data.type == "waterfall") minOf(0.0, totals.flatMap { listOfNotNull(it.first, it.second) }.minOrNull() ?: 0.0) else 0.0
            val high = if (data.type == "waterfall") maxOf(0.0, totals.flatMap { listOfNotNull(it.first, it.second) }.maxOrNull() ?: 0.0) else max
            Canvas(
                Modifier.fillMaxWidth().height(if (data.type == "radar") 240.dp else 190.dp)
                    .semantics { contentDescription = "${data.type} chart. Use observation controls for exact values." }
                    .pointerInput(data) {
                        if (VisualPreferences.enabled(store, "gestures") && data.type != "radar") {
                            detectTapGestures {
                                selected = (it.x / size.width * count).toInt().coerceIn(0, count - 1)
                            }
                        }
                    }
            ) {
                if (data.type == "radar") {
                    val center = Offset(size.width / 2, size.height / 2)
                    val radius = minOf(size.width, size.height) * .42f
                    fun point(i: Int, r: Float): Offset {
                        val angle = 2 * PI * i / count - PI / 2
                        return center + Offset(cos(angle).toFloat() * r, sin(angle).toFloat() * r)
                    }
                    for (i in 0 until count) drawLine(Color.Gray, center, point(i, radius))
                    for (level in 1..4) drawCircle(Color.Gray.copy(alpha = .25f), radius * level / 4, center, style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
                    for (col in 0 until columns) {
                        if (values.any { it[col] == null }) continue
                        val path = Path()
                        for (i in 0 until count) {
                            val p = point(i, ((values[i][col] ?: 0.0) / max * radius).toFloat())
                            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                        }
                        path.close()
                        drawPath(path, colors[col].copy(alpha = .15f))
                        drawPath(path, colors[col], style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                    }
                } else {
                    val span = (high - low).coerceAtLeast(1e-12)
                    fun y(v: Double) = size.height - ((v - low) / span * size.height).toFloat()
                    val cell = size.width / count
                    drawLine(Color.Gray, Offset(0f, y(0.0)), Offset(size.width, y(0.0)))
                    values.forEachIndexed { i, row ->
                        val value = row[0]
                        if (value != null) {
                            val before = if (data.type == "waterfall") totals[i].first else 0.0
                            val after = if (data.type == "waterfall") requireNotNull(totals[i].second) else value
                            val a = y(before)
                            val b = y(after)
                            drawRect(
                                colors[if (after < before) 4 else 0],
                                Offset(i * cell + cell * .08f, minOf(a, b)),
                                Size(cell * .84f, kotlin.math.abs(a - b))
                            )
                        }
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { selected = (selected - 1).coerceAtLeast(0) }, enabled = selected > 0) { Text("Previous") }
                TextButton(onClick = { selected = (selected + 1).coerceAtMost(count - 1) }, enabled = selected < count - 1) { Text("Next") }
            }
            Text(data.rows[selected][0], rememberAnswerTextSweep(), style = MaterialTheme.typography.titleSmall)
            for (col in 1..columns) Text("${data.columns[col]}: ${data.seriesValue(selected, col)}", rememberAnswerTextSweep())
            AskAboutChartPoint(data, selected)
            DatasetRowNote(data, selected)
        }
    }
}
