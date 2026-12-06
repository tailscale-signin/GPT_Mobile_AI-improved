package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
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
                                Text(data.rows[index][0], style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(data.displayedValue(index), style = MaterialTheme.typography.headlineSmall)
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
                        Text(data.rows[index][0], style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(data.displayedValue(index), style = MaterialTheme.typography.bodyMedium)
                        DatasetRowNote(data, index)
                    }
                } else {
                    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(data.rows[index][0], Modifier.weight(0.4f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(0.6f)) {
                            Text(data.displayedValue(index), style = MaterialTheme.typography.bodyMedium)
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
                Text("${data.rows[index][0]} · ${data.displayedValue(index)}", style = MaterialTheme.typography.bodySmall)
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
            Text(scale.minimum.toPlainString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(scale.maximum.toPlainString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun AnswerDistribution(data: AnswerDataset, indices: List<Int>) {
    val values = remember(data) { data.rows.map { requireNotNull(AnswerDataset.number(it[1])) } }
    val total = remember(data) { values.fold(BigDecimal.ZERO, BigDecimal::add) }
    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.outline)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (total.signum() == 0) "All listed values are zero." else "Share of listed values", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (total.signum() > 0) {
            Canvas(Modifier.fillMaxWidth().height(12.dp).clearAndSetSemantics {}) {
                var offset = 0f
                indices.forEach { index ->
                    val width = (values[index].toDouble() / total.toDouble()).toFloat() * size.width
                    drawRect(colors[index % colors.size], topLeft = Offset(offset, 0f), size = Size(width, size.height))
                    offset += width
                }
            }
        }
        indices.forEach { index ->
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text("${data.rows[index][0]} · ${data.displayedValue(index)}", style = MaterialTheme.typography.bodySmall)
                DatasetRowNote(data, index)
            }
        }
    }
}

@Composable
internal fun DatasetRowNote(data: AnswerDataset, index: Int) {
    data.notes.getOrNull(index)?.takeIf(String::isNotBlank)?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
