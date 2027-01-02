package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceMotionEnabled
import kotlin.math.abs
import kotlin.math.roundToInt

internal val LocalUltraEnabled = staticCompositionLocalOf { false }
internal val ProNavy = Color(0xFF173B70)
internal val ProTint = Color(0xFFDCE8FF)

internal fun proSliderColor(surface: Color): Color =
    if (surface.luminance() < 0.35f) Color(0xFF91B9FF) else ProNavy

internal fun ultraPurple(surface: Color): Color =
    if (surface.luminance() < 0.35f) Color(0xFFD8B4FE) else Color(0xFF6D28B0)

/** Only the open slider panel adopts this border. The unfocused composer stays theme-neutral. */
internal fun horizonSliderOutlineColor(effort: IntelligenceEffort, normal: Color, surface: Color): Color = when (effort) {
    IntelligenceEffort.PRO -> if (surface.luminance() < .35f) Color(0xFF4476BE) else ProNavy
    IntelligenceEffort.ULTRA -> if (surface.luminance() < .35f) Color(0xFFA77ADA) else Color(0xFF6D28B0)
    else -> normal
}

@Composable
internal fun Modifier.horizonSliderOutline(effort: IntelligenceEffort, normal: Color, surface: Color, radius: Dp, motion: Boolean): Modifier {
    val color = animateColorAsState(
        horizonSliderOutlineColor(effort, normal, surface),
        tween(if (motion) 650 else 0),
        label = "Horizon slider outline"
    )
    return drawWithCache {
        val stroke = 1.dp.toPx()
        val inset = stroke / 2f
        val corner = CornerRadius((radius.toPx() - inset).coerceAtLeast(0f))
        val bounds = Size((size.width - stroke).coerceAtLeast(0f), (size.height - stroke).coerceAtLeast(0f))
        onDrawWithContent {
            drawContent()
            drawRoundRect(color.value, Offset(inset, inset), bounds, corner, style = Stroke(stroke))
        }
    }
}

@Composable
internal fun ultraSliderColor(effort: IntelligenceEffort, normal: Color, surface: Color): Color {
    val target = when (effort) {
        IntelligenceEffort.ULTRA -> ultraPurple(surface)
        IntelligenceEffort.PRO -> proSliderColor(surface)
        else -> normal
    }
    return animateColorAsState(target, tween(if (voiceMotionEnabled()) 240 else 0), label = "intelligence slider color").value
}

internal fun Key.intelligenceStop(index: Int, last: Int, rtl: Boolean): Int? = when (this) {
    Key.DirectionLeft -> index + if (rtl) 1 else -1
    Key.DirectionRight -> index + if (rtl) -1 else 1
    Key.DirectionUp, Key.PageUp -> index + 1
    Key.DirectionDown, Key.PageDown -> index - 1
    Key.MoveHome -> 0
    Key.MoveEnd -> last
    else -> null
}?.coerceIn(0, last)

/** One selectable surface. The renderer has no independent focus target or selection state. */
@Composable
internal fun IntelligenceSlider(
    effort: IntelligenceEffort,
    onSelect: (IntelligenceEffort) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    motionEnabled: Boolean = voiceMotionEnabled()
) {
    val ultra = LocalUltraEnabled.current
    val levels = IntelligenceEffort.availableLevels(ultra)
    val selected = effort.availableWhen(ultra)
    val index = levels.indexOf(selected)
    val last = levels.lastIndex
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val latestSelect by rememberUpdatedState(onSelect)
    val current by rememberUpdatedState(index)
    var drag by remember(ultra, enabled, rtl) { mutableFloatStateOf(Float.NaN) }

    fun select(stop: Int): Boolean {
        val next = stop.coerceIn(0, last)
        if (!enabled || next == current) return false
        latestSelect(levels[next])
        return true
    }

    val input = modifier.semantics {
        progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..last.toFloat(), last - 1)
        stateDescription = selected.title
        if (enabled) {
            setProgress { it.isFinite() && select(it.roundToInt()) }
        } else {
            disabled()
        }
    }.onKeyEvent { event ->
        if (!enabled || event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val next = event.key.intelligenceStop(index, last, rtl) ?: return@onKeyEvent false
        select(next)
        true
    }.focusable(enabled).pointerInput(ultra, enabled, rtl) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val geometry = SliderGeometry(size.width.toFloat(), size.height.toFloat())
            fun fraction(x: Float) = geometry.fraction(if (rtl) size.width - x else x)
            val initial = current.toFloat() / last
            val offset = if (abs(fraction(down.position.x) - initial) * geometry.travel <= geometry.thumbRadius) {
                fraction(down.position.x) - initial
            } else {
                0f
            }
            var previous = current
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) break
                    if (drag.isNaN() && change.pressed) {
                        val delta = change.position - down.position
                        if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) break
                        if (abs(delta.x) < viewConfiguration.touchSlop) continue
                    }
                    change.consume()
                    val position = (fraction(change.position.x) - offset).coerceIn(0f, 1f)
                    if (change.pressed) drag = position
                    val next = (position * last).roundToInt()
                    // Recomposition may lag multiple crossings in one input frame.
                    if (next != previous) {
                        latestSelect(levels[next])
                        previous = next
                    }
                    if (!change.pressed) break
                }
            } finally {
                drag = Float.NaN
            }
        }
    }
    IntelligenceSliderTrack(selected, last, input, motionEnabled && enabled, drag)
}
