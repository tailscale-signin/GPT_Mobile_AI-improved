package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Remeasurement
import androidx.compose.ui.layout.RemeasurementModifier
import androidx.compose.ui.layout.onGloballyPositioned
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Keeps the text the reader sees at the same place on screen when something above it changes size: a progress row
 * appears or closes, a photo loads, the header opens. A lazy list only holds the top of a turn in place, and one turn
 * can be many screens tall. The correction happens in the same frame, after layout and before drawing.
 */
@Stable
internal class ChatViewportAnchor(val list: LazyListState, private val input: ChatScrollInput?, private val present: () -> Boolean) {
    /** The end of the transcript is being followed. */
    var following = false

    /** Stay at the end without a glide, for example while a conversation is still opening. */
    var instant = false

    private class Part(var node: LayoutCoordinates) {
        var top = 0
    }

    private class Turn {
        var root: LayoutCoordinates? = null
        var height = 0
        val parts = TreeMap<Int, Part>()
    }

    private class Held(val turn: Turn, val part: Part)

    private data class Frame(val width: Int, val height: Int, val before: Int, val after: Int, val distance: Float)

    private val room = ScreenRoom()
    private val turns = HashMap<Any, Turn>()
    private var held: Held? = null
    private var frame: Frame? = null
    private var remeasurement: Remeasurement? = null
    private var viewport: LayoutCoordinates? = null
    private var moving = false

    init {
        input?.afterDispatch = ::settle
    }

    /** Automatic movement yields to a finger that rests on the text, to a fling and to an explicit jump. */
    fun mayMove(): Boolean = present() && input?.holding != true && !list.isScrollInProgress && list.layoutInfo.viewportSize.height > 0

    fun moveBy(pixels: Float) {
        if (pixels == 0f || moving || !present()) return
        moving = true
        try {
            list.dispatchRawDelta(pixels)
        } finally {
            moving = false
        }
        settle()
    }

    fun moveToEnd(promptItem: Int = -1) {
        val info = list.layoutInfo
        if (info.totalItemsCount == 0) return
        val target = if (promptItem >= 0) promptItem else info.totalItemsCount - 1
        if (info.visibleItemsInfo.any { it.index == target }) moveBy(list.distanceToFollow(promptItem)) else list.requestScrollToItem(target)
    }

    private val position: Modifier = object : RemeasurementModifier {
        override fun onRemeasurementAvailable(remeasurement: Remeasurement) {
            this@ChatViewportAnchor.remeasurement = remeasurement
        }
    }.then(
        Modifier.onGloballyPositioned {
            viewport = it
            settle()
        }
    )

    /** For the list itself, with the padding it uses for its content. */
    fun listModifier(padding: PaddingValues): Modifier = ScreenRoomElement(room, padding).then(position)

    /** As tall as the visible part of the list, except for its last row, a one dp marker. */
    val screenModifier: Modifier = SpareRoomElement(room)

    /** The whole turn, including the prompt and the progress steps above its answer. */
    fun turnModifier(key: Any): Modifier = Modifier.onGloballyPositioned { root ->
        val turn = turns.getOrPut(key) { Turn() }
        if (turn.root !== root) {
            if (held?.turn === turn) held = null
            turn.root = root
        }
        settle()
    }

    /** Something in the turn that the reader reads: the answer, or one page of a long answer. */
    fun partModifier(key: Any, index: Int): Modifier = Modifier.onGloballyPositioned { node ->
        val parts = turns.getOrPut(key) { Turn() }.parts
        val part = parts[index]
        // A replaced node starts its own record. Its distance from the old one is not a movement.
        if (part == null || part.node !== node && !part.node.isAttached) {
            if (part != null && held?.part === part) held = null
            parts[index] = Part(node)
        }
        settle()
    }

    fun forget(key: Any) {
        val turn = turns.remove(key)
        if (held?.turn === turn) held = null
    }

