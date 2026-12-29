package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerBarScale
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.ChartTransforms
import dev.chungjungsoo.gptmobile.data.model.VisualPreferences
import kotlin.math.abs

@Composable
internal fun SpotlightPlot(
    data: AnswerDataset,
    mode: String,
    indices: List<Int>,
    scale: AnswerBarScale,
    colors: List<Color>,
    selectedIndex: Int,
    full: Boolean,
    logarithmic: Boolean,
    onSelect: (Int) -> Unit,
    onResize: (Int) -> Unit,
    colourByRow: Boolean = data.columns.size == 2
) {
    val active = (1 until data.columns.size).toList()
    val store = chartPreferences()
    val gestures = VisualPreferences.enabled(store, "gestures")
    val positions = remember(data, mode, indices) { ChartTransforms.xPositions(data, mode, indices) }
    fun nearest(fraction: Float): Int = indices[positions.indices.minBy { abs(positions[it] - fraction) }]
    val grid = MaterialTheme.colorScheme.onSurface.copy(alpha = .13f)
    val baseline = MaterialTheme.colorScheme.outline
    val foreground = MaterialTheme.colorScheme.onSurface
    val palette = LocalChartPalette.current
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val perItem = colourByRow && active.size == 1 && data.seriesColors.isEmpty()
    val stackScale = scale
    val select by rememberUpdatedState(onSelect)
    val resize by rememberUpdatedState(onResize)
    val latestCount by rememberUpdatedState(indices.size)
    val logValues = remember(data, logarithmic) {
        if (logarithmic) {
            data.rows.flatMap { it.drop(1).mapNotNull { cell -> AnswerDataset.number(cell) } }.map { kotlin.math.ln(it.toDouble()) }
        } else {
            emptyList()
        }
    }
    val logMin = logValues.minOrNull() ?: 0.0
    val logMax = logValues.maxOrNull() ?: 0.0
    fun position(value: java.math.BigDecimal): Float =
        if (logValues.isEmpty()) {
            scale.position(value)
        } else if (logMax == logMin) {
            .5f
        } else {
            ((kotlin.math.ln(value.toDouble()) - logMin) / (logMax - logMin)).toFloat().coerceIn(0f, 1f)
        }
    val scaleLabel = if (logValues.isEmpty()) {
        ChartTransforms.scaleLabel(scale, data.chartUnit())
    } else {
        val positives = data.rows.flatMap { it.drop(1).mapNotNull { cell -> AnswerDataset.number(cell) } }
        "Log scale: ${positives.minOrNull()?.toPlainString()} to ${positives.maxOrNull()?.toPlainString()} ${data.valueUnit}".trimEnd()
    }
    Text(scaleLabel, style = MaterialTheme.typography.labelSmall)
    if (data.yLabel.isNotBlank()) Text(data.yLabel, style = MaterialTheme.typography.labelSmall)
    Canvas(
        Modifier.fillMaxWidth().height(
            if (full) {
                300.dp
            } else if (mode == "sparkline") {
                90.dp
            } else {
                190.dp
            }
        )
            .testTag("answer_chart_plot")
            .semantics {
                contentDescription = if (VisualPreferences.enabled(store, "accessibility")) {
                    "Interactive $mode chart. Drag horizontally or use the observation arrows and series controls for exact values."
                } else {
                    "$mode chart"
                }
            }
            .pointerInput(data, gestures) {
                if (gestures && data.interaction.zoom) {
                    awaitEachGesture {
                        var accumulatedZoom = 1f
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } >= 2) {
                                val zoom = event.calculateZoom()
                                accumulatedZoom *= zoom
                                if (accumulatedZoom >= 1.5f) {
                                    resize((latestCount / 2).coerceAtLeast(1))
                                    accumulatedZoom = 1f
                                } else if (accumulatedZoom <= 0.67f) {
                                    resize((latestCount * 2).coerceAtMost(data.rows.size))
                                    accumulatedZoom = 1f
                                }
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
            }
            .pointerInput(data, gestures, indices, positions) {
                if (gestures && data.interaction.tooltip) {
                    detectTapGestures { touch ->
                        if (size.width <= 0) return@detectTapGestures
                        select(nearest(touch.x / size.width))
                    }
                }
            }
            .pointerInput(data, gestures, indices, positions) {
                if (gestures && data.interaction.tooltip) {
                    detectHorizontalDragGestures { change, _ ->
                        if (size.width > 0) {
                            select(nearest(change.position.x / size.width))
                            change.consume()
                        }
                    }
                }
            }
    ) {
        val projection = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
        val top = 9.dp.toPx()
        val bottom = size.height - 9.dp.toPx()
        val height = (bottom - top).coerceAtLeast(1f)
        val cell = size.width / indices.size
        fun x(i: Int) = positions[i] * size.width
        fun y(value: Float) = bottom - value * height
        val zero = y(if (logValues.isEmpty()) scale.zero else 0f)
        for (i in 0..4) drawLine(grid, Offset(0f, y(i / 4f)), Offset(size.width, y(i / 4f)), strokeWidth = 0.7.dp.toPx())
        if (logValues.isEmpty() && ChartTransforms.includesZero(scale)) {
            drawLine(baseline, Offset(0f, zero), Offset(size.width, zero), strokeWidth = 1.dp.toPx())
        }
        val selX = x(indices.indexOf(selectedIndex))
        drawLine(foreground.copy(alpha = 0.45f), Offset(selX, top), Offset(selX, bottom), strokeWidth = 1.dp.toPx())
        active.forEachIndexed { seriesIndex, column ->
            val color = colors[column - 1]
            val values = indices.map { AnswerDataset.number(data.rows[it][column])?.let(::position) }
            if (mode == "stacked-bar" || mode == "stacked-area") {
                var previousTop: Offset? = null
                var previousBottom: Offset? = null
                indices.forEachIndexed { i, row ->
                    val value = AnswerDataset.number(data.rows[row][column])
                    val lower = active.take(seriesIndex).mapNotNull { AnswerDataset.number(data.rows[row][it]) }
                    // Unknown components invalidate the stack at this observation.
                    val known = lower.size == seriesIndex && value != null
                    if (!known) {
                        previousTop = null
                        previousBottom = null
                    } else {
                        val lo = lower.fold(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
                        val hi = lo + requireNotNull(value)
                        val bottomPoint = Offset(x(i), y(stackScale.position(lo)))
                        val topPoint = Offset(x(i), y(stackScale.position(hi)))
                        if (mode == "stacked-bar") {
                            drawRect(color, Offset(x(i) - cell * 0.35f, topPoint.y), Size(cell * 0.7f, (bottomPoint.y - topPoint.y).coerceAtLeast(0f)))
                        } else {
                            val pt = previousTop
                            val pb = previousBottom
                            if (pt != null && pb != null) {
                                val path = Path().apply {
                                    moveTo(pt.x, pt.y)
                                    lineTo(topPoint.x, topPoint.y)
                                    lineTo(bottomPoint.x, bottomPoint.y)
                                    lineTo(pb.x, pb.y)
                                    close()
                                }
                                drawPath(path, color.copy(alpha = 0.65f))
                            }
                            previousTop = topPoint
                            previousBottom = bottomPoint
                        }
                    }
                }
            } else if (mode == "grouped-bar") {
                val width = cell * 0.76f / active.size
                values.forEachIndexed { i, v ->
                    if (v != null) {
                        val end = y(v)
                        val left = x(i) - cell * 0.38f + seriesIndex * width
                        val gradient = if (perItem) palette.colors(indices[i], dark) else listOf(color, color)
                        if (abs(end - zero) > 0.5f) {
                            drawRoundRect(
                                brush = Brush.verticalGradient(gradient, startY = minOf(zero, end), endY = maxOf(zero, end)),
                                topLeft = Offset(left, minOf(zero, end)),
                                size = Size(width * 0.88f, abs(end - zero)),
                                cornerRadius = CornerRadius(2.dp.toPx())
                            )
                        } else {
                            drawLine(gradient.first(), Offset(left, zero), Offset(left + width * 0.88f, zero), strokeWidth = 2.dp.toPx())
                        }
                    }
                }
            } else {
                var previous: Offset? = null
                values.forEachIndexed { i, v ->
                    if (v == null) {
                        previous = null
                    } else {
                        val centerX = if (mode == "lollipop") x(i) + (seriesIndex - (active.size - 1) / 2f) * cell * .75f / active.size else x(i)
                        val point = Offset(centerX, y(v))
                        if (mode != "lollipop") {
                            previous?.let { last ->
                                val dash = projection.takeIf { data.isProjected(indices[i]) || data.isProjected(indices[i - 1]) }
                                if (mode == "area" && dash == null) {
                                    val path = Path().apply {
                                        moveTo(last.x, zero)
                                        lineTo(last.x, last.y)
                                        lineTo(point.x, point.y)
                                        lineTo(point.x, zero)
                                        close()
                                    }
                                    drawPath(path, brush = Brush.verticalGradient(listOf(color.copy(alpha = 0.27f), color.copy(alpha = 0.05f)), startY = top, endY = bottom))
                                }
                                if (mode == "step") {
                                    val corner = Offset(point.x, last.y)
                                    drawLine(color, last, corner, strokeWidth = 2.4.dp.toPx(), pathEffect = dash)
                                    drawLine(color, corner, point, strokeWidth = 2.4.dp.toPx(), pathEffect = dash)
                                } else {
                                    drawLine(color, last, point, strokeWidth = 2.4.dp.toPx(), pathEffect = dash)
                                }
                            }
                        }
                        val chosen = indices[i] == selectedIndex
                        val mark = if (mode == "lollipop" && perItem) palette.colors(indices[i], dark).last() else color
                        val radius = if (mode == "lollipop") minOf(4.dp.toPx(), cell * .32f / active.size) else 2.5.dp.toPx()
                        if (mode == "lollipop") drawLine(mark, Offset(point.x, zero), point, strokeWidth = minOf(radius, 3.dp.toPx()))
                        if (chosen) drawCircle(mark.copy(alpha = .20f), radius + 5.dp.toPx(), point)
                        drawCircle(mark, if (chosen) radius + 1.5.dp.toPx() else radius, point)
                        previous = point
                    }
                }
            }
        }
    }

    if (mode in setOf("line", "area", "step", "sparkline") &&
        indices.zipWithNext().any { (a, b) ->
            (data.isProjected(a) || data.isProjected(b)) && active.any { data.rows[a][it].isNotBlank() && data.rows[b][it].isNotBlank() }
        }
    ) {
        Text("Dashed line · Projected values", style = MaterialTheme.typography.labelSmall)
    }
    if (data.xLabel.isNotBlank()) Text(data.xLabel, style = MaterialTheme.typography.labelSmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(data.rows[indices.first()][0], Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
        if (indices.size > 1) Text(data.rows[indices.last()][0], Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End)
    }
}
