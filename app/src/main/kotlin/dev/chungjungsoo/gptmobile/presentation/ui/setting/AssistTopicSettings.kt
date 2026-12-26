package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedRules
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.expired
import dev.chungjungsoo.gptmobile.data.workspace.learningAllowed
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog

internal const val ASSIST_MEMORY_HINT = "In Memory, enable learning and recurring topics, then allow suggestions across chats."

internal fun AssistPreferences.withLearning(value: Boolean) = copy(
    learning = value,
    autoTeams = value && autoTeams,
    autoTopics = value && autoTopics,
    expandedTopics = value && autoTopics && expandedTopics
)

internal fun AssistPreferences.forSetup(memoryReady: Boolean) = copy(
    autoTeams = learning && autoTeams && memoryReady,
    autoTopics = learning && autoTopics && memoryReady,
    expandedTopics = learning && autoTopics && expandedTopics && memoryReady,
    nearby = nearby && validAssistArea(area),
    area = if (nearby && validAssistArea(area)) area.trim() else "",
    deals = false
)

internal fun AssistFollow.statusLabel(settings: AssistPreferences, memoryReady: Boolean, now: Long = System.currentTimeMillis()): String = when {
    finished -> "Finished · ${finals.size} of $limit results"
    expired(now) -> "Ended after 30 days without a result"
    paused -> "Paused"
    learned && (!learningAllowed(settings) || !memoryReady) -> "Automatic updates paused"
    learned && !team -> "Weekly · Followed from Memory for 30 days"
    !team -> "Weekly public updates"
    pinned -> "Following until you stop"
    else -> "${finals.size} of $limit results · ${limit - finals.size} left"
}

@Composable
internal fun AssistMemoryLink() {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("Open Memory controls") }
    if (open) {
        FadingDialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false), fullScreenScene = true) {
            FactVaultScreen(viewModel = hiltViewModel(), onBack = { open = false }, initialTab = "Controls:Learn recurring interests")
        }
    }
}

@Composable
private fun LearningSwitch(vm: VirtualAssistViewModel, p: AssistPreferences) {
    val ready by vm.memoryReady.collectAsStateWithLifecycle()
    AssistToggle("Learn from chats", if (ready) "Rank topics from voice and text chats, searches and updates you open" else ASSIST_MEMORY_HINT, p.learning) { checked ->
        vm.preferences { it.withLearning(checked) }
    }
}

@Composable
internal fun RecurringInterestSwitch(p: AssistPreferences, memoryReady: Boolean, change: (Boolean) -> Unit) {
    var askTopics by rememberSaveable { mutableStateOf(false) }
    AssistToggle(
        "Follow recurring interests",
        "Check approved public topics weekly after repeated voice or text questions",
        p.autoTopics && p.learning && memoryReady,
        enabled = p.learning && memoryReady
    ) { enabled ->
        if (enabled) askTopics = true else change(false)
    }
    if (p.autoTopics && !p.expandedTopics && p.learning && memoryReady) {
        TextButton(onClick = { askTopics = true }) { Text("Review five additional topics") }
    }
    if (askTopics && p.learning && memoryReady) {
        AlertDialog(
            onDismissRequest = { askTopics = false },
            title = { Text("Allow weekly public checks?") },
            text = {
                Text(
                    "When Memory confirms a recurring interest, check up to three topics for 30 days. " +
                        "Web Search receives only a matching label and the words “latest news”. These checks never include your transcript.\n\n" +
                        AssistFeedRules.publicTopics.joinToString(" · ")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    change(true)
                    askTopics = false
                }) { Text("Allow weekly checks") }
            },
            dismissButton = { TextButton(onClick = { askTopics = false }) { Text("Cancel") } }
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun AssistTopics(vm: VirtualAssistViewModel, feed: AssistFeedState) {
    val memoryReady by vm.memoryReady.collectAsStateWithLifecycle()
    val p = feed.preferences
    val suggestions by vm.topics.collectAsStateWithLifecycle(emptyList())
    var askTeams by rememberSaveable { mutableStateOf(false) }
    AssistGroup("Interest settings") {
        LearningSwitch(vm, p)
        RecurringInterestSwitch(p, memoryReady) { enabled ->
            vm.preferences { it.copy(autoTopics = enabled && it.learning, expandedTopics = enabled && it.learning) }
        }
        AssistToggle(
            "Auto-follow teams",
            if (!p.learning) {
                "Turn on Learn from chats first"
            } else if (!memoryReady) {
                "Waiting for Memory"
            } else {
                "Check results and team news after a search"
            },
            p.autoTeams && p.learning && memoryReady,
            enabled = p.learning && memoryReady
        ) { enabled ->
            if (enabled) askTeams = true else vm.preferences { it.copy(autoTeams = false) }
        }
    }
    if (p.learning && !memoryReady) AssistMemoryLink()
    if (p.learning && memoryReady) {
        AssistNote("Repeated questions and opening a highlight move that topic up. Opening Virtual Assist within an hour also boosts the last topic you asked about. These signals fade over 30 days.")
    }
    if (askTeams && p.learning && memoryReady) {
        AlertDialog(
            onDismissRequest = { askTeams = false },
            title = { Text("Allow automatic team updates?") },
            text = { Text("When you ask about a specific team, Nexus can check its name and league with public sources for the next ${p.games} games. Your conversation stays private.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.preferences { it.copy(autoTeams = it.learning) }
                    askTeams = false
                }) { Text("Allow updates") }
            },
            dismissButton = { TextButton(onClick = { askTeams = false }) { Text("Cancel") } }
        )
    }
    AssistNote("Duration for new team follows")
    AssistChoices(listOf(1 to "1 game", 3 to "3 games", 5 to "5 games"), p.games) { n -> vm.preferences { it.copy(games = n) } }
    AssistGroup("Add an interest") {
        var team by rememberSaveable { mutableStateOf(true) }
        var term by remember(team) { mutableStateOf("") }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChoices(listOf(true to "Team", false to "Weekly topic"), team) { team = it }
            OutlinedTextField(
                term,
                { term = it.take(80) },
                Modifier.fillMaxWidth(),
                label = { Text(if (team) "Team name" else "Public topic") },
                singleLine = true
            )
            AssistNote(if (team) "Use the full team name. Only its public identity is sent. For other teams, use a weekly topic." else "Public search will use the words above once a week.")
            Button(
                onClick = { if (team) vm.startTeam(term.trim()) else vm.followTopic(term.trim()) },
                enabled = term.isNotBlank()
            ) {
                Text(
                    if (!team) {
                        "Allow weekly search"
                    } else if (p.games == 1) {
                        "Follow next game"
                    } else {
                        "Follow next ${p.games} games"
                    }
                )
            }
        }
    }
    if (p.learning && memoryReady && suggestions.isNotEmpty()) {
        AssistGroup("From voice and text chats") {
            suggestions.forEach { name ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    FlowRow {
                        TextButton(onClick = { vm.followTopic(name) }) { Text("Allow weekly public search") }
                        TextButton(onClick = { vm.muteTopic(name) }) { Text("Not interested") }
                    }
                }
            }
        }
    }
    if (feed.follows.isNotEmpty()) {
        AssistGroup("Following") {
            feed.follows.forEachIndexed { index, follow ->
                key(follow.id) {
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(follow.name, style = MaterialTheme.typography.titleMedium)
                        Text(follow.statusLabel(p, memoryReady), style = MaterialTheme.typography.bodySmall)
                        FlowRow {
                            if (!follow.finished && !follow.expired(System.currentTimeMillis())) {
                                TextButton(onClick = { vm.pauseFollow(follow.id) }) { Text(if (follow.paused) "Resume" else "Pause") }
                            }
                            if (!follow.pinned) TextButton(onClick = { vm.keepFollowing(follow.id) }) { Text("Keep following") }
                            TextButton(onClick = { vm.removeFollow(follow.id) }) { Text("Remove") }
                            TextButton(onClick = { vm.muteFollow(follow.id) }) { Text("Not interested") }
                        }
                    }
                }
            }
        }
        AssistNote("Only completed games count. Keep following removes the limit. Not interested also mutes future suggestions.")
    }
    if (feed.status.isNotBlank()) AssistNote(feed.status)
    if (feed.follows.isNotEmpty() || p.nearby) {
        OutlinedButton(onClick = { vm.refreshFeed() }, modifier = Modifier.fillMaxWidth()) { Text("Check for updates") }
    }
}

