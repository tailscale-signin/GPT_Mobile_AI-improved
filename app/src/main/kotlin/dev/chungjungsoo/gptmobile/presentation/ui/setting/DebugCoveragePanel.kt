package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.diagnostics.AndroidLogState
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.BackupAction
import dev.chungjungsoo.gptmobile.data.diagnostics.BackupObservation
import dev.chungjungsoo.gptmobile.data.diagnostics.BackupSignal
import dev.chungjungsoo.gptmobile.data.diagnostics.DebugSession
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import dev.chungjungsoo.gptmobile.data.diagnostics.ReportFeature

@Composable
internal fun DebugCoveragePanel(onDebugChange: (Boolean) -> Unit) {
    val debug by LocalDiagnosticsPolicy.state.collectAsStateWithLifecycle()
    val tracking by AppLogRecorder.enabled.collectAsStateWithLifecycle()
    val privateSession by IssueReportIncidents.privateSession.collectAsStateWithLifecycle()
    val reader by AppLogRecorder.readerState.collectAsStateWithLifecycle()
    val tick = rememberLiveClock(!privateSession && (debug || tracking))
    var expanded by rememberSaveable { mutableStateOf(false) }
    SettingsPanel("Capture status") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Debug Mode", Modifier.weight(1f))
            Switch(debug, onDebugChange, Modifier.testTag("debug_mode_logs").semantics { contentDescription = "Debug Mode" })
        }
        val appEvents = when {
            !tracking -> "Tracking off"
            privateSession -> "Paused"
            else -> "Tracking on"
        }
        MetricLine("App events", appEvents)
        MetricLine("Android log stream", reader.label())
        if (privateSession) {
            Text("Capture pauses during private and temporary chats.", style = MaterialTheme.typography.bodySmall)
            return@SettingsPanel
        }
        if (reader == AndroidLogState.UNAVAILABLE || reader == AndroidLogState.ENDED) {
            Text("App events are still recorded. Switch Track app logs off and on to retry the Android stream.", style = MaterialTheme.typography.bodySmall)
        }
        val losses = remember(tick, tracking) { AppLogRecorder.droppedCount to AppLogRecorder.droppedCriticalCount }
        if (losses.first > 0) MetricLine("Dropped records", "${losses.first} total · ${losses.second} critical")
        Text("Debug Mode shows session counters and recent backup steps here. Track app logs saves events separately for export.", style = MaterialTheme.typography.bodySmall)
        if (!debug) return@SettingsPanel
        val snapshot = remember(tick, debug) { DebugSession.snapshot() }
        val observed = snapshot.areas.values.sumOf { it.observed }
        Text("Observed events · $observed", style = MaterialTheme.typography.titleSmall)
        if (observed > 0) {
            snapshot.areas.forEach { (area, counts) ->
                if (counts.observed > 0) MetricLine(area.label(), "${counts.observed} · ${counts.warnings} warnings · ${counts.errors} errors")
            }
        } else {
            Text("No supported app events yet.", style = MaterialTheme.typography.bodySmall)
        }
        Text("Backup & startup · newest first", style = MaterialTheme.typography.titleSmall)
        if (snapshot.backups.isEmpty()) {
            Text("Open Backup & Restore to see progress, waits and outcomes. File names, passwords and chat text are excluded.", style = MaterialTheme.typography.bodySmall)
        }
        snapshot.backups.take(if (expanded) 32 else 3).forEach { event ->
            MetricLine("#${event.sequence} · ${event.action.label}", event.summary())
        }
        if (snapshot.backups.size > 3) {
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show latest three" else "Show all ${snapshot.backups.size} steps") }
        }
        Text("Session details clear when you turn off Debug Mode, enter a private chat, clear logs or restart the app.", style = MaterialTheme.typography.bodySmall)
    }
}

private fun ReportFeature.label(): String = when (this) {
    ReportFeature.APP -> "App & database"
    ReportFeature.CHAT -> "Chat & providers"
    ReportFeature.VOICE -> "Voice"
    ReportFeature.GATEWAY -> "Gateway & GitHub"
    ReportFeature.LOCAL -> "Local models"
    ReportFeature.TOOLS -> "Tools & research"
}

internal fun AndroidLogState.label(): String = when (this) {
    AndroidLogState.OFF -> "Off"
    AndroidLogState.STARTING -> "Starting"
    AndroidLogState.ACTIVE -> "Active"
    AndroidLogState.PAUSED_PRIVATE -> "Paused for privacy"
    AndroidLogState.UNAVAILABLE -> "Unavailable"
    AndroidLogState.ENDED -> "Disconnected"
}

internal fun BackupObservation.summary(): String = buildList {
    if (phase != null) add(phase.label)
    if (action == BackupAction.EXPORT) add(if (bytes < 0L) "Preparing" else "Writing")
    add(
        when (signal) {
            BackupSignal.STARTED -> "Started"
            BackupSignal.PHASE -> "In progress"
            BackupSignal.PROGRESS -> "Progress"
            BackupSignal.QUIET -> "No progress for 15 s"
            BackupSignal.SUCCEEDED -> "Completed"
            BackupSignal.FAILED -> "Failed"
            BackupSignal.CANCELLED -> "Cancelled"
            BackupSignal.TIMED_OUT -> "Timed out"
        }
    )
    if (failure != null && signal != BackupSignal.TIMED_OUT) add(failure.name.lowercase())
    add(formatLatency(elapsedMs))
    if (rows > 0L) add("$rows rows")
    if (bytes > 0L) add("$bytes bytes")
}.joinToString(" · ")
