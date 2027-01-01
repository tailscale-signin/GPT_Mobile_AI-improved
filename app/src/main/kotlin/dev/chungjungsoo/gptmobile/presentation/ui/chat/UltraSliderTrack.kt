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
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val WIDTH = 1366f
private const val HEIGHT = 220f
private const val INSET = 111f
private const val THUMB = 61.3f
internal const val ULTRA_BURST_MS = 1180
internal const val HORIZON_SLIDER_PULSE_MS = 3200L
internal const val HORIZON_SLIDER_AURORA_MS = 12000L

/** Selection owns the breathing light; an idle reply must not stop the selected PRO slider. */
internal fun horizonSliderPulse(millis: Long, animated: Boolean): Float =
    if (animated) (.5 + .5 * cos(millis.mod(HORIZON_SLIDER_PULSE_MS) * 2.0 * PI / HORIZON_SLIDER_PULSE_MS)).toFloat() else .65f

/** A bounded horizontal drift leaves all seven slider stops and touch geometry untouched. */
internal fun horizonSliderDrift(millis: Long, animated: Boolean): Float =
    if (animated) sin(millis.mod(HORIZON_SLIDER_AURORA_MS) * 2.0 * PI / HORIZON_SLIDER_AURORA_MS).toFloat() else 0f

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

private fun horizonHalo(color: Color) = Brush.radialGradient(
    0f to color,
    .35f to color.copy(alpha = .62f),
    .7f to color.copy(alpha = .18f),
    1f to Color.Transparent,
    center = Offset.Zero,
    radius = 1f
)

private val horizonBlue = horizonHalo(Color(0xFF529DFF))
private val horizonViolet = horizonHalo(Color(0xFFA765F5))
private val horizonLavender = horizonHalo(Color(0xFFC3A1FF))
private val horizonIndigo = horizonHalo(Color(0xFF6978D8))

/** Cached unit shaders become broad, soft light with canvas transforms, without per-frame allocation. */
private fun DrawScope.horizonCloud(brush: Brush, at: Offset, width: Float, height: Float, alpha: Float) {
    if (alpha <= .001f) return
    withTransform({
        translate(at.x, at.y)
        scale(width.coerceAtLeast(1f), height.coerceAtLeast(1f), Offset.Zero)
    }) {
        drawCircle(brush, 1f, Offset.Zero, alpha.coerceIn(0f, 1f))
    }
}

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
    val animate = motionEnabled && rememberPreviewMotionAllowed()
    val ultra = effort == IntelligenceEffort.ULTRA
    val pro = effort == IntelligenceEffort.PRO
    var visible by remember { mutableStateOf(false) }
    val clock = rememberPreviewClock(effort.isProOrUltra, visible, animate)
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
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val height = (maxWidth * (HEIGHT / WIDTH)).coerceIn(48.dp, 76.dp).coerceAtMost(maxHeight)
        val dotScale = (500.dp / maxWidth).coerceIn(1f, 1.32f)
        val fullFill = remember(maxWidth, height) {
            ultraFill(navy, 1f, maxOf(WIDTH, maxWidth / height * HEIGHT) - INSET + 73.5f)
        }
        Canvas(
            Modifier.fillMaxWidth().height(height).onGloballyPositioned {
                visible = it.isAttached && !it.boundsInWindow().isEmpty
            }
        ) {
            if (size.isEmpty()) return@Canvas
            val unit = SliderGeometry(size.width, size.height).scale
            val width = size.width / unit
            val rtl = layoutDirection == LayoutDirection.Rtl
            val x = INSET + (width - INSET * 2f) * position.coerceIn(0f, 1f)
            val end = x + 73.5f
            // Observe the clock in drawing only. Background/offscreen/reduced-motion sliders keep
            // a visible static glow; they do not keep an animation coroutine or recompose each frame.
            val age = clock.millis.toFloat()
            val pulse = horizonSliderPulse(clock.millis, clock.animated)
            val drift = horizonSliderDrift(clock.millis, clock.animated)
            val proAmount = navyAmount * (1f - purpleAmount)
            val base = mix(cyan, navy, navyAmount)
            withTransform({
                translate(if (rtl) size.width else 0f, size.height / 2f)
                scale(if (rtl) -unit else unit, unit, Offset.Zero)
            }) {
                horizonCloud(horizonBlue, Offset(x, 18f), 144f, 132f, proAmount * (.2f + .18f * pulse))
                horizonCloud(horizonViolet, Offset(x + drift * 16f, 28f), 162f, 132f, purpleAmount * .34f)
                drawRoundRect(Color(0xFF303030), Offset(0f, -110f), Size(width, HEIGHT), CornerRadius(110f))
                horizonCloud(horizonBlue, Offset(width * .6f, 100f), width * .56f, 146f, proAmount * (.18f + .16f * pulse))
                horizonCloud(horizonViolet, Offset(width * (.62f + .07f * drift), 110f), width * .56f, 155f, purpleAmount * .4f)
                horizonCloud(horizonIndigo, Offset(width * (.2f - .035f * drift), 90f), width * .36f, 120f, purpleAmount * .16f)
                drawRoundRect(
                    rim,
                    Offset(1.275f, -108.725f),
                    Size(width - 2.55f, HEIGHT - 2.55f),
                    CornerRadius(108.725f),
                    style = Stroke(2.55f)
                )
                // Both the familiar capsule rim and its halo inherit the same fading mode amounts.
                repeat(3) { layer ->
                    val stroke = when (layer) {
                        0 -> 14f
                        1 -> 7f
                        else -> 2.55f
                    }
                    val opacity = when (layer) {
                        0 -> .055f
                        1 -> .13f
                        else -> .64f
                    }
                    val color = mix(Color(0xFF4476BE), Color(0xFFA77ADA), purpleAmount)
                    drawRoundRect(
                        color,
                        Offset(2f, -108f),
                        Size(width - 4f, HEIGHT - 4f),
                        CornerRadius(108f),
                        alpha = navyAmount * opacity * (.72f + .28f * pulse),
                        style = Stroke(stroke)
                    )
                }
                val topLeft = Offset(37f, -73.5f)
                val fillSize = Size(end - 37f, 147f)
                val cap = CornerRadius(73.5f)
                if (purpleAmount <= 0.002f) {
                    drawRoundRect(base, topLeft, fillSize, cap)
                } else {
                    val brush = if (purpleAmount == 1f && position == 1f) fullFill else ultraFill(base, purpleAmount, end)
                    drawRoundRect(brush, topLeft, fillSize, cap)
                    // The aurora is the main treatment. Keep the existing stars quiet within it.
                    val opacity = purpleAmount * .22f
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
                horizonCloud(horizonBlue, Offset(x, 0f), 118f, 118f, proAmount * (.46f + .32f * pulse))
                horizonCloud(horizonViolet, Offset(x + drift * 11f, 7f), 130f, 118f, purpleAmount * .65f)
                horizonCloud(horizonLavender, Offset(x - 18f - drift * 9f, -23f), 90f, 100f, purpleAmount * .36f)
                drawCircle(Color.White, THUMB, Offset(x, 0f))
            }
        }
    }
}
