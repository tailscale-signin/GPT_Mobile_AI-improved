package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import kotlin.math.abs
import kotlin.math.roundToInt

/** All interaction is local, on bounded immutable data; no model calls or executable payloads. */
@Composable
internal fun InteractiveAnswerChart(data: AnswerDataset) {
    val modes = if (data.supportsSeriesChart && data.type in setOf("line", "area")) listOf("grouped-bar", "line", "area") else listOf("grouped-bar")
    var mode by rememberSaveable(data) { mutableStateOf(if (data.supportsSeriesChart) data.type else "grouped-bar") }
    var selected by rememberSaveable(data) { mutableIntStateOf(0) }
    var visibleMask by rememberSaveable(data) { mutableIntStateOf((1 shl (data.columns.size - 1)) - 1) }
    var expanded by rememberSaveable(data) { mutableStateOf(false) }
    var windowSize by rememberSaveable(data) { mutableIntStateOf(data.rows.size.coerceAtMost(12)) }
    var start by rememberSaveable(data) { mutableIntStateOf(0) }
    val safeStart = start.coerceIn(0, (data.rows.size - windowSize).coerceAtLeast(0))
    val indices = (safeStart until (safeStart + windowSize).coerceAtMost(data.rows.size)).toList()
    val active = (1 until data.columns.size).filter { visibleMask and (1 shl (it - 1)) != 0 }
    val scale = remember(data) { if (data.supportsSeriesChart) data.seriesScale() else data.barScale() }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val palette = if (dark) listOf(0xFF60A5FA, 0xFFA78BFA, 0xFF34D399, 0xFFFBBF24, 0xFFFB7185, 0xFF22D3EE, 0xFFF472B6)
        else listOf(0xFF1D61B7, 0xFF7043BB, 0xFF087F5B, 0xFF9A5800, 0xFFB72D54, 0xFF087C92, 0xFFAB397D)
    val colors = palette.map { Color(it) }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val foreground = MaterialTheme.colorScheme.onSurface
    val baseline = MaterialTheme.colorScheme.outline
    val selectedIndex = selected.coerceIn(indices.first(), indices.last())

    @Composable
    fun Body(full: Boolean) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                modes.forEach { option ->
                    FilterChip(selected = mode == option, onClick = { mode = option },
                        label = { Text(when (option) { "grouped-bar" -> "Bars"; "line" -> "Line"; else -> "Area" }) })
                }
                TextButton(onClick = { expanded = !full }) { Text(if (full) "Close" else "Fullscreen") }
            }
            Text("Scale: ${scale.minimum.toPlainString()} to ${scale.maximum.toPlainString()}" +
                if (data.valueUnit.isBlank()) "" else " ${data.valueUnit}", style = MaterialTheme.typography.labelSmall)
            Canvas(Modifier.fillMaxWidth().height(if (full) 300.dp else 190.dp)
                .semantics { contentDescription = "Interactive ${mode} chart. Drag horizontally or use the observation slider and series controls for exact values." }
                .pointerInput(indices, mode) {
                    detectTapGestures { touch ->
                        val fraction = (touch.x / size.width).coerceIn(0f, 0.99999f)
                        val local = if (mode == "grouped-bar") (fraction * indices.size).toInt()
                            else ((fraction * indices.size) - 0.5f).roundToInt()
                        selected = indices[local.coerceIn(indices.indices)]
                    }
                }
                .pointerInput(indices) {
                    detectHorizontalDragGestures { change, _ ->
                        if (size.width > 0) {
                            val fraction = (change.position.x / size.width).coerceIn(0f, 0.99999f)
                            selected = indices[(fraction * indices.size).toInt().coerceIn(indices.indices)]
                            change.consume()
                        }
                    }
                }) {
                val top = 9.dp.toPx()
                val bottom = size.height - 9.dp.toPx()
                val height = (bottom - top).coerceAtLeast(1f)
                val cell = size.width / indices.size
                fun x(i: Int) = (i + 0.5f) * cell
                fun y(value: Float) = bottom - value * height
                val zero = y(scale.zero)
                for (i in 0..4) drawLine(grid, Offset(0f, y(i / 4f)), Offset(size.width, y(i / 4f)), strokeWidth = 0.7.dp.toPx())
                drawLine(baseline, Offset(0f, zero), Offset(size.width, zero), strokeWidth = 1.dp.toPx())
                val selX = x(indices.indexOf(selectedIndex))
                drawLine(foreground.copy(alpha = 0.45f), Offset(selX, top), Offset(selX, bottom), strokeWidth = 1.dp.toPx())
                active.forEachIndexed { seriesIndex, column ->
                    val color = colors[column - 1]
                    val values = indices.map { AnswerDataset.number(data.rows[it][column])?.let(scale::position) }
                    if (mode == "grouped-bar") {
                        val width = cell * 0.76f / active.size
                        values.forEachIndexed { i, v ->
                            if (v != null) {
                                val end = y(v)
                                val left = x(i) - cell * 0.38f + seriesIndex * width
                                if (abs(end - zero) > 0.5f) drawRoundRect(color,
                                    topLeft = Offset(left, minOf(zero, end)),
                                    size = Size(width * 0.88f, abs(end - zero)), cornerRadius = CornerRadius(2.dp.toPx()))
                                else drawLine(color, Offset(left, zero), Offset(left + width * 0.88f, zero), strokeWidth = 2.dp.toPx())
                            }
                        }
                    } else {
                        var previous: Offset? = null
                        values.forEachIndexed { i, v ->
                            if (v == null) previous = null
                            else {
                                val point = Offset(x(i), y(v))
                                previous?.let { last ->
                                    if (mode == "area") {
                                        val path = Path().apply {
                                            moveTo(last.x, zero); lineTo(last.x, last.y); lineTo(point.x, point.y); lineTo(point.x, zero); close()
                                        }
                                        drawPath(path, brush = Brush.verticalGradient(listOf(color.copy(alpha = 0.27f), color.copy(alpha = 0.05f)), startY = top, endY = bottom))
                                    }
                                    drawLine(color, last, point, strokeWidth = 2.4.dp.toPx())
                                }
                                drawCircle(color, if (indices[i] == selectedIndex) 5.dp.toPx() else 2.5.dp.toPx(), point)
                                previous = point
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(data.rows[indices.first()][0], modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, maxLines = 2)
                if (indices.size > 1) Text(data.rows[indices.last()][0], modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, maxLines = 2)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (1 until data.columns.size).forEach { column ->
                    val bit = 1 shl (column - 1)
                    FilterChip(selected = column in active, onClick = {
                        if (column !in active || active.size > 1) visibleMask = visibleMask xor bit
                    }, label = { Text(data.columns[column], color = colors[column - 1]) })
                }
            }
            if (indices.size > 1) Slider(value = selectedIndex.toFloat(), onValueChange = { selected = it.roundToInt() },
                valueRange = indices.first().toFloat()..indices.last().toFloat(), steps = (indices.size - 2).coerceAtLeast(0),
                modifier = Modifier.semantics { contentDescription = "Select observation" })
            if (data.rows.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { windowSize = (windowSize / 2).coerceAtLeast(1) }, enabled = windowSize > 1) { Text("Zoom in") }
                    TextButton(onClick = { windowSize = (windowSize * 2).coerceAtMost(data.rows.size) }, enabled = windowSize < data.rows.size) { Text("Zoom out") }
                    TextButton(onClick = { start = (safeStart - windowSize).coerceAtLeast(0) }, enabled = safeStart > 0) { Text("Previous") }
                    TextButton(onClick = { start = (safeStart + windowSize).coerceAtMost(data.rows.size - windowSize) }, enabled = indices.last() < data.rows.lastIndex) { Text("Next") }
                    TextButton(onClick = {
                        windowSize = data.rows.size.coerceAtMost(12)
                        start = 0
                        selected = 0
                        visibleMask = (1 shl (data.columns.size - 1)) - 1
                        mode = if (data.supportsSeriesChart) data.type else "grouped-bar"
                    }) { Text("Reset view") }
                }
            }
            Text(data.rows[selectedIndex][0], style = MaterialTheme.typography.titleSmall)
            active.forEach { column ->
                val value = if (data.supportsSeriesChart) data.seriesValue(selectedIndex, column) else data.displayedValue(selectedIndex)
                Text("${data.columns[column]}: $value", style = MaterialTheme.typography.bodyMedium, color = colors[column - 1])
            }
            if (mode != "grouped-bar" && selectedIndex > 0) {
                active.forEach { column ->
                    val previous = AnswerDataset.number(data.rows[selectedIndex - 1][column])
                    val current = AnswerDataset.number(data.rows[selectedIndex][column])
                    if (previous != null && current != null) {
                        val change = current.subtract(previous).stripTrailingZeros().toPlainString()
                        Text("${data.columns[column]} change from ${data.rows[selectedIndex - 1][0]}: $change", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            DatasetRowNote(data, selectedIndex)
        }
    }
    Body(false)
    if (expanded) Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                Text(data.title, style = MaterialTheme.typography.titleLarge)
                Body(true)
            }
        }
    }
}
