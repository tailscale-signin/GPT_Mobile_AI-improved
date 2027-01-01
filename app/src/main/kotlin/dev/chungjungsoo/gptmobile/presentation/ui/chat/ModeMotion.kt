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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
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

/** Pick both stops against the actual activity surface, including custom and tinted canvases. */
internal data class ModeInk(val base: Color, val shine: Color)

internal fun ReplyTint.inkOn(surface: Color): ModeInk {
    val foreground = previewSummaryInk(surface)
    val dark = foreground == Color.White
    val base = when (this) {
        ReplyTint.Pro -> if (dark) Color(0xFF609FFF) else accent
        ReplyTint.Ultra -> if (dark) Color(0xFFC28AFF) else Color(0xFF5E209F)
    }
    val shine = when (this) {
        ReplyTint.Pro -> if (dark) light else Color(0xFF006CB3)
        ReplyTint.Ultra -> if (dark) Color(0xFFFFB2EC) else Color(0xFFAB147D)
    }
    return ModeInk(previewAccent(base, foreground, surface), previewAccent(shine, foreground, surface))
}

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
internal fun ModeProgress(tint: ReplyTint, clock: PreviewClock) {
    // Cache the shader and translate one complete period across the clipped rail.
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(24.dp).drawWithCache {
            val width = size.width.coerceAtLeast(1f)
            val peak = if (tint == ReplyTint.Ultra) Color(0xFFE293FF) else tint.light
            val brush = Brush.horizontalGradient(
                listOf(tint.accent, peak, tint.accent, peak, tint.accent),
                endX = width * 2f
            )
            val start = Offset(0f, size.height / 2f)
            val end = Offset(width, start.y)
            val rtl = layoutDirection == LayoutDirection.Rtl
            onDrawBehind {
                val phase = previewGradientPhase(clock.millis * if (tint == ReplyTint.Ultra) 2L else 1L)
                val offset = width * if (rtl) -phase else phase - 1f
                translate(left = offset) {
                    val shift = Offset(offset, 0f)
                    drawLine(brush, start - shift, end - shift, 4.dp.toPx(), StrokeCap.Round)
                }
                if (clock.animated && tint == ReplyTint.Ultra) {
                    repeat(3) { i ->
                        val wave = sin(PI * (clock.millis / 1900.0 + i / 3.0))
                        replySpark(Offset(width * (.12f + .38f * i), center.y + (if (i == 1) 6 else -6).dp.toPx()), (wave * wave).toFloat())
                    }
                }
            }
        }
    )
}

/** Only a live-to-delivered transition can start a finish. Opening history stays still. */
internal class ReplyArrival {
    private var armed = false

    fun update(pending: Boolean, delivered: Boolean): Boolean {
        val arrived = armed && delivered && !pending
        armed = pending
        return arrived
    }
}

@Composable
internal fun CompletionLights(identity: Any, tint: ReplyTint, pending: Boolean, delivered: Boolean, enabled: Boolean, modifier: Modifier) {
    val arrival = remember(identity, tint) { ReplyArrival() }
    val progress = remember(arrival) { Animatable(1f) }
    LaunchedEffect(arrival, pending, delivered, enabled) {
        progress.snapTo(1f)
        if (arrival.update(pending, delivered) && enabled) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(if (tint == ReplyTint.Ultra) 1450 else 900, easing = LinearEasing))
        }
    }
    Canvas(modifier) {
        val t = progress.value
        if (t < 1f && enabled) {
            val envelope = sin(PI * t).toFloat()
            val radius = size.minDimension * (.4f + .25f * t)
            if (tint == ReplyTint.Pro) {
                drawCircle(Color(0xFF449DFF), radius, alpha = .65f * envelope, style = Stroke(1.6.dp.toPx()))
            } else {
                repeat(4) { i ->
                    val angle = PI * (.25 + .5 * i + .22 * t)
                    val point = center + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * radius
                    replySpark(point, envelope, if (i % 2 == 0) tint.light else Color(0xFFC28AFF))
                }
            }
        }
    }
}

