package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogEntry
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationOwner
import dev.chungjungsoo.gptmobile.data.diagnostics.IncrementalAppLogGroups
import dev.chungjungsoo.gptmobile.data.diagnostics.UiOperationContext
import dev.chungjungsoo.gptmobile.presentation.common.diagnosticFrameTiming
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LogViewRequest(
    val entries: List<dev.chungjungsoo.gptmobile.data.diagnostics.AppLogEntry>,
    val errorsOnly: Boolean,
    val selectedTag: String,
    val query: String,
    val pageIndex: Int
)

@Composable
internal fun AppLogPanel(entriesOverride: List<AppLogEntry>? = null) {
    val enabled by AppLogRecorder.enabled.collectAsStateWithLifecycle()
    val recordedEntries by AppLogRecorder.entries.collectAsStateWithLifecycle()
    val entries by rememberUpdatedState(entriesOverride ?: recordedEntries)
    val error by AppLogRecorder.error.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var errorsOnly by rememberSaveable { mutableStateOf(false) }
    var selectedTag by rememberSaveable { mutableStateOf("All tags") }
    var pageIndex by remember { mutableIntStateOf(0) }
    var structuredExport by rememberSaveable { mutableStateOf(true) }
    var frozen by remember { mutableStateOf<List<dev.chungjungsoo.gptmobile.data.diagnostics.AppLogEntry>?>(null) }
    var projection by remember { mutableStateOf(AppLogProjection()) }
    DisposableEffect(Unit) {
        val leaveScreen = dev.chungjungsoo.gptmobile.data.diagnostics.FrameTimingRecorder.screen("Debug/Logs")
        onDispose { leaveScreen() }
    }
    LaunchedEffect(Unit) {
        val grouping = IncrementalAppLogGroups()
        val projector = AppLogProjector()
        // Keep the newest pending snapshot while one is being grouped, rather
        // than restarting expensive parsing on every logging update.
        snapshotFlow { LogViewRequest(frozen ?: entries, errorsOnly, selectedTag, query, pageIndex) }.conflate().collect { request ->
            projection = withContext(Dispatchers.Default) {
                val grouped = grouping.update(request.entries)
                projector.project(request.entries, grouped, request.errorsOnly, request.selectedTag, request.query, request.pageIndex)
            }
        }
    }
    val logRowsTiming = remember(projection.rows.size, projection.matchingRows, projection.totalEvents, projection.pageIndex, frozen != null) {
        Modifier.diagnosticFrameTiming(
            CombinedOperationOwner(
                screen = "DebugLogs",
                uiContext = UiOperationContext(
                    component = "LogRows",
                    itemCount = projection.rows.size,
                    retainedItemCount = projection.matchingRows,
                    eventCount = projection.totalEvents,
                    pageIndex = projection.pageIndex,
                    frozen = frozen != null
                )
            )
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Track app logs", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    Switch(enabled, AppLogRecorder::setEnabled)
                }
                Text("Capture app events, errors, model requests, tools, compact network exchanges and Android logs for this app. Detailed network headers are optional in Debug → Logs.", style = MaterialTheme.typography.bodyMedium)
                Text("Raw logs stay on this device until you share them. With Debug enabled, allowlisted event metadata synchronizes with your selected paired gateway; raw messages and request content are excluded from that bridge. Credentials are redacted. Provider error details in local logs may include request content; successful HTTP bodies are excluded. Review the export before sharing. Up to 2 MiB of recent logs and a separate 256 KiB of critical events are retained.", style = MaterialTheme.typography.bodySmall)
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val warningCount = projection.warningEvents
        val failureCount = projection.errorEvents
        Text(
            "${projection.totalEvents} recent events · $warningCount warnings · $failureCount errors · ${projection.tags.size - 1} tags",
            style = MaterialTheme.typography.labelLarge,
            color = if (failureCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(query, {
            query = it
            pageIndex = 0
        }, label = { Text("Filter logs") }, modifier = Modifier.fillMaxWidth().testTag("app_log_filter"), singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!errorsOnly, {
                errorsOnly = false
                pageIndex = 0
            }, label = { Text("All levels") })
            FilterChip(errorsOnly, {
                errorsOnly = true
                pageIndex = 0
            }, label = { Text("Warnings & errors") })
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            projection.tags.forEach { tag ->
                FilterChip(selectedTag == tag, {
                    selectedTag = tag
                    pageIndex = 0
                }, label = { Text(tag) })
            }
        }
        FilterChip(structuredExport, { structuredExport = !structuredExport }, label = { Text("Structured export (JSONL)") })
        Row {
            TextButton(onClick = {
                frozen = if (frozen == null) entries else null
                pageIndex = 0
            }) { Text(if (frozen == null) "Pause view" else "Resume") }
            TextButton(onClick = {
                val request = RetainedLogShare(structuredExport, AppLogRecorder::retainedShareEpoch)
                scope.launch(Dispatchers.Main.immediate) {
                    try {
                        val sent = request.share(
                            export = AppLogRecorder::export,
                            uriFor = { file -> FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file) }
                        ) { uri, mime ->
                            context.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).apply {
                                        type = mime
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    },
                                    "Share diagnostic logs"
                                )
                            )
                        }
                        if (!sent) Toast.makeText(context, "Logs unavailable or capture changed. Retry outside private conversations.", Toast.LENGTH_SHORT).show()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportBusy) {
                        Toast.makeText(context, "A diagnostic export is already running. Try again when it finishes.", Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) {
                        Toast.makeText(context, "Unable to export logs", Toast.LENGTH_SHORT).show()
                    }
                }
            }) { Text("Export retained logs") }
            TextButton(onClick = {
                frozen = null
                pageIndex = 0
                AppLogRecorder.clear()
            }) { Text("Clear logs") }
        }
        Text("${projection.visibleEvents} events · ${projection.visibleIssues} unresolved issue groups · ${projection.rows.size} of ${projection.matchingRows} matching rows · page ${projection.pageIndex + 1} · newest first", style = MaterialTheme.typography.labelMedium)
        Row {
            TextButton(onClick = { pageIndex = (projection.pageIndex - 1).coerceAtLeast(0) }, enabled = projection.pageIndex > 0) { Text("Newer rows") }
            TextButton(onClick = {
                if (frozen == null) frozen = entries
                pageIndex = projection.pageIndex + 1
            }, enabled = projection.hasOlderRows) { Text("Older rows") }
        }
        Text("Records with the same incident or operation identity share one issue group. Similar messages may share a display row; expand it for every event. Missing causal identities remain separate.", style = MaterialTheme.typography.labelSmall)
        if (projection.rows.isEmpty()) Text(if (enabled) "Waiting for matching app events…" else "Enable tracking to record a test session.")
        LazyColumn(Modifier.then(logRowsTiming).fillMaxWidth().heightIn(max = 560.dp).testTag("app_log_rows"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(projection.rows, key = { it.key }) { row ->
                val group = row.group
                var expanded by remember(row.key) { mutableStateOf(false) }
                Card(Modifier.fillMaxWidth()) {
                    Column {
                        Text(
                            row.preview,
                            modifier = Modifier.padding(12.dp),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color = when (row.severity) {
                                "error", "critical" -> MaterialTheme.colorScheme.error
                                "warning" -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.onSurface
                            }
                        )
                        if (row.hasDetails) {
                            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide Raw Details" else "Show Raw Details") }
                            if (expanded) AppLogRawDetails(group.rawDetails)
                        }
                    }
                }
            }
        }
    }
}
