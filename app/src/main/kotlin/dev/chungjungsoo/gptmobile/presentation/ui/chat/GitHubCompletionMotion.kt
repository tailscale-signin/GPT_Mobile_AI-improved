package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val GITHUB_COMPLETION_PROMPT_SCROLL_MILLIS = 2000
internal const val GITHUB_COMPLETION_GLOW_HOLD_MILLIS = 3000
internal const val GITHUB_COMPLETION_GLOW_FADE_MILLIS = 2000

/** Reopening historical messages must never masquerade as a newly completed generation. */
internal fun shouldBeginGitHubFinalReveal(
    github: Boolean,
    observedLiveTurn: Boolean,
    awaitingTurn: Boolean,
    hasCompletedAnswer: Boolean,
    delivered: Boolean
): Boolean = github && observedLiveTurn && !awaitingTurn && hasCompletedAnswer && !delivered

/** Only an answer observed live on this screen may trigger the completion motion. */
@Composable
internal fun rememberGitHubCompletionGlow(
    roomId: Int,
    newestPromptKey: String?,
    githubPromptMode: Boolean,
    hasNewerHistory: Boolean,
    awaitingGitHubTurn: Boolean,
    completedGitHubAnswer: Boolean,
    githubScrollMode: GitHubScrollMode,
    scrollInput: ChatScrollInput,
    listState: LazyListState,
    latestTurnItem: Int,
    animate: Boolean,
    onReposition: () -> Unit
): Modifier {
    if (!githubPromptMode) return Modifier
    var sawLiveGitHubTurn by remember(roomId, newestPromptKey) { mutableStateOf(false) }
    var celebratedGitHubTurn by remember(roomId, newestPromptKey) { mutableStateOf(false) }
    var completionCue by remember(roomId, newestPromptKey) { mutableIntStateOf(0) }
    val completionGlow = remember(roomId, newestPromptKey) { Animatable(0f) }
    LaunchedEffect(roomId, newestPromptKey, githubPromptMode, awaitingGitHubTurn, completedGitHubAnswer) {
        if (!githubPromptMode || hasNewerHistory || newestPromptKey == null) return@LaunchedEffect
        if (awaitingGitHubTurn) sawLiveGitHubTurn = true
        if (
            shouldBeginGitHubFinalReveal(
                githubPromptMode,
                sawLiveGitHubTurn,
                awaitingGitHubTurn,
                completedGitHubAnswer,
                celebratedGitHubTurn
            )
        ) {
            celebratedGitHubTurn = true
            completionCue++
        }
    }
    LaunchedEffect(roomId, newestPromptKey, completionCue) {
        if (completionCue == 0) return@LaunchedEffect
        // Completion must never steal the scroll from a user reading history
        // or from an actively followed bottom. Only an explicitly pinned prompt
        // may take the cinematic repositioning path.
        val repositionPrompt = mayRepositionCompletedPrompt(githubScrollMode, scrollInput.dragging)
        if (repositionPrompt) onReposition()
        coroutineScope {
            if (repositionPrompt) {
                launch {
                    try {
                        listState.animateToGitHubPrompt(
                            latestTurnItem,
                            isUserDragging = { scrollInput.dragging },
                            shouldAnchor = { !scrollInput.dragging },
                            animate = animate,
                            durationMillis = GITHUB_COMPLETION_PROMPT_SCROLL_MILLIS
                        )
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        // A direct user gesture wins; never restart an automated
                        // anchor over their scroll or dismiss their keyboard.
                        if (!scrollInput.dragging) throw cancelled
                    }
                }
            }
            launch {
                if (animate) {
                    completionGlow.snapTo(1f)
                    delay(GITHUB_COMPLETION_GLOW_HOLD_MILLIS.toLong())
                    completionGlow.animateTo(0f, tween(GITHUB_COMPLETION_GLOW_FADE_MILLIS))
                } else {
                    completionGlow.snapTo(0f)
                }
            }
        }
    }

    // Observe the frame only inside draw. Invalidating ChatScreenContent
    // on every frame also invalidates the whole transcript and input bar.
    val accent = MaterialTheme.colorScheme.primary
    return remember(completionGlow, accent) {
        Modifier.githubCompletionEdgeGlow({ completionGlow.value }, accent)
    }
}

/** Draw only on the phone's outer edges; do not create a touch/focus surface. */
internal fun Modifier.githubCompletionEdgeGlow(amount: () -> Float, accent: Color): Modifier = drawWithContent {
    drawContent()
    val opacity = amount().takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f
    if (opacity <= 0f || size.width <= 0f || size.height <= 0f) return@drawWithContent
    val reach = 36.dp.toPx().coerceAtMost(size.minDimension / 3f)
    val glow = accent.copy(alpha = .32f * opacity)
    drawRect(
        Brush.horizontalGradient(listOf(glow, Color.Transparent), startX = 0f, endX = reach),
        topLeft = Offset.Zero,
        size = Size(reach, size.height)
    )
    drawRect(
        Brush.horizontalGradient(
            listOf(Color.Transparent, glow),
            startX = size.width - reach,
            endX = size.width
        ),
        topLeft = Offset(size.width - reach, 0f),
        size = Size(reach, size.height)
    )
    drawRect(
        Brush.verticalGradient(listOf(glow, Color.Transparent), startY = 0f, endY = reach),
        topLeft = Offset.Zero,
        size = Size(size.width, reach)
    )
    drawRect(
        Brush.verticalGradient(
            listOf(Color.Transparent, glow),
            startY = size.height - reach,
            endY = size.height
        ),
        topLeft = Offset(0f, size.height - reach),
        size = Size(size.width, reach)
    )
}

/** User reading position and active bottom following outrank cinematic completion. */
internal fun mayRepositionCompletedPrompt(mode: GitHubScrollMode, dragging: Boolean): Boolean =
    mode == GitHubScrollMode.PIN_PROMPT && !dragging
