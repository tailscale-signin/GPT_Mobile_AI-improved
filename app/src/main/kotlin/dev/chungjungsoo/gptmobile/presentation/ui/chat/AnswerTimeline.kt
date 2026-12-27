package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset

/** Events retain their supplied order and date labels, including approximate dates. */
@Composable
internal fun AnswerTimeline(data: AnswerDataset, indices: List<Int>) {
    val accent = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.outlineVariant
    Column {
        indices.forEachIndexed { position, index ->
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min).semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(Modifier.width(20.dp).fillMaxHeight()) {
                    Canvas(Modifier.matchParentSize()) {
                        val center = size.width / 2
                        val dot = 5.dp.toPx()
                        val y = 12.dp.toPx()
                        if (position > 0) drawLine(line, Offset(center, 0f), Offset(center, y), 2.dp.toPx())
                        if (position < indices.lastIndex) drawLine(line, Offset(center, y), Offset(center, size.height), 2.dp.toPx())
                        drawCircle(accent, dot, Offset(center, y))
                    }
                }
                Column(
                    Modifier.weight(1f).padding(bottom = if (position < indices.lastIndex) 10.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(data.rows[index][0], rememberAnswerTextSweep(), style = MaterialTheme.typography.labelMedium, color = accent)
                    Text(data.rows[index][1], rememberAnswerTextSweep(), style = MaterialTheme.typography.bodyMedium)
                    DatasetRowNote(data, index)
                }
            }
        }
    }
}
