package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.ChartTransforms
import dev.chungjungsoo.gptmobile.data.model.VisualPreferences
import kotlin.math.abs
import kotlin.math.roundToInt

/** All interaction is local, on bounded immutable data; no model calls or executable payloads. */
@Composable
internal fun InteractiveAnswerChart(original: AnswerDataset) {
    var relative by rememberSaveable(original) { mutableStateOf(false) }
    var logarithmic by rememberSaveable(original) { mutableStateOf(false) }
    val relativeData = remember(original) { ChartTransforms.relativeToFirst(original) }
    val data = if (relative) relativeData ?: original else original
    val store = chartPreferences()
    val haptics = LocalHapticFeedback.current
    val modes = if (!data.supportsSeriesChart) {
        listOf("grouped-bar")
    } else if (data.type !in setOf("stacked-bar", "stacked-area")) {
        listOf("grouped-bar", "line", "area", "step", "lollipop", "sparkline")
    } else {
        listOf(data.type)
    }

    var mode by rememberSaveable(data) {
        mutableStateOf(
            if (data.type == "survival") {
                "step"
            } else if (data.supportsSeriesChart) {
                data.type
            } else {
                "grouped-bar"
            }
        )
    }
    var selected by rememberSaveable(data) { mutableIntStateOf(0) }
    var visibleMask by rememberSaveable(data) { mutableIntStateOf((1 shl (data.columns.size - 1)) - 1) }
    var expanded by rememberSaveable(data) { mutableStateOf(false) }
    var windowSize by rememberSaveable(data) { mutableIntStateOf(data.rows.size.coerceAtMost(12)) }
    var start by rememberSaveable(data) { mutableIntStateOf(0) }
    val preferenceKey = remember(data) {
        val identity = data.datasetId.ifBlank { data.title + data.columns + data.rows }
        java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    val rememberView = VisualPreferences.enabled(store, "remember")
    LaunchedEffect(preferenceKey, rememberView) {
        if (rememberView) {
            val savedMode = store.getString("mode:$preferenceKey", null)
            if (savedMode in modes) mode = requireNotNull(savedMode)
            visibleMask = store.getInt("mask:$preferenceKey", visibleMask).takeIf {
                it > 0 && it < (1 shl (data.columns.size - 1))
            } ?: visibleMask
        }
    }
    LaunchedEffect(preferenceKey, rememberView, mode, visibleMask) {
        if (rememberView) {
            // Bound the local preference store as charts accumulate.
            val editor = store.edit()
            val keys = store.all.keys.filter { it.startsWith("mode:") }
            if (keys.size >= 100 && "mode:$preferenceKey" !in keys) {
                val oldest = keys.first().substringAfter(':')
                editor.remove("mode:$oldest").remove("mask:$oldest")
            }
            editor.putString("mode:$preferenceKey", mode).putInt("mask:$preferenceKey", visibleMask).apply()
        }
    }
    val safeStart = start.coerceIn(0, (data.rows.size - windowSize).coerceAtLeast(0))
    val indices = (safeStart until (safeStart + windowSize).coerceAtMost(data.rows.size)).toList()
    val active = (1 until data.columns.size).filter { visibleMask and (1 shl (it - 1)) != 0 }
    val stackScale = remember(data, visibleMask) {
        val max = data.rows.maxOf { row ->
            (1 until data.columns.size).filter { visibleMask and (1 shl (it - 1)) != 0 }
                .mapNotNull { AnswerDataset.number(row[it]) }.fold(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
        }
        dev.chungjungsoo.gptmobile.data.model.AnswerBarScale(java.math.BigDecimal.ZERO, max)
    }
    val scale = remember(data, mode, stackScale) {
        if (mode in setOf("stacked-bar", "stacked-area")) {
            stackScale
        } else {
            ChartTransforms.linearScale(data, mode)
        }
    }
    val positions = remember(data, mode, indices) { ChartTransforms.xPositions(data, mode, indices) }
    fun nearest(fraction: Float): Int = indices[positions.indices.minBy { abs(positions[it] - fraction) }]
    val summary = remember(data, mode, indices) { ChartTransforms.trendSummary(data, mode, indices.first(), indices.last()) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val palette = ChartAppearance.colors(store.getString("theme", "Adaptive").orEmpty(), dark)
    val colors = if (data.seriesColors.isNotEmpty()) data.seriesColors.map { Color(("FF" + it.drop(1)).toLong(16)) } else palette
    val grid = if (dark) Color(0xFF303640) else MaterialTheme.colorScheme.outlineVariant
    val reveal by animateFloatAsState(
        1f,
        animationSpec = if (ChartAppearance.animationsEnabled(store)) {
            androidx.compose.animation.core.tween(250)
        } else {
            snap()
        },
        label = "Chart transition"
    )
    val foreground = MaterialTheme.colorScheme.onSurface
    val baseline = MaterialTheme.colorScheme.outline
    val selectedIndex = selected.coerceIn(indices.first(), indices.last())

    @Composable
    fun Body(full: Boolean) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (summary != null) TrendComparison(summary)
            var showOptions by rememberSaveable(data, full) { mutableStateOf(false) }
            val primaryModes = (modes.take(3) + mode).distinct()
            val hasOptions = modes.size > primaryModes.size || relativeData != null || ChartTransforms.supportsLog(original)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (if (showOptions) modes else primaryModes).forEach { option ->
                    FilterChip(
                        selected = mode == option,
                        onClick = {
                            mode = option
                            if (option !in setOf("line", "area", "step", "sparkline")) logarithmic = false
                        },
                        label = {
                            Text(
                                when (option) {
                                    "grouped-bar" -> "Bars"
                                    "line" -> "Line"
                                    else -> option.replace('-', ' ').replaceFirstChar { it.uppercase() }
                                }
                            )
                        }
                    )
                }
                if (showOptions && relativeData != null) {
                    FilterChip(
                        selected = relative,
                        onClick = {
                            relative = !relative
                            logarithmic = false
                        },
                        label = { Text("Relative %") }
                    )
                }
                if (showOptions && !relative && ChartTransforms.supportsLog(original) && mode in setOf("line", "area", "step", "sparkline")) {
                    FilterChip(selected = logarithmic, onClick = { logarithmic = !logarithmic }, label = { Text("Log scale") })
                }
                if (hasOptions || data.interaction.fullscreen && VisualPreferences.enabled(store, "fullscreen")) {
                    TextButton(onClick = { showOptions = !showOptions }) { Text(if (showOptions) "Less" else "More") }
                }
                if ((showOptions || full) && VisualPreferences.enabled(store, "fullscreen") && data.interaction.fullscreen) {
                    TextButton(onClick = { expanded = !full }) { Text(if (full) "Close" else "Fullscreen") }
                }
            }
            val logValues = if (logarithmic && !relative && ChartTransforms.supportsLog(original) && mode in setOf("line", "area", "step", "sparkline")) {
                data.rows.flatMap { it.drop(1).mapNotNull { cell -> AnswerDataset.number(cell) } }.map { kotlin.math.ln(it.toDouble()) }
            } else {
                emptyList()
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
                ChartTransforms.scaleLabel(scale, data.valueUnit)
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
                            "Interactive $mode chart. Drag horizontally or use the observation slider and series controls for exact values."
                        } else {
                            "$mode chart"
                        }
                    }
                    .pointerInput(data) {
                        if (VisualPreferences.enabled(store, "gestures") && data.interaction.zoom) {
                            awaitEachGesture {
                                var accumulatedZoom = 1f
                                do {
                                    val event = awaitPointerEvent()
                                    if (event.changes.count { it.pressed } >= 2) {
                                        val zoom = event.calculateZoom()
                                        accumulatedZoom *= zoom
                                        if (accumulatedZoom >= 1.5f) {
                                            windowSize = (windowSize / 2).coerceAtLeast(1)
                                            accumulatedZoom = 1f
                                        } else if (accumulatedZoom <= 0.67f) {
                                            windowSize = (windowSize * 2).coerceAtMost(data.rows.size)
                                            accumulatedZoom = 1f
                                        }
                                        event.changes.forEach { it.consume() }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        }
                    }
                    .pointerInput(data, indices, positions) {
                        if (VisualPreferences.enabled(store, "gestures") && data.interaction.tooltip) {
                            detectTapGestures { touch ->
                                if (size.width <= 0) return@detectTapGestures
                                selected = nearest(touch.x / size.width)
                                if (store.getBoolean("haptics", false)) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    }
                    .pointerInput(data, indices, positions) {
                        if (VisualPreferences.enabled(store, "gestures") && data.interaction.tooltip) {
                            detectHorizontalDragGestures { change, _ ->
                                if (size.width > 0) {
                                    selected = nearest(change.position.x / size.width)
                                    change.consume()
                                }
                            }
                        }
                    }
            ) {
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
                            val value = AnswerDataset.number(data.rows[row][column])?.toDouble()
                            val lower = active.take(seriesIndex).mapNotNull { AnswerDataset.number(data.rows[row][it])?.toDouble() }
                            // Unknown components invalidate the stack at this observation.
                            val known = lower.size == seriesIndex && value != null
                            if (!known) {
                                previousTop = null
                                previousBottom = null
                            } else {
                                val lo = lower.sum().toBigDecimal()
                                val hi = lo + requireNotNull(value).toBigDecimal()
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
                                if (abs(end - zero) > 0.5f) {
                                    drawRoundRect(
                                        color,
                                        topLeft = Offset(left, minOf(zero, end)),
                                        size = Size(width * 0.88f, abs(end - zero)),
                                        cornerRadius = CornerRadius(2.dp.toPx())
                                    )
                                } else {
                                    drawLine(color, Offset(left, zero), Offset(left + width * 0.88f, zero), strokeWidth = 2.dp.toPx())
                                }
                            }
                        }
                    } else {
                        var previous: Offset? = null
                        values.forEachIndexed { i, v ->
                            if (v == null) {
                                previous = null
                            } else {
                                val point = Offset(x(i), y(v))
                                previous?.let { last ->
                                    if (mode == "area") {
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
                                        drawLine(color, last, corner, strokeWidth = 2.4.dp.toPx())
                                        drawLine(color, corner, point, strokeWidth = 2.4.dp.toPx())
                                    } else {
                                        drawLine(color, last, point, strokeWidth = 2.4.dp.toPx())
                                    }
                                }
                                if (mode == "lollipop") drawLine(color, Offset(point.x, zero), point, strokeWidth = 2.dp.toPx())
                                drawCircle(color, if (indices[i] == selectedIndex) (3f + 2f * reveal).dp.toPx() else 2.5.dp.toPx(), point)
                                previous = point
                            }
                        }
                    }
                }
            }
            if (data.xLabel.isNotBlank()) Text(data.xLabel, style = MaterialTheme.typography.labelSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (mode in setOf("grouped-bar", "stacked-bar") && indices.size <= 5) {
                    // Each bar occupies one equal-width slot. Keep every category visible on small comparisons.
                    indices.forEach { row ->
                        Column(Modifier.weight(1f).padding(horizontal = 2.dp)) {
                            Text(
                                data.rows[row][0],
                                modifier = Modifier.fillMaxWidth(),
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (active.size == 1) {
                                val value = if (data.supportsSeriesChart) data.seriesValue(row, active.single()) else data.displayedValue(row)
                                Text(
                                    value,
                                    modifier = Modifier.fillMaxWidth(),
                                    style = MaterialTheme.typography.labelMedium,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                } else {
                    Text(data.rows[indices.first()][0], modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, maxLines = 2)
                    if (indices.size > 1) Text(data.rows[indices.last()][0], modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End, maxLines = 2)
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (1 until data.columns.size).forEach { column ->
                    val bit = 1 shl (column - 1)
                    FilterChip(selected = column in active, onClick = {
                        if (data.interaction.legendToggle && (column !in active || active.size > 1)) visibleMask = visibleMask xor bit
                    }, label = { Text(data.columns[column], color = ChartAppearance.readable(colors[column - 1], dark)) })
                }
            }
            if (indices.size > 1) {
                Slider(
                    value = selectedIndex.toFloat(),
                    onValueChange = { selected = it.roundToInt() },
                    valueRange = indices.first().toFloat()..indices.last().toFloat(),
                    steps = (indices.size - 2).coerceAtLeast(0),
                    modifier = Modifier.semantics { contentDescription = "Select observation" }
                )
            }
            val dated = remember(data) { data.rows.all { row -> runCatching { java.time.LocalDate.parse(row[0]) }.isSuccess } }
            if (dated && data.interaction.zoom) {
                FlowRow(Modifier.fillMaxWidth()) {
                    listOf("Latest 7", "Latest 30", "All dates").forEach { range ->
                        TextButton(onClick = {
                            val amount = when (range) {
                                "Latest 7" -> 7
                                "Latest 30" -> 30
                                else -> data.rows.size
                            }
                            windowSize = amount.coerceAtMost(data.rows.size)
                            start = data.rows.size - windowSize
                        }) { Text(range) }
                    }
                }
            }
            if (data.rows.size > 1 && (data.interaction.zoom || data.interaction.pan)) {
                FlowRow(Modifier.fillMaxWidth()) {
                    if (data.interaction.zoom) TextButton(onClick = { windowSize = (windowSize / 2).coerceAtLeast(1) }, enabled = windowSize > 1) { Text("Zoom in") }
                    if (data.interaction.zoom) TextButton(onClick = { windowSize = (windowSize * 2).coerceAtMost(data.rows.size) }, enabled = windowSize < data.rows.size) { Text("Zoom out") }
                    if (data.interaction.pan && windowSize < data.rows.size) TextButton(onClick = { start = (safeStart - windowSize).coerceAtLeast(0) }, enabled = safeStart > 0) { Text("Previous") }
                    if (data.interaction.pan && windowSize < data.rows.size) TextButton(onClick = { start = (safeStart + windowSize).coerceAtMost(data.rows.size - windowSize) }, enabled = indices.last() < data.rows.lastIndex) { Text("Next") }
                    TextButton(onClick = {
                        relative = false
                        logarithmic = false
                        windowSize = data.rows.size.coerceAtMost(12)
                        start = 0
                        selected = 0
                        visibleMask = (1 shl (data.columns.size - 1)) - 1
                        mode = if (data.type == "survival") {
                            "step"
                        } else if (data.supportsSeriesChart) {
                            data.type
                        } else {
                            "grouped-bar"
                        }
                    }) { Text("Reset view") }
                }
            }
            Text(data.rows[selectedIndex][0], style = MaterialTheme.typography.titleSmall)
            active.forEach { column ->
                val value = if (data.supportsSeriesChart) data.seriesValue(selectedIndex, column) else data.displayedValue(selectedIndex)
                Text("${data.columns[column]}: $value", style = MaterialTheme.typography.bodyMedium, color = ChartAppearance.readable(colors[column - 1], dark))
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
            if (data.rowSources.isNotEmpty() && VisualPreferences.enabled(store, "sources")) {
                val handler = androidx.compose.ui.platform.LocalUriHandler.current
                data.rowSources[selectedIndex].forEach { sourceIndex ->
                    val source = data.sources[sourceIndex]
                    TextButton(onClick = { runCatching { handler.openUri(source.url) } }) { Text(source.title) }
                }
            }
            if (!logarithmic && mode in setOf("grouped-bar", "line", "step", "sparkline", "lollipop")) ChartExportController(data, mode, indices, active, scale)
            AskAboutChartPoint(data, selectedIndex)
            DatasetRowNote(data, selectedIndex)
        }
    }
    Body(false)
    if (expanded) {
        Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Text(data.title, style = MaterialTheme.typography.titleLarge)
                    if (original.dataStatus.isNotBlank()) Text(original.dataStatus, style = MaterialTheme.typography.bodySmall)
                    Body(true)
                }
            }
        }
    }
}

@Composable
private fun TrendComparison(summary: ChartTransforms.TrendSummary) {
    Surface(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = summary.description },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(summary.interval, style = MaterialTheme.typography.labelMedium)
            Text(summary.values, style = MaterialTheme.typography.titleLarge)
            Text(summary.change, style = MaterialTheme.typography.labelLarge)
        }
    }
}
