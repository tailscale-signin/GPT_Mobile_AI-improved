package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal enum class ReplyTint(val accent: Color, val light: Color) {
    Ultra(Color(0xFFB231FF), Color(0xFFFF60C8)),
    Pro(Color(0xFF173B99), Color(0xFFE2F6FF))
}

internal fun replyTint(effort: IntelligenceEffort?) = when (effort) {
    IntelligenceEffort.ULTRA -> ReplyTint.Ultra
    IntelligenceEffort.PRO -> ReplyTint.Pro
    else -> null
}

internal val LocalReplyTint = compositionLocalOf<ReplyTint?> { null }

/** Shared pulse keeps the response logo and activity indicator in phase. */
internal fun proGlowStrength(millis: Long): Float =
    (.5 + .5 * cos(millis * (2.0 * PI / 2400.0))).toFloat()

internal fun DrawScope.replySpark(at: Offset, intensity: Float, color: Color = Color(0xFFCD77FF)) {
    val radius = (2f + intensity * 3f) * density
    val ink = color.copy(alpha = intensity.coerceIn(0f, 1f))
    drawLine(ink, at - Offset(radius, 0f), at + Offset(radius, 0f), density)
    drawLine(ink, at - Offset(0f, radius), at + Offset(0f, radius), density)
    drawCircle(ink, radius * .34f, at)
}

@Composable
internal fun ModeProgress(tint: ReplyTint) {
    val clock = rememberPreviewClock(true, true)
    Canvas(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(24.dp)) {
        val phase = previewGradientPhase(clock.millis * if (tint == ReplyTint.Ultra) 2L else 1L)
        val x = (phase - 1f) * size.width
        val peak = if (tint == ReplyTint.Ultra) Color(0xFFE293FF) else Color(0xFFE2F6FF)
        val brush = Brush.horizontalGradient(
            listOf(tint.accent, peak, tint.accent, peak, tint.accent),
            startX = x,
            endX = x + size.width * 2f + .01f
        )
        drawLine(brush, Offset(0f, center.y), Offset(size.width, center.y), 4.dp.toPx(), StrokeCap.Round)
        if (clock.animated && tint == ReplyTint.Ultra) {
            repeat(3) { i ->
                val wave = sin(PI * (clock.millis / 1900.0 + i / 3.0))
                replySpark(Offset(size.width * (.12f + .38f * i), center.y + (if (i == 1) 6 else -6).dp.toPx()), (wave * wave).toFloat())
            }
        }
    }
}

@Composable
internal fun CompletionLights(identity: Any, running: Boolean, delivered: Boolean, enabled: Boolean, modifier: Modifier) {
    var armed by remember(identity) { mutableStateOf(running) }
    val progress = remember(identity) { Animatable(1f) }
    LaunchedEffect(identity, running, delivered, enabled) {
        progress.snapTo(1f)
        if (running) armed = true
        if (!running && delivered && armed) {
            armed = false
            if (enabled) {
                progress.snapTo(0f)
                progress.animateTo(1f, tween(2000, easing = LinearEasing))
            }
        }
    }
    Canvas(modifier) {
        val t = progress.value
        if (t < 1f) {
            repeat(4) { i ->
                val wave = sin(PI * t * (1 + i % 2))
                replySpark(Offset(if (i % 2 == 0) 0f else size.width, size.height * (.1f + i * .26f)), (wave * wave).toFloat())
            }
        }
    }
}

