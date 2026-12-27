package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.openrouter.BATCH_MODE_MAX_CHARS
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeReview
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeBlockReason
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeModels
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterSettingsViewModel
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState

@Composable
internal fun BatchModeComposer(state: OpenRouterWorkspaceState, vm: OpenRouterSettingsViewModel, hasDraft: Boolean, editConnection: () -> Unit) {
    val features by vm.batchFeatures.collectAsStateWithLifecycle(initialValue = null)
    val prompts by vm.batchText.collectAsStateWithLifecycle()
    val revision = state.revision ?: return
    val blocked = when {
        features == null -> "Checking plugin settings…"
        features?.openRouterBatchProcessing != true -> "Turn on Batch Mode in Plugins & Tools to submit new jobs."
        features?.spendBudget?.enforced == true -> "Batch cannot enforce your app spending limits. Use a regular chat."
        hasDraft -> "Save or discard changes to your OpenRouter connection first."
        state.stale || state.snapshot?.expired != false -> "Validate your OpenRouter key again."
        else -> batchModeBlockReason(state.settings)
    }
    val models = remember(state.catalog) { batchModeModels(state.catalog) }
    var selectedId by rememberSaveable(revision) { mutableStateOf<String?>(null) }
    val selected = models.firstOrNull { it.id == selectedId }
    var picker by remember(revision) { mutableStateOf(false) }
    var reviewing by remember(revision, state.settings.revision, selected, prompts) { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    val count = remember(prompts) { prompts.lineSequence().count { it.isNotBlank() } }
    val limit = state.settings.batchSize
    val allowed = blocked == null && state.canSubmitBatch && selected != null && !overflow && count in 1..limit
    LaunchedEffect(revision, blocked) {
        if (blocked == null && (state.catalogAt == null || System.currentTimeMillis() - state.catalogAt > 900_000)) vm.refreshCatalog()
    }
    SettingsPanel(state.connection?.name ?: "OpenRouter") {
        TextButton(onClick = editConnection, enabled = !state.batchLoading) { Text("Connection and routing") }
        state.batchNotice?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        if (blocked != null) {
            Text(blocked)
            return@SettingsPanel
        }
        Text("Each nonblank line runs as a separate request. Your chat history stays out of the batch.")
        OutlinedButton(onClick = { picker = true }, enabled = models.isNotEmpty() && !state.catalogLoading && !state.batchLoading, modifier = Modifier.fillMaxWidth().testTag("batch_pick_model")) {
            Text(selected?.title ?: "Choose a batch model")
        }
        selected?.let { BatchPrices(it) }
        when {
            state.catalogLoading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            state.catalogError -> Text("Couldn’t load current prices. Refresh the model list to retry.")
            state.catalogAt != null && models.isEmpty() -> Text("No priced text batch models are available on this connection.")
            state.catalogAt != null && System.currentTimeMillis() - state.catalogAt > 900_000 -> Text("Refresh model prices before submitting.")
        }
        TextButton(onClick = vm::refreshCatalog, enabled = !state.catalogLoading && !state.batchLoading) { Text("Refresh model prices") }
        OutlinedTextField(
            value = prompts,
            onValueChange = {
                overflow = it.length > BATCH_MODE_MAX_CHARS
                if (!overflow) vm.editBatchText(it)
            },
            modifier = Modifier.fillMaxWidth().testTag("batch_prompts"),
            label = { Text("One prompt per line") },
            minLines = 4,
            maxLines = 10,
            enabled = !state.batchLoading,
            isError = overflow || count > limit,
            supportingText = {
                Text(
                    when {
                        overflow -> "Input too long. Edit the text or paste up to 65,536 characters."
                        count > limit -> "This connection allows $limit requests. Split the batch or change the batch size in Routing."
                        else -> "$count of $limit requests"
                    }
                )
            }
        )
        Button(onClick = { reviewing = true }, enabled = allowed, modifier = Modifier.fillMaxWidth().testTag("batch_review")) {
            Text("Review batch")
        }
    }
    if (picker && blocked == null) {
        BatchModelPicker(models, { picker = false }) {
            selectedId = it.id
            picker = false
        }
    }
    if (reviewing && allowed) {
        FadingAlertDialog(
            onDismissRequest = { reviewing = false },
            title = { Text("Submit to OpenRouter?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${state.connection?.name} · $count requests")
                    Text(selected.title)
                    BatchPrices(selected)
                    Text("Your account will be billed for actual usage. OpenRouter may keep inputs and results for 30 days.")
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        reviewing = false
                        vm.submitBatch(BatchModeReview(revision, state.settings.revision, selected), prompts)
                    },
                    modifier = Modifier.testTag("batch_confirm")
                ) { Text("Submit batch") }
            },
            dismissButton = { TextButton(onClick = { reviewing = false }) { Text("Edit") } }
        )
    }
}

@Composable
private fun BatchPrices(model: BatchModeModel) {
    Text(model.id, style = MaterialTheme.typography.bodySmall)
    Text("USD per million tokens · $${model.inputPrice} input · $${model.outputPrice} output", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun BatchModelPicker(models: List<BatchModeModel>, close: () -> Unit, select: (BatchModeModel) -> Unit) {
    var filter by remember { mutableStateOf("") }
    val matches = remember(models, filter) { models.filter { it.title.contains(filter.trim(), true) || it.id.contains(filter.trim(), true) } }
    FadingAlertDialog(
        onDismissRequest = close,
        title = { Text("Batch models") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = filter, onValueChange = { filter = it }, label = { Text("Find a model") }, singleLine = true)
                if (matches.isEmpty()) Text("No matching models.")
                LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(matches, key = { it.id }) { model ->
                        TextButton(onClick = { select(model) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(model.title, style = MaterialTheme.typography.titleSmall)
                                BatchPrices(model)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } }
    )
}
