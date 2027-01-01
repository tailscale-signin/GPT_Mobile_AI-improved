package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.runtime.key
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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

/** One pass across the active text. */
internal const val PREVIEW_GRADIENT_MILLIS = 1933L
internal const val PREVIEW_GRADIENT_WIDTH = 2.5f
internal const val PREVIEW_ROTATION_MILLIS = 4800L
internal const val PREVIEW_PULSE_MILLIS = 2400L
internal const val PREVIEW_PULSE_OFFSET_MILLIS = 300L
internal const val PREVIEW_ARRANGEMENT_MILLIS = 14_400L
internal const val PREVIEW_SETTLE_MILLIS = 1000

/** Redraw interval while the app is short of frames. The pan is slow enough to stay smooth. */
internal const val PREVIEW_PRESSURE_FRAME_MILLIS = 50L
internal val PREVIEW_ICON_SIZE = 18.dp

/**
 * The active label and timeline indicators keep their phase across text changes and pauses.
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
internal fun rememberPreviewClock(
    live: Boolean,
    visible: Boolean,
    motion: Boolean = rememberPreviewMotionAllowed(),
    ambient: Boolean = false
): PreviewClock {
    val clock = remember { PreviewClock() }
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val running = live && visible && motion && scale > 0f
    SideEffect { clock.animated = running }
    if (running) {
        val reduced by FrameEffectPressure.guard.reduced.collectAsStateWithLifecycle()
        LaunchedEffect(clock, scale, reduced, ambient) {
            // Keep the same phase across delivery. The idle sky drifts at one eighth speed.
            val interval = when {
                ambient -> 80L
                reduced -> PREVIEW_PRESSURE_FRAME_MILLIS
                else -> 0L
            }
            clock.run(if (ambient) scale * 8f else scale, interval)
        }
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

/** An active task gets the accent immediately. Only the old label settles into grey. */
@Composable
internal fun rememberPreviewInk(active: Boolean, animate: Boolean, accent: Color, settled: Color): State<Color> {
    val target = if (active) accent else settled
    if (!animate) return rememberUpdatedState(target)
    // Only handoffs animate. A new palette must be readable on its first frame.
    val fade = key(accent, settled) {
        animateColorAsState(
            target,
            if (active) snap() else tween(PREVIEW_SETTLE_MILLIS, easing = LinearEasing),
            label = "preview_ink"
        )
    }
    return if (active) rememberUpdatedState(target) else fade
}

/** Resolve the scene before applying the optional, animated activity background. */
internal fun previewCanvas(base: Color, tint: Color = Color.Transparent): Color {
    // A restored RGB canvas may lack the alpha byte. Transparent overlays must stay transparent.
    val canvas = if (base.alpha == 0f) base.copy(alpha = 1f) else base
    return if (tint.alpha == 0f) canvas else tint.compositeOver(canvas)
}

/** Summaries keep full contrast, even while the activity above them settles. */
internal fun previewSummaryInk(background: Color): Color =
    if (contrastRatio(Color.White, background) >= contrastRatio(Color.Black, background)) Color.White else Color.Black

internal fun previewSettledInk(background: Color): Color {
    val foreground = previewSummaryInk(background)
    val grey = if (foreground == Color.White) Color(0xFFA6A6A6) else Color(0xFF646464)
    return previewAccent(grey, foreground, background)
}

/** Theme accent for text, moved toward the text colour only as far as readable contrast needs. */
internal fun previewAccent(accent: Color, text: Color, background: Color): Color {
    val opaque = accent.copy(alpha = 1f)
    if (contrastRatio(opaque, background) >= MINIMUM_CONTRAST) return opaque
    val ink = text.copy(alpha = 1f).takeIf { contrastRatio(it, background) >= MINIMUM_CONTRAST } ?: previewSummaryInk(background)
    return (1..10).asSequence().map { lerp(opaque, ink, it / 10f) }.firstOrNull { contrastRatio(it, background) >= MINIMUM_CONTRAST } ?: ink
}

/** Keep the theme hue and choose a saturated stop with readable contrast. */
internal fun previewHighlight(accent: Color, text: Color, background: Color): Color {
    val high = maxOf(accent.red, accent.green, accent.blue)
    val low = minOf(accent.red, accent.green, accent.blue)
    val range = high - low
    val hue = if (range < 0.03f) {
        Color(0xFF00D9C7)
    } else {
        Color((accent.red - low) / range, (accent.green - low) / range, (accent.blue - low) / range)
    }
    // If the hue alone cannot give enough separation, use its nearest saturated neighbour.
    val neighbours = listOf(Color.Cyan, Color.Magenta, Color.Yellow, Color.Green, Color.Blue, Color.Red)
        .sortedBy { previewColourDistance(hue, it) }
    for (candidate in listOf(hue) + neighbours.map { lerp(hue, it, 0.55f) }) {
        for (index in 0..20) {
            val stop = if (index <= 10) lerp(candidate, Color.Black, index / 11f) else lerp(candidate, Color.White, (index - 10) / 11f)
            if (contrastRatio(stop, background) >= MINIMUM_CONTRAST && previewColourDistance(stop, accent) >= 0.35f) return stop
        }
    }
    return previewAccent(hue, text, background)
}

