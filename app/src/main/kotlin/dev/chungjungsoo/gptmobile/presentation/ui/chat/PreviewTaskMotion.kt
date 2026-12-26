package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.diagnostics.FrameEffectPressure
import dev.chungjungsoo.gptmobile.presentation.theme.contrastRatio
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.delay

/** One pass from the activity glyph through the final dot. */
internal const val PREVIEW_GRADIENT_MILLIS = 1933L
internal const val PREVIEW_GRADIENT_WIDTH = 2.5f
internal const val PREVIEW_ROTATION_MILLIS = 4800L
internal const val PREVIEW_PULSE_MILLIS = 2400L
internal const val PREVIEW_PULSE_OFFSET_MILLIS = 300L
internal const val PREVIEW_ARRANGEMENT_MILLIS = 14_400L
internal const val PREVIEW_DOTS_MILLIS = 1800L
internal const val PREVIEW_SETTLE_MILLIS = 1000
internal const val PREVIEW_SETTLED_ALPHA = 0.40f

/** Redraw interval while the app is short of frames. The pan is slow enough to stay smooth. */
internal const val PREVIEW_PRESSURE_FRAME_MILLIS = 50L
internal val PREVIEW_ICON_SIZE = 18.dp

/**
 * One frame clock for every moving part of a feed. The gradient, squares and dots each derive their
 * own phase from it, so they stay independent, and a new text or a pause never restarts any of them.
 * Read [millis] only while drawing.
 */
@Stable
internal class PreviewClock {
    var millis by mutableLongStateOf(0L)
        private set

    /** False for reduced motion or a background app. Frame pressure slows redraws but never stops them. */
    var animated by mutableStateOf(false)
        internal set

    /** Nanoseconds that do not fill a millisecond yet, so slow drift cannot build up. */
    private var remainder = 0L

    internal suspend fun run(durationScale: Float, frameInterval: Long = 0L) {
        var previous = withInfiniteAnimationFrameNanos { it }
        while (true) {
            if (frameInterval > 0L) delay(frameInterval)
            withInfiniteAnimationFrameNanos { now ->
                val elapsed = ((now - previous).coerceAtLeast(0L) / durationScale).toLong() + remainder
                previous = now
                remainder = elapsed % NANOS_PER_MILLI
                millis += elapsed / NANOS_PER_MILLI
            }
        }
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

/** Runs only while something is live, visible and allowed to move. Pausing keeps the phase. */
@Composable
internal fun rememberPreviewClock(live: Boolean, visible: Boolean): PreviewClock {
    val clock = remember { PreviewClock() }
    val motion = rememberPreviewMotionAllowed()
    val reduced by FrameEffectPressure.guard.reduced.collectAsStateWithLifecycle()
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val running = live && visible && motion && scale > 0f
    SideEffect { clock.animated = running }
    LaunchedEffect(clock, running, scale, reduced) {
        if (running) clock.run(scale, if (reduced) PREVIEW_PRESSURE_FRAME_MILLIS else 0L)
    }
    return clock
}

/** A foreground app with system animations on. Unlike decorative effects, this ignores frame pressure. */
@Composable
internal fun rememberPreviewMotionAllowed(): Boolean {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.CREATED)
    val durationScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    return lifecycle.isAtLeast(Lifecycle.State.STARTED) &&
        durationScale > 0f &&
        !dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort.current.reduceDecorativeEffects
}

/** A wrap happens off the glyphs, when both ends of the brush show the base tint. */
internal fun previewGradientPhase(millis: Long): Float =
    millis.mod(PREVIEW_GRADIENT_MILLIS).toFloat() / PREVIEW_GRADIENT_MILLIS

internal fun previewGradientOffset(phase: Float, rtl: Boolean): Float =
    (PREVIEW_GRADIENT_WIDTH - 1f) * (if (rtl) -phase else phase - 1f)

internal fun previewSquareRotation(millis: Long): Float = millis.mod(PREVIEW_ROTATION_MILLIS).toFloat() / PREVIEW_ROTATION_MILLIS * 360f

/** 0..1 for one square. Each square starts 300 ms after the one before it. */
internal fun previewSquarePulse(millis: Long, index: Int): Float {
    val phase = (millis - index * PREVIEW_PULSE_OFFSET_MILLIS).mod(PREVIEW_PULSE_MILLIS).toFloat() / PREVIEW_PULSE_MILLIS
    return (1f - cos(phase * 2f * PI.toFloat())) / 2f
}

/** Mostly 0. Once in every cycle the squares glide into an offset pinwheel and return. */
internal fun previewSquareShift(millis: Long): Float {
    val phase = millis.mod(PREVIEW_ARRANGEMENT_MILLIS).toFloat() / PREVIEW_ARRANGEMENT_MILLIS
    val window = ((phase - 0.6f) / 0.3f).coerceIn(0f, 1f)
    return sin(window * PI.toFloat())
}

/** Dots fade one after another. The value never reaches zero, so the width stays visible. */
internal fun previewDotAlpha(millis: Long, index: Int): Float {
    val phase = (millis - index * (PREVIEW_DOTS_MILLIS / 6)).mod(PREVIEW_DOTS_MILLIS).toFloat() / PREVIEW_DOTS_MILLIS
    return 0.28f + 0.72f * (1f - cos(phase * 2f * PI.toFloat())) / 2f
}

/**
 * Only a handoff fades a previously active row. A short gap between two tasks keeps its last
 * brightness. An already settled row (including restored history) starts at the final opacity.
 */
@Composable
internal fun rememberPreviewOpacity(live: Boolean, animate: Boolean, awaitNext: Boolean = false): State<Float> {
    var wasBright by remember { mutableStateOf(live) }
    val bright = live || (awaitNext && wasBright)
    SideEffect { wasBright = bright }
    val target = if (bright) 1f else PREVIEW_SETTLED_ALPHA
    val fade = animateFloatAsState(
        target,
        if (animate && !bright) tween(PREVIEW_SETTLE_MILLIS, easing = LinearEasing) else snap(),
        label = "preview_opacity"
    )
    // Snap on this very frame, including when a partially faded group resumes.
    return if (bright || !animate) rememberUpdatedState(target) else fade
}

/** The layer above owns opacity. Colour mixing alone gives a slight theme tint to finished text. */
internal fun previewSettled(text: Color, accent: Color): Color = lerp(text, accent, 0.16f).copy(alpha = 1f)

/** Theme accent for text, moved toward the text colour only as far as readable contrast needs. */
internal fun previewAccent(accent: Color, text: Color, background: Color): Color {
    val opaque = accent.copy(alpha = 1f)
    if (contrastRatio(opaque, background) >= MINIMUM_CONTRAST) return opaque
    val ink = text.copy(alpha = 1f)
    return (1..10).asSequence().map { lerp(opaque, ink, it / 10f) }.firstOrNull { contrastRatio(it, background) >= MINIMUM_CONTRAST } ?: ink
}

/**
 * Prefer a bright theme highlight. A pale or near-black accent may need a neutral contrast stop
 * to keep the moving band visible on its background.
 */
internal fun previewHighlight(accent: Color, text: Color, background: Color): Color {
    val target = if (background.luminance() < 0.5f) Color.White else Color.Black
    val shine = previewAccent(lerp(accent, target, 0.85f), text, background)
    if (previewColourDistance(accent, shine) >= 0.35f) return shine
    val shades = if (background.luminance() < 0.18f) CONTRAST_GREY..255 else CONTRAST_GREY downTo 0
    val neutral = shades.asSequence().map { Color(it, it, it) }.firstOrNull { contrastRatio(it, background) >= MINIMUM_CONTRAST } ?: return shine
    return if (previewColourDistance(accent, neutral) > previewColourDistance(accent, shine)) neutral else shine
}

/** Straight-line distance in sRGB, from 0 for the same colour to about 1.7 for black and white. */
internal fun previewColourDistance(first: Color, second: Color): Float {
    val red = first.red - second.red
    val green = first.green - second.green
    val blue = first.blue - second.blue
    return sqrt(red * red + green * green + blue * blue)
}

/**
 * One brush covers the icon, text and ellipsis together. The brush is built once per size and theme;
 * each frame moves only the colour. All stops stay opaque.
 */
internal fun Modifier.previewGradient(clock: PreviewClock, accent: Color, highlight: Color): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val width = size.width * PREVIEW_GRADIENT_WIDTH
        val edge = 1f / PREVIEW_GRADIENT_WIDTH
        val brush = Brush.linearGradient(
            edge to accent,
            0.5f to highlight,
            1f - edge to accent,
            start = Offset.Zero,
            end = Offset(width.coerceAtLeast(1f), 0f)
        )
        val rtl = layoutDirection == LayoutDirection.Rtl
        val area = Size(width, size.height)
        onDrawWithContent {
            drawContent()
            if (clock.animated) {
                val phase = previewGradientPhase(clock.millis)
                translate(left = size.width * previewGradientOffset(phase, rtl)) {
                    drawRect(brush, size = area, blendMode = BlendMode.SrcAtop)
                }
            }
        }
    }

