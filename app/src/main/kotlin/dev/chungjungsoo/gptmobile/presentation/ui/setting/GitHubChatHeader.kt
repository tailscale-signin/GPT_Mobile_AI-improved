package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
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
    // A saved room resolves asynchronously. Preserve a tap while that same room loads.
    return remember(connectionUid, initialChatId, chatId ?: initialChatId) { GitHubHeaderState() }
}

@Composable
internal fun GitHubWorkspaceHeader(floatingToggle: Boolean, content: @Composable () -> Unit) {
    if (!floatingToggle) {
        Column(Modifier.zIndex(1f).animateContentSize(tween(220))) { content() }
    }
}

/** Only the top inset moves into the transcript when the expanded toolbar overlays it. */
@Composable
internal fun gitHubWorkspaceInsets(padding: PaddingValues, overlayExpanded: Boolean): PaddingValues {
    if (!overlayExpanded) return padding
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = padding.calculateStartPadding(direction),
        end = padding.calculateEndPadding(direction),
        bottom = padding.calculateBottomPadding()
    )
}

/** The startup picker keeps its history button until it hands off to the conversation. */
@Composable
internal fun rememberStandaloneGitHubHeader(showTopBar: Boolean, startupVisible: Boolean, workspaceKey: String?, chatId: Int): GitHubHeaderState? {
    if (!showTopBar || startupVisible || workspaceKey == null) return null
    return remember(workspaceKey, chatId) { GitHubHeaderState() }
}

@Composable
internal fun GitHubAwareChatScaffold(
    standalone: GitHubHeaderState?,
    modifier: Modifier,
    snackbarHost: @Composable () -> Unit,
    topBar: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
    val floating = standalone?.takeUnless { it.expanded }
    // Replace only the system insets normally supplied by TopAppBar. Keep the
    // transcript in one composition when the header opens and closes.
    val safeArea = if (floating == null) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
    GitHubChatFrame(safeArea, floating) {
        Scaffold(
            modifier = modifier,
            snackbarHost = snackbarHost,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = { if (floating == null) topBar() },
            content = content
        )
    }
}

@Composable
internal fun GitHubChatFrame(modifier: Modifier, state: GitHubHeaderState, floatingToggle: Boolean, content: @Composable () -> Unit) {
    GitHubChatFrame(modifier, state.takeIf { floatingToggle }, content)
}

@Composable
private fun GitHubChatFrame(modifier: Modifier, floating: GitHubHeaderState?, content: @Composable () -> Unit) {
    Box(modifier.fillMaxWidth()) {
        // An embedded transcript inherits the outer workspace's corner clearance.
        val inset = if (floating != null) GitHubHeaderToggleSize else LocalGitHubChatCornerInset.current
        CompositionLocalProvider(LocalGitHubChatCornerInset provides inset, content = content)
        if (floating != null) {
            GitHubHeaderToggle(floating, Modifier.align(Alignment.TopEnd), onClick = floating::toggle)
        }
    }
}

@Composable
internal fun GitHubHeaderToggle(state: GitHubHeaderState, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val expanded = state.expanded
    // Keep the entire 48 dp square tappable. Only the visual glyph is circular.
    Box(
        modifier = modifier.size(GitHubHeaderToggleSize).testTag("github_chat_header_toggle")
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
        contentAlignment = Alignment.Center
    ) {
        ThemeIcon(
            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            if (expanded) "Collapse GitHub workspace header" else "Expand GitHub workspace header",
            modifier = if (expanded) Modifier else Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape).padding(2.dp),
            tint = MaterialTheme.colorScheme.primary
        )
    }
}
