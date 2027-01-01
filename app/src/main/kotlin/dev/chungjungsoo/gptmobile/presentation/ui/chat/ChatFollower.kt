package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first

/**
 * The only code that scrolls the transcript by itself while a reply is written.
 *
 * It moves the list in small steps on the frame clock and never takes the scroll lock. A tap on a link still counts
 * as a tap, and a touch, drag or fling pauses it at once instead of competing with it.
 */
@Composable
internal fun ChatFollower(
    viewport: ChatViewportAnchor,
    mode: GitHubScrollMode,
    enabled: Boolean = true,
    promptItem: Int = -1,
    settling: Boolean = false,
    animate: Boolean = true
) {
    val list = viewport.list
    val following = enabled && mode != GitHubScrollMode.USER_HISTORY
    val target by rememberUpdatedState(if (mode == GitHubScrollMode.PIN_PROMPT) promptItem else -1)
    SideEffect {
        viewport.following = enabled && mode == GitHubScrollMode.FOLLOW_BOTTOM
        viewport.instant = settling || !animate
    }
    LaunchedEffect(viewport, following, mode, settling, animate) {
        if (!following) return@LaunchedEffect
        val instant = settling || !animate || currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f
        val motion = ChatFollowMotion()
        while (true) {
            snapshotFlow { viewport.mayMove() && list.canScrollForward && list.distanceToFollow(target) >= 1f }.first { it }
            if (instant) {
                viewport.moveToEnd(target)
                withFrameNanos { }
                continue
            }
            motion.rest()
            var previous = 0L
            do {
                // Move inside the frame callback. Code after it runs only once this frame has been drawn.
                val moved = withFrameNanos { now ->
                    val distance = if (viewport.mayMove()) list.distanceToFollow(target) else 0f
                    if (distance < 1f || !list.canScrollForward) return@withFrameNanos false
                    if (previous != 0L) viewport.moveBy(motion.advance(distance, list.layoutInfo.viewportSize.height.toFloat(), now - previous))
                    previous = now
                    true
                }
            } while (moved)
        }
    }
}

/** How far the end of the transcript is below the visible area. Rows that are not measured yet are estimated. */
internal fun LazyListState.distanceToEnd(): Float {
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull() ?: return 0f
    val hidden = info.totalItemsCount - 1 - last.index
    val average = if (hidden > 1) info.visibleItemsInfo.sumOf { it.size } / info.visibleItemsInfo.size else 0
    val unseen = (hidden.toLong() * average).coerceIn(0L, info.viewportSize.height.toLong())
    val end = last.offset + last.size + unseen + info.afterContentPadding
    return (end - info.viewportEndOffset).coerceAtLeast(if (hidden > 0) 1L else 0L).toFloat()
}

/** With a prompt to pin, stop when it reaches the top, even if more text follows below. */
internal fun LazyListState.distanceToFollow(promptItem: Int = -1): Float {
    val end = distanceToEnd()
    if (promptItem < 0) return end
    if (promptItem < firstVisibleItemIndex) return 0f
    val prompt = layoutInfo.visibleItemsInfo.firstOrNull { it.index == promptItem } ?: return end
    return minOf(end, prompt.offset.toFloat()).coerceAtLeast(0f)
}
