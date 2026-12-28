package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun rememberShelf(): BatchShelf {
    val app = LocalContext.current.applicationContext
    return remember(app) {
        BatchShelf(AndroidSecretVault(app, "nexus-batch-library-v1", "batch-library-v1"))
    }
}

@Composable
internal fun SaveBatchPreset(
    text: String,
    instruction: String?,
    selected: BatchModeModel?,
    effort: IntelligenceEffort,
    rowSources: Map<String, String> = emptyMap(),
    onSaved: () -> Unit = {}
) {
    val shelf = rememberShelf()
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    val kind = if (instruction == null) "draft" else "template"
    Text("Save this $kind, model and level encrypted on this device.", style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !saving, label = { Text("Name") }, singleLine = true)
    OutlinedButton(
        onClick = {
            saving = true
            val item = BatchPreset(name.trim(), text, selected?.id, effort, instruction, rowSources = rowSources)
            scope.launch {
                try {
                    shelf.save(item)
                    feedback = "Saved in your batch library."
                    name = ""
                    onSaved()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    feedback = "Couldn’t save. Check storage and the 24-item library limit."
                } finally {
                    saving = false
                }
            }
        },
        enabled = !saving && name.isNotBlank() && name.length <= 80
    ) { Text("Save $kind") }
    if (feedback.isNotEmpty()) Text(feedback, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun BatchLibrary(
    text: String,
    effort: IntelligenceEffort,
    selected: BatchModeModel?,
    models: List<BatchModeModel>,
    ultraEnabled: Boolean,
    rowSources: Map<String, String>,
    restore: (BatchPreset, BatchModeModel?) -> Unit
) {
    val shelf = rememberShelf()
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<BatchPreset>?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(reload) {
        try {
            entries = shelf.list()
            error = ""
        } catch (ex: CancellationException) {
            throw ex
        } catch (_: Exception) {
            error = "Couldn’t open your encrypted library."
        }
    }
    if (text.isNotBlank()) SaveBatchPreset(text, null, selected, effort, rowSources) { reload++ }
    Text("Saved on this device", style = MaterialTheme.typography.titleMedium)
    if (error.isNotEmpty()) {
        Text(error, color = MaterialTheme.colorScheme.error)
        TextButton({ reload++ }) { Text("Try again") }
    } else if (entries == null) {
        Text("Opening library…")
    } else if (entries.isNullOrEmpty()) {
        Text("Save a template or draft to reuse it here.")
    }
    entries.orEmpty().forEach { item ->
        val model = models.singleOrNull { it.id == item.modelId }
        val template = item.instruction != null
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.name, style = MaterialTheme.typography.titleMedium)
            val status = model?.title ?: if (item.modelId != null) "Model unavailable · keep current" else "Keep current model"
            Text("${item.effort.availableWhen(ultraEnabled).title} · $status", style = MaterialTheme.typography.bodySmall)
            Text((item.instruction ?: item.text).take(120), maxLines = 2)
            Row {
                if (deleting == item.id) {
                    TextButton({
                        deleting = null
                        scope.launch {
                            try {
                                shelf.remove(item)
                                reload++
                            } catch (ex: CancellationException) {
                                throw ex
                            } catch (_: Exception) {
                                error = "Couldn’t delete that item."
                            }
                        }
                    }) { Text("Confirm deletion", color = MaterialTheme.colorScheme.error) }
                    TextButton({ deleting = null }) { Text("Cancel") }
                } else {
                    TextButton({ restore(item, model) }) { Text(if (template) "Open template" else "Replace draft") }
                    TextButton({ deleting = item.id }) { Text("Delete") }
                }
            }
        }
    }
}
