package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.openrouter.BATCH_MODE_MAX_CHARS
import dev.chungjungsoo.gptmobile.data.openrouter.MAX_BATCH_DRAFT_ROWS
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SHEET_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

@Composable
internal fun BatchFileImport(change: (String) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var read by remember { mutableStateOf<BatchTable?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                loading = true
                try {
                    read = withContext(Dispatchers.IO) {
                        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                            if (it.moveToFirst()) it.getString(0) else null
                        }
                        val extension = name?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotEmpty() }
                            ?: when (resolver.getType(uri)) {
                                SHEET_TYPE -> "xlsx"
                                "text/csv" -> "csv"
                                else -> "txt"
                            }
                        requireNotNull(resolver.openInputStream(uri)).use { batchReadTable(it, extension) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                } finally {
                    loading = false
                }
            }
        }
    }
    TextButton(
        onClick = {
            try {
                picker.launch(arrayOf("text/plain", "text/csv", "application/csv", "application/vnd.ms-excel", SHEET_TYPE))
            } catch (_: android.content.ActivityNotFoundException) {
                failed = true
            }
        },
        enabled = !loading,
        modifier = Modifier.testTag("batch_import")
    ) { Text(if (loading) "Reading…" else "Import") }
    if (failed) {
        FadingAlertDialog(
            onDismissRequest = { failed = false },
            title = { Text("Couldn’t import file") },
            text = { Text("Choose a UTF-8 TXT, CSV or XLSX file up to 4 MB with at most 10,000 rows and 128 columns. The draft hasn’t changed.") },
            confirmButton = { TextButton(onClick = { failed = false }) { Text("Close") } }
        )
    }
    read?.let { table ->
        var index by remember(table) { mutableStateOf(table.rows.first().indexOfFirst { it.equals("prompt", true) }.coerceAtLeast(0)) }
        var header by remember(table) { mutableStateOf(table.rows.first().any { it.equals("prompt", true) }) }
        val selected = remember(table, index, header) { table.column(index, header) }
        val fits = selected.size in 1..MAX_BATCH_DRAFT_ROWS && selected.sumOf { it.length + 1 } - 1 <= BATCH_MODE_MAX_CHARS
        FadingAlertDialog(
            onDismissRequest = { read = null },
            title = { Text("Import prompts") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (table.fromSheet) Text("First numbered worksheet · formulas and error cells excluded")
                    Text("Choose a column. Each nonblank cell becomes a prompt. Line breaks inside cells become spaces.")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        repeat(table.width) { i ->
                            FilterChip(
                                selected = i == index,
                                onClick = { index = i },
                                label = { Text("${i + 1} · ${table.rows.first().getOrNull(i).orEmpty().take(24)}") }
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = header, onCheckedChange = { header = it })
                        Text("Skip header row")
                    }
                    Text("${selected.size} prompts · replaces the current draft")
                    if (!fits) Text("Choose a column with 1–1,000 prompts and up to 65,536 characters.")
                    selected.take(4).forEach { Text(it.take(160)) }
                }
            },
            confirmButton = {
                Button(enabled = fits, onClick = {
                    change(selected.joinToString("\n"))
                    read = null
                }) { Text("Use prompts") }
            },
            dismissButton = { TextButton(onClick = { read = null }) { Text("Cancel") } }
        )
    }
}
