package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.LayoutDirection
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
    val clock = rememberPreviewClock(motion, visible)
    val visibility = if (motion) {
        Modifier.onGloballyPositioned { visible = it.isAttached && !it.boundsInWindow().isEmpty }
    } else {
        Modifier
    }
    val radius = if (photos) 24f else 32f
    Spacer(
        Modifier.matchParentSize().then(visibility).graphicsLayer().drawWithCache {
            val corner = CornerRadius(radius.dp.toPx())
            val rtl = layoutDirection == LayoutDirection.Rtl
            fun x(position: Float) = if (rtl) size.width - position else position
            val gradient = Brush.linearGradient(
                listOf(accentTone(accent), Color(0xFF543699), Color(0xFF762BC3)),
                start = Offset(x(0f), 0f),
                end = Offset(x(size.width), size.height * .65f)
            )
            val glow = Brush.radialGradient(
                listOf(Color(0x449D62E8), Color.Transparent),
                center = Offset(x(size.width * .8f), size.height * .12f),
                radius = size.width.coerceAtLeast(1f) * .68f
            )
            val horizon = Brush.radialGradient(
                listOf(Color(0x38BD7AFF), Color(0x148F6ACA), Color.Transparent),
                center = Offset(x(size.width * .66f), size.height * 1.15f),
                radius = size.width.coerceAtLeast(1f) * .8f
            )
            val insetPx = 7.dp.toPx()
            val starX = x(size.width - 16.dp.toPx())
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
                val phase = (clock.millis % PERIOD_MS) * (2.0 * PI / PERIOD_MS)
                val light = (.5 + .5 * cos(phase)).toFloat()
                drawRoundRect(gradient, cornerRadius = corner)
                drawRoundRect(glow, cornerRadius = corner, alpha = .28f + .65f * light)
                drawRoundRect(horizon, cornerRadius = corner, alpha = .3f + .4f * light)
                if (tap > 0f) drawRoundRect(Color.White, cornerRadius = corner, alpha = tap * .06f)
                if (size.width >= 60.dp.toPx() && size.height >= 32.dp.toPx()) {
                    withTransform({ translate(x(size.width * .71f), insetPx) }) {
                        drawPath(star, Color.White, .22f + .45f * light)
                    }
                    withTransform({ translate(starX, size.height * .74f) }) {
                        drawPath(star, Color(0xFFFFF1FF), .96f - .15f * light)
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
