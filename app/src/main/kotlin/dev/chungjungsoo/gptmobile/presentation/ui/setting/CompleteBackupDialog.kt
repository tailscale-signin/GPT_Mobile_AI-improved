package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.backup.BackupStatus
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupGroup
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSection
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSelection
import dev.chungjungsoo.gptmobile.data.backup.RestoreProgress
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import java.text.DateFormat
import java.util.Date

@Composable
fun CompleteBackupDialog(
    state: SettingViewModelV2.BackupUiState,
    backupStatus: BackupStatus,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onRecentRestore: (String) -> Unit = {},
    onSectionChange: (CompleteBackupSection, Boolean) -> Unit = { _, _ -> },
    onPasswordProtectionChange: (Boolean) -> Unit = {},
    onPasswordChange: (String) -> Unit = {},
    onDismiss: () -> Unit,
    restoreOnly: Boolean = false,
    onGroupChange: ((CompleteBackupGroup?, Boolean) -> Unit)? = null,
    onCancelPreparation: () -> Unit = {}
) {
    var choosingContents by rememberSaveable { mutableStateOf(false) }
    if (choosingContents && !state.isBusy && !restoreOnly) {
        BackupSelectionDialog(
            state = state,
            onSectionChange = onSectionChange,
            onGroupChange = onGroupChange,
            onPasswordChange = onPasswordChange,
            onCancel = { choosingContents = false },
            onContinue = {
                choosingContents = false
                onBackup()
            }
        )
        return
    }

    // Refusing a dismissal after a fade leaves a transparent dialog intercepting every touch.
    // Opening the saved preferences is read-only and must always be dismissible.
    val canDismiss = !state.isBusy || state.isLoadingProtection
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = canDismiss, dismissOnClickOutside = canDismiss)
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainer
        ) {
            if (state.isWorking) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (state.isRestoring) {
                        RestoreWorkingContent(state.restoreProgress)
                    } else {
                        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text(state.workingMessage, style = MaterialTheme.typography.titleMedium)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    if (!state.isRestoring) {
                        TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).padding(12.dp).testTag("backup_hide")) {
                            Text("Hide")
                        }
                    } else if (state.canCancelRestore) {
                        TextButton(onClick = onCancelPreparation, modifier = Modifier.align(Alignment.End).padding(12.dp).testTag("restore_cancel")) {
                            Text(stringResource(R.string.cancel))
                        }
                    }
                }
            } else {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(if (restoreOnly) "Restore" else stringResource(R.string.backup_and_restore), style = MaterialTheme.typography.headlineSmall)
                    if (!restoreOnly) Text(stringResource(R.string.backup_compact_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    dev.chungjungsoo.gptmobile.presentation.common.DetailsSection(title = "Moving to another device") {
                        Text("Save the backup to a location you can open on the new device, then choose Restore there. Enter the original password for an encrypted backup. Older backups may use a separate recovery key. Review the included sections before restoring.", style = MaterialTheme.typography.bodySmall)
                        Text("Profiles without credentials need their API keys again. Download local models again on the new device. Recheck Gateway connectivity and send a short message after restore.", style = MaterialTheme.typography.bodySmall)
                    }
                    if (!restoreOnly) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                stringResource(if (state.encryptBackup) R.string.backup_password_recovery_notice else R.string.backup_unencrypted_notice),
                                modifier = Modifier.padding(start = 10.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            backupStatus.lastBackupEpochMs?.let {
                                stringResource(R.string.complete_backup_last, DateFormat.getDateTimeInstance().format(Date(it)))
                            } ?: stringResource(R.string.complete_backup_none),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (!state.isBusy && state.recentBackups.isNotEmpty()) {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Recent backups", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                state.recentBackups.take(3).forEach { recent ->
                                    TextButton(
                                        onClick = { onRecentRestore(recent.uri) },
                                        enabled = !state.isBusy,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Rounded.Restore, null)
                                        Column(
                                            Modifier.weight(1f).padding(start = 10.dp),
                                            horizontalAlignment = Alignment.Start
                                        ) {
                                            Text(recent.displayName, maxLines = 1)
                                            Text(
                                                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                                                    .format(Date(recent.savedAtEpochMs)),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!state.isBusy && !state.isWorking) {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (!restoreOnly) {
                                    Button(
                                        onClick = { choosingContents = true },
                                        enabled = !state.isBusy,
                                        modifier = Modifier.fillMaxWidth().testTag("backup_all")
                                    ) {
                                        Icon(Icons.Rounded.Backup, null)
                                        Text("Backup", Modifier.padding(start = 8.dp))
                                    }
                                }
                                OutlinedButton(
                                    onClick = onRestore,
                                    enabled = !state.isBusy,
                                    modifier = Modifier.fillMaxWidth().testTag("restore_all")
                                ) {
                                    Icon(Icons.Rounded.Restore, null)
                                    Text("Restore", Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                    }

                    if (!restoreOnly) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.primary)
                            Text(stringResource(R.string.audit_use_password), Modifier.weight(1f).padding(start = 10.dp))
                            Switch(
                                checked = state.encryptBackup,
                                onCheckedChange = onPasswordProtectionChange,
                                enabled = !state.isBusy && !state.selection.requiresEncryption,
                                modifier = Modifier.testTag("backup_encrypt")
                            )
                        }
                        if (state.encryptBackup) BackupPasswordField(state, onPasswordChange)
                    }

                    if (state.isBusy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    state.message?.let {
                        Text(
                            it,
                            color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    TextButton(onClick = onDismiss, enabled = canDismiss, modifier = Modifier.align(Alignment.End).testTag("backup_close")) {
                        Text(stringResource(R.string.close))
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupPasswordField(state: SettingViewModelV2.BackupUiState, onPasswordChange: (String) -> Unit) {
    if (state.selection.requiresEncryption) {
        Text(stringResource(R.string.backup_password_required), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
    OutlinedTextField(
        value = state.backupPassword,
        onValueChange = onPasswordChange,
        label = { Text("Password") },
        supportingText = { Text("Use at least 8 characters. Saved on this device for future exports only.") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        singleLine = true,
        enabled = !state.isBusy,
        modifier = Modifier.fillMaxWidth().testTag("backup_password")
    )
}

@Composable
internal fun RestoreWorkingContent(progress: RestoreProgress?) {
    val fraction = progress?.fraction
    Column(
        modifier = Modifier.fillMaxWidth().padding(24.dp).testTag("restore_progress_panel"),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Icon(
                    Icons.Rounded.Restore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Restoring backup", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    progress?.phase?.label ?: "Opening backup",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("restore_current_task").semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }
        if (fraction == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("restore_loading_bar"))
        } else {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().testTag("restore_loading_bar")
            )
            Text(
                "${(fraction * 100).toInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.End).testTag("restore_percentage")
            )
        }
    }
}

@Composable
private fun BackupSelectionDialog(
    state: SettingViewModelV2.BackupUiState,
    onSectionChange: (CompleteBackupSection, Boolean) -> Unit,
    onGroupChange: ((CompleteBackupGroup?, Boolean) -> Unit)?,
    onPasswordChange: (String) -> Unit,
    onCancel: () -> Unit,
    onContinue: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        icon = {
            Icon(
                Icons.Rounded.Backup,
                null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = { Text("Backup contents") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (state.encryptBackup) BackupPasswordField(state, onPasswordChange)
                BackupSelectionContent(state, onGroupChange, onSectionChange)
            }
        },
        confirmButton = {
            Button(onClick = onContinue, enabled = state.canBackup) {
                Text("Backup")
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
internal fun BackupSelectionContent(
    state: SettingViewModelV2.BackupUiState,
    onGroupChange: ((CompleteBackupGroup?, Boolean) -> Unit)? = null,
    onSectionChange: (CompleteBackupSection, Boolean) -> Unit,
    availableSections: Set<CompleteBackupSection>? = null
) {
    val available = availableSections ?: CompleteBackupSelection.EXPORT_SECTIONS
    fun change(group: CompleteBackupGroup?, checked: Boolean) {
        if (onGroupChange != null && availableSections == null) {
            onGroupChange(group, checked)
        } else {
            (group?.sections ?: available).intersect(available).forEach { onSectionChange(it, checked) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = state.selection.sections.containsAll(available),
                enabled = !state.isBusy,
                onCheckedChange = { change(null, it) }
            )
            Text("Select all", fontWeight = FontWeight.SemiBold)
        }
        CompleteBackupGroup.entries.filter { it.sections.any(available::contains) }.forEach { group ->
            val sections = group.sections.intersect(available)
            var expanded by rememberSaveable(group.name) { mutableStateOf(false) }
            val selected = sections.count { it in state.selection.sections }
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TriStateCheckbox(
                            state = when (selected) {
                                0 -> ToggleableState.Off
                                sections.size -> ToggleableState.On
                                else -> ToggleableState.Indeterminate
                            },
                            enabled = !state.isBusy && !state.isWorking,
                            modifier = Modifier.testTag("backup_group_select_${group.name}"),
                            onClick = { change(group, selected != sections.size) }
                        )
                        Column(Modifier.weight(1f).clickable { expanded = !expanded }.padding(vertical = 8.dp)) {
                            Text(group.title, style = MaterialTheme.typography.titleSmall)
                            Text("$selected / ${sections.size} selected", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text(group.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("backup_group_expand_${group.name}")) {
                            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, stringResource(if (expanded) R.string.backup_collapse_category else R.string.backup_expand_category))
                        }
                    }
                    AnimatedVisibility(visible = expanded) {
                        Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) {
                            sections.forEach { section ->
                                val description = backupSectionDescription(section)
                                Row(
                                    Modifier.fillMaxWidth().clickable(enabled = !state.isBusy && !state.isWorking) { onSectionChange(section, !state.selection.includes(section)) }.padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = state.selection.includes(section),
                                        enabled = !state.isBusy && !state.isWorking,
                                        onCheckedChange = { onSectionChange(section, it) },
                                        modifier = Modifier.testTag("backup_section_${section.name}")
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(description.first, style = MaterialTheme.typography.bodyMedium)
                                        Text(description.second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Text(
            if (availableSections == null) {
                stringResource(R.string.backup_compact_notice)
            } else {
                "Select only the sections you want to restore. Related records are included automatically."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

/** Every row maps to an existing archive section; no decorative selection controls. */
internal fun backupSectionDescription(section: CompleteBackupSection): Pair<String, String> = when (section) {
    CompleteBackupSection.SETTINGS -> "Appearance & preferences" to "Theme, display, behavior and saved app preferences."
    CompleteBackupSection.CONVERSATIONS -> "Chats & favorites" to "Conversation folders, prompts, responses and favorite messages."
    CompleteBackupSection.PLATFORMS -> "AI profiles & provider settings" to "Models, prompts and profile configurations. API secrets are selected separately."
    CompleteBackupSection.TOOLS -> "Plugins & MCP connections" to "Tool configuration, enabled plugins and connection definitions."
    CompleteBackupSection.GITHUB_WORKSPACE -> "GitHub workspace drafts" to "Encrypted saved file edits and programmer drafts; requires encryption. Restoring never commits changes."
    CompleteBackupSection.CREDENTIALS -> "API keys & connection secrets" to "GitHub API tokens, sign-in sessions and other connection credentials; requires encryption."
    CompleteBackupSection.MEMORY -> "Saved memory" to "Local memory and learned facts; requires encryption."
    CompleteBackupSection.LOCAL_MODELS -> "Downloaded local model files" to "Installed model assets. Large files can make the backup substantially larger."
    CompleteBackupSection.ATTACHMENTS -> "Chat attachments" to "Images and files associated with saved conversations. Includes chats."
    CompleteBackupSection.AGENT_HISTORY -> "AI runs & tool activity" to "Execution records, tool calls and response history. Includes chats."
    CompleteBackupSection.STATISTICS -> "Usage & execution statistics" to "Recorded usage and tool statistics. Includes chats, AI profiles and run history."
    CompleteBackupSection.AMAZON_DATA -> "Shopping data" to "Saved Amazon data and product information."
    CompleteBackupSection.HEALTH_DATA -> "Imported health history" to "Locally imported Health Connect records; requires encryption."
    CompleteBackupSection.RESEARCH_ARCHIVE -> "Research archive" to "Saved studies and archive entries; requires encryption."
    CompleteBackupSection.CHAT_RESEARCH -> "Chat research evidence" to "Retained research sources linked to conversations. Includes chats; requires encryption."
    CompleteBackupSection.RESEARCH_APPRAISALS -> "Article appraisals" to "Saved evaluations of research articles; requires encryption."
}
