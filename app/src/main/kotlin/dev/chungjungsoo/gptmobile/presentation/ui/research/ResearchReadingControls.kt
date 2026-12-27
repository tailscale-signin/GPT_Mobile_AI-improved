package dev.chungjungsoo.gptmobile.presentation.ui.research

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

@Composable
internal fun ReadingTabs(titles: List<String>, current: String, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().selectableGroup().background(colors.surfaceContainer, RoundedCornerShape(16.dp)).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        titles.forEach { title ->
            val selected = current == title
            Text(
                title,
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                    .background(if (selected) colors.primaryContainer else Color.Transparent)
                    .selectable(selected, role = Role.Tab) { onChange(title) }
                    .padding(horizontal = 3.dp, vertical = 13.dp),
                textAlign = TextAlign.Center,
                color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}

@Composable
internal fun ReadingAction(title: String, modifier: Modifier = Modifier, new: Boolean = false, onClick: () -> Unit) {
    ResearchAction(onClick, enabled = true, modifier = modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (new) Icons.Rounded.Add else Icons.Rounded.History, null, Modifier.size(18.dp))
            Text(title, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
internal fun readingAccent(warning: Boolean): Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    return if (warning) {
        if (dark) Color(0xFFFFC477) else Color(0xFF814400)
    } else {
        if (dark) Color(0xFF61E2CB) else Color(0xFF006457)
    }
}

/** Local, stable covers never send the research title to an image service. */
@Composable
internal fun ResearchCover(topic: String) {
    val index = (topic.hashCode() and Int.MAX_VALUE) % 3
    val start = listOf(Color(0xFF24245A), Color(0xFF07253C), Color(0xFF402337))[index]
    val end = listOf(Color(0xFF7055DE), Color(0xFF007496), Color(0xFFCC5179))[index]
    val ink = listOf(Color(0xFF9EF3EA), Color(0xFF7BEFDA), Color(0xFFFFD480))[index]
    Canvas(Modifier.size(66.dp).clip(RoundedCornerShape(16.dp)).background(Brush.linearGradient(listOf(start, end)))) {
        drawCircle(ink, size.width * 0.065f, Offset(size.width * 0.23f, size.height * 0.24f))
        repeat(14) { line ->
            val path = Path()
            for (i in 0..48) {
                val x = i / 48f
                val wave = sin((x * (1.7 + index * 0.42) + line * 0.045) * PI).toFloat()
                val y = 0.68f - x * 0.32f + line * 0.017f + wave * (0.17f + 0.06f * x)
                if (i == 0) path.moveTo(0f, y * size.height) else path.lineTo(x * size.width, y * size.height)
            }
            drawPath(path, ink.copy(alpha = 1f - line * 0.042f), style = Stroke(0.76.dp.toPx()))
        }
    }
}
