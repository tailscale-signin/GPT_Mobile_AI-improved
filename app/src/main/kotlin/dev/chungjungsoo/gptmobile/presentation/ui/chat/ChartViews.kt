package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerBarScale
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
internal fun ChartViewSwitcher(view: ChartView, animate: Boolean, onView: (ChartView) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().selectableGroup()
            .background(colors.onSurface.copy(alpha = .05f), RoundedCornerShape(16.dp))
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChartView.entries.forEach { item ->
            val current = view == item
            val tint by animateColorAsState(
                if (current) colors.primary.copy(alpha = .16f) else Color.Transparent,
                animationSpec = if (animate) tween(200) else snap(),
                label = "Chart tab"
            )
            Box(
                Modifier.weight(if (item == ChartView.HEAD_TO_HEAD) 1.2f else 1f)
                    .heightIn(min = 48.dp)
                    .background(tint, RoundedCornerShape(13.dp))
                    .testTag("chart_view_" + item.name.lowercase())
                    .selectable(current, role = Role.Tab) { onView(item) }
                    .padding(horizontal = 3.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    item.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    color = if (current) colors.primary else colors.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
internal fun ChartPaletteMenu(
    selection: ChartPalette,
    originalLabel: String?,
    originalSelected: Boolean,
    onPalette: (ChartPalette?) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f

    @Composable
    fun Swatch(palette: ChartPalette) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(5) { index ->
                Box(Modifier.size(9.dp).background(Brush.linearGradient(palette.colors(index, dark)), CircleShape))
            }
        }
    }
    Box {
        TextButton(modifier = Modifier.testTag("chart_palette"), onClick = { open = true }) {
            if (!originalSelected) Swatch(selection)
            Text(if (originalSelected) originalLabel.orEmpty() else selection.label, Modifier.padding(start = 6.dp))
            Icon(Icons.Rounded.KeyboardArrowDown, "Chart colours")
        }
        WithoutResponseSelection {
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                ChartPalette.entries.forEach { palette ->
                    DropdownMenuItem(
                        text = { Text(palette.label) },
                        leadingIcon = { Swatch(palette) },
                        modifier = Modifier.testTag("chart_palette_" + palette.name.lowercase()),
                        onClick = {
                            onPalette(palette)
                            open = false
                        }
                    )
                }
                if (originalLabel != null) {
                    DropdownMenuItem(
                        text = { Text(originalLabel) },
                        onClick = {
                            onPalette(null)
                            open = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun rowGradient(data: AnswerDataset, index: Int, column: Int): List<Color> {
    val custom = data.seriesColors.getOrNull(column - 1)
    if (custom != null) {
        val tint = Color(("FF" + custom.drop(1)).toLong(16))
        return listOf(tint.copy(alpha = .76f), tint)
    }
    return LocalChartPalette.current.colors(index, MaterialTheme.colorScheme.surface.luminance() < .5f)
}

/** Keep coloured text readable on the current surface, including custom and pale palettes. */
@Composable
private fun chartInk(accent: Color): Color {
    val colors = MaterialTheme.colorScheme
    val background = colors.surface.luminance()
    for (step in 0..4) {
        val ink = lerp(accent, colors.onSurface, step / 4f)
        val foreground = ink.luminance()
        if ((maxOf(foreground, background) + .05f) / (minOf(foreground, background) + .05f) >= 5f) return ink
    }
    return colors.onSurface
}

@Composable
private fun ChartTrack(
    value: BigDecimal?,
    scale: AnswerBarScale,
    gradient: List<Color>,
    animate: Boolean,
    large: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val end by animateFloatAsState(
        value?.let(scale::position) ?: scale.zero,
        animationSpec = if (animate) tween(260) else snap(),
        label = "Chart bar"
    )
    Canvas(Modifier.fillMaxWidth().height(if (large) 15.dp else 10.dp).clearAndSetSemantics {}) {
        val round = CornerRadius(5.dp.toPx())
        drawRoundRect(colors.onSurface.copy(alpha = .085f), cornerRadius = round)
        val zero = scale.zero * size.width
        val x = end * size.width
        if (value != null && abs(x - zero) > 0f) {
            drawRoundRect(
                Brush.horizontalGradient(gradient, startX = minOf(zero, x), endX = maxOf(x, zero)),
                topLeft = Offset(minOf(zero, x), 0f),
                size = Size(abs(x - zero), size.height),
                cornerRadius = round
            )
        }
        if (scale.minimum.signum() < 0) {
            drawLine(colors.outline, Offset(zero, 0f), Offset(zero, size.height), strokeWidth = 1.dp.toPx())
        }
    }
}

@Composable
internal fun ChartOverview(
    data: AnswerDataset,
    selection: ChartSelection,
    indices: List<Int>,
    ordered: List<Int>,
    scale: AnswerBarScale,
    animate: Boolean,
    showGap: Boolean,
    ranks: List<Int>,
    onGap: ((Boolean) -> Unit)?,
    onChange: (ChartSelection) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val column = selection.column
    val ranking = ranks.isNotEmpty()
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Box {
            var open by remember { mutableStateOf(false) }
            TextButton(onClick = { open = true }) {
                Text(selection.order.label)
                Icon(Icons.Rounded.KeyboardArrowDown, null)
            }
            WithoutResponseSelection {
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    ChartOrder.entries.forEach { order ->
                        DropdownMenuItem(
                            text = { Text(order.label) },
                            onClick = {
                                onChange(selection.copy(order = order))
                                open = false
                            }
                        )
                    }
                }
            }
        }
        if (onGap != null) {
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(false, true).forEach { gap ->
                    FilterChip(
                        selected = gap == showGap,
                        modifier = Modifier.testTag(if (gap) "chart_gap" else "chart_score"),
                        onClick = { onGap(gap) },
                        label = {
                            Text(
                                if (gap) {
                                    "Gap"
                                } else if (ranking) {
                                    "Score"
                                } else {
                                    "Value"
                                }
                            )
                        }
                    )
                }
            }
        }
    }
    val label = if (showGap) "Gap below the highest value (%)" else data.columns.first() + " · " + data.columns[column]
    Text(label, rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("answer_chart_plot")) {
        val largeText = maxWidth < 245.dp || LocalDensity.current.fontScale > 1.25f
        Column(Modifier.selectableGroup()) {
            indices.forEach { index ->
                key(index) {
                    val current = selection.first == index
                    val name = data.rows[index].first()
                    val number = AnswerDataset.number(data.rows[index][column])
                    val value = when {
                        showGap && ranking && ranks[index] == 1 -> "Leader"
                        showGap && number != null -> number.chartPercent()
                        else -> data.displayChartValue(index, column)
                    }
                    val gradient = rowGradient(data, index, column)
                    val ink = chartInk(gradient.last())
                    val style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
                    val mod = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .background(if (current) ink.copy(alpha = .08f) else Color.Transparent, RoundedCornerShape(11.dp))
                        .testTag("chart_row_$index")
                        .selectable(current, role = if (ranking) Role.Button else Role.RadioButton) {
                            val next = selection.select(index)
                            onChange(if (ranking) next.copy(view = ChartView.SPOTLIGHT) else next)
                        }
                        .padding(horizontal = 6.dp, vertical = 8.dp)
                    Row(mod, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (ranking) {
                            Text(ranks[index].toString().padStart(2, '0'), rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium, color = ink)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (largeText || value.length > 16) {
                                Text(name, rememberAnswerTextSweep(), style = style)
                                Text(value, rememberAnswerTextSweep(), style = style, fontWeight = FontWeight.SemiBold, color = if (current) ink else colors.onSurface)
                            } else {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(name, Modifier.weight(1f).then(rememberAnswerTextSweep()), style = style)
                                    Text(value, rememberAnswerTextSweep(), style = style, fontWeight = FontWeight.SemiBold, color = if (current) ink else colors.onSurface)
                                }
                            }
                            ChartRowStatus(data, index)
                            ChartTrack(number, scale, gradient, animate)
                        }
                    }
                }
            }
        }
    }
    if (ordered.size > ChartSelection.PREVIEW_COUNT) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            val from = ordered.indexOf(indices.first())
            if (!selection.showAll && from > 0) {
                Text("${from + 1}–${from + indices.size} of ${ordered.size}", style = MaterialTheme.typography.labelMedium)
            }
            TextButton(
                modifier = Modifier.testTag("chart_expand_rows"),
                onClick = {
                    val next = if (selection.showAll) selection.select(ordered.first()) else selection
                    onChange(next.copy(showAll = !selection.showAll))
                }
            ) {
                Text(if (selection.showAll) "Show first ${ChartSelection.PREVIEW_COUNT}" else "Show all ${ordered.size}")
            }
        }
    }
}

@Composable
private fun ChartRowStatus(data: AnswerDataset, index: Int) {
    if (data.rowStatus.isNotEmpty()) {
        Text(
            data.statusAt(index).replaceFirstChar { it.uppercase() },
            modifier = rememberAnswerTextSweep(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun SpotlightReadout(data: AnswerDataset, active: List<Int>, selection: ChartSelection, accent: Color, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val first = selection.first
    val ink = chartInk(accent)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onSelect(first - 1) }, enabled = first > 0) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous observation")
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            val position = if (data.isScoreRanking()) "Rank ${data.scoreRank(first)}" else "Observation ${first + 1}"
            Text("$position of ${data.rows.size}", rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium, color = ink)
            Text(data.rows[first].first(), rememberAnswerTextSweep(), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            ChartRowStatus(data, first)
        }
        IconButton(onClick = { onSelect(first + 1) }, enabled = first < data.rows.lastIndex) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next observation")
        }
    }
    active.forEach { column ->
        val value = data.displayChartValue(first, column)
        Text(
            if (data.columns.size == 2) value else "${data.columns[column]}: $value",
            modifier = Modifier.fillMaxWidth().then(rememberAnswerTextSweep()),
            style = if (data.columns.size == 2) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.bodyLarge,
            color = if (column == selection.column) ink else colors.onSurface,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun SpotlightScrubber(data: AnswerDataset, selection: ChartSelection, accent: Color, onChange: (ChartSelection) -> Unit) {
    if (data.rows.size < 2) return
    val first = selection.first
    val measure = if (data.columns.size > 2) "${data.columns[selection.column]}: " else ""
    Slider(
        value = first.toFloat(),
        onValueChange = { onChange(selection.select(it.roundToInt().coerceIn(data.rows.indices))) },
        valueRange = 0f..data.rows.lastIndex.toFloat(),
        steps = data.rows.size - 2,
        colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
        modifier = Modifier.fillMaxWidth().testTag("chart_spotlight_slider").semantics {
            contentDescription = "Select observation"
            stateDescription = data.rows[first].first() + " · " + measure + data.chartValue(first, selection.column)
        }
    )
    val other = if (first > 0) first - 1 else 1
    val adjacent = selection.copy(second = other)
    val a = AnswerDataset.number(data.rows[first][selection.column])
    val b = AnswerDataset.number(data.rows[other][selection.column])
    if (a != null && b != null) {
        val amount = (a - b).abs().stripTrailingZeros().toPlainString()
        val unit = when {
            data.chartUnit() != "%" -> data.chartUnit()
            amount == "1" -> "percentage point"
            else -> "percentage points"
        }
        val delta = "$amount $unit".trim()
        val text = when {
            a > b -> "$delta above"
            a < b -> "$delta below"
            else -> "Equal to"
        }
        Text("$measure$text ${data.rows[other].first()}", rememberAnswerTextSweep(), style = MaterialTheme.typography.bodyMedium)
        TextButton(
            modifier = Modifier.fillMaxWidth().testTag("chart_compare_neighbour"),
            onClick = { onChange(adjacent.copy(view = ChartView.HEAD_TO_HEAD)) }
        ) { Text("Compare with " + data.rows[other].first()) }
    }
}

@Composable
internal fun HeadToHeadChart(
    data: AnswerDataset,
    selection: ChartSelection,
    scale: AnswerBarScale,
    animate: Boolean,
    onChange: (ChartSelection) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    if (data.rows.size < 2) {
        Text("Comparing values needs at least two observations.", style = MaterialTheme.typography.bodyMedium)
        Text(data.rows.first().first() + " · " + data.chartValue(0, selection.column), rememberAnswerTextSweep())
        return
    }
    val pair = selection.pair()
    val unit = data.chartUnit()
    val difference = selection.difference(data)
    val delta = difference?.toPlainString() ?: "Not available"
    val suffix = when {
        difference == null -> ""
        unit == "%" -> if (delta == "1") "percentage point" else "percentage points"
        else -> unit
    }
    val description = "Absolute difference $delta $suffix".trim()
    val gradients = listOf(rowGradient(data, pair[0], selection.column), rowGradient(data, pair[1], selection.column))
    val palette = gradients.map { it.last() }
    var dial by rememberSaveable { mutableStateOf(false) }
    var explain by rememberSaveable { mutableStateOf(false) }
    val percent = selection.relativeDifference(data)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${scale.minimum.toPlainString()} – ${scale.maximum.toPlainString()} $unit".trim(), Modifier.weight(1f).then(rememberAnswerTextSweep()), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            IconButton(onClick = { onChange(selection.swap()) }) { Icon(Icons.Rounded.SwapVert, "Swap observations") }
        }
        pair.forEachIndexed { slot, index ->
            var open by remember { mutableStateOf(false) }
            val label = if (slot == 0) "First" else "Second"
            val ring = when {
                dial -> if (slot == 0) "Outer" else "Inner"
                slot == 0 -> "First"
                else -> "Baseline"
            }
            val tint = palette[slot]
            Row(
                Modifier.padding(vertical = 4.dp).fillMaxWidth().heightIn(min = 52.dp)
                    .background(tint.copy(alpha = .11f), RoundedCornerShape(13.dp))
                    .testTag("chart_pair_$slot")
                    .clickable(role = Role.Button, onClickLabel = "Choose $label observation") { open = true }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(ring, rememberAnswerTextSweep(), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    Text(data.rows[index].first(), rememberAnswerTextSweep(), style = MaterialTheme.typography.bodyMedium)
                    ChartRowStatus(data, index)
                }
                Text(
                    data.displayChartValue(index, selection.column),
                    Modifier.weight(.8f).then(rememberAnswerTextSweep()),
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.End,
                    color = chartInk(tint)
                )
                Icon(Icons.Rounded.KeyboardArrowDown, null)
            }
            if (!dial) {
                ChartTrack(AnswerDataset.number(data.rows[index][selection.column]), scale, gradients[slot], animate, large = true)
            }
            if (open) {
                WithoutResponseSelection {
                    AlertDialog(
                        onDismissRequest = { open = false },
                        title = { Text("$label observation") },
                        text = {
                            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                                data.rows.forEachIndexed { id, row ->
                                    val available = id != pair[1 - slot]
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                            .testTag("chart_choice_$id")
                                            .selectable(index == id, enabled = available, role = Role.RadioButton) {
                                                onChange(if (slot == 0) selection.select(id) else selection.copy(second = id))
                                                open = false
                                            }.padding(vertical = 7.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        val ink = when {
                                            !available -> colors.onSurface.copy(alpha = .38f)
                                            index == id -> colors.primary
                                            else -> colors.onSurface
                                        }
                                        Text(row.first(), Modifier.weight(1f), color = ink)
                                        Text(data.chartValue(id, selection.column), Modifier.weight(.75f), color = ink, textAlign = TextAlign.End)
                                    }
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } }
                    )
                }
            }
        }
        if (dial) {
            val fractions = pair.map { row ->
                AnswerDataset.number(data.rows[row][selection.column])?.let { scale.position(it) - scale.zero } ?: 0f
            }
            val outer by animateFloatAsState(fractions[0], animationSpec = if (animate) tween(430) else snap(), label = "First arc")
            val inner by animateFloatAsState(fractions[1], animationSpec = if (animate) tween(430) else snap(), label = "Second arc")
            BoxWithConstraints(Modifier.fillMaxWidth().testTag("answer_chart_plot"), contentAlignment = Alignment.Center) {
                val side = minOf(maxWidth, 262.dp)
                val outside = side < 235.dp || scale.maximum == scale.minimum || LocalDensity.current.fontScale > 1.25f || delta.length > 6 || suffix.length > 10
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(contentAlignment = Alignment.Center) {
                        if (scale.maximum > scale.minimum) {
                            Canvas(Modifier.size(side).clearAndSetSemantics {}) {
                                val width = size.minDimension * .056f
                                val center = this.center
                                val zero = 135f + scale.zero * 270f
                                for (i in 0..60) {
                                    val angle = Math.toRadians(135.0 + 4.5 * i)
                                    val vector = Offset(cos(angle).toFloat(), sin(angle).toFloat())
                                    val radius = size.minDimension * .317f
                                    drawLine(
                                        colors.outline.copy(alpha = if (i % 5 == 0) .8f else .45f),
                                        center + vector * radius,
                                        center + vector * (radius - width * if (i % 5 == 0) .42f else .2f),
                                        strokeWidth = 1.dp.toPx()
                                    )
                                }
                                listOf(outer, inner).forEachIndexed { i, fraction ->
                                    val inset = width * (.65f + 1.48f * i)
                                    val point = Offset(inset, inset)
                                    val arcSize = Size(size.width - 2 * inset, size.height - 2 * inset)
                                    val stroke = Stroke(width, cap = StrokeCap.Round)
                                    drawArc(palette[i].copy(alpha = .14f), 135f, 270f, false, point, arcSize, style = stroke)
                                    if (fraction != 0f) drawArc(palette[i], zero, 270f * fraction, false, point, arcSize, style = stroke)
                                    if (scale.minimum.signum() < 0) {
                                        val rad = Math.toRadians(zero.toDouble())
                                        drawCircle(colors.onSurface, width * .16f, center + Offset(cos(rad).toFloat(), sin(rad).toFloat()) * (size.width / 2 - inset))
                                    }
                                }
                            }
                        }
                        if (!outside) {
                            Column(Modifier.size(side * .5f).semantics(mergeDescendants = true) { contentDescription = description }, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Difference", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                                Text(delta, rememberAnswerTextSweep(), style = if (delta.length > 4) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
                                if (suffix.isNotBlank()) Text(suffix, rememberAnswerTextSweep(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (outside) Text(description, rememberAnswerTextSweep(), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall)
                }
            }
        }
        if (!dial) {
            Column(
                Modifier.fillMaxWidth().testTag("answer_chart_plot"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (difference == null) {
                    Text(description, rememberAnswerTextSweep(), style = MaterialTheme.typography.titleSmall)
                } else {
                    FlowRow(
                        Modifier.semantics(mergeDescendants = true) { contentDescription = description },
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                    ) {
                        Text("Difference", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        Text(delta, rememberAnswerTextSweep(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (suffix.isNotBlank()) Text(suffix, rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        if (percent != null) {
            Text(
                (if (percent.signum() > 0) "+" else "") + percent.chartPercent(),
                Modifier.testTag("chart_pair_percent").then(rememberAnswerTextSweep()),
                style = MaterialTheme.typography.headlineMedium,
                color = chartInk(palette.first()),
                fontWeight = FontWeight.Bold
            )
            Text(
                data.rows[selection.first][0] + " relative to " + data.rows[selection.second][0],
                modifier = rememberAnswerTextSweep(),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
            TextButton(onClick = { explain = !explain }) { Text(if (explain) "Hide calculation" else "How is this calculated?") }
            if (explain) {
                val a = data.rows[selection.first][selection.column]
                val b = data.rows[selection.second][selection.column]
                Text("($a − $b) ÷ $b × 100 = ${percent.chartPercent()}", rememberAnswerTextSweep(), style = MaterialTheme.typography.bodySmall)
            }
        }
        TextButton(onClick = { dial = !dial }, modifier = Modifier.testTag("chart_compare_style")) {
            Text(if (dial) "Compare with bars" else "Show dial")
        }
    }
}
