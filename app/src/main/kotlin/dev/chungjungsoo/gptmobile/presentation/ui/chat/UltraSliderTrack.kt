package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort

private const val WIDTH = 1366f
private const val HEIGHT = 220f
private const val INSET = 111f
private const val THUMB = 61.3f
internal const val ULTRA_BURST_MS = 1180

/** Match the reference in design units. On wide layouts, extend the straight section only. */
internal class SliderGeometry(width: Float, height: Float) {
    val scale = minOf(width / WIDTH, height / HEIGHT)
    val thumbRadius = THUMB * scale
    val travel = (width - 2f * INSET * scale).coerceAtLeast(1f)
    fun fraction(x: Float) = (x - INSET * scale) / travel
}

private val move = Easing { t -> t * t * t * (t * (t * 6f - 15f) + 10f) }
private val fade = Easing { t -> t * t * (3f - 2f * t) }
internal fun ultraDotOpacity(ageMs: Float): Float = fade.transform(((ageMs - 700f) / (ULTRA_BURST_MS - 700f)).coerceIn(0f, 1f))

private val cyan = Color(0xFF00A5ED)
private val navy = Color(0xFF143369)
private val rim = Brush.verticalGradient(
    0f to Color(0xFF505050),
    0.52f to Color(0xFF454545),
    1f to Color(0xFF414141),
    startY = -110f,
    endY = 110f
)

// Interpolate the sRGB channels used by the approved preview.
private fun mix(a: Color, b: Color, t: Float) = Color(
    a.red + (b.red - a.red) * t,
    a.green + (b.green - a.green) * t,
    a.blue + (b.blue - a.blue) * t
)

private fun ultraFill(base: Color, opacity: Float, end: Float) = Brush.horizontalGradient(
    0f to mix(base, Color(0xFF0D2554), opacity),
    0.23f to mix(base, Color(0xFF112961), opacity),
    0.44f to mix(base, Color(0xFF262B8A), opacity),
    0.63f to mix(base, Color(0xFF4D2BC1), opacity),
    0.825f to mix(base, Color(0xFF7F2AF1), opacity),
    1f to mix(base, Color(0xFFB335FF), opacity),
    startX = 37f,
    endX = end
)

@Composable
internal fun IntelligenceSliderTrack(
    effort: IntelligenceEffort,
    last: Int,
    modifier: Modifier,
    motionEnabled: Boolean,
    drag: Float = Float.NaN
) {
    val animate = motionEnabled && !LocalReadingComfort.current.reduceDecorativeEffects
    val ultra = effort == IntelligenceEffort.ULTRA
    val pro = effort == IntelligenceEffort.PRO
    val duration = when {
        ultra -> 460
        pro -> 450
        else -> 365
    }
    val colorDuration = when {
        ultra -> 565
        pro -> 525
        else -> 410
    }
    val position by animateFloatAsState(
        if (drag.isNaN()) effort.rank.toFloat() / last else drag,
        if (!animate || !drag.isNaN()) snap() else tween(duration, easing = move),
        label = "Intelligence thumb"
    )
    val navyAmount by animateFloatAsState(
        if (effort.isProOrUltra) 1f else 0f,
        tween(if (animate) colorDuration else 0, easing = fade),
        label = "PRO fill"
    )
    val purpleAmount by animateFloatAsState(
        if (ultra) 1f else 0f,
        tween(if (animate) colorDuration else 0, easing = fade),
        label = "Ultra fill"
    )
    val stars = remember(last) { lazy { UltraSliderStars(last) } }
    val clip = remember { Path() }
    // The burst, rim and thumb share one draw clock. Scrolling a settings panel off screen
    // suspends the clock without replaying the burst when the panel returns.
    var visible by remember { mutableStateOf(false) }
    val clock = key(ultra) { rememberPreviewClock(effort.isProOrUltra && animate, visible) }
    val viewport = if (effort.isProOrUltra && animate) {
        Modifier.onGloballyPositioned { visible = it.isAttached && !it.boundsInWindow().isEmpty }
    } else {
        Modifier
    }
    BoxWithConstraints(modifier.fillMaxWidth().then(viewport)) {
        val horizon = remember(maxWidth, maxHeight) { HorizonRim() }
        val height = (maxWidth * (HEIGHT / WIDTH)).coerceIn(48.dp, 76.dp).coerceAtMost(maxHeight)
        val dotScale = (500.dp / maxWidth).coerceIn(1f, 1.32f)
        val fullFill = remember(maxWidth, height) {
            ultraFill(navy, 1f, maxOf(WIDTH, maxWidth / height * HEIGHT) - INSET + 73.5f)
        }
        Canvas(Modifier.fillMaxWidth().height(height)) {
            if (size.isEmpty()) return@Canvas
            val unit = SliderGeometry(size.width, size.height).scale
            val width = size.width / unit
            val rtl = layoutDirection == LayoutDirection.Rtl
            val x = INSET + (width - INSET * 2f) * position.coerceIn(0f, 1f)
            val end = x + 73.5f
            val age = if (ultra && animate) clock.millis.toFloat() else ULTRA_BURST_MS.toFloat()
            val base = mix(cyan, navy, navyAmount)
            withTransform({
                translate(if (rtl) size.width else 0f, size.height / 2f)
                scale(if (rtl) -unit else unit, unit, Offset.Zero)
            }) {
                drawRoundRect(Color(0xFF303030), Offset(0f, -110f), Size(width, HEIGHT), CornerRadius(110f))
                drawRoundRect(
                    rim,
                    Offset(1.275f, -108.725f),
                    Size(width - 2.55f, HEIGHT - 2.55f),
                    CornerRadius(108.725f),
                    style = Stroke(2.55f)
                )
                if (navyAmount > 0f) {
                    with(horizon) { drawRim(width, navyAmount, purpleAmount, clock) }
                }
                val topLeft = Offset(37f, -73.5f)
                val fillSize = Size(end - 37f, 147f)
                val cap = CornerRadius(73.5f)
                if (purpleAmount <= 0.002f) {
                    drawRoundRect(base, topLeft, fillSize, cap)
                } else {
                    val brush = if (purpleAmount == 1f && position == 1f) fullFill else ultraFill(base, purpleAmount, end)
                    drawRoundRect(brush, topLeft, fillSize, cap)
                    val opacity = purpleAmount * ultraDotOpacity(age)
                    if (opacity > 0f) {
                        clip.reset()
                        clip.addRoundRect(RoundRect(37f, -73.5f, end, 73.5f, cap))
                        clipPath(clip) {
                            withTransform({ scale(width / WIDTH, 1f, Offset.Zero) }) {
                                with(stars.value) { drawDots(age, opacity, dotScale) }
                            }
                        }
                    }
                }
                repeat(last + 1) { i ->
                    val center = INSET + (width - INSET * 2f) * i / last
                    val tint = if (center <= x) Color.White.copy(alpha = 0.215f + 0.048f * navyAmount) else Color(0xFF696969)
                    drawCircle(tint, 18.5f, Offset(center, 0f))
                }
                if (navyAmount > 0f) {
                    with(horizon) { drawHalo(x, navyAmount, purpleAmount, clock) }
                }
                drawCircle(Color.White, THUMB, Offset(x, 0f))
                if (ultra && age < ULTRA_BURST_MS) {
                    withTransform({ scale(width / WIDTH, 1f, Offset.Zero) }) {
                        with(stars.value) { drawBurst(age) }
                    }
                }
            }
        }
    }
}

