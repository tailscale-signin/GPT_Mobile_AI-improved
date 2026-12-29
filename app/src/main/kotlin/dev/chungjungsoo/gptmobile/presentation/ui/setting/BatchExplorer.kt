package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.openrouter.MAX_BATCH_DRAFT_ROWS
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptRow
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptText
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class BatchDisplay(val rows: List<BatchOutput>, val insights: String, val retry: String?)

@Composable
internal fun BatchExplorer(
    raw: String,
    prompts: Map<String, String>,
    level: Int,
    retry: (String) -> Unit,
    close: () -> Unit,
    onUseAsPrompts: (String) -> Unit = retry,
    retryModel: String? = null,
    canStage: Boolean = true,
    partial: Boolean = false,
    sources: Map<String, String> = emptyMap(),
    runName: String? = null,
    embedded: Boolean = false,
    chatUnavailable: Boolean = false,
    retryWithSources: (String, Map<String, String>) -> Unit = { text, _ -> retry(text) }
) {
    key(raw, level, prompts, sources) {
        var display by retain { mutableStateOf<BatchDisplay?>(null) }
        var problem by remember { mutableStateOf(false) }
        LaunchedEffect(raw, level, prompts, sources) {
            problem = false
            try {
                display = withContext(Dispatchers.Default) {
                    val rows = reviewBatchAnswers(batchOutputs(raw), prompts, level, sources)
                    val successes = rows.filterNot { it.failed }.map { it.text }
                    val insights = if (successes.isEmpty()) "" else batchResultInsights(successes, level)
                    BatchDisplay(rows, insights, failedBatchDraft(rows, prompts))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                problem = true
            }
        }
        val heading: @Composable () -> Unit = {
            if (embedded) {
                BatchRunHeader(runName ?: "Batch results", "Results · ${batchEffort(level).title} · Choose run", choosing = true, onClick = close)
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(runName?.takeIf { it.isNotBlank() } ?: "Batch results", style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("Results · ${batchEffort(level).title}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    TextButton(onClick = close) { Text("Close") }
                }
            }
            if (partial) {
                Text("Partial results only. Missing rows may have been billed. Check usage before sending them again.")
            } else if (chatUnavailable) {
                Text(
                    "Some prompts or replies couldn’t be saved to chat. You can still review and export these results.",
                    modifier = Modifier.testTag("batch_chat_unavailable"),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
        val content: @Composable () -> Unit = {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp).testTag("batch_explorer"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val loaded = display
                    if (problem || loaded == null) {
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            heading()
                            if (problem) {
                                Text("Couldn’t read these results. Refresh the job and try again.")
                            } else {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                        }
                    } else {
                        BatchResultsList(raw, loaded, prompts, level, retryWithSources, onUseAsPrompts, retryModel, canStage, heading)
                    }
                }
            }
        }
        if (embedded) {
            androidx.activity.compose.BackHandler(onBack = close)
            content()
        } else {
            Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false), content = content)
        }
    }
}

@Composable
private fun ColumnScope.BatchResultsList(
    raw: String,
    data: BatchDisplay,
    prompts: Map<String, String>,
    level: Int,
    retry: (String, Map<String, String>) -> Unit,
    onUseAsPrompts: (String) -> Unit,
    retryModel: String?,
    canStage: Boolean,
    heading: @Composable () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var compare by remember { mutableStateOf(listOf<String>()) }
    var draft by remember { mutableStateOf<BatchDraftReview?>(null) }
    var selection by remember { mutableStateOf(emptySet<String>()) }
    var export by remember { mutableStateOf<List<BatchOutput>?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    val ready = remember(data) { data.rows.filter { it.ready } }
    val attention = data.rows.size - ready.size
    val failed = data.rows.count { it.failed }
    val uncertain = data.rows.count { it.checkUsage }
    val retryable = failed - uncertain
    val matches = remember(data, filter, compare, query, prompts) {
        data.rows.filter { row ->
            when (filter) {
                "Compare" -> row.id in compare
                else -> {
                    val found = query.isBlank() ||
                        row.id.contains(query, true) ||
                        row.text.contains(query, true) ||
                        prompts[row.id]?.contains(query, true) == true ||
                        row.source?.contains(query, true) == true
                    val include = when (filter) {
                        "Ready" -> row.ready
                        "Needs review" -> !row.ready
                        "Failed" -> row.failed
                        "Check usage" -> row.checkUsage
                        else -> true
                    }
                    include && found
                }
            }
        }.sortedBy { filter == "All" && it.ready }
    }
    val clipboard = LocalClipboardManager.current
    val list = rememberLazyListState()
    LaunchedEffect(filter) { list.scrollToItem(0) }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxWidth().weight(1f),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            // Tall run names and warnings should scroll with the answers, even with large text.
            Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { heading() }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${ready.size} ready", style = MaterialTheme.typography.headlineSmall)
                if (attention > 0) {
                    val label = if (attention == 1) "1 needs review" else "$attention need review"
                    Text(label, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium)
                }
            }
            info?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            if (data.insights.isNotBlank()) {
                val palette = MaterialTheme.colorScheme
                val summaryInk = if (palette.background.luminance() < 0.18f) Color.White else palette.onBackground
                Text(data.insights, style = MaterialTheme.typography.bodyMedium, color = summaryInk)
            }
            if (uncertain > 0) {
                val message = if (uncertain == 1) "1 request may already have been billed." else "$uncertain requests may already have been billed."
                Text("$message Check OpenRouter usage before retrying these rows individually. Bulk retry skips them.")
            }
            if (retryable > 0) {
                val failedDraft = data.retry
                if (failedDraft == null) {
                    Text("Some original prompts are unavailable. Review individual failures that have a matching draft.")
                } else {
                    OutlinedButton(
                        onClick = {
                            val failedRows = data.rows.filter { it.failed && !it.checkUsage }
                            val title = if (retryable == 1) "Review failed request" else "Review $retryable failed requests"
                            draft = BatchDraftReview(failedDraft, title, rowSources = retryBatchReferences(failedRows))
                        },
                        modifier = Modifier.testTag("batch_retry_failed")
                    ) { Text(if (retryable == 1) "Review 1 failure" else "Review $retryable failures") }
                }
            }
            if (filter != "Compare") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Find prompt, result, source or ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("batch_find")
                )
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("All", "Ready", "Needs review", "Failed", "Check usage", "Compare").forEach { name ->
                    FilterChip(
                        selected = filter == name,
                        enabled = name != "Compare" || compare.size == 2,
                        onClick = {
                            if (name == "Compare") query = ""
                            filter = name
                        },
                        label = { Text(if (name == "Compare") "Compare ${compare.size}/2" else name) }
                    )
                }
            }
            if (filter == "Compare") {
                TextButton(onClick = {
                    compare = emptyList()
                    query = ""
                    filter = "All"
                }) { Text("Clear comparison") }
                Text(matches.joinToString("  ·  ") { "${it.id}  ${it.text.length} characters" })
            } else if (matches.isEmpty()) {
                Text("No matching results.")
            }
        }
        items(matches, key = { it.id }) { row ->
            var expanded by remember(row.id) { mutableStateOf(false) }
            val comparing = filter == "Compare"
            val selected = row.id in compare
            val opened = expanded || comparing
            val original = prompts[row.id]?.let { batchPromptText(it) }
            val tint = if (row.ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            val title = original ?: row.text
            val subtitle = when {
                row.advice != null -> row.advice
                row.incomplete -> "Incomplete · Check usage"
                row.checkUsage -> "Check usage before retrying"
                row.unsent -> if (original == null) "Not sent" else "Not sent · Can retry"
                row.rejected -> if (original == null) "Rejected" else "Rejected · Can retry"
                row.failed -> "Failed · Review request"
                row.source != null -> "Ready · Research"
                else -> "Ready"
            }
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)
                        .clickable(enabled = !comparing, onClickLabel = if (opened) "Collapse" else "Expand") { expanded = !expanded }
                        .testTag("batch_result_${row.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(if (row.ready) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber, null, tint = tint)
                    Column(Modifier.weight(1f)) {
                        Text(
                            row.id.removePrefix("row-").padStart(2, '0') + "  ·  " + title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = if (opened && original != null) Int.MAX_VALUE else 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = tint)
                    }
                    if (row.id in selection) Text("Selected", style = MaterialTheme.typography.labelSmall)
                    if (!comparing) Icon(if (opened) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight, null)
                }
                if (!opened) HorizontalDivider()
            }
            if (!opened) return@items
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.source?.let { source ->
                        SelectionContainer {
                            Text(source, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    SelectionContainer { Text(row.text.ifBlank { "Empty response" }) }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if (!comparing) {
                            val checked = row.id in selection
                            TextButton(
                                onClick = { selection = if (checked) selection - row.id else selection + row.id },
                                modifier = Modifier.testTag("batch_select_${row.id}")
                            ) { Text(if (checked) "Deselect" else "Select") }
                            TextButton(
                                enabled = selected || compare.size < 2,
                                onClick = {
                                    compare = if (selected) compare - row.id else compare + row.id
                                    if (compare.size == 2) {
                                        query = ""
                                        filter = "Compare"
                                    }
                                }
                            ) { Text(if (selected) "Unselect" else "Compare") }
                        }
                        TextButton(onClick = {
                            info = try {
                                clipboard.setText(AnnotatedString(row.text))
                                "Copied ${row.id}"
                            } catch (_: Exception) {
                                "Copy failed. Try exporting instead."
                            }
                        }) { Text("Copy") }
                        if (row.failed) {
                            val single = row.retryPrompt(prompts)
                            if (single != null) {
                                TextButton(onClick = {
                                    val title = if (row.checkUsage) "Check usage before retrying ${row.id}" else "Retry ${row.id}?"
                                    draft = BatchDraftReview(single, title, checkUsage = row.checkUsage, rowSources = retryBatchReferences(listOf(row)))
                                }) { Text(if (row.checkUsage) "Review this row" else "Retry this row") }
                                val partial = row.partialAnswer
                                if (partial != null) {
                                    TextButton(onClick = {
                                        val continuation = batchPromptRow(
                                            "Continue the answer to this original request. Avoid repeating the partial answer.\n" +
                                                batchPromptText(single) + "\nPartial answer\n" + partial
                                        )
                                        draft = BatchDraftReview(continuation, "Review continuation", checkUsage = true, rowSources = retryBatchReferences(listOf(row)))
                                    }) { Text("Continue answer") }
                                }
                            }
                        } else if (row.text.isNotBlank()) {
                            TextButton(onClick = {
                                draft = BatchDraftReview(row.text, "Use as prompts", useAsPrompts = true)
                            }) { Text("Use as prompts") }
                        }
                    }
                    if (!row.failed && row.text.isNotBlank()) BatchResultDestinations(row.text, level)
                }
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val chosen = selection.isNotEmpty()
        val count = if (chosen) selection.size else ready.size
        Button(
            enabled = count > 0,
            onClick = { export = if (chosen) data.rows.filter { it.id in selection } else ready },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            modifier = Modifier.weight(1.5f).heightIn(min = 52.dp).testTag("batch_export_ready")
        ) {
            Text(
                if (chosen) {
                    "Export $count selected"
                } else if (count == 1) {
                    "Export 1 result"
                } else {
                    "Export $count results"
                }
            )
        }
        if (chosen) {
            TextButton(onClick = { selection = emptySet() }, modifier = Modifier.weight(1f)) { Text("Clear") }
        } else {
            TextButton(onClick = { export = data.rows }, modifier = Modifier.weight(1f).testTag("batch_export")) { Text("Export all") }
        }
    }
    draft?.let { pending ->
        FadingAlertDialog(
            onDismissRequest = { draft = null },
            title = { Text(pending.title) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (pending.useAsPrompts) Text("Choose how to add these prompts in Create.") else Text(stringResource(R.string.batch_review_replace))
                    Text("This draft opens in Private Batch at standard rates.")
                    if (pending.checkUsage) Text("Check usage before submitting. A new request may be billed.")
                    val count = if (pending.count > MAX_BATCH_DRAFT_ROWS) "Over 1,000" else pending.count.toString()
                    Text("$count prompts · ${pending.content.length} characters", color = MaterialTheme.colorScheme.primary)
                    if (!pending.useAsPrompts) Text(retryModel ?: "Choose a batch model before submitting again.")
                    if (!canStage) Text("Resolve the previous submission in Jobs first.", color = MaterialTheme.colorScheme.error)
                    if (!pending.fits) Text("Use 1–1,000 prompts and up to 65,536 characters. Copy the result to edit it first.", color = MaterialTheme.colorScheme.error)
                    if (pending.content.length > 4096) Text("Preview · first 4,096 characters")
                    Text(batchPromptText(pending.content.take(4096)), modifier = Modifier.padding(top = 16.dp))
                }
            },
            confirmButton = {
                Button(enabled = pending.fits && canStage, onClick = {
                    draft = null
                    if (pending.useAsPrompts) onUseAsPrompts(pending.content) else retry(pending.content, pending.rowSources)
                }) { Text(if (pending.useAsPrompts) "Choose how to add" else "Replace draft") }
            },
            dismissButton = { TextButton(onClick = { draft = null }) { Text("Cancel") } }
        )
    }
    BatchExportMenu(raw, export, dismiss = { export = null }, notify = { info = it })
}

