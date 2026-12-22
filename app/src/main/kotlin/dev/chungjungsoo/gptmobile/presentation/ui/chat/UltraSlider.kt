package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceMotionEnabled
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.delay

internal val LocalUltraEnabled = staticCompositionLocalOf { false }
internal val ProNavy = Color(0xFF173B70)
internal val ProTint = Color(0xFFDCE8FF)

internal fun proSliderColor(surface: Color): Color =
    if (surface.luminance() < 0.35f) Color(0xFF91B9FF) else ProNavy

internal fun ultraPurple(surface: Color): Color =
    if (surface.luminance() < 0.35f) Color(0xFFD8B4FE) else Color(0xFF6D28B0)

@Composable
internal fun ultraSliderColor(effort: IntelligenceEffort, normal: Color, surface: Color): Color {
    val target = when (effort) {
        IntelligenceEffort.ULTRA -> ultraPurple(surface)
        IntelligenceEffort.PRO -> proSliderColor(surface)
        else -> normal
    }
    return animateColorAsState(target, tween(if (voiceMotionEnabled()) 240 else 0), label = "intelligence slider color").value
}

/** Decorative glints remain outside the touch and accessibility semantics of the slider. */
internal fun Modifier.ultraStars(effort: IntelligenceEffort, color: Color, enabled: Boolean = true): Modifier = composed {
    if (!enabled || LocalReadingComfort.current.reduceDecorativeEffects || !voiceMotionEnabled()) return@composed this
    val selected = effort == IntelligenceEffort.ULTRA
    val phase = remember { Animatable(0f) }
    LaunchedEffect(selected) {
        while (true) {
            phase.snapTo(0f)
            phase.animateTo(1f, tween(if (selected) 1800 else 2600, easing = LinearEasing))
            delay(if (selected) 250 else 900)
        }
    }
    drawWithContent {
        drawContent()
        val count = if (selected) 8 else 3
        repeat(count) { index ->
            val progress = ((phase.value - index * 0.075f) / 0.42f).coerceIn(0f, 1f)
            val alpha = sin(PI * progress).toFloat().coerceAtLeast(0f) * if (selected) 0.95f else 0.55f
            if (alpha > 0.01f) {
                val fraction = if (selected) 0.12f + index * 0.15f else 0.76f + index * 0.10f
                val x = size.width * if (layoutDirection == LayoutDirection.Rtl) 1f - fraction else fraction
                val y = size.height * (0.5f + if (index % 2 == 0) -0.27f else 0.27f)
                val center = Offset(x, y)
                val radius = (2.5f + index % 3).dp.toPx() * (0.55f + alpha * 0.45f)
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(color.copy(alpha = alpha * 0.35f), Color.Transparent),
                        center = center,
                        radius = radius * 3f
                    ),
                    radius = radius * 3f,
                    center = center
                )
                val star = Path().apply {
                    moveTo(x, y - radius)
                    lineTo(x + radius * 0.25f, y - radius * 0.25f)
                    lineTo(x + radius, y)
                    lineTo(x + radius * 0.25f, y + radius * 0.25f)
                    lineTo(x, y + radius)
                    lineTo(x - radius * 0.25f, y + radius * 0.25f)
                    lineTo(x - radius, y)
                    lineTo(x - radius * 0.25f, y - radius * 0.25f)
                    close()
                }
                drawPath(star, color.copy(alpha = alpha))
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
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        steps = steps,
        enabled = enabled,
        modifier = modifier.ultraStars(effort, ultraPurple(scheme.surface), LocalUltraEnabled.current && enabled),
        colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
    )
}
