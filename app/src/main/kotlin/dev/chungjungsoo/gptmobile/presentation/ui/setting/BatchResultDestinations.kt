package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterSettingsViewModel
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import kotlinx.coroutines.CancellationException

@Composable
internal fun BatchResultDestinations(text: String, level: Int) {
    val nav = LocalBatchController.current ?: return
    if (text.isBlank() || PrivacyModeStore.active()) return
    var choosing by remember(text) { mutableStateOf(false) }
    TextButton(onClick = { choosing = true }, modifier = Modifier.testTag("batch_result_draft")) { Text("Chat or research") }
    if (!choosing) return

    val bridge: BatchBridgeViewModel = hiltViewModel()
    val batch: OpenRouterSettingsViewModel = hiltViewModel()
    val context = LocalContext.current
    val features by bridge.features.collectAsStateWithLifecycle(initialValue = null)
    val image = StudioPreferences.observe().imageEnabled
    val allowed = features?.openRouterBatchProcessing == true
    val research = features?.batchResearchEnabled() == true
    var rooms by remember { mutableStateOf<List<BatchChatChoice>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(bridge, allowed) {
        if (!allowed) return@LaunchedEffect
        try {
            rooms = bridge.destinations()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }
    fun open(draft: BatchChatDraft) {
        if (!allowed || draft.research && !research || PrivacyModeStore.active()) return
        choosing = false
        nav.openBatchDraft(draft, batch.batchText.value.isNotBlank(), context)
    }
    FadingAlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text("Open as a draft") },
        text = {
            val matches = rooms.orEmpty().filter { it.title.contains(query.trim(), ignoreCase = true) }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Column {
                        Text("Review the result before sending. Returning to an open chat closes this Batch screen.")
                        TextButton(onClick = { open(BatchChatDraft(text)) }, enabled = allowed, modifier = Modifier.testTag("batch_new_chat")) { Text("New chat") }
                        TextButton(onClick = { open(BatchChatDraft(text, research = true, effortPreset = batchEffort(level))) }, enabled = research, modifier = Modifier.testTag("batch_new_research")) { Text("Check with Research Mode · ${batchEffort(level).availableWhen(features?.ultraIntelligenceEnabled == true).title}") }
                        if (image) {
                            TextButton(
                                onClick = { open(BatchChatDraft(text, image = true)) },
                                enabled = allowed && text.length <= 4000,
                                modifier = Modifier.testTag("batch_image_draft")
                            ) { Text(if (text.length <= 4000) "Use as Image Studio prompt" else "Image prompts must fit 4,000 characters") }
                        }
                        if (features != null && !research) Text("Enable Batch Mode and Research Mode in Plugins & Tools.")
                        OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Find an existing chat") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                }
                when {
                    failed -> item { Text("Couldn’t load conversations. Close and try again.") }
                    !allowed -> Unit
                    rooms == null -> item { Text("Loading conversations…") }
                    matches.isEmpty() -> item { Text("No matching regular conversations.") }
                    else -> items(matches, key = { it.id }) { target ->
                        TextButton(onClick = { open(BatchChatDraft(text, target.id)) }, modifier = Modifier.fillMaxWidth()) {
                            Text(target.title.ifBlank { "Conversation ${target.id}" }, maxLines = 2)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosing = false }) { Text("Cancel") } }
    )
}
