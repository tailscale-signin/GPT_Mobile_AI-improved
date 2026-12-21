package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceMotionEnabled
import kotlinx.coroutines.delay

internal val LocalUltraEnabled = staticCompositionLocalOf { false }

internal fun ultraPurple(surface: Color): Color =
    if (surface.luminance() < 0.35f) Color(0xFFD8B4FE) else Color(0xFF6D28B0)

@Composable
internal fun ultraSliderColor(effort: IntelligenceEffort, normal: Color, surface: Color): Color {
    val target = if (effort == IntelligenceEffort.ULTRA) ultraPurple(surface) else normal
    return animateColorAsState(target, tween(if (voiceMotionEnabled()) 240 else 0), label = "intelligence slider color").value
}

/** Small, staggered bursts are drawn on the slider without changing its semantics or layout. */
internal fun Modifier.ultraStars(effort: IntelligenceEffort, color: Color): Modifier = composed {
    if (effort != IntelligenceEffort.ULTRA || LocalReadingComfort.current.reduceDecorativeEffects || !voiceMotionEnabled()) return@composed this
    val phase = remember { Animatable(0f) }
    LaunchedEffect(phase) {
        while (true) {
            phase.snapTo(0f)
            phase.animateTo(1f, tween(950))
            delay(850)
        }
    }
    drawWithContent {
        drawContent()
        repeat(4) { index ->
            val progress = ((phase.value - index * 0.09f) / 0.68f).coerceIn(0f, 1f)
            val alpha = 0.85f * (1f - kotlin.math.abs(2f * progress - 1f))
            if (alpha > 0f) {
                val point = Offset(size.width * (0.21f + index * 0.19f), size.height * (0.56f - 0.35f * progress))
                val radius = (2.5f + (index % 2)).dp.toPx()
                val tint = color.copy(alpha = alpha)
                drawLine(tint, point.copy(x = point.x - radius), point.copy(x = point.x + radius), 1.1.dp.toPx(), StrokeCap.Round)
                drawLine(tint, point.copy(y = point.y - radius), point.copy(y = point.y + radius), 1.1.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun UltraDecoratedSlider(
    effort: IntelligenceEffort,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val accent = ultraSliderColor(effort, scheme.primary, scheme.surface)
    Box {
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            modifier = modifier,
            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
        )
        Box(Modifier.matchParentSize().ultraStars(effort, accent))
    }
}