@Composable
internal fun ModeGlyph(clock: PreviewClock?, icon: @Composable () -> Unit) {
    val tint = LocalReplyTint.current
    if (tint == null || clock == null) {
        icon()
        return
    }
    if (tint == ReplyTint.Pro) {
        Box(
            Modifier.drawWithCache {
                val radius = (size.minDimension * .72f).coerceAtLeast(1f)
                val glow = Brush.radialGradient(
                    listOf(Color(0xFF65B5FF), Color(0xFF174BC4), Color.Transparent),
                    center = Offset(size.width / 2f, size.height / 2f),
                    radius = radius
                )
                onDrawBehind {
                    val strength = if (clock.animated) proGlowStrength(clock.millis) else .75f
                    drawCircle(glow, radius, alpha = .40f + .54f * strength)
                }
            }
        ) { icon() }
        return
    }
    val glyph = Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
        val width = size.width.coerceAtLeast(1f)
        val violet = Color(0xFF794BFF)
        val brush = Brush.horizontalGradient(
            listOf(violet, tint.accent, tint.light, violet, tint.accent, tint.light, violet),
            endX = width * 2f
        )
        val area = Size(width * 2f, size.height)
        onDrawWithContent {
            drawContent()
            val x = -(clock.millis % 3500L) / 3500f * width
            translate(left = x) {
                drawRect(brush, size = area, blendMode = BlendMode.SrcAtop)
            }
        }
    }
    // Draw the diffuse light and stars outside the masked logo. Only the glyph uses a layer.
    Box(
        Modifier.drawWithCache {
            val unit = size.minDimension.coerceAtLeast(1f)
            val radius = unit * .8f
            val haze = Brush.radialGradient(
                listOf(Color(0xFFAD54FF), Color(0xA05D49EE), Color.Transparent),
                radius = radius
            )
            onDrawBehind {
                val phase = (clock.millis % 7000L) * (2.0 * PI / 7000.0)
                drawCircle(haze, radius, alpha = .58f + .21f * sin(phase).toFloat())
                repeat(3) { i ->
                    val angle = phase + i * (2.0 * PI / 3.0)
                    val offset = Offset(.56f * cos(angle).toFloat(), .43f * sin(angle).toFloat()) * unit
                    val power = .48f + .38f * cos(2.0 * angle).toFloat()
                    replySpark(center + offset, power, if (i == 0) tint.light else Color(0xFFC8B5FF))
                }
            }
        }.then(glyph)
    ) { icon() }
}

internal fun DrawScope.revealInk(box: androidx.compose.ui.geometry.Rect, alpha: Float) {
    val ink = lerp(Color(0xFFFF219D), Color.White, alpha)
    // Crossfade back to the original glyph (including links and light-theme text).
    drawRect(ink, box.topLeft, box.size, alpha = ((1f - alpha) * 3f).coerceIn(0f, 1f), blendMode = BlendMode.SrcAtop)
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

// White prompt text retains at least 4.5:1 contrast even at the brightest cyan point.
internal fun proPromptEdge(pulse: Float): Color = lerp(Color(0xFF1855C5), Color(0xFF007696), pulse.coerceIn(0f, 1f))

/** Blue and cyan light stays behind the selectable prompt text. */
@Composable
internal fun Modifier.proPromptBackground(photos: Boolean, animate: Boolean): Modifier {
    val motion = animate && LocalReadingMotionEnabled.current
    var visible by remember { mutableStateOf(false) }
    val clock = rememberPreviewClock(motion, visible)
    val visibility = if (motion) {
        Modifier.onGloballyPositioned { visible = it.isAttached && !it.boundsInWindow().isEmpty }
    } else {
        Modifier
    }
    return then(visibility).drawWithCache {
        val radius = androidx.compose.ui.geometry.CornerRadius((if (photos) 24 else 32).dp.toPx())
        val rtl = layoutDirection == LayoutDirection.Rtl
        fun background(edge: Color) = Brush.linearGradient(
            listOf(Color(0xFF173B99), edge),
            start = Offset(if (rtl) size.width else 0f, 0f),
            end = Offset(if (rtl) 0f else size.width, size.height)
        )
        val blue = background(proPromptEdge(0f))
        val cyan = background(proPromptEdge(1f))
        onDrawBehind {
            val pulse = if (clock.animated) (.5 + .5 * cos(clock.millis * 2.0 * PI / 3200.0)).toFloat() else .35f
            drawRoundRect(blue, cornerRadius = radius)
            drawRoundRect(cyan, cornerRadius = radius, alpha = pulse)
        }
    }
}
