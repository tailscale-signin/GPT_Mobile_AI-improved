package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
    partial: Boolean = false
) {
    key(raw) {
        var display by retain { mutableStateOf<BatchDisplay?>(null) }
        var problem by remember { mutableStateOf(false) }
        LaunchedEffect(raw, level, prompts) {
            problem = false
            try {
                display = withContext(Dispatchers.Default) {
                    val rows = batchOutputs(raw)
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
        Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp).testTag("batch_explorer"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Batch results", style = MaterialTheme.typography.headlineSmall)
                            Text(batchEffort(level).title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        TextButton(onClick = close) { Text("Close") }
                    }
                    if (partial) {
                        Text("Partial results only. Missing rows may have been billed. Check usage before sending them again.")
                    }
                    val loaded = display
                    when {
                        problem -> Text("Couldn’t read these results. Refresh the job and try again.")
                        loaded == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        else -> BatchResultsList(raw, loaded, prompts, level, retry, onUseAsPrompts, retryModel, canStage)
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchResultsList(
    raw: String,
    data: BatchDisplay,
    prompts: Map<String, String>,
    level: Int,
    retry: (String) -> Unit,
    onUseAsPrompts: (String) -> Unit,
    retryModel: String?,
    canStage: Boolean
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var compare by remember { mutableStateOf(listOf<String>()) }
    var draft by remember { mutableStateOf<BatchDraftReview?>(null) }
    var export by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    val failed = data.rows.count { it.failed }
    val uncertain = data.rows.count { it.checkUsage }
    val retryable = failed - uncertain
    val matches = remember(data, filter, compare, query, prompts) {
        data.rows.filter { row ->
            when (filter) {
                "Compare" -> row.id in compare
                else -> {
                    val found = query.isBlank() || row.id.contains(query, true) || row.text.contains(query, true) || prompts[row.id]?.contains(query, true) == true
                    (filter == "All" || filter == row.status) && found
                }
            }
        }
    }
    val clipboard = LocalClipboardManager.current
    val list = rememberLazyListState()
    LaunchedEffect(filter) { list.scrollToItem(0) }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${data.rows.size - failed} complete · $failed failed", Modifier.weight(1f))
                TextButton(onClick = { export = true }, modifier = Modifier.testTag("batch_export")) { Text("Export all") }
            }
            info?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            if (data.insights.isNotBlank()) Text(data.insights, style = MaterialTheme.typography.bodyMedium)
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
                        onClick = { draft = BatchDraftReview(failedDraft, if (retryable == 1) "Review failed request" else "Review $retryable failed requests") },
                        modifier = Modifier.testTag("batch_retry_failed")
                    ) { Text(if (retryable == 1) "Review 1 failure" else "Review $retryable failures") }
                }
            }
            if (filter != "Compare") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Find prompt, result or ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("batch_find")
                )
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("All", "Complete", "Failed", "Compare").forEach { name ->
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
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${row.id} · ${row.status}",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (row.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                    prompts[row.id]?.let {
                        Text(batchPromptText(it), style = MaterialTheme.typography.labelLarge, maxLines = if (expanded || comparing) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (expanded || comparing) {
                        SelectionContainer { Text(row.text.ifBlank { "Empty response" }) }
                    } else {
                        Text(row.text.ifBlank { "Empty response" }, maxLines = 5, overflow = TextOverflow.Ellipsis)
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if (!comparing) {
                            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Collapse" else "Expand") }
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
                                    draft = BatchDraftReview(single, title)
                                }) { Text(if (row.checkUsage) "Review this row" else "Retry this row") }
                            }
                        } else if (row.text.isNotBlank()) {
                            TextButton(onClick = {
                                draft = BatchDraftReview(row.text, "Use as prompts", useAsPrompts = true)
                            }) { Text("Use as prompts") }
                        }
                    }
                    if (!row.failed && row.text.isNotBlank() && (expanded || comparing)) BatchResultDestinations(row.text, level)
                }
            }
        }
    }
    draft?.let { pending ->
        FadingAlertDialog(
            onDismissRequest = { draft = null },
            title = { Text(pending.title) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.batch_review_replace))
                    Text("This draft opens in Private Batch at standard rates.")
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
                    if (pending.useAsPrompts) onUseAsPrompts(pending.content) else retry(pending.content)
                }) { Text("Replace draft") }
            },
            dismissButton = { TextButton(onClick = { draft = null }) { Text("Cancel") } }
        )
    }
    BatchExportMenu(raw, data.rows, export, dismiss = { export = false }, notify = { info = it })
}

@Composable
private fun BatchExportMenu(
    raw: String,
    rows: List<BatchOutput>,
    open: Boolean,
    dismiss: () -> Unit,
    notify: (String) -> Unit
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by retain { mutableStateOf<BatchOutputFormat?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val format = pending
        val uri = result.data?.data
        pending = null
        if (result.resultCode == android.app.Activity.RESULT_OK && format != null && uri != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                            writeBatchOutputs(raw, rows, format, it)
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
    if (open) {
        FadingAlertDialog(
            onDismissRequest = dismiss,
            title = { Text("Export all ${rows.size} results") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("JSON includes the full provider response. Other formats contain IDs, statuses and result text.")
                    BatchOutputFormat.entries.forEach { format ->
                        TextButton(onClick = {
                            pending = format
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
