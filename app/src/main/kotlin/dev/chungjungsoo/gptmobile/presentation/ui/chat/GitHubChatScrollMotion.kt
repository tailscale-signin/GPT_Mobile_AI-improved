package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyLayoutScrollScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first

/** A single cancellable animation, with the distance corrected as lazy rows are measured. */
internal suspend fun LazyListState.animateToGitHubPrompt(
    targetItem: Int,
    isUserDragging: () -> Boolean = { false },
    shouldAnchor: () -> Boolean = { true },
    currentTargetItem: () -> Int = { targetItem },
    animate: Boolean = true,
    durationMillis: Int = GitHubPromptAnchor.PROMPT_ANIMATION_MILLIS
) {
    snapshotFlow { !shouldAnchor() || layoutInfo.totalItemsCount > currentTargetItem() && layoutInfo.viewportSize.height > 0 }.first { it }
    if (!shouldAnchor()) return
    // Reattachment is requested from nested scroll while the user's scroll mutation
    // still owns the list. Wait for it instead of losing the animation to its priority.
    snapshotFlow { !shouldAnchor() || !isScrollInProgress && !isUserDragging() }.first { it }
    if (!shouldAnchor()) return
    if (!animate || currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) {
        scrollToItem(currentTargetItem())
        return
    }
    scroll {
        val layout = LazyLayoutScrollScope(this@animateToGitHubPrompt, this)
        var previous = 0f
        androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(durationMillis, easing = FastOutSlowInEasing)) { fraction, _ ->
            if (!shouldAnchor() || isUserDragging()) throw CancellationException("GitHub prompt positioning superseded by user intent")
            val remainingFraction = (1f - previous).coerceAtLeast(0.000001f)
            val share = ((fraction - previous) / remainingFraction).coerceIn(0f, 1f)
            layout.scrollBy(layout.calculateDistanceTo(currentTargetItem()).toFloat() * share)
            previous = fraction
        }
    }
}