@Composable
internal fun ModeGlyph(icon: @Composable () -> Unit) {
    val tint = LocalReplyTint.current
    if (tint == null) {
        icon()
        return
    }
    val motion = rememberPreviewMotionAllowed()
    val clock = rememberPreviewClock(true, true, motion)
    if (tint == ReplyTint.Pro) {
        Box(
            Modifier.drawBehind {
                val strength = if (clock.animated) proGlowStrength(clock.millis) else .65f
                val radius = size.minDimension * .72f
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0xFF65B5FF).copy(alpha = .75f * strength), Color(0xFF174BC4).copy(alpha = .42f * strength), Color.Transparent),
                        center = center,
                        radius = radius.coerceAtLeast(1f)
                    ),
                    radius = radius,
                    center = center
                )
            }
        ) { icon() }
        return
    }
    val fade = remember(tint) { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(fade, motion) {
        fade.animateTo(1f, tween(if (motion) 500 else 0))
    }
    val glyph = Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        if (fade.value > 0f) {
            val blue = if (tint == ReplyTint.Ultra) Color(0xFF3477FF) else Color(0xFF102869)
            val x = -(clock.millis % 3500L) / 3500f * size.width
            val brush = Brush.horizontalGradient(
                listOf(blue, tint.accent, tint.light, blue, tint.accent, tint.light, blue),
                startX = x,
                endX = x + size.width * 2f + .01f
            )
            drawRect(brush, alpha = fade.value, blendMode = BlendMode.SrcAtop)
        }
    }
    Box(glyph) { icon() }
}

internal fun DrawScope.revealInk(box: androidx.compose.ui.geometry.Rect, alpha: Float) {
    val ink = lerp(Color(0xFFFF219D), Color.White, alpha)
    drawRect(ink, box.topLeft, box.size, blendMode = BlendMode.SrcAtop)
    drawRect(Color.Black, box.topLeft, box.size, 1f - alpha, blendMode = BlendMode.DstOut)
}

internal class PreviewReveal(val source: String, val plan: GhostReveal, start: Long) {
    var layout by mutableStateOf<TextLayoutResult?>(null)
    val time = Animatable(start.toFloat())
    val mask = Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val result = layout ?: return@drawWithContent
        val text = result.layoutInput.text.text
        val now = time.value.toLong()
        if (text != source) return@drawWithContent
        if (now >= plan.finishesAt) return@drawWithContent
        var edge: Offset? = null
        for (index in plan.first until minOf(text.length, plan.end)) {
            val alpha = plan.alpha(index, now)
            if (alpha >= 1f || text[index].isWhitespace()) continue
            val box = result.getBoundingBox(index)
            revealInk(box, alpha)
            if (alpha > .05f) edge = box.centerRight
        }
        edge?.let { replySpark(it, .65f + .3f * sin(now / 180.0).toFloat(), Color(0xFFFF82D5)) }
    }
}

@Composable
internal fun rememberPreviewReveal(text: String, enabled: Boolean): PreviewReveal? {
    if (!enabled || LocalReplyTint.current != ReplyTint.Ultra || !rememberPreviewMotionAllowed()) return null
    var previous by remember { mutableStateOf<PreviewReveal?>(null) }
    val state = remember(text) {
        val old = previous
        val now = old?.time?.value?.toLong() ?: 0L
        val plan = (old?.plan ?: GhostReveal.Ultra).updatePreview(old?.source.orEmpty(), text, now)
        PreviewReveal(text, plan, now)
    }
    androidx.compose.runtime.SideEffect { previous = state }
    LaunchedEffect(state) {
        val end = state.plan.finishesAt.toFloat()
        val remaining = end - state.time.value
        if (remaining > 0f) {
            state.time.animateTo(end, tween((remaining / 4f).toInt().coerceAtLeast(1), easing = LinearEasing))
        }
    }
    return state
}

/** Blue and cyan light stays behind the selectable prompt text. */
@Composable
internal fun Modifier.proPromptBackground(photos: Boolean, animate: Boolean): Modifier {
    val clock = rememberPreviewClock(animate, true)
    return drawBehind {
        val radius = androidx.compose.ui.geometry.CornerRadius((if (photos) 24 else 32).dp.toPx())
        val pulse = if (clock.animated) (.5 + .5 * cos(clock.millis * 2.0 * PI / 3200.0)).toFloat() else .35f
        drawRoundRect(
            Brush.linearGradient(
                listOf(Color(0xFF173B99), lerp(Color(0xFF1855C5), Color(0xFF00A5D1), pulse)),
                start = Offset.Zero,
                end = Offset(size.width, size.height)
            ),
            cornerRadius = radius
        )
    }
}
