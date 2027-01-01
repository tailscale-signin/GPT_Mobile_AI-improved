package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** The caller supplies the 1366-unit track transform and clips only the small points to the fill. */
internal class UltraSliderStars(last: Int) {
    // Reuse unit shapes and shaders across frames. Only the canvas transforms and opacity change.
    private val star = glint(1f, 0.206f)
    private val core = glint(0.46f, 0.155f)
    private val violet = halo(Color(0xFF9521FF), 1.85f)
    private val facets = Brush.linearGradient(
        0f to Color(0xFFF9E1FF),
        0.36f to Color(0xFFD088FF),
        0.69f to Color(0xFFAA44FF),
        1f to Color(0xFF7721FF),
        start = Offset(-0.5f, -1f),
        end = Offset(0.4f, 1f)
    )

    fun DrawScope.drawBurst(ageMs: Float) {
        if (ageMs < 0f || ageMs >= ULTRA_BURST_MS) return
        flares.forEachIndexed { index, flare ->
            val life = (ageMs - flare.delay) / (ULTRA_BURST_MS - flare.delay)
            if (life <= 0f) return@forEachIndexed
            val alpha = smooth(life / 0.29f) * (1f - smooth((life - 0.73f) / 0.27f))
            val travel = 1f - (1f - life).pow(2.2f)
            val angle = flare.angle + (-0.26f + 0.46f * travel) * (if (index % 2 == 0) -1 else 1)
            val radius = flare.radius * (0.06f + 0.94f * smooth(life / 0.32f)) *
                (1f - 0.95f * smooth((life - 0.72f) / 0.28f)) * (1f + 0.075f * sin(life * 9f + index))
            withTransform({
                translate(flare.x + flare.dx * (travel - 0.6f), flare.y + flare.dy * (travel - 0.6f))
                rotate(angle * (180f / PI.toFloat()), Offset.Zero)
                scale(radius * 0.86f, radius, Offset.Zero)
            }) {
                drawCircle(violet, 1.85f, Offset.Zero, alpha * 0.65f)
                drawPath(star, facets, alpha)
                drawPath(core, Color(0xFFF6D5FF), alpha)
            }
        }
    }

    private class Dot(val center: Offset, val radius: Float, val rate: Float, val phase: Float, val strength: Float, val glow: Brush, val tint: Color)

    // Use the same seeded sequence on every layout, rejecting points over the enabled stops or outside the cap.
    private val dots = buildList {
        val spacing = 1144.0 / last
        val blue = halo(Color(0xFF8EC1FF))
        val lavender = halo(Color(0xFFB6A1FF))
        val pink = halo(Color(0xFFFFB6FF))
        var seed = 6099L
        fun random(): Double {
            seed = seed * 16807 % 2147483647
            return seed / 2147483647.0
        }
        repeat(65) { index ->
            val x = 63 + (index + random() * 0.85) * 17.8
            val y = (random() - 0.5) * 125
            val nearest = 111 + ((x - 111) / spacing).roundToInt() * spacing
            if (hypot(x - nearest, y) < 31 || (x < 110 && hypot(x - 111, y) > 65)) return@repeat
            add(
                Dot(
                    center = Offset(x.toFloat(), y.toFloat()),
                    radius = (0.85 + random() * 1.25 + if (index % 5 == 1) 1.2 else 0.0).toFloat(),
                    rate = (2 * PI / (1360 + random() * 2420)).toFloat(),
                    phase = (2 * PI * random()).toFloat(),
                    strength = (0.72 + random() * 0.28).toFloat(),
                    glow = if (x < 500) {
                        blue
                    } else if (x < 900) {
                        lavender
                    } else {
                        pink
                    },
                    tint = if (x < 500) {
                        Color(0xFFC9E1FF)
                    } else if (x < 900) {
                        Color(0xFFDCD2FF)
                    } else {
                        Color(0xFFFFDCFF)
                    }
                )
            )
        }
    }

    fun DrawScope.drawDots(timeMs: Float, opacity: Float, sizeScale: Float) {
        if (opacity <= 0.001f) return
        for (dot in dots) {
            val pulse = 0.5f + 0.5f * sin(timeMs * dot.rate + dot.phase)
            val power = pulse * pulse * pulse * pulse
            val radius = sizeScale * dot.radius * (0.74f + 0.53f * power)
            val alpha = opacity * dot.strength * (0.32f + 0.68f * power)
            if (dot.radius > 1.5f || power > 0.35f) {
                val spread = radius * (3.6f + 1.8f * power)
                withTransform({
                    translate(dot.center.x, dot.center.y)
                    scale(spread, spread, Offset.Zero)
                }) {
                    drawCircle(dot.glow, 1f, Offset.Zero, alpha * (0.5f + 0.5f * power))
                }
            }
            drawCircle(if (power > 0.45f) Color.White else dot.tint, radius, dot.center, alpha)
        }
    }

    private fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun glint(r: Float, curvature: Float) = Path().apply {
        val k = curvature * r
        moveTo(0f, -r)
        cubicTo(k, -k, k, -k, r, 0f)
        cubicTo(k, k, k, k, 0f, r)
        cubicTo(-k, k, -k, k, -r, 0f)
        cubicTo(-k, -k, -k, -k, 0f, -r)
        close()
    }

    private fun halo(color: Color, radius: Float = 1f) = Brush.radialGradient(
        0f to color,
        0.28f to color.copy(alpha = 0.57f),
        0.58f to color.copy(alpha = 0.15f),
        1f to color.copy(alpha = 0f),
        center = Offset.Zero,
        radius = radius
    )

    private class Flare(val x: Int, val y: Int, val radius: Int, val dx: Int, val dy: Int, val delay: Int, val angle: Float)

    private val flares = arrayOf(
        Flare(835, -73, 15, -12, -18, 115, 0.11f),
        Flare(930, -134, 31, -9, -28, 50, -0.17f),
        Flare(996, -161, 11, 7, -27, 172, 0.12f),
        Flare(1080, -78, 21, 6, -18, 120, 0.2f),
        Flare(1170, -121, 13, 12, -16, 205, -0.1f),
        Flare(1280, -158, 36, 18, -25, 80, 0.14f),
        Flare(1340, -112, 13, 20, -18, 182, -0.11f),
        Flare(1356, -37, 20, 19, -11, 150, 0.24f),
        Flare(1322, 84, 23, 15, 16, 60, -0.14f),
        Flare(1222, 102, 10, 16, 12, 160, -0.22f),
        Flare(1120, 92, 27, 10, 14, 135, 0.13f),
        Flare(1047, 112, 9, -8, 12, 57, -0.15f),
        Flare(951, 34, 17, -7, 12, 190, -0.28f),
        Flare(834, 81, 11, -8, 13, 94, 0.15f),
        Flare(1154, -20, 12, 17, -11, 180, 0.02f)
    )
}
