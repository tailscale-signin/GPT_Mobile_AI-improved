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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerBarScale
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import kotlin.math.abs
import kotlin.math.cos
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
internal fun ChartOverview(
    data: AnswerDataset,
    selection: ChartSelection,
    indices: List<Int>,
    ordered: List<Int>,
    scale: AnswerBarScale,
    accent: Color,
    onChange: (ChartSelection) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val column = selection.column
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val label = if (data.columns.size == 2) data.columns.joinToString(" · ") else data.columns.first()
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        Box {
            var open by remember { mutableStateOf(false) }
            TextButton(onClick = { open = true }) {
                Text(selection.order.label)
                Icon(Icons.Rounded.KeyboardArrowDown, null)
            }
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
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("answer_chart_plot")) {
        val stacked = maxWidth < 285.dp ||
            LocalDensity.current.fontScale > 1.25f ||
            indices.any { data.chartValue(it, column).length > 10 }
        Column(Modifier.selectableGroup()) {
            indices.forEach { index ->
                val current = selection.first == index
                val value = data.chartValue(index, column)
                val name = data.rows[index].first()
                val number = AnswerDataset.number(data.rows[index][column])
                val weight = if (current) FontWeight.Bold else FontWeight.Normal
                val ink = if (current) colors.primary else colors.onSurface
                val mod = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .background(if (current) colors.primary.copy(alpha = .11f) else Color.Transparent, RoundedCornerShape(11.dp))
                    .testTag("chart_row_$index")
                    .selectable(current, role = Role.RadioButton) { onChange(selection.select(index)) }
                    .padding(horizontal = 8.dp, vertical = 5.dp)

                @Composable
                fun Track(modifier: Modifier) {
                    val tint = if (current) colors.primary else accent.copy(alpha = .75f)
                    Canvas(modifier.height(10.dp).clearAndSetSemantics {}) {
                        val round = CornerRadius(3.dp.toPx())
                        drawRoundRect(colors.onSurface.copy(alpha = .075f), cornerRadius = round)
                        val zero = scale.zero * size.width
                        if (number != null && number.signum() != 0) {
                            val x = scale.position(number) * size.width
                            drawRoundRect(
                                Brush.horizontalGradient(listOf(tint.copy(alpha = tint.alpha * .68f), tint)),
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
                val style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                if (stacked) {
                    Column(mod, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(name, Modifier.weight(1f), style = style, color = ink, fontWeight = weight)
                            Text(value, Modifier.weight(1f), style = style, color = ink, textAlign = TextAlign.End, fontWeight = FontWeight.SemiBold)
                        }
                        Track(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(mod, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(name, Modifier.weight(.38f), style = style, color = ink, fontWeight = weight)
                        Track(Modifier.weight(.39f))
                        Text(value, Modifier.weight(.23f), style = style, color = ink, textAlign = TextAlign.End, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
    if (ordered.size > indices.size) {
        val from = ordered.indexOf(indices.first())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { onChange(selection.select(ordered[(from - ChartSelection.PAGE_SIZE).coerceAtLeast(0)])) },
                enabled = from > 0
            ) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous rows") }
            Text("${from + 1}–${from + indices.size} of ${ordered.size}", style = MaterialTheme.typography.labelMedium)
            IconButton(
                onClick = { onChange(selection.select(ordered[from + indices.size])) },
                enabled = from + indices.size < ordered.size
            ) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next rows") }
        }
    }
}

@Composable
internal fun SpotlightReadout(data: AnswerDataset, active: List<Int>, first: Int, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onSelect(first - 1) }, enabled = first > 0) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous observation")
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(data.rows[first].first(), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
            active.forEach { column ->
                val value = data.chartValue(first, column)
                Text(
                    if (data.columns.size == 2) value else "${data.columns[column]}: $value",
                    style = if (data.columns.size == 2) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.bodyLarge,
                    color = colors.primary,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
            }
        }
        IconButton(onClick = { onSelect(first + 1) }, enabled = first < data.rows.lastIndex) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next observation")
        }
    }
}

@Composable
internal fun HeadToHeadChart(
    data: AnswerDataset,
    selection: ChartSelection,
    scale: AnswerBarScale,
    accent: Color,
    alternate: Color,
    animate: Boolean,
    onChange: (ChartSelection) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    if (data.rows.size < 2) {
        Text("Comparing values needs at least two observations.", style = MaterialTheme.typography.bodyMedium)
        Text(data.rows.first().first() + " · " + data.chartValue(0, selection.column))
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
    val fractions = pair.map { row ->
        AnswerDataset.number(data.rows[row][selection.column])?.let { scale.position(it) - scale.zero } ?: 0f
    }
    val outer by animateFloatAsState(fractions[0], animationSpec = if (animate) tween(430) else snap(), label = "First arc")
    val inner by animateFloatAsState(fractions[1], animationSpec = if (animate) tween(430) else snap(), label = "Second arc")
    val palette = listOf(accent, alternate)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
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
                            Text(delta, style = if (delta.length > 4) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
                            if (suffix.isNotBlank()) Text(suffix, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (outside) Text(description, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${scale.minimum.toPlainString()} – ${scale.maximum.toPlainString()} $unit".trim(), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            IconButton(onClick = { onChange(selection.swap()) }) { Icon(Icons.Rounded.SwapVert, "Swap observations") }
        }
        pair.forEachIndexed { slot, index ->
            var open by remember { mutableStateOf(false) }
            val label = if (slot == 0) "First" else "Second"
            val ring = if (slot == 0) "Outer" else "Inner"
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
                    Text(ring, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    Text(data.rows[index].first(), style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    data.chartValue(index, selection.column),
                    Modifier.weight(.8f),
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.End,
                    color = ChartAppearance.readable(tint, colors.surface.luminance() < .5f)
                )
                Icon(Icons.Rounded.KeyboardArrowDown, null)
            }
            if (open) {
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
}
