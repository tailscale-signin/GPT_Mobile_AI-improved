package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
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
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

internal val ultraPromptInkSurface = Color(0xFF5120B7)
private val vividPurple = Color(0xFFB335FF)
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
    Box(
        Modifier.matchParentSize().then(visibility).graphicsLayer().drawWithCache {
            val backdrop = GalaxyGradient(accent, size.width / density, size.height / density, radius)
            onDrawBehind { inPromptUnits { with(backdrop) { draw(tap, if (motion) clock.longValue else 0L) } } }
        }
    ) {
        // Keep the foreground star trail near the lower rim.
        Spacer(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(52.dp)
                .graphicsLayer()
                .drawWithCache {
                    val trail = StarTrail(size.width / density, size.height / density, radius)
                    onDrawBehind {
                        val time = if (motion && visible) clock.longValue else 0L
                        inPromptUnits { with(trail) { draw(time) } }
                    }
                }
        )
    }
}

private inline fun DrawScope.inPromptUnits(draw: DrawScope.() -> Unit) {
    if (size.isEmpty()) return
    val rtl = layoutDirection == LayoutDirection.Rtl
    val unit = density
    val right = size.width
    withTransform({
        if (rtl) translate(right, 0f)
        scale(if (rtl) -unit else unit, unit, Offset.Zero)
    }, draw)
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

private class GalaxyGradient(accent: Color, width: Float, height: Float, radius: Float) {
    private val bounds = Size(width, height)
    private val corner = CornerRadius(minOf(radius, width / 2f, height / 2f))
    private val tone = accentTone(accent)
    private val shoulder = when {
        accent.green > accent.red && accent.green > accent.blue * .8f -> Color(0xFF1D51BD)
        accent.red > accent.green * 1.3f && accent.red > accent.blue -> Color(0xFF9C188B)
        else -> Color((tone.red + .28f) / 2, (tone.green + .13f) / 2, (tone.blue + .8f) / 2)
    }
    private val fill = Brush.horizontalGradient(
        0f to accent,
        minOf(.087f, 17f / width.coerceAtLeast(1f)) to tone,
        .31f to shoulder,
        .52f to ultraPromptInkSurface,
        .78f to Color(0xFF7723E8),
        .93f to Color(0xFFA125FC),
        1f to vividPurple,
        endX = width.coerceAtLeast(1f)
    )
    private val depth = Brush.verticalGradient(
        0f to Color(0x22FFFFFF),
        .18f to Color(0x100A0235),
        .81f to Color(0x18080031),
        1f to Color(0x4A130542),
        endY = height.coerceAtLeast(1f)
    )
    private val rim = Brush.horizontalGradient(
        listOf(accent, accent.copy(alpha = .5f), Color(0x99B774FF), Color(0xB8F0ADFF), Color(0xFFEE88FF)),
        endX = width.coerceAtLeast(1f)
    )
    private val bloom = Brush.radialGradient(
        listOf(Color(0x99EF8EFF), Color(0x3FC62BFF), Color(0x00C62BFF)),
        center = Offset(width - 14f, height - 27f),
        radius = 39f
    )
    private val stroke = Stroke(1f)

    private val violet = Brush.radialGradient(listOf(Color(0x99BD25FF), Color.Transparent), Offset(bounds.width * .52f, bounds.height * .48f), maxOf(1f, bounds.width * .43f))
    private val blue = Brush.radialGradient(listOf(Color(0x992E29D9), Color.Transparent), Offset(bounds.width * .64f, bounds.height * .63f), maxOf(1f, bounds.width * .32f))
    private val mask = Path().apply { addRoundRect(RoundRect(0f, 0f, bounds.width, bounds.height, corner)) }

    fun DrawScope.draw(tap: Float, time: Long) {
        drawRoundRect(fill, size = bounds, cornerRadius = corner)
        drawRoundRect(depth, size = bounds, cornerRadius = corner)
        drawRoundRect(bloom, size = bounds, cornerRadius = corner)
        val phase = time * 2.0 * PI / PERIOD_MS
        clipPath(mask) {
            listOf(violet, blue).forEachIndexed { i, brush ->
                val x = bounds.width * .2f * cos(phase + i * PI).toFloat()
                val y = bounds.height * .25f * kotlin.math.sin(phase * (i + 1)).toFloat()
                withTransform({ translate(x, y) }) {
                    drawRect(brush, Offset(-bounds.width, -bounds.height), bounds * 3f)
                }
            }
            repeat(16) { i ->
                val pulse = .55f + .45f * cos(phase * (2 + i % 4) + i * 13.7).toFloat()
                val at = Offset(bounds.width * ((i * 37 + 9) % 100) / 100f, if (i % 2 == 0) 5f + i % 5 else bounds.height - 6f)
                val tint = if (i % 3 == 0) Color(0xFFE1A5FF) else Color.White
                drawCircle(tint, .5f + pulse, at, pulse)
            }
        }
        drawRoundRect(rim, size = bounds, cornerRadius = corner, style = stroke)
        if (tap > 0f) drawRoundRect(Color.White, size = bounds, cornerRadius = corner, alpha = tap * .09f)
    }
}

private class StarTrail(private val w: Float, private val h: Float, radius: Float) {
    private val x = w - 25f
    private val y = h - 26.52f
    private val clip = Path().apply {
        addRoundRect(RoundRect(0f, 0f, w, h, CornerRadius(minOf(radius, w / 2, h / 2))))
    }
    private val ribbons = listOf(
        Path().apply {
            moveTo(w * .02f, h + 7)
            cubicTo(w * .27f, h - 19, w * .70f, h + 17, x, y)
        },
        Path().apply {
            moveTo(w * .02f, h + 13)
            cubicTo(w * .25f, h - 23, w * .72f, h + 14, x, y + 1)
        },
        Path().apply {
            moveTo(w * .02f, h + 10)
            cubicTo(w * .40f, h - 18, w * .88f, h + 15, w + 4, 11f)
        }
    )
    private val line = Stroke(.55f)
    private val haze = Stroke(3f)
    private val glint = glintPath(.185f)
    private val ray = glintPath(.095f)
    private val purple = glintPath(.206f)
    private val facets = Brush.linearGradient(
        0f to Color(0xFFF9E1FF),
        .36f to Color(0xFFD088FF),
        .69f to Color(0xFFAA44FF),
        1f to Color(0xFF7721FF),
        start = Offset(-.4f, -1f),
        end = Offset(.4f, 1f)
    )
    private val violet = halo(Color(0xFF6D00FF))
    private val white = halo(Color(0xFFFFCCFF))
    private val dust = Random(13338).let { random ->
        List(if (w < 159f) 22 else 83) { index ->
            val at = random.nextFloat()
            val offset = if (index % 4 == 0) {
                Offset(w - random.nextFloat() * 45f, random.nextFloat() * h)
            } else {
                Offset(at * w, h - 1f - random.nextFloat() * 9f - 19f * at.pow(10))
            }
            Speck(offset, .18f + random.nextFloat().pow(2) * .69f, random.nextFloat(), random.nextInt(3, 6))
        }
    }

    fun DrawScope.draw(timeMs: Long) = clipPath(clip) {
        val phase = (timeMs % PERIOD_MS).toFloat() / PERIOD_MS
        ribbons.forEachIndexed { i, path ->
            drawPath(path, Color(0x22E8AAFF), style = haze)
            drawPath(path, Color(0xA0F2C8FF), alpha = 1f - .26f * i, style = line)
        }
        dust.forEachIndexed { i, p ->
            val intensity = if (i % 4 == 2) wave(phase * p.rate - p.shift) else p.shift
            drawCircle(Color(0xFFFFDCFF), p.radius, p.center, .13f + .62f * intensity)
        }
        violetStar(x - 12, y - 12, 6f)
        violetStar(x + 9, y + 11, 5f)
        if (w >= 159f) {
            violetStar(x - 25, h - 10, 5.9f)
            violetStar(w * .53f, h - 4.2f, 3.8f)
            violetStar(w * .22f, h - 7, 4.2f)
            twinkle(w * .32f, h - 8, 2.6f, phase * 3)
            twinkle(w * .6f, h - 6.7f, 3.3f, phase * 3 - .14f)
            twinkle(x - 47, h - 8, 3.7f, phase * 3 - .27f)
        }
        twinkle(x - 15, y + 9, 4.6f, phase * 3 - .4f)
        twinkle(x, y, 11.5f, phase * 3 - .56f, main = true)
        twinkle(x + 9, y - 10, 2.8f, phase * 3 - .76f)
    }

    private fun DrawScope.violetStar(cx: Float, cy: Float, r: Float) = withTransform({
        translate(cx, cy)
        scale(.87f * r, r, Offset.Zero)
    }) {
        drawCircle(violet, 1.64f, Offset.Zero, .82f)
        drawPath(purple, facets)
        withTransform({ scale(.33f, .33f, Offset.Zero) }) { drawPath(glint, Color(0xFFF6D5FF)) }
    }

    private fun DrawScope.twinkle(cx: Float, cy: Float, base: Float, phase: Float, main: Boolean = false) {
        val energy = wave(phase).pow(1.45f)
        val r = base * (.65f + .43f * energy)
        val alpha = .38f + .62f * energy
        withTransform({
            translate(cx, cy)
            if (main) rotate(5.73f, Offset.Zero)
            scale(.86f * r, r, Offset.Zero)
        }) {
            drawCircle(white, 1.64f, Offset.Zero, alpha)
            if (main) {
                withTransform({ scale(1.56f, 1.27f, Offset.Zero) }) { drawPath(ray, Color(0xADF9CFFF), alpha) }
                withTransform({
                    rotate(45f, Offset.Zero)
                    scale(.52f, .52f, Offset.Zero)
                }) { drawPath(ray, Color.White, alpha * .6f) }
            }
            drawPath(glint, Color.White, alpha)
        }
    }

    private class Speck(val center: Offset, val radius: Float, val shift: Float, val rate: Int)

    private fun wave(turns: Float) = .5f + .5f * cos(2.0 * PI * turns).toFloat()

    private fun glintPath(k: Float) = Path().apply {
        moveTo(0f, -1f)
        cubicTo(k, -k, k, -k, 1f, 0f)
        cubicTo(k, k, k, k, 0f, 1f)
        cubicTo(-k, k, -k, k, -1f, 0f)
        cubicTo(-k, -k, -k, -k, 0f, -1f)
        close()
    }

    private fun halo(color: Color) = Brush.radialGradient(
        0f to color,
        .45f to color.copy(alpha = .46f),
        1f to color.copy(alpha = 0f),
        center = Offset.Zero,
        radius = 1.64f
    )
}