@Composable
private fun BatchExportMenu(
    raw: String,
    rows: List<BatchOutput>?,
    dismiss: () -> Unit,
    notify: (String) -> Unit
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by retain { mutableStateOf<Pair<BatchOutputFormat, List<BatchOutput>>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = pending
        val uri = result.data?.data
        pending = null
        if (result.resultCode == android.app.Activity.RESULT_OK && request != null && uri != null) {
            val (format, selected) = request
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                            writeBatchOutputs(raw, selected, format, it)
                        }
                    }
                    notify("Saved ${format.name} results")
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    notify("Couldn’t save the export. Try another location or format.")
                }
            }
        }
    }
    if (rows != null) {
        FadingAlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (rows.size == 1) "Export 1 result" else "Export ${rows.size} results") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Includes IDs, statuses, answers and available Research references. JSON also includes provider data for the exported rows.")
                    BatchOutputFormat.entries.forEach { format ->
                        TextButton(onClick = {
                            pending = format to rows
                            dismiss()
                            try {
                                launcher.launch(
                                    Intent(Intent.ACTION_CREATE_DOCUMENT)
                                        .addCategory(Intent.CATEGORY_OPENABLE)
                                        .setType(format.mime)
                                        .putExtra(Intent.EXTRA_TITLE, "batch-results.${format.extension}")
                                )
                            } catch (_: android.content.ActivityNotFoundException) {
                                pending = null
                                notify("Install a document picker to export results.")
                            }
                        }) { Text("${format.name}  ·  .${format.extension}") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
        )
    }
}
