package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

// Both voice and chronological answers inset their content by 12 dp. Reserve an
// additional 3 dp beside the text and 5 dp above and below, even for a short line.
private const val SIDE = 9f
private const val END = 7f
private const val TURN = (2 * PI).toFloat()

private class Star(val center: Offset, val radius: Float, val color: Color, random: Random) {
    val phase = random.nextFloat() * TURN
    val speed = TURN / (2.5f + 2.8f * random.nextFloat())
    val angle = random.nextFloat() * 40f - 20f
    val depth = .68f + .32f * random.nextFloat()
    val flare = radius > 1.1f
}

/** Cached in dp. A sparse upper-left cluster and a smaller lower-right one leave the sides open. */
internal class QuietStarField(
    private val width: Float,
    private val height: Float,
    private val header: Boolean,
    accent: Color,
    light: Boolean,
    seed: Int
) {
    private val stars = mutableListOf<Star>()
    private val core = lerp(accent, if (light) Color(0xFF0E0B1A) else Color.White, .58f)
    private val glow = if (light) .16f else .38f
    private val halo: Brush
    private val sparkle = Path().apply {
        moveTo(0f, -1f)
        cubicTo(.115f, -.19f, .19f, -.115f, 1f, 0f)
        cubicTo(.19f, .115f, .115f, .19f, 0f, 1f)
        cubicTo(-.115f, .19f, -.19f, .115f, -1f, 0f)
        cubicTo(-.19f, -.115f, -.115f, -.19f, 0f, -1f)
        close()
    }

    init {
        val average = (accent.red + accent.green + accent.blue) / 3
        fun channel(value: Float) = (average + (value - average) * 1.9f + (if (light) 26f else -24f) / 255f).coerceIn(0f, 1f)
        val rich = Color(channel(accent.red), channel(accent.green), channel(accent.blue))
        halo = Brush.radialGradient(0f to rich, .36f to rich.copy(alpha = .39f), 1f to rich.copy(alpha = 0f), center = Offset.Zero, radius = 3.1f)
        val colors = listOf(accent, lerp(accent, rich, .52f), accent, lerp(accent, core, .43f), core, rich, accent)
        val random = Random(seed xor if (header) 7090437 else 7090438)

        // Vary adjacent replies while keeping the two clusters and generous reading clearance.
        fun scatter(fraction: Float) = width * (fraction + (random.nextFloat() - .5f) * .055f)
        fun place(x: Float, y: Float, radius: Float) {
            val center = Offset(x, y)
            if (minOf(x, width - x, y, height - y) < radius * .7f + 1f) return
            if (!header && x in SIDE..width - SIDE && y in END..height - END) return
            if (stars.any {
                    val gap = if (it.flare && radius > 1.1f) 18f else 2f
                    (it.center - center).getDistance() < radius + it.radius + gap
                }
            ) {
                return
            }
            stars += Star(center, radius, colors.random(random), random)
        }
        if (header) {
            place(scatter(.12f), height * .48f, 4.75f)
            place(scatter(.27f), height * .22f, 2.52f)
            place(scatter(.7f), height * .75f, 3.45f)
            place(scatter(.84f), height * .4f, 2f)
        } else {
            place(scatter(.79f), height - 3.5f, 3.55f)
            place(4f, height * (.6f + .22f * random.nextFloat()), 2.65f)
            place(width - 4f, height * (.18f + .22f * random.nextFloat()), 3.2f)
            place(scatter(.07f), 3.5f, 3.1f)
            place(scatter(.55f), 3f, 2.25f)
            place(scatter(.92f), height - 3f, 2.1f)
            repeat((height / 190f).toInt().coerceAtMost(8)) {
                place(if (random.nextBoolean()) 4.5f else width - 4.5f, height * random.nextFloat(), 2f + random.nextFloat())
            }
        }
        val limit = if (header) (width / 7).toInt().coerceAtMost(40) else (width / 12 + height / 27).toInt().coerceAtMost(70)
        for (star in stars.toList()) {
            repeat(if (star.radius > 3.5f) 12 else 5) {
                if (stars.size < limit) {
                    val angle = random.nextFloat() * TURN
                    val distance = 7 + random.nextFloat() * 28
                    place(star.center.x + distance * cos(angle), star.center.y + distance * .8f * sin(angle), .45f + random.nextFloat() * .59f)
                }
            }
        }
        repeat(100) {
            if (stars.size < limit) place(width * random.nextFloat(), height * random.nextFloat(), .42f + random.nextFloat() * .54f)
        }
    }

    fun DrawScope.paint(time: Float, alpha: Float, motion: Boolean) {
        val unit = density
        withTransform({ scale(unit, unit, Offset.Zero) }) {
            clipRect(0f, 0f, width, height) {
                if (header) {
                    drawStars(time, alpha, motion)
                } else if (width > 2 * SIDE && height > 2 * END) {
                    // Clip the complete animated pass, including drift and the full radial halo.
                    clipRect(SIDE, END, width - SIDE, height - END, ClipOp.Difference) {
                        drawStars(time, alpha, motion)
                    }
                }
            }
        }
    }

    private fun DrawScope.drawStars(time: Float, alpha: Float, motion: Boolean) {
        for (star in stars) {
            val wave = if (motion) sin(time * .62f + star.phase) else 0f
            val pulse = if (motion) (.5f + .5f * cos(time * star.speed + star.phase + .32f * wave)).pow(1.6f) else .76f
            val drift = if (motion) Offset(.98f * sin(time * .46f + star.phase), 1.04f * cos(time * .62f + star.phase)) else Offset.Zero
            val center = star.center + if (header || !star.flare) drift else drift * .28f
            if (!star.flare) {
                drawCircle(star.color, star.radius * (.84f + .16f * pulse), center, alpha * (.31f + .62f * pulse) * star.depth)
                continue
            }
            val big = star.radius > 3.5f
            // Fit the glow before clipping so a narrow gutter never slices a bright disc.
            val outer = minOf(center.x, width - center.x, center.y, height - center.y)
            val inner = maxOf(SIDE - center.x, center.x - (width - SIDE), END - center.y, center.y - (height - END))
            val room = if (header) outer else minOf(outer, inner)
            if (room <= 0f) continue
            val size = minOf(room * .9f, star.radius * ((if (big) .75f else .64f) + .39f * pulse))
            val strength = if (big) .6f + .4f * pulse else .42f + .58f * pulse
            if (big || pulse > .7f) {
                val spread = minOf(size, room / 3.1f)
                withTransform({
                    translate(center.x, center.y)
                    scale(spread, spread, Offset.Zero)
                }) {
                    drawCircle(halo, 3.1f, Offset.Zero, alpha * glow * (.28f + .72f * pulse))
                }
            }
            withTransform({
                translate(center.x, center.y)
                rotate(star.angle + 4.87f * wave, Offset.Zero)
                scale(.91f * size, 1.07f * size, Offset.Zero)
            }) {
                drawPath(sparkle, star.color, alpha * strength)
                if (big) {
                    withTransform({ scale(.53f, .54f, Offset.Zero) }) {
                        drawPath(sparkle, core, alpha * (.64f + .35f * pulse))
                    }
                }
            }
        }
    }
}
