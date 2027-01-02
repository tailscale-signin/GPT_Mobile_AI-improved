package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistPublicChecks
import dev.chungjungsoo.gptmobile.data.workspace.nextFor

@Composable
internal fun AssistCadence(hours: Int, select: (Int) -> Unit) {
    AssistChoices(listOf(6 to "6 hours", 24 to "Daily", 168 to "Weekly"), hours, select)
}

@Composable
internal fun AssistNextCheck(feed: AssistFeedState, follow: AssistFollow, now: Long) {
    val next = feed.nextFor(follow, now)
    Text(if (next <= now) "Due now" else "Eligible after ${AssistPublicChecks.date(next)}", style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun AssistSourceControls(vm: VirtualAssistViewModel, feed: AssistFeedState, topics: () -> Unit) {
    val p = feed.preferences
    val access by vm.blocker.collectAsStateWithLifecycle(initialValue = null)
    val checking by vm.checking.collectAsStateWithLifecycle()
    AssistGroup("Background checks") {
        AssistToggle("Public checks", "Search for topics, teams and areas you approve", p.publicChecks) { value ->
            vm.preferences { it.copy(publicChecks = value) }
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (access != null) AssistNote(access.orEmpty())
            if (feed.status.isNotBlank()) AssistNote(feed.status)
            OutlinedButton(onClick = topics, modifier = Modifier.fillMaxWidth()) {
                Text(if (feed.follows.isEmpty()) "Add a topic or team" else "Manage ${feed.follows.size} follows")
            }
            if (checking || feed.requested.isNotEmpty()) {
                TextButton(onClick = vm::cancelRefresh) { Text("Cancel check") }
            } else if (feed.follows.isNotEmpty() || p.nearby) {
                TextButton(onClick = vm::refreshFeed, enabled = access == null) { Text("Check now") }
            }
            if (p.publicChecks) {
                Text(if (p.searchConnection.isEmpty()) "Search provider · Auto" else "Search provider · Pinned connection")
                TextButton(onClick = { vm.availableSearch(p) }) { Text("Choose profile connection") }
                if (p.searchConnection.isNotEmpty()) TextButton(onClick = { vm.chooseSearch(p, "") }) { Text("Use Auto instead") }
                vm.providers?.let { choices ->
                    AssistNote(if (choices.isEmpty()) "No eligible search connections." else "Allow recurring public queries through this connection. Provider charges may apply.")
                    choices.forEach { (pin, name) ->
                        TextButton(onClick = { vm.chooseSearch(p, pin) }) { Text(if (pin == p.searchConnection) "Selected · $name" else "Allow $name") }
                    }
                }
            }
        }
    }
    AssistGroup("From your projects") {
        AssistToggle("GitHub checks", "Show watched checks from saved chats. Start a watch in Following.", p.githubUpdates) { value ->
            vm.preferences { it.copy(githubUpdates = value) }
        }
        AssistToggle("Studio results", "Show completed work from regular chats. No model is started.", p.studioUpdates) { value ->
            vm.preferences { it.copy(studioUpdates = value) }
        }
        AssistToggle("Saved video replies", "Show locally saved video attachments from assistant replies in regular chats", p.videoUpdates) { value ->
            vm.preferences { it.copy(videoUpdates = value) }
        }
        var gb by remember(p.gpuMemoryGB) { mutableStateOf(p.gpuMemoryGB.takeIf { it > 0 }?.toString().orEmpty()) }
        Column(Modifier.padding(16.dp)) {
            OutlinedTextField(gb, { gb = it.filter(Char::isDigit).take(3) }, label = { Text("GPU memory in GB (optional)") }, singleLine = true)
            AssistNote("Compare explicit VRAM figures in source excerpts on this device. Your limit stays out of search queries.")
            val value = gb.toIntOrNull() ?: 0
            if (value != p.gpuMemoryGB) {
                TextButton(onClick = { vm.preferences { it.copy(gpuMemoryGB = value) } }) { Text(if (value > 0) "Use $value GB" else "Clear comparison") }
            }
        }
    }
}
