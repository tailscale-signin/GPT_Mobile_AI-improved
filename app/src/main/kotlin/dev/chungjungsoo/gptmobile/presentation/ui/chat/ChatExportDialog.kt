package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.TextSnippet
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.SettingsHelpIcon
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon

@Composable
internal fun ChatExportDialog(
    onDismiss: () -> Unit,
    debugMode: Boolean = false,
    includeUserMessages: Boolean = false,
    diagnosticNotice: String? = null,
    restrictedDiagnostics: Boolean = false,
    onReducedDebugExport: (() -> Unit)? = null,
    onFullDebugExport: (() -> Unit)? = null,
    onResumeDebugExport: (() -> Unit)? = null,
    forensicPreview: () -> String = { "Full forensic export includes original private content, model thoughts and configured network details. Credentials remain redacted." },
    onForensicDebugExport: (() -> Unit)? = null,
    onResumeForensicExport: (() -> Unit)? = null,
    onExport: (ChatExportFormat) -> Unit
) {
    var forensicAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var preview by remember { mutableStateOf("") }
    if (forensicAction != null && debugMode) {
        var accepted by remember(forensicAction) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = {
                preview = ""
                forensicAction = null
            },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("Review full forensic export") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Anyone with this ZIP can read original messages, AI replies, model thoughts, workspace data and network details. Privacy Mode and Temporary Chat cannot remove shared copies.", color = MaterialTheme.colorScheme.error)
                    Text(preview, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("forensic_export_preview"))
                    Text("A local copy is prepared before you choose a recipient. A resumed export can include earlier parts. Use the redacted option to omit original content.", style = MaterialTheme.typography.bodySmall)
                    Row(
                        Modifier.fillMaxWidth().testTag("acknowledge_forensic_export").toggleable(
                            value = accepted,
                            role = Role.Checkbox,
                            onValueChange = { accepted = it }
                        ).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Checkbox(checked = accepted, onCheckedChange = null)
                        Text("Include original private content in this export", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val action = forensicAction
                    preview = ""
                    forensicAction = null
                    if (accepted) action?.invoke()
                }, enabled = accepted, modifier = Modifier.testTag("confirm_forensic_export")) { Text("Export full forensic archive") }
            },
            dismissButton = {
                TextButton(onClick = {
                    preview = ""
                    forensicAction = null
                }) { Text("Back") }
            }
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.FileDownload, null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Export conversation") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(if (includeUserMessages) "Save your messages and the selected AI replies. Active and failed responses are included as a snapshot." else "Choose how to save this conversation.", style = MaterialTheme.typography.bodyMedium)
                ExportFormatCard(
                    "Plain text",
                    ".txt",
                    "Easy to read in any text editor",
                    Icons.Rounded.TextSnippet,
                    if (includeUserMessages) "Includes your messages and selected AI replies in order, with repository and snapshot details. System prompts, thinking and tool activity are excluded." else "Saves readable text in a .txt file. Markdown formatting is removed, source links remain, and code stays readable. Exports the selected response revisions without prompts, thinking, or tool activity."
                ) { onExport(ChatExportFormat.PLAIN_TEXT) }
                ExportFormatCard(
                    "Markdown",
                    ".md",
                    "Keep headings, links, tables and code",
                    Icons.Rounded.Description,
                    if (includeUserMessages) "Includes your messages and selected AI replies with headings, tables, links and code. System prompts, thinking and tool activity are excluded." else "Saves the original response formatting in a .md file. Open it in a Markdown editor to render headings, tables, source links, and code blocks. Exports the selected response revisions without prompts, thinking, or tool activity."
                ) { onExport(ChatExportFormat.MARKDOWN) }
                if (debugMode) {
                    if (!restrictedDiagnostics) {
                        val recording by AppLogRecorder.enabled.collectAsStateWithLifecycle()
                        val privateSession by IssueReportIncidents.privateSession.collectAsStateWithLifecycle()
                        val paused = privateSession || AppLogRecorder.privateSessionActive
                        diagnosticRecordingWarning(recording, paused)?.let { warning ->
                            Text(warning, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("diagnostic_recording_warning"))
                        }
                        if (!paused) {
                            Text(
                                if (recording) {
                                    "Recording is on. Reproduce the issue, then export a fresh diagnostic summary."
                                } else {
                                    "Recording starts with future events. Logs may include request details. Review them before sharing."
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                            TextButton(
                                onClick = {
                                    if (!IssueReportIncidents.privateSession.value && !AppLogRecorder.privateSessionActive) AppLogRecorder.setEnabled(!recording)
                                },
                                modifier = Modifier.testTag("diagnostic_recording_toggle")
                            ) {
                                Text(if (recording) "Stop recording app logs" else "Capture application logs for future troubleshooting")
                            }
                        }
                    }
                    diagnosticNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    ExportFormatCard(
                        if (restrictedDiagnostics) "Privacy status · Redacted" else "Redacted diagnostic summary",
                        ".debug.zip",
                        if (restrictedDiagnostics) "Privacy flags only, with no conversation or log data" else "Latest verdict, failures and approval state",
                        Icons.Rounded.Description,
                        if (restrictedDiagnostics) {
                            "Reports the app build, chat privacy settings and log suppression. Excludes messages, profiles, workspace records and logs. Provider delivery remains unknown."
                        } else {
                            "Includes run, tool and log evidence with timing and any omissions. Original private text, thoughts and local network details are omitted. Credentials are redacted."
                        }
                    ) { onExport(ChatExportFormat.DEBUG) }
                    onFullDebugExport?.takeUnless { restrictedDiagnostics }?.let { full ->
                        ExportFormatCard(
                            "Full diagnostic history · Redacted",
                            ".debug.zip",
                            "Include conversation and workspace checkpoints",
                            Icons.Rounded.Description,
                            "Includes retained conversation and workspace structure, timings and protection ranges. Private text and thoughts are omitted. History depth is separate from permission to include original content. Full captures can take longer and may span multiple parts."
                        ) { full() }
                    }
                    onReducedDebugExport?.takeUnless { restrictedDiagnostics }?.let { reduced ->
                        ExportFormatCard(
                            "Low-memory diagnostics · Redacted",
                            ".zip",
                            "Preserve critical logs with smaller capture limits",
                            Icons.Rounded.Description,
                            "Uses smaller record and section limits. Every omitted record or section is listed in the manifest. This is useful when a full capture cannot finish."
                        ) { reduced() }
                    }
                    onResumeDebugExport?.takeUnless { restrictedDiagnostics }?.let { resume ->
                        ExportFormatCard(
                            "Resume redacted diagnostic capture",
                            ".zip",
                            "Export the next part or continue an interrupted capture",
                            Icons.Rounded.Description,
                            "Continues after the last complete history record. After an archive has been shared, the next part contains new history and references earlier files by name and digest. Keep all parts together. Interrupted captures retain their completed records, and the latest state is refreshed because the conversation may have changed."
                        ) { resume() }
                    }
                    onForensicDebugExport?.let { full ->
                        ExportFormatCard(
                            "Full forensic export",
                            ".debug.zip",
                            "Review original private content before exporting",
                            Icons.Rounded.Description,
                            "An explicit separate choice. Includes original conversation text, thoughts and configured network details. Credentials remain redacted. This does not change the chat's privacy policy."
                        ) {
                            preview = forensicPreview()
                            forensicAction = full
                        }
                    }
                    onResumeForensicExport?.let { resume ->
                        ExportFormatCard(
                            "Resume full forensic capture",
                            ".zip",
                            "Review and continue the original-content archive",
                            Icons.Rounded.Description,
                            "Only resumes a full forensic capture. A redacted export never reuses its original-content checkpoints. Keep all parts together."
                        ) {
                            preview = forensicPreview()
                            forensicAction = resume
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ExportFormatCard(title: String, extension: String, subtitle: String, icon: ImageVector, help: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f), border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("$title · $extension", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SettingsHelpIcon(help)
        }
    }
}