/** Straight-line distance in sRGB, from 0 for the same colour to about 1.7 for black and white. */
internal fun previewColourDistance(first: Color, second: Color): Float {
    val red = first.red - second.red
    val green = first.green - second.green
    val blue = first.blue - second.blue
    return sqrt(red * red + green * green + blue * blue)
}

/**
 * The active text owns the brush. Each frame moves only the colour. All stops stay opaque.
 */
internal fun Modifier.previewGradient(clock: PreviewClock, accent: Color, highlight: Color, speed: Long = 1L): Modifier = this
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
                val phase = previewGradientPhase(clock.millis * speed)
                translate(left = size.width * previewGradientOffset(phase, rtl)) {
                    drawRect(brush, size = area, blendMode = BlendMode.SrcAtop)
                }
            }
        }
    }

/** Reuse the visible preview clock so the icon and text pause together. */
@Composable
internal fun PreviewSquares(clock: PreviewClock?, color: Color, modifier: Modifier = Modifier, size: Dp = PREVIEW_ICON_SIZE) {
    val tint = LocalReplyTint.current
    androidx.compose.foundation.layout.Spacer(
        modifier.size(size).drawWithCache {
            val unit = this.size.minDimension
            val glow = if (tint == ReplyTint.Pro) {
                Brush.radialGradient(
                    listOf(Color(0xFF438CFF), Color.Transparent),
                    center = Offset(this.size.width / 2f, this.size.height / 2f),
                    radius = (unit * .5f).coerceAtLeast(1f)
                )
            } else {
                null
            }
            // Cache the three faces once per size. All orbiters reuse this geometry.
            val cube = if (tint == ReplyTint.Ultra) OrbitCube(unit) else null
            onDrawBehind {
                if (glow != null) {
                    val strength = if (clock?.animated == true) proGlowStrength(clock.millis) else .65f
                    drawCircle(glow, unit * .5f, alpha = .15f + .55f * strength)
                }
                if (cube != null) {
                    drawCircle(color, unit * .19f, style = cube.ring)
                    rotate(previewSquareRotation((clock?.millis ?: 0L) * 3L)) {
                        repeat(3) { index ->
                            rotate(index * 120f) {
                                translate(center.x, center.y - unit * .37f) {
                                    drawPath(cube.left, color, alpha = .82f)
                                    drawPath(cube.right, color)
                                    drawPath(cube.top, color, alpha = .6f)
                                }
                            }
                        }
                    }
                } else if (clock?.animated == true) {
                    val millis = clock.millis
                    rotate(previewSquareRotation(millis)) { squares(color, previewSquareShift(millis)) { previewSquarePulse(millis, it) } }
                } else {
                    squares(color, shift = 0f) { 0.7f }
                }
            }
        }
    )
}

private class OrbitCube(unit: Float) {
    private val radius = unit * .115f
    val ring = Stroke(unit * .06f)
    val top = Path().apply {
        moveTo(0f, -radius)
        lineTo(radius, -radius / 2f)
        lineTo(0f, 0f)
        lineTo(-radius, -radius / 2f)
        close()
    }
    val left = side(-radius)
    val right = side(radius)

    private fun side(x: Float) = Path().apply {
        moveTo(0f, 0f)
        lineTo(x, -radius / 2f)
        lineTo(x, radius / 2f)
        lineTo(0f, radius)
        close()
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
internal fun PreviewDots(color: Color, modifier: Modifier = Modifier, clock: PreviewClock? = null) {
    Canvas(modifier.size(width = 16.dp, height = 12.dp)) {
        val radius = 1.4.dp.toPx()
        val step = 5.dp.toPx()
        for (index in 0 until 3) {
            drawCircle(
                color,
                radius,
                Offset(radius + 2.dp.toPx() + index * step, size.height - radius - 1.dp.toPx()),
                alpha = if (clock?.animated == true) 0.25f + 0.75f * previewSquarePulse(clock.millis, index) else 0.8f
            )
        }
    }
}

private const val MINIMUM_CONTRAST = 4.5
