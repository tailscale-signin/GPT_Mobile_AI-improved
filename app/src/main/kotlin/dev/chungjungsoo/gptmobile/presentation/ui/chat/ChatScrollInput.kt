package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.flow.distinctUntilChanged

/** Explicit downward user motion, not viewport reflow, authorizes returning to bottom. */
internal class ChatBottomReturnIntent {
    private var returning = false

    fun recordMotion(delta: Float) {
        if (delta.isFinite() && delta != 0f) returning = delta < 0f
    }

    fun shouldFollow(atBottom: Boolean): Boolean = returning && atBottom

    fun finish() {
        returning = false
    }
}

internal class ChatScrollInput {
    var dragging by mutableStateOf(false)
    var pointerActive by mutableStateOf(false)
        private set
    var dragSerial by mutableStateOf(0L)
        private set
    var userFlingActive by mutableStateOf(false)
        private set
    var modifier: Modifier = Modifier
    var replyModifier: Modifier = Modifier

    /** The reader is moving the list, by touch, by its momentum or with a wheel. */
    val scrolling: Boolean get() = dragging || userFlingActive

    /** A finger rests on the text or moves it. Automatic scrolling waits. */
    val holding: Boolean get() = pointerActive || scrolling

    /** The list is applying one step of the reader's own scroll. [afterDispatch] runs when it is done. */
    var dispatching = false
        internal set
    var afterDispatch: () -> Unit = {}

    private val readingGate = ChatReadingScrollGate()
    private val bottomIntent = ChatBottomReturnIntent()
    var scrollingFasterThanReading by mutableStateOf(false)
        private set

    fun recordPointer(active: Boolean) {
        pointerActive = active
    }

    fun recordUserDelta(deltaDp: Float) {
        if (!dragging && deltaDp.isFinite() && deltaDp != 0f) dragSerial++
        bottomIntent.recordMotion(deltaDp)
        scrollingFasterThanReading = readingGate.recordDelta(deltaDp, SystemClock.uptimeMillis())
    }

    fun recordFling(velocityDpPerSecond: Float) {
        userFlingActive = velocityDpPerSecond.isFinite() && velocityDpPerSecond != 0f
        bottomIntent.recordMotion(velocityDpPerSecond)
        scrollingFasterThanReading = readingGate.recordFling(velocityDpPerSecond)
    }

    fun shouldFollowAtBottom(atBottom: Boolean): Boolean = bottomIntent.shouldFollow(atBottom)

    fun finishUserScroll() {
        bottomIntent.finish()
    }

    fun stopScroll() {
        userFlingActive = false
        dispatching = false
        readingGate.stop()
        scrollingFasterThanReading = false
    }
}

