package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled

internal const val HIGHLIGHT_FADE_MS = 2_000
internal const val HIGHLIGHT_DIM = .75f
internal val LocalHighlightIsolation = staticCompositionLocalOf<HighlightIsolation?> { null }

internal fun highlightFill(mark: ResponseMark, background: Color): Color =
    Color(mark.color).copy(alpha = mark.opacity / 100f).compositeOver(background)

internal fun highlightInk(fill: Color): Color = if (fill.luminance() > .179f) Color.Black else Color.White

internal data class HighlightEntry(val mark: ResponseMark, val text: String)
internal data class HighlightFragment(val mark: ResponseMark, val rect: Rect)
internal data class HighlightPlacement(val origin: Offset, val clip: Rect, val coordinates: LayoutCoordinates)

// A scrolled-out paragraph can still be an Extend endpoint. Only discard detached
// or invalid geometry, not a valid placement with an empty visible clip.
internal fun LayoutCoordinates.highlightPlacement(): HighlightPlacement? {
    if (!isAttached) return null
    val origin = positionInRoot()
    val clip = boundsInRoot()
    if (!origin.isFinite || !clip.topLeft.isFinite || !clip.bottomRight.isFinite) return null
    return HighlightPlacement(origin, clip, this)
}

// A collapsed layout retains the complete input. Compose only creates paragraph
// geometry up to the last measured line, including when a mark spans that cut.
internal fun TextLayoutResult.highlightLayoutEnd(): Int {
    val last = lineCount - 1
    if (last < 0) return 0
    return getLineEnd(last, visibleEnd = isLineEllipsized(last)).coerceIn(0, layoutInput.text.length)
}

// The palette must only offer colours on glyphs we can subsequently paint and isolate.
internal fun TextLayoutResult.highlightGlyph(index: Int): Rect? {
    val character = layoutInput.text[index]
    if (character == '\n' || character == '\r') return null
    return getBoundingBox(index).takeUnless { it.isEmpty }
}

/**
 * All three operations (paint, hit test and cut-out) share the same glyph bounds.
 * A selection path can include the unused end of a wrapped line. Combining adjacent
 * glyph boxes instead also preserves holes inside mixed-direction selections.
 */
internal fun highlightFragments(layout: TextLayoutResult, marks: List<ResponseMark>): List<HighlightFragment> = buildList {
    val text = layout.layoutInput.text.text
    val end = layout.highlightLayoutEnd()
    for (mark in marks) {
        if (mark.start >= end || !mark.matches(mark.page, text)) continue
        var span: Rect? = null
        for (index in mark.start until minOf(mark.end, end)) {
            val box = layout.highlightGlyph(index) ?: continue
            val last = span
            if (last != null &&
                last.top == box.top &&
                last.bottom == box.bottom &&
                last.left <= box.right + .5f &&
                box.left <= last.right + .5f
            ) {
                span = Rect(minOf(last.left, box.left), box.top, maxOf(last.right, box.right), box.bottom)
            } else {
                if (last != null) add(HighlightFragment(mark, last))
                span = box
            }
        }
        span?.let { add(HighlightFragment(mark, it)) }
    }
}

internal class HighlightPage(val text: String, val marks: List<ResponseMark>) {
    val requester = BringIntoViewRequester()
    var placement by mutableStateOf<HighlightPlacement?>(null)
        private set
    var fragments by mutableStateOf(emptyList<HighlightFragment>())
        private set

    fun layout(result: TextLayoutResult) {
        fragments = if (result.layoutInput.text.text == text) highlightFragments(result, marks) else emptyList()
    }

    fun position(coordinates: LayoutCoordinates) {
        placement = coordinates.highlightPlacement()
    }

    fun detach() {
        placement = null
    }

    fun isVisible(fragment: HighlightFragment): Boolean {
        val bounds = placement?.takeIf { it.coordinates.isAttached } ?: return false
        return !bounds.clip.isEmpty && bounds.clip.overlaps(fragment.rect.translate(bounds.origin))
    }

    fun hit(point: Offset): ResponseMark? {
        if (placement?.coordinates?.isAttached != true) return null
        return fragments.lastOrNull { point in it.rect }?.mark
    }

    suspend fun reveal(mark: ResponseMark) {
        if (placement?.coordinates?.isAttached != true) return
        val start = fragments.firstOrNull { it.mark == mark }?.rect ?: return
        requester.bringIntoView(start)
    }
}

internal class HighlightIsolation {
    val pages = mutableStateListOf<HighlightPage>()
    val feedback = SnackbarHostState()

