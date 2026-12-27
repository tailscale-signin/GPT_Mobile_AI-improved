package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalGitHubChatCornerInset

private val GitHubHeaderToggleSize = 48.dp

/** Chat expansion belongs to this visit. Other workspace tabs keep their saved preference. */
@Composable
internal fun rememberGitHubHeaderState(
    workspace: GitHubHeaderState,
    chat: Boolean,
    connectionUid: String,
    initialChatId: Int?,
    chatId: Int?
): GitHubHeaderState {
    if (!chat) return workspace
    return remember(connectionUid, initialChatId, chatId) { GitHubHeaderState() }
}

@Composable
internal fun GitHubWorkspaceHeader(floatingToggle: Boolean, content: @Composable () -> Unit) {
    if (!floatingToggle) {
        Column(Modifier.zIndex(1f).animateContentSize(tween(220))) { content() }
    }
}

@Composable
internal fun GitHubChatFrame(modifier: Modifier, state: GitHubHeaderState, floatingToggle: Boolean, content: @Composable () -> Unit) {
    Box(modifier) {
        CompositionLocalProvider(LocalGitHubChatCornerInset provides if (floatingToggle) GitHubHeaderToggleSize else 0.dp, content = content)
        if (floatingToggle) {
            GitHubHeaderToggle(state, Modifier.align(Alignment.TopEnd), onClick = state::toggle)
        }
    }
}

@Composable
internal fun GitHubHeaderToggle(state: GitHubHeaderState, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val expanded = state.expanded
    IconButton(
        onClick = onClick,
        modifier = modifier.size(GitHubHeaderToggleSize).testTag("github_chat_header_toggle").semantics {
            stateDescription = if (expanded) "Expanded" else "Collapsed"
        }
    ) {
        ThemeIcon(
            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            if (expanded) "Collapse GitHub workspace header" else "Expand GitHub workspace header",
            modifier = if (expanded) Modifier else Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape).padding(2.dp),
            tint = MaterialTheme.colorScheme.primary
        )
    }
}