@Composable
internal fun AssistHomeOptions(vm: VirtualAssistViewModel, feed: AssistFeedState) {
    val p = feed.preferences
    AssistGroup("On Home") {
        AssistToggle("Show highlights", if (p.stackedHome) "Above the chat list" else "Below the chat list", p.showHighlights) { value -> vm.preferences { it.copy(showHighlights = value) } }
        AssistToggle("Update bubble", "Tap a new briefing to continue in chat", p.showBubbles, p.showHighlights) { value -> vm.preferences { it.copy(showBubbles = value) } }
        AssistToggle("Compact view", "Show one row with See all", p.compact, p.showHighlights) { value -> vm.preferences { it.copy(compact = value) } }
        AssistToggle("Hide scores", "Reveal each result with a tap", p.hideScores) { value -> vm.preferences { it.copy(hideScores = value) } }
        AssistToggle("Include team news", "Show updates between games", p.news) { value -> vm.preferences { it.copy(news = value) } }
    }
    AssistNote("Hiding the cards leaves approved updates running. Turn off Virtual Assist to pause all checks.")
    if (feed.dismissed.isNotEmpty()) {
        OutlinedButton(onClick = { vm.restoreHighlights() }) { Text("Restore dismissed highlights") }
    }
}

@Composable
internal fun AssistPrivacyControl(privacy: PrivacyModeViewModel = hiltViewModel()) {
    val state by privacy.state.collectAsStateWithLifecycle()
    AssistToggle("Background privacy", "Pause Virtual Assist. Choose Privacy Mode separately above Send in each new chat.", state.enabled, change = privacy::setEnabled)
}

@Composable
internal fun AssistMemory(vm: VirtualAssistViewModel, feed: AssistFeedState) {
    var clear by rememberSaveable { mutableStateOf(false) }
    AssistGroup("Conversation access") {
        LearningSwitch(vm, feed.preferences)
        AssistPrivacyControl()
    }
    AssistNote("Private and temporary chats are excluded. Disabling learning also stops automatic team and interest updates.")
    AssistMemoryLink()
    if (feed.muted.isNotEmpty()) {
        AssistGroup("Muted topics") {
            feed.muted.forEach { name ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f))
                    TextButton(onClick = { vm.unmute(name) }) { Text("Unmute") }
                }
            }
        }
    }
    OutlinedButton(onClick = { clear = true }) { Text("Clear learned interests") }
    AssistNote("Keep reminders, muted topics, chats and follows you explicitly chose.")
    if (clear) {
        AlertDialog(
            onDismissRequest = { clear = false },
            title = { Text("Clear learned interests?") },
            text = { Text("Remove automatic follows, their highlights and recent ranking activity. Existing conversations and saved Memory are unchanged.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.clearLearned()
                    clear = false
                }) { Text("Clear interests") }
            },
            dismissButton = { TextButton(onClick = { clear = false }) { Text("Cancel") } }
        )
    }
}
