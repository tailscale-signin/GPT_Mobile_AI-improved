package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.unit.LayoutDirection
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import kotlin.random.Random

internal val LocalQuietStars = compositionLocalOf<QuietStars?> { null }

/** One clock per reply. A long reply can have its header off screen and its body still visible. */
internal class QuietStarClock(val seed: Int) {
    var elapsed by mutableLongStateOf(0L)
        private set
    private var viewers by mutableIntStateOf(0)

    @Composable
    fun Observe() {
        DisposableEffect(this) {
            viewers++
            onDispose { viewers-- }
        }
    }

    @Composable
    fun TickWhileVisible() {
        if (viewers == 0) return
        LaunchedEffect(this) {
            val start = withInfiniteAnimationFrameMillis { it } - elapsed
            while (true) {
                val next = withInfiniteAnimationFrameMillis { it } - start
                if (next - elapsed >= 32) elapsed = next
            }
        }
    }
}

internal class QuietStars(val opacity: State<Float>, val accent: Color, val light: Boolean, val motion: Boolean, val clock: QuietStarClock) {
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
    // Changing palettes keeps the phase and positions. No message content is stored in the field.
    val clock = remember(identity) { QuietStarClock(identity.hashCode()) }
    if (motion) clock.TickWhileVisible()
    return remember(clock, opacity, colors.primary, colors.background, motion) {
        QuietStars(opacity, colors.primary, colors.background.luminance() > .5f, motion, clock)
    }
}

/** Both the empty space between header buttons and the answer gutters are decoration-only. */
@Composable
internal fun QuietStarsLayer(stars: QuietStars?, modifier: Modifier, header: Boolean = false) {
    if (stars == null || !stars.visible) return
    var inView by remember { mutableStateOf(false) }
    if (stars.motion && inView) stars.clock.Observe()
    Spacer(
        modifier.then(if (header) Modifier else Modifier.testTag("quiet_stars"))
            .onGloballyPositioned { inView = it.isAttached && !it.boundsInWindow().isEmpty }
            .graphicsLayer()
            .drawWithCache {
                val field = QuietStarField(size.width / density, size.height / density, header, stars.accent, stars.light, stars.clock.seed)
                onDrawBehind {
                    with(field) { paint(stars.clock.elapsed / 1000f, stars.opacity.value, stars.motion) }
                }
            }
    )
}

/** Attached only to prose. The pulse clock is deliberately inaccessible to this drawing. */
internal class QuietStarsProse(stars: QuietStars?, private val measured: MutableState<TextLayoutResult?>, page: String) {

    fun measure(result: TextLayoutResult) {
        measured.value = result
    }

    // Keep the layout callback available before the first tap. Ordinary replies have
    // no draw node, and filled lines never subscribe to the per-frame fade.
    val modifier = if (stars == null) {
        Modifier
    } else {
        Modifier.drawWithCache {
            val text = measured.value ?: return@drawWithCache onDrawBehind {}
            val dots = quietGaps(text, size.width, density, stars.clock.seed xor page.hashCode())
            if (dots.isEmpty()) return@drawWithCache onDrawBehind {}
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
}

internal data class QuietDot(val center: Offset, val radius: Float, val depth: Float)

// A whole line is occupied, including its word spacing. Only use true blank lines or
// measured left/right tails. Reflow, font scaling and RTL are handled by the text layout.
internal fun quietGaps(text: TextLayoutResult, width: Float, density: Float, seed: Int = 0): List<QuietDot> {
    val random = Random(2884511 xor seed)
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
    // Prose, fallback and voice pages occupy start-aligned slots in a Column.
    // A one-line Text can wrap to its intrinsic width. Use the bounded slot for
    // its tail without resizing the selectable Text or expanding its hit area.
    val constraints = text.layoutInput.constraints
    val slot = if (constraints.hasBoundedWidth) constraints.maxWidth.toFloat() else width
    val start = if (text.layoutInput.layoutDirection == LayoutDirection.Rtl) width - slot else 0f
    var bottom = 0f
    for (line in 0 until text.lineCount) {
        if (dots.size >= 44) break
        val left = text.getLineLeft(line)
        val right = text.getLineRight(line)
        if (right <= left) continue
        val top = text.getLineTop(line)
        if (top - bottom > 23 * density && slot > 54 * density) {
            place(start + slot * (.17f + .63f * random.nextFloat()), (bottom + top) / 2)
        }
        bottom = text.getLineBottom(line)
        // Compose trims the first and last line's leading. Only an adjacent
        // row needs the full clearance, even at compact text sizes.
        val low = if (line == 0) top else top + 11 * density
        val high = if (line == text.lineCount - 1) bottom else bottom - 11 * density
        if (low > high) continue
        val middle = ((top + bottom) / 2).coerceIn(low, high)
        tail(start, left - 15 * density, middle)
        tail(right + 15 * density, start + slot, middle)
    }
    return dots
}

@Composable
internal fun rememberQuietStarsProse(page: String): QuietStarsProse? {
    val stars = LocalQuietStars.current ?: return null
    if (!page.startsWith("prose:") && !page.startsWith("fallback:") && page != "voice:spoken") return null
    // A palette change can invalidate drawing without causing another text layout.
    val measured = remember(stars.clock, page) { mutableStateOf<TextLayoutResult?>(null) }
    val active = stars.takeIf { it.visible }
    return remember(active, measured) { QuietStarsProse(active, measured, page) }
}