// The same mirrored design coordinates as the fill keep light centred on the thumb, even mid-drag.
private class HorizonRim {
    private val pro = Color(0xFF499AFF)
    private val violet = Color(0xFFC082FF)
    private val blue = halo(pro)
    private val purple = halo(violet)
    private val north = Brush.radialGradient(
        listOf(Color(0xAA67D7FF), Color(0x688454FF), Color.Transparent),
        center = Offset.Zero,
        radius = 1f
    )
    private val south = Brush.radialGradient(
        listOf(Color(0xC0FC9AFF), Color(0x70943EFF), Color.Transparent),
        center = Offset.Zero,
        radius = 1f
    )

    private fun halo(color: Color) = Brush.radialGradient(
        listOf(color, color.copy(alpha = .8f), Color.Transparent),
        center = Offset.Zero,
        radius = 107f
    )

    fun DrawScope.drawRim(width: Float, amount: Float, purpleAmount: Float, clock: PreviewClock) {
        val color = lerp(pro, violet, purpleAmount)
        val wave = if (clock.animated) proGlowStrength(clock.millis) else .6f
        val strength = amount * (.58f + .42f * wave)
        val bounds = Offset(3f, -107f)
        val extent = Size(width - 6f, 214f)
        val radius = CornerRadius(107f)
        drawRoundRect(color, bounds, extent, radius, alpha = strength * .10f, style = Stroke(54f))
        drawRoundRect(color, bounds, extent, radius, alpha = strength * .24f, style = Stroke(24f))
        drawRoundRect(color, bounds, extent, radius, alpha = strength, style = Stroke(6f))
        if (purpleAmount <= 0f) return
        val slide = kotlin.math.sin((clock.millis % 6400L) * (2.0 * kotlin.math.PI / 6400.0)).toFloat() * .22f
        fun light(brush: Brush, x: Float, y: Float) {
            withTransform({
                translate(width * x, y)
                scale(width * .30f, 45f, Offset.Zero)
            }) {
                drawCircle(brush, 1f, Offset.Zero, alpha = purpleAmount)
            }
        }
        light(north, .33f + slide, -97f)
        light(south, .67f - slide, 97f)
    }

    fun DrawScope.drawHalo(x: Float, amount: Float, purpleAmount: Float, clock: PreviewClock) {
        val alpha = amount * if (clock.animated) .52f + .46f * proGlowStrength(clock.millis) else .72f
        withTransform({ translate(x, 0f) }) {
            if (purpleAmount < 1f) drawCircle(blue, 107f, Offset.Zero, alpha * (1f - purpleAmount))
            if (purpleAmount > 0f) drawCircle(purple, 107f, Offset.Zero, alpha * purpleAmount)
        }
    }
}
