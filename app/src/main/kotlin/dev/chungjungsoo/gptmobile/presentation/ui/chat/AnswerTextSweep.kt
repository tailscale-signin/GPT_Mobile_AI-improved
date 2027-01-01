package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp

/** The screen owns the one-shot clock. No paragraph starts or restarts a sweep. */
internal val LocalAnswerSweep = compositionLocalOf<State<Float>?> { null }
internal val LocalAnswerSweepArea = compositionLocalOf<AnswerSweepArea?> { null }

/** Shared coordinates keep short headings, nested lists and individual table cells in phase. */
internal class AnswerSweepArea(val progress: State<Float>, val accent: Color, val shine: Color) {
    var left by mutableFloatStateOf(0f)
        private set
    var width by mutableFloatStateOf(0f)
        private set
    val measure = Modifier.onGloballyPositioned {
        left = it.positionInRoot().x
        width = it.size.width.toFloat()
    }
}

@Composable
internal fun rememberAnswerSweepArea(enabled: Boolean): AnswerSweepArea? {
    if (!enabled) return null
    val progress = LocalAnswerSweep.current ?: return null
    val colors = MaterialTheme.colorScheme
    val tint = LocalReplyTint.current
    if (tint != null) {
        return remember(progress, tint, colors.surface) {
            val ink = tint.inkOn(colors.surface)
            AnswerSweepArea(progress, ink.base, ink.shine)
        }
    }
    return remember(progress, colors.primary, colors.onSurface, colors.surface) {
        val accent = previewAccent(colors.primary, colors.onSurface, colors.surface)
        val lift = if (colors.surface.luminance() < 0.5f) 0.48f else 0.2f
        val lifted = previewAccent(lerp(accent, Color.White, lift), colors.onSurface, colors.surface)
        // Only substitute a neutral stop when both colors would disappear into the text.
        val shine = if (previewColourDistance(accent, colors.onSurface) < 0.25f && previewColourDistance(lifted, colors.onSurface) < 0.25f) {
            previewHighlight(accent, colors.onSurface, colors.surface)
        } else {
            lifted
        }
        AnswerSweepArea(progress, accent, shine)
    }
}

/**
 * Applied directly to the visible answer glyphs, inside selection ink and outside the
 * streaming mask. Reuse the drawn text for a faint halo without drawing the Markdown
 * subtree or invoking its delivery callbacks a second time.
 */
@Composable
internal fun rememberAnswerTextSweep(): Modifier {
    val area = LocalAnswerSweepArea.current ?: return Modifier
    return remember(area) {
        var visible by mutableStateOf(Rect.Zero)
        val inView by derivedStateOf { !visible.isEmpty }
        var left by mutableFloatStateOf(0f)
        Modifier.onGloballyPositioned {
            val origin = it.positionInRoot()
            left = origin.x
            visible = it.boundsInRoot().translate(-origin)
        }.graphicsLayer().drawWithCache {
            // Scrolling changes the viewport clip, but leaves the band and layer reusable.
            val answerWidth = area.width
            if (answerWidth <= 0f || !inView) return@drawWithCache onDrawWithContent { drawContent() }
            val glyphs = obtainGraphicsLayer()
            val width = answerWidth * ANSWER_SWEEP_WIDTH
            val accent = area.accent
            val clear = accent.copy(alpha = 0f)
            val band = Brush.horizontalGradient(
                0f to clear,
                0.32f to accent,
                0.5f to area.shine,
                0.68f to accent,
                1f to clear,
                endX = width
            )
            val halo = Brush.horizontalGradient(0f to clear, 0.5f to accent, 1f to clear, endX = width)
            val radius = 0.9.dp.toPx()
            val paint = Paint()
            onDrawWithContent {
                val progress = area.progress.value
                val opacity = answerSweepOpacity(progress)
                val clip = visible
                val x = area.left - left + answerWidth * answerSweepLeft(progress)
                if (opacity <= 0f || x >= clip.right || x + width <= clip.left) {
                    drawContent()
                    return@onDrawWithContent
                }
                val scope = this
                glyphs.record { scope.drawContent() }
                // Bound the temporary layer to the viewport even for very long code or prose.
                val canvas = drawContext.canvas
                canvas.saveLayer(clip, paint)
                try {
                    canvas.clipRect(clip)
                    translate(left = -radius) { drawLayer(glyphs) }
                    translate(left = radius) { drawLayer(glyphs) }
                    translate(top = -radius) { drawLayer(glyphs) }
                    translate(top = radius) { drawLayer(glyphs) }
                    val origin = clip.topLeft - Offset(x, 0f)
                    translate(left = x) {
                        drawRect(halo, origin, clip.size, 0.22f * opacity, blendMode = BlendMode.SrcIn)
                    }
                    drawLayer(glyphs)
                    translate(left = x) {
                        drawRect(band, origin, clip.size, opacity, blendMode = BlendMode.SrcAtop)
                    }
                } finally {
                    canvas.restore()
                }
            }
        }
    }
}
