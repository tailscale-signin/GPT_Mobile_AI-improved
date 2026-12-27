package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

/** Only the collapsed, embedded GitHub chat has a floating control at the end. */
internal val LocalGitHubChatCornerInset = compositionLocalOf { 0.dp }

/** Keep the measured prompt width stable. Only the prompt passing the toggle moves aside.
 * Read scroll position during placement, so scrolling does not recompose the turn. */
internal fun gitHubPromptPosition(list: LazyListState, key: Any, corner: Dp): Modifier {
    if (corner <= 0.dp) return Modifier
    val clearance = (corner - 8.dp).coerceAtLeast(0.dp)
    return Modifier.padding(start = clearance).offset {
        val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        val distance = (row?.offset ?: 0) - corner.roundToPx()
        IntOffset((distance - clearance.roundToPx()).coerceIn(-clearance.roundToPx(), 0), 0)
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun GitHubChatStarters(draft: TextFieldState) {
    val empty by remember(draft) { derivedStateOf { draft.text.isEmpty() } }
    if (!empty) return
    FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = maxOf(16.dp, LocalGitHubChatCornerInset.current), top = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            "Open pull requests" to "List open pull requests",
            "Recent commits" to "Show recent commits",
            "Recent CI runs" to "Show recent workflow runs"
        ).forEach { (label, prompt) ->
            AssistChip(onClick = { draft.edit { if (length == 0) append(prompt) } }, label = { Text(label) })
        }
    }
}