    /** Runs after every layout of the list and after every scroll step. */
    fun settle() {
        if (moving || !present()) return
        // The list is in the middle of applying a drag or fling step. Its nested-scroll callback comes back here.
        if (input?.dispatching == true) return
        val was = frame
        val info = list.layoutInfo
        // A jump to another message owns the list. Only the reader's own scroll is corrected while it runs.
        // Refresh the anchor during touch and flings so reflow never adds a competing
        // raw delta and releasing the gesture cannot replay an old correction.
        val readerOwnsScroll = list.isScrollInProgress || input?.holding == true
        if (was != null && !readerOwnsScroll && info.viewportSize.height > 0) {
            val correction = if (was.width != info.viewportSize.width || instant) {
                if (following && input?.holding != true && was.distance <= 1f) list.distanceToEnd() else 0f
            } else {
                correction(was)
            }
            if (abs(correction) >= 1f) apply(correction)
        }
        remember()
    }

    private fun correction(was: Frame): Float {
        val info = list.layoutInfo
        val distance = list.distanceToEnd()
        val header = info.beforeContentPadding - was.before
        val grown = info.viewportSize.height - was.height
        val composer = info.afterContentPadding - was.after
        // The keyboard moves the bottom edge every frame. Move with it instead of trailing behind it.
        val attached = following && was.distance <= was.height && input?.holding != true
        val opening = if (attached) minOf(-grown.toFloat(), distance - was.distance).coerceAtLeast(0f) else 0f
        val closing = if (attached) grown.toFloat().coerceAtLeast(0f) else 0f
        val turn = held?.turn
        val part = held?.part?.takeIf { it.node.isAttached }
        val root = turn?.root?.takeIf { it.isAttached }
        if (root == null || part == null) return opening
        val shift = topOf(root, part.node) - part.top + header
        if (shift == 0 && grown == 0) return 0f
        // At the end of the transcript the list has already pulled the text back down to fill the screen.
        val unclamped = was.distance + (root.size.height - turn.height) + header + composer - grown
        val pulled = if (distance > 0f) 0f else (-unclamped).coerceAtLeast(0f)
        return shift + (pulled - closing).coerceAtLeast(0f) + opening
    }

    private fun apply(pixels: Float) {
        moving = true
        try {
            list.dispatchRawDelta(pixels)
            // A scroll can postpone placement to the next frame. This text must not be drawn at the wrong place once.
            remeasurement?.forceRemeasure()
        } finally {
            moving = false
        }
    }

    private fun remember() {
        val info = list.layoutInfo
        frame = Frame(info.viewportSize.width, info.viewportSize.height, info.beforeContentPadding, info.afterContentPadding, list.distanceToEnd())
        held = null
        val port = viewport?.takeIf { it.isAttached } ?: return
        val top = info.beforeContentPadding
        val bottom = info.viewportSize.height - info.afterContentPadding
        var followed = Int.MIN_VALUE
        turns.values.forEach { turn ->
            val root = turn.root?.takeIf { it.isAttached } ?: return@forEach
            val turnTop = port.localPositionOf(root, Offset.Zero).y.roundToInt()
            turn.height = root.size.height
            var above: Part? = null
            var below: Part? = null
            turn.parts.forEach { (index, part) ->
                if (!part.node.isAttached || part.node.size.height == 0) return@forEach
                part.top = topOf(root, part.node)
                val partTop = turnTop + part.top
                if (partTop < top) {
                    above = part
                } else if (below == null && index != ANSWER && partTop < bottom) {
                    below = part
                }
            }
            val reading = above
            if (reading != null && turnTop + turn.height > top) {
                // Between two pages, hold the lower one: the page above it may still be loading.
                if (followed != Int.MAX_VALUE) held = Held(turn, below ?: reading)
                followed = Int.MAX_VALUE
            } else if (following) {
                val answer = turn.parts[ANSWER]?.takeIf { it.node.isAttached && it.node.size.height > 0 } ?: return@forEach
                val answerTop = turnTop + answer.top
                if (answerTop < bottom && answerTop > followed) {
                    followed = answerTop
                    held = Held(turn, answer)
                }
            }
        }
    }

    private fun topOf(root: LayoutCoordinates, part: LayoutCoordinates) = root.localPositionOf(part, Offset.Zero).y.roundToInt()

    companion object {
        const val ANSWER = -1
    }
}

@Composable
internal fun rememberChatViewportAnchor(list: LazyListState, input: ChatScrollInput? = null, present: () -> Boolean = { true }): ChatViewportAnchor =
    remember(list, input) { ChatViewportAnchor(list, input, present) }
