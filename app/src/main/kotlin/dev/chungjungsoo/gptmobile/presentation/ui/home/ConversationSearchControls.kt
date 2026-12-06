package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchScope

@Composable
internal fun ConversationSearchControls(
    state: ConversationSearchState,
    filter: (ConversationSearchScope) -> Unit,
    previous: () -> Unit,
    next: () -> Unit,
    retry: () -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("conversation-search-controls")) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ConversationSearchScope.entries.forEach { scope ->
                FilterChip(selected = state.request.scope == scope, onClick = { filter(scope) }, label = { Text(scope.label) })
            }
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        val progress = state.page.progress
        if (progress.pending > 0) Text("Updating search · ${progress.pending} replies remaining", style = MaterialTheme.typography.bodySmall)
        if (progress.failed > 0 || state.error != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(state.error ?: "${progress.failed} replies need another indexing attempt", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = retry) { Text("Retry") }
            }
        }
        if (state.request.text.isNotBlank() || state.request.scope != ConversationSearchScope.ALL) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = previous, enabled = state.pageNumber > 1 && !state.loading) { Text("Previous") }
                Text("Page ${state.pageNumber}", style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = next, enabled = state.page.next != null && !state.loading) { Text("Next") }
            }
        }
    }
}
