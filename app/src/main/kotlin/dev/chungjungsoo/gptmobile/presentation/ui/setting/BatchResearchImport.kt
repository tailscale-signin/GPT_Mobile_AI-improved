package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.BATCH_MODE_MAX_CHARS
import dev.chungjungsoo.gptmobile.data.openrouter.MAX_BATCH_DRAFT_ROWS
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.research.ResearchReportLibrary
import dev.chungjungsoo.gptmobile.data.research.ResearchReportSummary
import dev.chungjungsoo.gptmobile.data.research.SavedResearchReport
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun OpenReportInBatch(report: SavedResearchReport, dismiss: () -> Unit) {
    val nav = LocalBatchController.current ?: return
    val bridge: BatchBridgeViewModel = hiltViewModel()
    val settings by bridge.features.collectAsStateWithLifecycle(initialValue = null)
    if (settings?.batchResearchEnabled() != true || PrivacyModeStore.active()) return
    IconButton(
        onClick = {
            if (!PrivacyModeStore.active() && settings?.batchResearchEnabled() == true) {
                nav.navigate(Route.BATCH_MODE)
                nav.currentBackStackEntry?.takeIf { it.destination.route == Route.BATCH_MODE }?.let {
                    it.batchTransfer().report = report
                    dismiss()
                }
            }
        },
        modifier = Modifier.testTag("research_open_batch")
    ) { Icon(Icons.Rounded.Layers, "Choose prompts for Batch Mode") }
}

@Composable
internal fun batchResearchImportAction(
    onSources: (Map<String, String>) -> Unit = {},
    change: (String, IntelligenceEffort?) -> Unit
): (() -> Unit)? {
    if (LocalBatchController.current == null || PrivacyModeStore.active()) return null
    val bridge: BatchBridgeViewModel = hiltViewModel()
    val transfer: BatchTransfer = viewModel()
    val settings by bridge.features.collectAsStateWithLifecycle(initialValue = null)
    var browsing by remember { mutableStateOf(false) }
    val browse: () -> Unit = { browsing = true }
    if (!browsing && transfer.report == null) return browse
    val close = {
        browsing = false
        transfer.report = null
    }
    if (settings?.batchResearchEnabled() == true) {
        BatchReportSelection(transfer.report, close) { text, effort, sources ->
            if (!PrivacyModeStore.active() && settings?.batchResearchEnabled() == true) {
                onSources(sources)
                change(text, effort?.availableWhen(settings?.ultraIntelligenceEnabled == true))
                close()
            }
        }
    } else if (settings != null) {
        FadingAlertDialog(
            onDismissRequest = close,
            title = { Text("Research unavailable") },
            text = { Text("Enable Research Mode and Batch Mode in Plugins & Tools to import saved reports.") },
            confirmButton = { TextButton(onClick = close) { Text("Close") } }
        )
    }
    return browse
}

@Composable
internal fun BatchReportPicker(initial: SavedResearchReport?, dismiss: () -> Unit, replace: (String, IntelligenceEffort?) -> Unit) {
    BatchReportSelection(initial, dismiss) { text, effort, _ -> replace(text, effort) }
}

@Composable
private fun BatchReportSelection(
    initial: SavedResearchReport?,
    dismiss: () -> Unit,
    apply: (String, IntelligenceEffort?, Map<String, String>) -> Unit
) {
    val context = LocalContext.current.applicationContext
    val library = remember(context) { ResearchReportLibrary(context) }
    var reportId by remember(initial?.id) { mutableStateOf(initial?.id) }
    var reports by remember { mutableStateOf<List<ResearchReportSummary>?>(null) }
    var effort by remember(reportId) { mutableStateOf<IntelligenceEffort?>(null) }
    var options by remember(reportId) { mutableStateOf<List<BatchResearchRow>?>(null) }
    var selected by remember(reportId) { mutableStateOf(emptySet<Int>()) }
    var error by remember(reportId) { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val selectedText = remember(options, selected) { options.orEmpty().selectedPrompts(selected) }
    val fits = selected.size <= MAX_BATCH_DRAFT_ROWS && selectedText.length <= BATCH_MODE_MAX_CHARS
    LaunchedEffect(library, reportId) {
        val id = reportId
        try {
            if (id == null) {
                reports = library.index().reports
            } else {
                val report = initial?.takeIf { it.id == id } ?: requireNotNull(library.open(id))
                effort = report.effortPreset
                options = withContext(Dispatchers.Default) { report.batchResearchRows() }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            error = "Couldn’t read this research. Reopen the report or choose another revision."
        }
    }
    FadingAlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (reportId == null) "Research library" else "Choose prompts") },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 410.dp).testTag(if (options == null) "batch_research_reports" else "batch_research_choices"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (reportId != null) item { TextButton(onClick = { reportId = null }) { Text("All reports") } }
                when {
                    error != null -> item { Text(error.orEmpty()) }
                    reportId == null -> {
                        item {
                            OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Find a report") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        }
                        val matches = reports.orEmpty().filter { it.question.contains(query.trim(), ignoreCase = true) }
                        if (matches.isEmpty()) item { Text(if (reports == null) "Loading reports…" else "No matching reports. Save a Research report first.") }
                        items(matches, key = { it.id }) { report ->
                            TextButton(onClick = { reportId = report.id }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(report.question, maxLines = 3)
                                    Text("v${report.revision} · ${report.readable} sources", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    options == null -> item { Text("Reading report…") }
                    else -> {
                        item { Text("Review the selected prompts before sending. The report reference stays with the draft on this device.") }
                        itemsIndexed(options.orEmpty()) { index, item ->
                            val checked = index in selected
                            Row(
                                modifier = Modifier.fillMaxWidth().testTag("batch_research_row_$index").toggleable(value = checked, role = Role.Checkbox) { select ->
                                    selected = if (select) selected + index else selected - index
                                }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                                Column {
                                    Text(item.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                    Text(item.prompt, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (reportId != null) {
                Button(
                    onClick = { apply(selectedText, effort, options.orEmpty().selectedSources(selected)) },
                    enabled = selectedText.isNotBlank() && fits,
                    modifier = Modifier.testTag("batch_research_replace")
                ) {
                    Text(if (!fits) "Select fewer rows" else "Review (${selected.size})")
                }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
}