    // Even two consecutive views of the same colour have different exit actions.
    class Session(val color: Int, val owner: Any?)
    var session by mutableStateOf<Session?>(null)
        private set
    val color: Int? get() = session?.color
    var exiting by mutableStateOf(false)
        private set
    val shade = Animatable(0f)

    // Only the active editor is retained. An isolated passage may scroll out
    // of composition, so keep just its opaque token until isolation ends.
    private var editor: ResponseHighlights? = null

    fun focusEditor(reply: ResponseHighlights?) {
        if (editor === reply) return
        editor?.editing = false
        editor = reply
    }

    fun releaseEditor(reply: ResponseHighlights) {
        if (editor === reply) editor = null
    }

    fun enter(value: Int, owner: Any? = null) {
        if (color != null) return
        focusEditor(null)
        feedback.currentSnackbarData?.dismiss()
        session = Session(value, owner)
    }

    fun exit(expected: Session? = session): Boolean {
        if (expected == null || session !== expected || exiting) return false
        exiting = true
        return true
    }

    fun revoke(owner: Any) {
        if (session?.owner !== owner) return
        session = null
        exiting = false
    }

    suspend fun animate(motion: Boolean) {
        val active = session
        if (active == null) {
            if (shade.value != 0f) shade.snapTo(0f)
            return
        }
        val leaving = exiting
        val target = if (leaving) 0f else HIGHLIGHT_DIM
        if (motion) {
            shade.animateTo(target, tween(HIGHLIGHT_FADE_MS, easing = Easing { it * it * (3f - 2f * it) }))
        } else {
            shade.snapTo(target)
        }
        // Never fill the holes while the outgoing shade is still visible.
        if (leaving && exiting && session === active) {
            session = null
            exiting = false
        }
    }
}

internal fun DrawScope.highlightRadius() = CornerRadius(3.dp.toPx())

/** Compose only visible fragments, clipping to both the vertical viewport and code scroll containers. */
private fun HighlightIsolation.holes(origin: Offset, radius: CornerRadius): Path {
    val mask = Path()
    for (page in pages) {
        val placement = page.placement ?: continue
        if (!placement.coordinates.isAttached || placement.clip.isEmpty) continue
        val visible = placement.clip.translate(-origin)
        val offset = placement.origin - origin
        page.fragments.forEach { piece ->
            if (piece.mark.color != color) return@forEach
            val bounds = piece.rect.translate(offset)
            if (!visible.overlaps(bounds)) return@forEach
            val round = RoundRect(bounds, radius)
            if (visible.intersect(bounds) == bounds) {
                mask.addRoundRect(round)
            } else {
                val shape = Path().apply { addRoundRect(round) }
                val clip = Path().apply { addRect(visible) }
                mask.addPath(Path.combine(PathOperation.Intersect, shape, clip))
            }
        }
    }
    return mask
}

/**
 * One layer above the whole navigation surface (or an independent dialog window).
 * No duplicate text rendering and no opaque overlay over the scrollable content.
 */
@Composable
internal fun HighlightIsolationHost(sessionKey: Any? = Unit, content: @Composable () -> Unit) {
    val state = remember(sessionKey) { HighlightIsolation() }
    val motion = LocalReadingMotionEnabled.current && !LocalReadingComfort.current.reduceDecorativeEffects
    var origin by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(state, state.session, state.exiting, motion) { state.animate(motion) }
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned { if (it.isAttached) origin = it.positionInRoot() }
            .drawWithContent {
                drawContent()
                val alpha = state.shade.value
                if (alpha > 0f && state.color != null) {
                    clipPath(state.holes(origin, highlightRadius()), ClipOp.Difference) {
                        drawRect(Color.Black, alpha = alpha)
                    }
                }
            }
            .pointerInput(state) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val active = state.session ?: return@awaitEachGesture
                    // A consumed down prevents buttons, links and text selection from arming.
                    // Scrollables still receive every movement and decide when to start a drag.
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.singleOrNull() ?: break
                        if (change.id != down.id || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                        if (!change.pressed) {
                            change.consume()
                            if (change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) state.exit(active)
                            break
                        }
                    }
                }
            },
        propagateMinConstraints = true
    ) {
        CompositionLocalProvider(LocalHighlightIsolation provides state, content = content)
        // Keep the snackbar outside child layout and the editor above the keyboard.
        if (state.feedback.currentSnackbarData != null) {
            Box(Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 72.dp), contentAlignment = Alignment.BottomCenter) {
                SnackbarHost(state.feedback)
            }
        }
        BackHandler(enabled = state.color != null) { state.exit() }
    }
}
