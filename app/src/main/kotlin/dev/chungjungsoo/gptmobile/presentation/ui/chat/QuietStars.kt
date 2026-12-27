package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import kotlin.random.Random

internal val LocalQuietStars = compositionLocalOf<QuietStars?> { null }

internal class QuietStars(val opacity: State<Float>, val accent: Color, val light: Boolean, val motion: Boolean) {
    val visible by derivedStateOf { opacity.value > 0f }
}

private val smoothStep = Easing { it * it * (3f - 2f * it) }

/** Keep the fade with the persisted reply, independent of toolbar visibility and the preview session. */
@Composable
internal fun rememberQuietStars(identity: Any, favorite: Boolean, eligible: Boolean): QuietStars? {
    if (!eligible) return null
    val colors = MaterialTheme.colorScheme
    val motion = LocalReadingMotionEnabled.current && !LocalReadingComfort.current.reduceDecorativeEffects
    val target = if (favorite) 1f else 0f
    // A restored or newly selected answer starts at its own saved value. Only toggles animate.
    val opacity = if (motion) {
        val fade = remember(identity) { Animatable(target) }
        LaunchedEffect(fade, target) {
            if (fade.value != target) fade.animateTo(target, tween(1_500, easing = smoothStep))
        }
        fade.asState()
    } else {
        rememberUpdatedState(target)
    }
    return remember(opacity, colors.primary, colors.background, motion) {
        QuietStars(opacity, colors.primary, colors.background.luminance() > .5f, motion)
    }
}

/** Both the empty space between header buttons and the answer gutters are decoration-only. */
@Composable
internal fun QuietStarsLayer(stars: QuietStars?, modifier: Modifier, header: Boolean = false) {
    if (stars == null || !stars.visible) return
    var inView by remember(stars) { mutableStateOf(false) }
    val clock = remember(stars) { mutableLongStateOf(0L) }
    if (stars.motion && inView) {
        LaunchedEffect(stars) {
            val start = withInfiniteAnimationFrameMillis { it } - clock.longValue
            while (true) {
                val elapsed = withInfiniteAnimationFrameMillis { it } - start
                if (elapsed - clock.longValue >= 32) clock.longValue = elapsed
            }
        }
    }
    Spacer(
        modifier.then(if (header) Modifier else Modifier.testTag("quiet_stars"))
            .onGloballyPositioned { inView = it.isAttached && !it.boundsInWindow().isEmpty }
            .graphicsLayer()
            .drawWithCache {
                val field = QuietStarField(size.width / density, size.height / density, header, stars.accent, stars.light)
                onDrawBehind {
                    with(field) { paint(clock.longValue / 1000f, stars.opacity.value, stars.motion) }
                }
            }
    )
}

/** Attached only to prose. The pulse clock is deliberately inaccessible to this drawing. */
internal class QuietStarsProse(stars: QuietStars, private val measured: MutableState<TextLayoutResult?>) {

    fun measure(result: TextLayoutResult) {
        measured.value = result
    }

    val modifier = Modifier.drawWithCache {
        val text = measured.value
        if (text == null) return@drawWithCache onDrawBehind {}
        val dots by lazy(LazyThreadSafetyMode.NONE) { quietGaps(text, size.width, density) }
        val tint = stars.accent.copy(alpha = if (stars.light) .78f else 1f)
        onDrawBehind {
            val opacity = stars.opacity.value
            if (opacity == 0f) return@onDrawBehind
            for (dot in dots) {
                drawCircle(tint, dot.radius, dot.center, alpha = opacity * dot.depth)
            }
        }
    }
}

internal data class QuietDot(val center: Offset, val radius: Float, val depth: Float)

// A whole line is occupied, including its word spacing. Only use true blank lines or
// measured left/right tails. Reflow, font scaling and RTL are handled by the text layout.
internal fun quietGaps(text: TextLayoutResult, width: Float, density: Float): List<QuietDot> {
    val random = Random(2884511)
    val dots = mutableListOf<QuietDot>()
    fun place(x: Float, y: Float) {
        val center = Offset(x, y)
        if (dots.size >= 44 || dots.any { (it.center - center).getDistance() < 17 * density }) return
        dots += QuietDot(center, (.55f + .29f * random.nextFloat()) * density, .115f + .09f * random.nextFloat())
    }
    fun tail(start: Float, end: Float, y: Float) {
        val gap = end - start
        if (gap < 54 * density) return
        val fraction = .28f + .44f * random.nextFloat()
        place(start + gap * fraction, y)
        if (gap >= 125 * density) place(start + gap * (if (fraction > .5f) .16f else .88f), y)
    }
    var bottom = 0f
    for (line in 0 until text.lineCount) {
        if (dots.size >= 44) break
        val left = text.getLineLeft(line)
        val right = text.getLineRight(line)
        if (right <= left) continue
        val top = text.getLineTop(line)
        if (top - bottom > 23 * density && width > 54 * density) {
            place(width * (.17f + .63f * random.nextFloat()), (bottom + top) / 2)
        }
        bottom = text.getLineBottom(line)
        // Compose trims the first and last line's leading. Only an adjacent
        // row needs the full clearance, even at compact text sizes.
        val low = if (line == 0) top else top + 11 * density
        val high = if (line == text.lineCount - 1) bottom else bottom - 11 * density
        if (low > high) continue
        val middle = ((top + bottom) / 2).coerceIn(low, high)
        tail(0f, left - 15 * density, middle)
        tail(right + 15 * density, width, middle)
    }
    return dots
}

@Composable
internal fun rememberQuietStarsProse(page: String): QuietStarsProse? {
    val stars = LocalQuietStars.current ?: return null
    if (!page.startsWith("prose:") && !page.startsWith("fallback:") && page != "voice:spoken") return null
    // A palette change can invalidate drawing without causing another text layout.
    val measured = remember(page) { mutableStateOf<TextLayoutResult?>(null) }
    return remember(stars, measured) { QuietStarsProse(stars, measured) }
}