/** The same deliberate bottom arrival is used by normal, Combined, Gateway and GitHub chat. */
@Composable
internal fun rememberChatScrollInput(
    listState: LazyListState,
    touchSlop: Float,
    roomId: Int = 0,
    bottomTolerancePx: Float = 1f,
    queueOpen: Boolean = false,
    streamingTouchSlopPx: Float? = null,
    promptKey: String? = null,
    onDetach: () -> Unit,
    onFollow: () -> Unit
): ChatScrollInput {
    val input = remember(listState, touchSlop, roomId) { ChatScrollInput() }
    val density = LocalDensity.current.density.coerceAtLeast(0.01f)
    val gesture = remember(listState, touchSlop, roomId) { GitHubPromptAnchor(touchSlop, GitHubScrollMode.FOLLOW_BOTTOM) }
    val boundary = remember(input, promptKey) { promptKey?.let { ChatPromptBoundary() } }
    val inspecting by rememberUpdatedState(queueOpen)
    val streamingSlop by rememberUpdatedState(streamingTouchSlopPx)
    val detach by rememberUpdatedState(onDetach)
    val follow by rememberUpdatedState(onFollow)
    fun followIfAtBottom() {
        if (inspecting) {
            input.finishUserScroll()
            return
        }
        if (input.shouldFollowAtBottom(listState.layoutInfo.totalItemsCount > 0 && (!listState.canScrollForward || listState.distanceToEnd() <= bottomTolerancePx))) {
            gesture.followBottom()
            input.dragging = false
            input.finishUserScroll()
            follow()
        }
    }
    val currentFollowIfAtBottom by rememberUpdatedState(::followIfAtBottom)
    // A user fling can settle at the sentinel after nested-scroll's last callback.
    // Never reattach for viewport reflow: the gesture's downward return intent
    // is mandatory, just as it is for the arrow and a completed swipe.
    LaunchedEffect(listState, gesture, input) {
        snapshotFlow {
            listState.layoutInfo.totalItemsCount > 0 &&
                (!listState.canScrollForward || listState.distanceToEnd() <= bottomTolerancePx) &&
                !listState.isScrollInProgress &&
                !input.dragging
        }.distinctUntilChanged().collect { atRestAtBottom ->
            if (atRestAtBottom) currentFollowIfAtBottom()
        }
    }
    LaunchedEffect(listState, input) {
        snapshotFlow { listState.isScrollInProgress }.distinctUntilChanged().collect { moving ->
            if (!moving) {
                if (!input.pointerActive) {
                    // A fling may reach the real footer after the last drag event.
                    currentFollowIfAtBottom()
                    // Wheel gestures have no pointer-up callback. Release the
                    // dragging latch before the next explicit follow request.
                    gesture.finishScroll()
                    input.dragging = false
                    // Prevent IME/header geometry changes from restoring follow later.
                    input.finishUserScroll()
                }
                input.stopScroll()
            }
        }
    }
    val connection = remember(input, gesture, listState, density, boundary) {
        object : NestedScrollConnection {
            private var beforeIndex = 0
            private var beforeOffset = 0
            private var historyPixels = 0f
            private var detached = false
            private var fromReply = false

            private fun detachOnce() {
                if (detached) return
                detached = true
                detach()
            }

            // A nested preview gets first use of its delta. Clamp only the motion
            // it hands off to the transcript, before LazyColumn can consume it.
            val reply = object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                    if (fromReply) scrollTranscript(available, source) else Offset.Zero

                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                    if (fromReply) flingTranscript(available) else Velocity.Zero
            }

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                input.dispatching = true
                beforeIndex = listState.firstVisibleItemIndex
                beforeOffset = listState.firstVisibleItemScrollOffset
                // LazyColumn holds a scroll mutation for its own drags and
                // flings. A child's dispatch arrives while the list is idle.
                fromReply = boundary != null && !listState.isScrollInProgress
                return if (fromReply) Offset.Zero else scrollTranscript(available, source)
            }

            private fun scrollTranscript(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    boundary?.recordInput(input.pointerActive, SystemClock.uptimeMillis())
                    if (!input.dragging || available.y < 0f) {
                        historyPixels = 0f
                        detached = false
                    }
                    val crossedHistoryThreshold = gesture.move(available.y)
                    input.recordUserDelta(available.y / density)
                    input.dragging = true
                    // During a live reply even a long swipe may belong entirely
                    // to an embedded document. Wait for measured movement below.
                    if (streamingSlop == null && crossedHistoryThreshold) detachOnce()
                }
                // A pre-scroll consumption must include SideEffect deltas: the fling
                // can reach the prompt several frames after the finger has lifted.
                if (boundary == null || inspecting || available.y == 0f) return Offset.Zero
                val row = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == promptKey } ?: return Offset.Zero
                val excess = boundary.consume(available.y, -row.offset, source == NestedScrollSource.UserInput)
                return Offset(0f, excess)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                input.dispatching = false
                // Fractional movement can round to the prompt on the final
                // frame without ever requesting an excess delta.
                if (boundary != null &&
                    !inspecting &&
                    consumed.y > 0f &&
                    beforeOffset > 0 &&
                    listState.firstVisibleItemScrollOffset == 0 &&
                    listState.layoutInfo.visibleItemsInfo.any { it.key == promptKey && it.offset == 0 }
                ) {
                    boundary.reachedPrompt()
                }
                // A reader can move back one line while a response is arriving.
                // Count only transcript movement inside this touch dispatch. A nested
                // document, a layout change or a programmatic scroll must not count.
                val slop = streamingSlop
                // Compose may dispatch the final drag after pointer-up. Its
                // UserInput source and measured movement remain authoritative.
                if (slop != null &&
                    !detached &&
                    input.dragging &&
                    source == NestedScrollSource.UserInput &&
                    consumed.y > 0f
                ) {
                    val moved = when {
                        listState.firstVisibleItemIndex < beforeIndex -> consumed.y
                        listState.firstVisibleItemIndex == beforeIndex -> (beforeOffset - listState.firstVisibleItemScrollOffset).toFloat()
                        else -> 0f
                    }
                    // The list stores integer pixels. Keep fractional drag events
                    // from rounding away a whole line of slow movement.
                    historyPixels += moved.coerceAtLeast(0f)
                    if (historyPixels >= slop) detachOnce()
                }
                // A child can consume a whole wheel tick without ever starting
                // a list scroll. Neither its direction nor its speed belongs to
                // the transcript. Unconsumed motion at the footer still counts.
                val userInput = source == NestedScrollSource.UserInput
                val childOnly = userInput &&
                    consumed.y != 0f &&
                    available.y == 0f &&
                    beforeIndex == listState.firstVisibleItemIndex &&
                    beforeOffset == listState.firstVisibleItemScrollOffset
                if (childOnly) {
                    input.finishUserScroll()
                } else if (consumed.y < 0f || available.y < 0f) {
                    currentFollowIfAtBottom()
                }
                // Wheel dispatches have no pointer-up and a stationary list
                // emits no idle transition to release the drag latch.
                if (userInput && !input.pointerActive && !listState.isScrollInProgress && !input.userFlingActive) {
                    gesture.finishScroll()
                    input.dragging = false
                    input.finishUserScroll()
                    input.stopScroll()
                }
                input.afterDispatch()
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity =
                if (fromReply) Velocity.Zero else flingTranscript(available)

            private fun flingTranscript(available: Velocity): Velocity {
                input.recordFling(available.y / density)
                gesture.endGesture()
                if (boundary?.stopFling(available.y) == true && !inspecting) {
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                currentFollowIfAtBottom()
                gesture.finishScroll()
                input.dragging = false
                input.finishUserScroll()
                input.stopScroll()
                return Velocity.Zero
            }
        }
    }
    input.replyModifier = remember(connection) { if (boundary == null) Modifier else Modifier.nestedScroll(connection.reply) }
    input.modifier = remember(connection, gesture, input, density, bottomTolerancePx) {
        val gestures = Modifier.nestedScroll(connection).pointerInput(gesture, density, bottomTolerancePx, boundary) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                boundary?.beginGesture()
                input.recordPointer(true)
                gesture.endGesture(cancelled = true)
                var released = false
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                    } while (event.changes.any { it.pressed })
                    released = true
                } finally {
                    input.recordPointer(false)
                    gesture.endGesture(cancelled = !released)
                    input.dragging = false
                    if (released) currentFollowIfAtBottom()
                    if (!listState.isScrollInProgress) input.finishUserScroll()
                }
            }
        }
        if (promptKey == null) return@remember gestures
        // Content padding is normally translucent under the header. Hide just
        // the preceding turn while the newest prompt is at the reading edge.
        gestures.drawWithContent {
            val layout = listState.layoutInfo
            val top = layout.beforeContentPadding
            val row = if (top > 0) layout.visibleItemsInfo.firstOrNull { it.key == promptKey } else null
            if (row != null && row.offset in -top..0) {
                clipRect(top = (top + row.offset).toFloat()) { this@drawWithContent.drawContent() }
            } else {
                drawContent()
            }
        }
    }
    return input
}
