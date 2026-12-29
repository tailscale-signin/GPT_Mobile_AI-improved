package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/** Decorative only. Cache the strands across progress updates and honour the active theme. */
@Composable
internal fun VoiceSetupWave(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Spacer(
        modifier.fillMaxWidth().height(140.dp).drawWithCache {
            val edge = colors.primary.copy(alpha = 0f)
            val accent = lerp(colors.primary, colors.secondary, .36f)
            val sheen = lerp(colors.primary, colors.onBackground, .24f)
            val gradient = Brush.horizontalGradient(0f to edge, .24f to accent, .52f to sheen, .78f to colors.primary, 1f to edge)
            val halo = Brush.radialGradient(
                listOf(colors.primary.copy(alpha = .14f), edge),
                center = Offset(size.width / 2f, size.height / 2f),
                radius = size.height.coerceAtLeast(1f)
            )
            val strands = List(29) { i ->
                val phase = (i - 14) / 14f
                Path().apply {
                    repeat(105) { index ->
                        val t = index / 104f
                        val envelope = sin(t * PI).toFloat()
                        val twist = sin(t * 3.6 * PI - .92 + phase * 1.3).toFloat()
                        val ripple = sin(t * 6.4 * PI + phase * 2.3).toFloat()
                        val x = size.width * t
                        val y = size.height * (.50f + envelope * (.32f * twist + .065f * ripple))
                        if (index == 0) moveTo(x, y) else lineTo(x, y)
                    }
                }
            }
            val thin = Stroke(.7.dp.toPx())
            val bright = Stroke(1.45.dp.toPx())
            val glow = Stroke(7.dp.toPx())
            onDrawBehind {
                drawRect(halo)
                strands.forEachIndexed { index, strand ->
                    val lit = index == 3 || index == 14 || index == 25
                    if (lit) drawPath(strand, gradient, alpha = .075f, style = glow)
                    drawPath(strand, gradient, alpha = if (lit) .96f else .36f, style = if (lit) bright else thin)
                }
            }
        }
    )
}
