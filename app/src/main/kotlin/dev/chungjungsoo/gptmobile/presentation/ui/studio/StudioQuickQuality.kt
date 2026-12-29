package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import kotlin.math.roundToInt

/** Material handles dragging, keyboard and accessibility. The canvas only paints the rail. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudioQuickQuality(quality: StudioQuality, onChange: (StudioQuality) -> Unit) {
    val colours = MaterialTheme.colorScheme
    val enabled = quickMotionEnabled()
    val pro = quality >= StudioQuality.PRO
    val label = quality.name.lowercase().replaceFirstChar { it.uppercase() }
    val last = StudioQuality.entries.lastIndex
    val position by animateFloatAsState(
        quality.ordinal.toFloat() / last,
        tween(if (enabled) 220 else 0),
        label = "Image quality level"
    )
    val track by animateColorAsState(
        if (quality == StudioQuality.ULTRA) {
            Color(0xFF9648EA)
        } else if (pro) {
            Color(0xFF1C509B)
        } else {
            colours.primary
        },
        tween(if (enabled) 360 else 0),
        label = "Image quality colour"
    )
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Quality", Modifier.weight(1f), fontSize = 15.sp)
        Text(
            label,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = if (pro && colours.surface.luminance() < .35f) Color(0xFF9ECEFF) else colours.primary
        )
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxWidth().height(22.dp)) {
            val inset = 10.dp.toPx()
            val travel = (size.width - 2 * inset).coerceAtLeast(0f)
            fun point(t: Float) = Offset(inset + travel * if (rtl) 1f - t else t, center.y)
            val stroke = 15.dp.toPx()
            drawLine(colours.onSurface.copy(.16f), point(0f), point(1f), stroke, StrokeCap.Round)
            drawLine(track, point(0f), point(position), stroke, StrokeCap.Round)
            for (i in 0..last) {
                val stop = i.toFloat() / last
                val dot = if (stop > position) {
                    colours.onSurface
                } else if (track.luminance() < .35f) {
                    Color.White
                } else {
                    Color.Black
                }
                drawCircle(dot.copy(alpha = .75f), 2.dp.toPx(), point(stop))
            }
            drawCircle(Color.Black.copy(.15f), 10.dp.toPx(), point(position))
            drawCircle(Color.White, 9.5.dp.toPx(), point(position))
        }
        Slider(
            value = quality.ordinal.toFloat(),
            onValueChange = { onChange(StudioQuality.entries[it.roundToInt().coerceIn(0, last)]) },
            valueRange = 0f..last.toFloat(),
            steps = last - 1,
            thumb = { Spacer(Modifier.size(20.dp)) },
            track = { Spacer(Modifier.fillMaxWidth().height(15.dp)) },
            modifier = Modifier.fillMaxWidth().testTag("studio.quick.quality")
                .semantics {
                    contentDescription = "Image quality"
                    stateDescription = label
                }
        )
    }
}
