package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

internal val ultraPromptInkSurface = Color(0xFF5120B7)
private const val PERIOD_MS = 9000L

/** A decorative sibling behind the existing selectable prompt. It never measures the text or handles input. */
@Composable
internal fun BoxScope.UltraPromptTrail(accent: Color, photos: Boolean, animate: Boolean, tap: Float) {
    val motion = animate && LocalReadingMotionEnabled.current && !LocalReadingComfort.current.reduceDecorativeEffects
    var visible by remember { mutableStateOf(false) }
    val clock = remember { mutableLongStateOf(0L) }
    if (motion && visible) {
        LaunchedEffect(Unit) {
            val start = withInfiniteAnimationFrameMillis { it } - clock.longValue
            var last = -32L
            while (true) {
                val elapsed = withInfiniteAnimationFrameMillis { it } - start
                if (elapsed - last >= 32L) {
                    clock.longValue = elapsed % PERIOD_MS
                    last = elapsed
                }
            }
        }
    }
    val visibility = if (motion) {
        Modifier.onGloballyPositioned { visible = it.isAttached && !it.boundsInWindow().isEmpty }
    } else {
        Modifier
    }
    val radius = if (photos) 24f else 32f
    Spacer(
        Modifier.matchParentSize().then(visibility).graphicsLayer().drawWithCache {
            val corner = CornerRadius(radius.dp.toPx())
            val gradient = Brush.linearGradient(
                listOf(accentTone(accent), Color(0xFF543699), Color(0xFF6924AA)),
                start = Offset.Zero,
                end = Offset(size.width, size.height * .65f)
            )
            val glow = Brush.radialGradient(
                listOf(Color(0x449D62E8), Color.Transparent),
                center = Offset(size.width * .8f, size.height * .12f),
                radius = size.width.coerceAtLeast(1f) * .68f
            )
            val insetPx = 7.dp.toPx()
            val star = Path().apply {
                moveTo(0f, -4.dp.toPx())
                lineTo(1.dp.toPx(), -1.dp.toPx())
                lineTo(3.dp.toPx(), 0f)
                lineTo(1.dp.toPx(), 1.dp.toPx())
                lineTo(0f, 4.dp.toPx())
                lineTo(-1.dp.toPx(), 1.dp.toPx())
                lineTo(-3.dp.toPx(), 0f)
                lineTo(-1.dp.toPx(), -1.dp.toPx())
                close()
            }
            onDrawBehind {
                val phase = clock.longValue * (2.0 * PI / PERIOD_MS)
                val light = (.5 + .5 * cos(phase)).toFloat()
                drawRoundRect(gradient, cornerRadius = corner)
                drawRoundRect(glow, cornerRadius = corner, alpha = .28f + .65f * light)
                if (tap > 0f) drawRoundRect(Color.White, cornerRadius = corner, alpha = tap * .06f)
                if (size.width >= 60.dp.toPx() && size.height >= 32.dp.toPx()) {
                    withTransform({ translate(size.width * .71f, insetPx) }) {
                        drawPath(star, Color.White, .22f + .45f * light)
                    }
                    withTransform({ translate(size.width * .32f, size.height - insetPx) }) {
                        drawPath(star, Color.White, .65f - .4f * light)
                    }
                }
            }
        }
    )
}

// Keep the actual accent on the leading rim. Darken only the ink area, even for white and pastel themes.
private fun accentTone(accent: Color): Color {
    val low = minOf(accent.red, accent.green, accent.blue)
    val span = maxOf(accent.red, accent.green, accent.blue) - low
    if (span < .047f) return Color(0xFF404969)
    fun channel(value: Float) = (.88f * (value - low) / span + .12f * value) * .91f
    val saturated = Color(channel(accent.red), channel(accent.green), channel(accent.blue))
    val scale = sqrt(.106f / saturated.luminance().coerceAtLeast(.106f))
    return Color(saturated.red * scale, saturated.green * scale, saturated.blue * scale)
}
