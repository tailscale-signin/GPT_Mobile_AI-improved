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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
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

/** Shared pulse profile for the response logo and visible activity indicators. */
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
            val horizon = Brush.radialGradient(
                listOf(peak.copy(alpha = .14f), tint.accent.copy(alpha = .08f), Color.Transparent),
                center = Offset(width * .62f, size.height * 1.2f),
                radius = width * .7f
            )
            val rtl = layoutDirection == LayoutDirection.Rtl
            onDrawBehind {
                drawRect(horizon)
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
internal fun ModeGlyph(clock: PreviewClock?, generating: Boolean = clock?.animated == true, icon: @Composable () -> Unit) {
    val tint = LocalReplyTint.current
    if (tint == null) {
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
                    val strength = if (generating && clock?.animated == true) proGlowStrength(clock.millis) else .65f
                    drawCircle(glow, radius, alpha = .42f + .48f * strength)
                }
            }
        ) { icon() }
        return
    }
    val cosmos = remember(tint, clock) { HorizonCosmosMotion() }
    val glyph = Modifier.drawWithCache {
        val origin = Offset(size.width / 2f, size.height / 2f)
        val radius = (size.minDimension * .56f).coerceAtLeast(1f)
        val halo = Brush.radialGradient(
            listOf(Color(0xFFB281FF), Color(0xFF653CBB).copy(alpha = .55f), Color.Transparent),
            center = origin,
            radius = radius * 1.35f
        )
        val bounds = androidx.compose.ui.geometry.Rect(origin - Offset(radius, radius), Size(radius * 2f, radius * 2f))
        val clip = androidx.compose.ui.graphics.Path().apply { addOval(bounds) }
        val nebula = Brush.radialGradient(
            listOf(Color(0xFFC081FF).copy(alpha = .65f), Color(0xFF713DBC).copy(alpha = .4f), Color.Transparent),
            center = origin + Offset(radius * .3f, radius * .27f),
            radius = radius
        )
        val horizon = Brush.radialGradient(
            listOf(Color(0xFF83ACDB).copy(alpha = .34f), Color(0xFF8D58E4).copy(alpha = .32f), Color.Transparent),
            center = origin + Offset(-radius * .5f, radius * .65f),
            radius = radius * .95f
        )
        val stars = List(13) { index ->
            val angle = index * 2.399963229728653
            val distance = radius * (.42f + .5f * (index % 4) / 3f)
            origin + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * distance
        }
        onDrawBehind {
            val phase = cosmos.phase(clock?.millis ?: 0L, generating, clock?.animated == true)
            drawCircle(halo, radius * 1.35f, alpha = .65f)
            clipPath(clip) {
                drawCircle(Color(0xFF221338), radius)
                rotate(phase * 360f) {
                    drawCircle(nebula, radius * 2f)
                    drawCircle(horizon, radius * 2f)
                    stars.forEachIndexed { index, point ->
                        val light = .52f + .3f * sin(phase * 2f * PI.toFloat() + index)
                        drawCircle(Color(0xFFECDDFF), (if (index % 4 == 0) .8f else .5f).dp.toPx(), point, alpha = light)
                    }
                }
            }
        }
    }
    Box(glyph) { icon() }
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
internal fun proPromptEdge(pulse: Float): Color = lerp(Color(0xFF183B6B), Color(0xFF15566C), pulse.coerceIn(0f, 1f))

internal val proPromptInkSurface = Color(0xFF142B4D)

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
            listOf(Color(0xFF121F36), edge),
            start = Offset(if (rtl) size.width else 0f, 0f),
            end = Offset(if (rtl) 0f else size.width, size.height)
        )
        val blue = background(proPromptEdge(0f))
        val cyan = background(proPromptEdge(1f))
        val horizon = Brush.radialGradient(
            listOf(Color(0xFF4693FF).copy(alpha = .26f), Color.Transparent),
            center = Offset(size.width * .68f, size.height * 1.2f),
            radius = size.width.coerceAtLeast(1f) * .8f
        )
        onDrawBehind {
            val pulse = if (clock.animated) (.5 + .5 * cos(clock.millis * 2.0 * PI / 3200.0)).toFloat() else .35f
            drawRoundRect(blue, cornerRadius = radius)
            drawRoundRect(cyan, cornerRadius = radius, alpha = pulse)
            drawRoundRect(horizon, cornerRadius = radius, alpha = .35f + .4f * pulse)
        }
    }
}
