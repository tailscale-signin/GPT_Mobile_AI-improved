package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable

/** The follower as the chat screen uses it, without the rest of the screen. */
@Composable
internal fun FollowLatest(list: LazyListState, enabled: Boolean = true, input: ChatScrollInput? = null, animate: Boolean = true): ChatViewportAnchor {
    val viewport = rememberChatViewportAnchor(list, input)
    ChatFollower(viewport, if (enabled) GitHubScrollMode.FOLLOW_BOTTOM else GitHubScrollMode.USER_HISTORY, animate = animate)
    return viewport
}

internal fun LazyListState.isAtEnd(): Boolean = layoutInfo.totalItemsCount > 0 && distanceToEnd() < 1f
