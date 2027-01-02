package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchServiceHealth
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceLearning
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog

@Composable
internal fun EffectiveSearchInventoryPanel(viewModel: PlatformSettingViewModel) {
    val engines by viewModel.effectiveSearchInventory.collectAsState()
    val health by SearchServiceHealth.observations.collectAsState()
    val features by viewModel.featureSettings.collectAsState()
    val profile by viewModel.platformState.collectAsState()
    val behavior = features.profileBehavior[viewModel.platformUid] ?: ProfileBehaviorSettings()
    val diagnostics by viewModel.searchTests.collectAsState()
    val learning by SearchPerformanceLearning.status.collectAsState()
    val resettingLearning by viewModel.searchLearningResetting.collectAsState()
    val learningMessage by viewModel.searchLearningMessage.collectAsState()
    val usable = engines.filter { it.authorized }
    var consent by remember(viewModel.platformUid, usable) { mutableStateOf(false) }
    var editing by remember(viewModel.platformUid) { mutableStateOf(false) }
    var saving by remember(viewModel.platformUid) { mutableStateOf(false) }
    var failed by remember(viewModel.platformUid) { mutableStateOf(false) }
    LaunchedEffect(viewModel.platformUid, features, profile?.disableRemoteTools, profile?.disableAllTools) {
        viewModel.refreshSearchInventory()
    }
    if (editing) {
        WebSearchEditor(
            initial = behavior.webSearch,
            saved = behavior.webSearchPresets,
            destination = if (failed) "Could not save. Check the settings and try again." else profile?.name ?: "This profile",
            draft = null,
            dismiss = { if (!saving) editing = false },
            busy = saving
        ) { options, presets ->
            saving = true
            failed = false
            viewModel.saveWebDefaults(options, presets) { success ->
                saving = false
                failed = !success
                editing = !success
            }
        }
    }
    if (consent) {
        FadingAlertDialog(
            onDismissRequest = { consent = false },
            title = { Text("Test selected engines?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Send “Toronto Public Library” to the approved search tools on these connections. Providers may charge for requests. No chat text is sent.")
                    usable.forEach { Text(it.name, style = MaterialTheme.typography.labelLarge) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    consent = false
                    viewModel.testSelectedSearchEngines(usable)
                }) { Text("Send sample") }
            },
            dismissButton = { TextButton(onClick = { consent = false }) { Text("Cancel") } }
        )
    }
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Effective search engines", style = MaterialTheme.typography.titleMedium)
            Text("App-assisted search uses these permissions, including for models without native tools. Conversation exclusions can further restrict access.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                failed = false
                editing = true
            }) { Text("Edit web defaults · ${behavior.webSearch.mode.title}") }
            engines.forEach { engine ->
                Text(engine.name, style = MaterialTheme.typography.labelLarge)
                Text(engine.reason, style = MaterialTheme.typography.bodySmall)
                if (engine.authorized) {
                    val observation = health[engine.id]
                    val status = when {
                        observation == null -> "Not checked"
                        observation.outcome == "SUCCESS" -> "Last search succeeded"
                        observation.retryAt == Long.MAX_VALUE -> "Requires connection repair · use Test connection in Plugins & Tools"
                        observation.retryAt > System.currentTimeMillis() -> "Temporarily unavailable · retry after ${java.text.DateFormat.getTimeInstance().format(java.util.Date(observation.retryAt))}"
                        else -> "Last search: ${observation.outcome}"
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall, color = if (observation?.outcome == "SUCCESS") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    observation?.takeIf { it.outcome != "SUCCESS" }?.let { Text(it.message, style = MaterialTheme.typography.bodySmall) }
                }
            }
            TextButton(onClick = viewModel::refreshSearchInventory) { Text("Refresh inventory") }
            if (diagnostics.running) {
                TextButton(onClick = viewModel::stopSearchTests) { Text("Stop testing") }
            } else {
                TextButton(onClick = { consent = true }, enabled = usable.isNotEmpty()) { Text("Test selected engines") }
            }
            diagnostics.rows.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text("Search performance learning", style = MaterialTheme.typography.titleSmall)
            Text(
                "Instant prefers quick, useful sources. PRO and Ultra improve those preferences as they research. Observations stay on this device and exclude private and temporary chats.",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                when {
                    !learning.ready -> "Preparing saved preferences"
                    !learning.enabled -> "Learning paused · Web Search and search reuse must be enabled"
                    learning.observations == 0 -> "Learning begins with your next eligible search"
                    else -> "${learning.routes} learned routes · ${learning.observations} recent observations"
                },
                style = MaterialTheme.typography.bodySmall
            )
            TextButton(onClick = viewModel::resetLearnedSearchPreferences, enabled = learning.ready && !resettingLearning) {
                Text(if (resettingLearning) "Resetting preferences…" else "Reset learned preferences")
            }
            learningMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
