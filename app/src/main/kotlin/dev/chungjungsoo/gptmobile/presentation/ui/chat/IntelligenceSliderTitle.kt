package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort

internal fun IntelligenceEffort.sliderTitle(): String = if (this == IntelligenceEffort.ULTRA) "ULTRA" else title

@Composable
internal fun IntelligenceSliderTitle(effort: IntelligenceEffort, surface: Color, motionEnabled: Boolean, modifier: Modifier = Modifier) {
    val dark = surface.luminance() < 0.16f
    if (effort.isProOrUltra) {
        val brush = effortInk(effort, surface)
        BasicText(
            effort.sliderTitle(),
            modifier.fillMaxWidth().effortTwinkles(effort == IntelligenceEffort.ULTRA, motionEnabled)
                .effortShimmer(effort, surface, motionEnabled),
            style = MaterialTheme.typography.titleSmall.copy(brush = brush, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        )
        return
    }
    val accent = when (effort) {
        IntelligenceEffort.ULTRA -> if (dark) Color(0xFFD4ADFF) else Color(0xFF562084)
        IntelligenceEffort.PRO -> if (dark) Color(0xFF94BAFF) else Color(0xFF143369)
        else -> if (dark) Color(0xFF75DCFF) else Color(0xFF00436A)
    }
    val ink = remember(dark, accent) {
        object : ShaderBrush() {
            override fun createShader(size: Size): androidx.compose.ui.graphics.Shader {
                // Project the text bounds onto the preview's 105° gradient, with stops at 8% and 115%.
                val axis = Offset(0.965926f, 0.258819f)
                val line = axis * (axis.x * size.width + axis.y * size.height)
                return LinearGradientShader(size.center - line * 0.42f, size.center + line * 0.65f, listOf(if (dark) Color.White else Color(0xFF0A101F), accent))
            }
        }
    }
    val enter = remember(effort, motionEnabled) { Animatable(if (motionEnabled) 0f else 1f) }
    LaunchedEffect(enter) {
        if (motionEnabled) enter.animateTo(1f, tween(270, easing = CubicBezierEasing(0.16f, 0.75f, 0.26f, 1f)))
    }
    Row(
        modifier.fillMaxWidth().graphicsLayer {
            alpha = 0.46f + 0.54f * enter.value
            translationY = 4.dp.toPx() * (1f - enter.value)
        },
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(Modifier.size(21.dp).sliderGlyph(effort, dark))
        BasicText(
            effort.sliderTitle(),
            style = MaterialTheme.typography.titleSmall.copy(
                brush = ink,
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun effortInk(level: IntelligenceEffort, surface: Color): Brush = remember(level, surface) {
    val ink = (if (level == IntelligenceEffort.ULTRA) ReplyTint.Ultra else ReplyTint.Pro).inkOn(surface)
    Brush.horizontalGradient(listOf(ink.base, ink.shine, ink.base))
}

/** Move color only at draw time; inactive labels never start a frame loop. */
@Composable
internal fun Modifier.effortShimmer(level: IntelligenceEffort, surface: Color, motion: Boolean): Modifier {
    if (!level.isProOrUltra || !motion) return this
    var visible by remember { mutableStateOf(false) }
    val clock = rememberPreviewClock(true, visible, rememberPreviewMotionAllowed())
    val ink = remember(level, surface) {
        (if (level == IntelligenceEffort.ULTRA) ReplyTint.Ultra else ReplyTint.Pro).inkOn(surface)
    }
    return onGloballyPositioned { visible = it.isAttached && !it.boundsInWindow().isEmpty }
        .previewGradient(clock, ink.base, ink.shine)
}

@Composable
internal fun Modifier.effortTwinkles(show: Boolean, motion: Boolean): Modifier {
    if (!show) return this
    var visible by remember { mutableStateOf(false) }
    val clock = rememberPreviewClock(motion, visible, motion && rememberPreviewMotionAllowed())
    return onGloballyPositioned { visible = it.isAttached && !it.boundsInWindow().isEmpty }.drawWithCache {
        onDrawWithContent {
            drawContent()
            repeat(4) { i ->
                val a = horizonSliderPulse(clock.millis, clock.animated)
                val power = if (i % 2 == 0) a else 1f - a
                val x = size.width / 2 + (if (i < 2) -1 else 1) * minOf(size.width * .48f, 27.dp.toPx())
                val y = size.height * (if (i == 0 || i == 3) .19f else .85f)
                val r = (1f + power * 2f).dp.toPx()
                val color = Color(0xFFB061FF).copy(alpha = .25f + .75f * power)
                drawLine(color, Offset(x - r, y), Offset(x + r, y), 1.dp.toPx())
                drawLine(color, Offset(x, y - r), Offset(x, y + r), 1.dp.toPx())
            }
        }
    }
}

private fun Modifier.sliderGlyph(effort: IntelligenceEffort, dark: Boolean) = drawWithCache {
    fun tone(rgb: Long): Color {
        val c = Color(rgb)
        return if (dark) c else Color(c.red * 0.55f, c.green * 0.55f, c.blue * 0.55f)
    }
    fun path(d: String) = PathParser().parsePathString(d).toPath()
    // The preview artwork uses a 100-unit square centered at the origin.
    val glyph = when (effort) {
        IntelligenceEffort.INSTANT -> path("M7 -43 L-33 6 H-7 L-16 43 L34 -12 H7 L22 -43 Z")
        IntelligenceEffort.FAST -> path("M-35 -30 H-17 L4 0 L-17 30 H-35 L-15 0 Z M1 -30 H19 L40 0 L19 30 H1 L21 0 Z")
        IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP -> Path().apply {
            val count = if (effort == IntelligenceEffort.BALANCED) 3 else 4
            repeat(count) { i ->
                val x = (i - (count - 1) / 2f) * 21f - 7f
                val top = 5f - i * (if (count == 3) 35f else 49f) / (count - 1)
                addRoundRect(RoundRect(x, top, x + 14f, 34f, CornerRadius(7f)))
            }
        }
        IntelligenceEffort.PRO -> path("M-43 -25 L-19 -6 L0 -38 L19 -6 L43 -25 L32 17 H-32 Z").apply {
            addRoundRect(RoundRect(-31f, 24f, 31f, 33f, CornerRadius(4.5f)))
        }
        IntelligenceEffort.ULTRA -> Path().apply {
            val k = 0.228f
            moveTo(0f, -1f)
            cubicTo(k, -k, k, -k, 1f, 0f)
            cubicTo(k, k, k, k, 0f, 1f)
            cubicTo(-k, k, -k, k, -1f, 0f)
            cubicTo(-k, -k, -k, -k, 0f, -1f)
            close()
        }
    }
    val fill = when (effort) {
        IntelligenceEffort.ULTRA -> Brush.linearGradient(
            0f to tone(0xFFFBF2FF),
            0.23f to tone(0xFFEFD5FF),
            0.49f to tone(0xFFC08BFF),
            0.76f to tone(0xFF9650FC),
            1f to tone(0xFF7359FF),
            start = Offset(-0.55f, -1f),
            end = Offset(0.35f, 1f)
        )
        IntelligenceEffort.PRO -> Brush.linearGradient(
            0f to tone(0xFFE2F3FF),
            0.48f to tone(0xFF7CAEFF),
            1f to tone(0xFF2C6BF8),
            start = Offset(-17f, -43f),
            end = Offset(22f, 44f)
        )
        else -> Brush.linearGradient(
            0f to tone(0xFFDBFAFF),
            0.48f to tone(0xFF61D5FF),
            1f to tone(0xFF0095F3),
            start = Offset(-17f, -43f),
            end = Offset(22f, 44f)
        )
    }
    val highlight = if (effort == IntelligenceEffort.PRO) path("M0 -38 L-19 -6 L0 17 Z") else null
    val lower = Brush.linearGradient(listOf(tone(0xFFFFF4FF), tone(0xFFAE70FF)), Offset(-0.6f, 0f), Offset(0.1f, 0.6f))
    val upper = Brush.linearGradient(listOf(tone(0xFFFFFFFF), tone(0xFFDBABFF)), Offset(0f, -0.7f), Offset(0.26f, 0.16f))
    onDrawBehind {
        val scale = size.minDimension / 100f
        withTransform({
            translate(center.x, center.y)
            scale(scale, scale, Offset.Zero)
        }) {
            if (effort == IntelligenceEffort.ULTRA) {
                fun jewel(x: Float, y: Float, radius: Float) = withTransform({
                    translate(x, y)
                    scale(0.9f * radius, radius, Offset.Zero)
                }) {
                    drawPath(glyph, fill)
                    clipPath(glyph) {
                        drawRect(lower, Offset(-1f, 0f), Size(1f, 1f))
                        drawRect(upper, Offset(0f, -1f), Size(1f, 1f))
                    }
                }
                jewel(-9f, 5f, 41f)
                jewel(24f, -27f, 18f)
                jewel(31f, 26f, 10f)
            } else {
                drawPath(glyph, fill)
                if (highlight != null) drawPath(highlight, tone(0xFFF4FAFF), 0.45f)
            }
        }
    }
}
