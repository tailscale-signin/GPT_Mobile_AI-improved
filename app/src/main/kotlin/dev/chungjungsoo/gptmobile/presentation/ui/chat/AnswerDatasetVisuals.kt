package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import java.math.BigDecimal

/** Bounded native views. The labels carry every value; color and geometry add no authority. */
@Composable
internal fun AnswerMetricCards(data: AnswerDataset, indices: List<Int>) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 300.dp && fontScale <= 1.3f) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            indices.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { index ->
                        Card(
                            modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {},
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(data.rows[index][0], rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(data.displayedValue(index), rememberAnswerTextSweep(), style = MaterialTheme.typography.headlineSmall)
                                DatasetRowNote(data, index)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AnswerOverview(data: AnswerDataset, indices: List<Int>) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 280.dp || fontScale > 1.3f
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            indices.forEachIndexed { position, index ->
                if (position > 0) HorizontalDivider()
                if (stacked) {
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                        Text(data.rows[index][0], rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(data.displayedValue(index), rememberAnswerTextSweep(), style = MaterialTheme.typography.bodyMedium)
                        DatasetRowNote(data, index)
                    }
                } else {
                    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(data.rows[index][0], Modifier.weight(0.4f).then(rememberAnswerTextSweep()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(0.6f)) {
                            Text(data.displayedValue(index), rememberAnswerTextSweep(), style = MaterialTheme.typography.bodyMedium)
                            DatasetRowNote(data, index)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AnswerBars(data: AnswerDataset, indices: List<Int>) {
    val scale = remember(data) { data.barScale() }
    val positive = MaterialTheme.colorScheme.primary
    val negative = MaterialTheme.colorScheme.tertiary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val baseline = MaterialTheme.colorScheme.outline
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        indices.forEach { index ->
            val value = remember(data, index) { AnswerDataset.number(data.rows[index][1]) }
            Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${data.rows[index][0]} · ${data.displayedValue(index)}", rememberAnswerTextSweep(), style = MaterialTheme.typography.bodySmall)
                if (value != null) {
                    Canvas(Modifier.fillMaxWidth().height(10.dp).clearAndSetSemantics {}) {
                        drawRect(track)
                        val end = scale.position(value) * size.width
                        val zero = scale.zero * size.width
                        drawRect(if (value.signum() < 0) negative else positive, topLeft = Offset(minOf(end, zero), 0f), size = Size(kotlin.math.abs(end - zero), size.height))
                        drawLine(baseline, Offset(zero, 0f), Offset(zero, size.height), strokeWidth = 1.dp.toPx())
                    }
                }
                DatasetRowNote(data, index)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(scale.minimum.toPlainString(), rememberAnswerTextSweep(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(scale.maximum.toPlainString(), rememberAnswerTextSweep(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun AnswerDistribution(data: AnswerDataset, indices: List<Int>) {
    val values = remember(data) { data.rows.map { requireNotNull(AnswerDataset.number(it[1])) } }
    val total = remember(data) { values.fold(BigDecimal.ZERO, BigDecimal::add) }
    var selection by rememberSaveable(data) { mutableIntStateOf(-1) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val colors = (
        if (dark) {
            listOf(0xFF60A5FA, 0xFFA78BFA, 0xFF34D399, 0xFFFBBF24, 0xFFFB7185, 0xFF22D3EE, 0xFFF472B6, 0xFF818CF8, 0xFFA3E635, 0xFFFB923C, 0xFF2DD4BF, 0xFFFCA5A5)
        } else {
            listOf(0xFF1D61B7, 0xFF7043BB, 0xFF087F5B, 0xFF9A5800, 0xFFB72D54, 0xFF087C92, 0xFFAB397D, 0xFF514EB2, 0xFF597B15, 0xFFAD5109, 0xFF087D74, 0xFFAC3A3A)
        }
        ).map { Color(it) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (total.signum() == 0) "All listed values are zero." else "Share of listed values", rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (total.signum() > 0) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(188.dp).clearAndSetSemantics {}) {
                    val stroke = 24.dp.toPx()
                    val inset = stroke / 2
                    var angle = -90f
                    indices.forEach { index ->
                        val sweep = (values[index].toDouble() / total.toDouble() * 360.0).toFloat()
                        drawArc(
                            colors[index].copy(alpha = if (selection < 0 || selection == index) 1f else 0.28f),
                            startAngle = angle,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = Size(size.width - stroke, size.height - stroke),
                            style = Stroke(stroke)
                        )
                        angle += sweep
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (selection in indices) shareLabel(values[selection], total) else "Total", rememberAnswerTextSweep(), style = MaterialTheme.typography.titleLarge)
                    if (selection !in indices) Text(total.stripTrailingZeros().toPlainString(), rememberAnswerTextSweep(), style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
        }
        indices.forEach { index ->
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { selection = if (selection == index) -1 else index }.padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Canvas(Modifier.size(12.dp).clearAndSetSemantics {}) { drawCircle(colors[index]) }
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text("${data.rows[index][0]} · ${data.displayedValue(index)}", rememberAnswerTextSweep(), style = MaterialTheme.typography.bodySmall)
                    DatasetRowNote(data, index)
                }
                if (total.signum() > 0) Text(shareLabel(values[index], total), rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

private fun shareLabel(value: BigDecimal, total: BigDecimal): String =
    value.multiply(BigDecimal(100)).divide(total, 1, java.math.RoundingMode.HALF_UP).toPlainString() + "%"

@Composable
internal fun DatasetRowNote(data: AnswerDataset, index: Int, showStatus: Boolean = true) {
    if (showStatus) {
        data.rowStatus.getOrNull(index)?.let { status ->
            Text("Data status: $status", rememberAnswerTextSweep(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    data.notes.getOrNull(index)?.takeIf(String::isNotBlank)?.let {
        Text(it, rememberAnswerTextSweep(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