/** Four rounded squares in a fixed box. The box never changes size, so the text beside it never moves. */
@Composable
internal fun PreviewSquares(clock: PreviewClock, color: Color, modifier: Modifier = Modifier, size: Dp = PREVIEW_ICON_SIZE) {
    Canvas(modifier.size(size)) {
        if (clock.animated) {
            val millis = clock.millis
            rotate(previewSquareRotation(millis)) { squares(color, previewSquareShift(millis)) { previewSquarePulse(millis, it) } }
        } else {
            squares(color, shift = 0f) { 0.7f }
        }
    }
}

private inline fun DrawScope.squares(color: Color, shift: Float, pulse: (Int) -> Float) {
    val unit = size.minDimension
    for (index in 0 until 4) {
        val strength = pulse(index)
        val side = unit * (0.22f + 0.13f * strength)
        // Clockwise from the top left. Shifting slides neighbours apart along the turning direction.
        val x = if (index == 0 || index == 3) -1f else 1f
        val y = if (index < 2) -1f else 1f
        val spread = unit * (0.21f + 0.02f * shift)
        val slide = unit * 0.10f * shift
        val centerX = center.x + x * spread + (if (index % 2 == 0) -y * slide else 0f)
        val centerY = center.y + y * spread + (if (index % 2 == 1) x * slide else 0f)
        drawRoundRect(
            color = color,
            topLeft = Offset(centerX - side / 2f, centerY - side / 2f),
            size = Size(side, side),
            cornerRadius = CornerRadius(side * 0.28f),
            alpha = 0.45f + 0.55f * strength
        )
    }
}

/** Three dots with a constant width, drawn separately from the text so new words never move them apart. */
@Composable
internal fun PreviewDots(clock: PreviewClock, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 16.dp, height = 12.dp)) {
        val radius = 1.4.dp.toPx()
        val step = 5.dp.toPx()
        for (index in 0 until 3) {
            drawCircle(
                color,
                radius,
                Offset(radius + 2.dp.toPx() + index * step, size.height - radius - 1.dp.toPx()),
                alpha = if (clock.animated) previewDotAlpha(clock.millis, index) else 0.8f
            )
        }
    }
}

private const val MINIMUM_CONTRAST = 4.5
private const val CONTRAST_GREY = 0x5F
