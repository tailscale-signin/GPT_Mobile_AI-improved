package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.text.format.Formatter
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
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
    onCancelExport: () -> Unit = {},
    onCancelPreparation: () -> Unit = {}
) {
    var restoring by rememberSaveable(restoreOnly) { mutableStateOf(restoreOnly) }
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
        onDismissRequest = if (state.isInspectingRestore) onCancelPreparation else onDismiss,
        properties = DialogProperties(dismissOnBackPress = canDismiss || state.isInspectingRestore, dismissOnClickOutside = canDismiss)
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainer
        ) {
            if (state.isWorking || state.isInspectingRestore) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (state.isRestoring || state.isInspectingRestore) {
                        RestoreWorkingContent(state.restoreProgress, inspecting = state.isInspectingRestore)
                    } else {
                        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text(state.workingMessage, style = MaterialTheme.typography.titleMedium)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            state.bytesWritten?.takeIf { it > 0L }?.let {
                                Text(Formatter.formatShortFileSize(LocalContext.current, it), modifier = Modifier.testTag("backup_written"))
                            }
                        }
                    }
                    if (!state.isRestoring && !state.isInspectingRestore) {
                        Row(Modifier.align(Alignment.End).padding(12.dp)) {
                            TextButton(onClick = onCancelExport, modifier = Modifier.testTag("backup_cancel")) {
                                Text(stringResource(R.string.cancel))
                            }
                            TextButton(onClick = onDismiss, modifier = Modifier.testTag("backup_hide")) {
                                Text("Hide")
                            }
                        }
                    } else if (state.canCancelRestore || state.isInspectingRestore) {
                        TextButton(onClick = onCancelPreparation, modifier = Modifier.align(Alignment.End).padding(12.dp).testTag("restore_cancel")) {
                            Text(stringResource(R.string.cancel))
                        }
                    } else {
                        Text(
                            stringResource(if (state.restoreQuiet) R.string.backup_restore_waiting_for_progress else R.string.backup_restore_applying),
                            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        stringResource(if (restoreOnly) R.string.complete_restore_action else R.string.backup_and_restore),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    if (!restoreOnly && !state.isBusy) {
                        SettingsTabs(listOf("Backup", "Restore"), if (restoring) 1 else 0) { restoring = it == 1 }
                    }
                    state.message?.let {
                        Text(
                            it,
                            color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("backup_status").semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    if (state.isBusy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        if (restoring) {
                            Text(stringResource(R.string.backup_restore_hint), style = MaterialTheme.typography.bodySmall)
                            Button(onClick = onRestore, modifier = Modifier.fillMaxWidth().testTag("restore_all")) {
                                Icon(Icons.Rounded.Restore, null)
                                Text(stringResource(R.string.backup_restore_from_file), Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                    if (restoring && !state.isBusy && state.recentBackups.isNotEmpty()) {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(stringResource(R.string.backup_recent_files), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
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
                                            Text(recent.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

                    if (!restoreOnly && !restoring && !state.isBusy) {
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.backup_export_settings), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    backupStatus.lastBackupEpochMs?.let {
                                        stringResource(R.string.complete_backup_last, DateFormat.getDateTimeInstance().format(Date(it)))
                                    } ?: stringResource(R.string.complete_backup_none),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(stringResource(R.string.backup_compact_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.primary)
                                    Text(stringResource(R.string.audit_use_password), Modifier.weight(1f).padding(start = 10.dp))
                                    Switch(
                                        checked = state.encryptBackup,
                                        onCheckedChange = onPasswordProtectionChange,
                                        enabled = !state.selection.requiresEncryption,
                                        modifier = Modifier.testTag("backup_encrypt")
                                    )
                                }
                                if (state.encryptBackup) BackupPasswordField(state, onPasswordChange)
                                BackupProtectionNotice(state.encryptBackup)
                                Text("Choose what to include, then save the file. The app will read it back to check the saved copy.", style = MaterialTheme.typography.bodySmall)
                                Button(onClick = { choosingContents = true }, modifier = Modifier.fillMaxWidth().testTag("backup_all")) {
                                    Icon(Icons.Rounded.Backup, null)
                                    Text(stringResource(R.string.backup_create_file), Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                    }
                    if (!state.isBusy) {
                        dev.chungjungsoo.gptmobile.presentation.common.DetailsSection(title = stringResource(R.string.backup_moving_devices)) {
                            Text(stringResource(R.string.backup_moving_help), style = MaterialTheme.typography.bodySmall)
                        }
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
private fun BackupProtectionNotice(encrypted: Boolean) {
    Text(
        stringResource(if (encrypted) R.string.backup_password_recovery_notice else R.string.backup_unencrypted_notice),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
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
internal fun RestoreWorkingContent(progress: RestoreProgress?, inspecting: Boolean = false) {
    val fraction = progress?.fraction
    val context = LocalContext.current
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
                Text(
                    stringResource(if (inspecting) R.string.backup_preview_checking else R.string.backup_restore_in_progress),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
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
        if (progress != null && progress.messagesCleared > 0L) {
            Text(
                stringResource(R.string.backup_restore_replacing_messages, progress.messagesCleared),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.testTag("restore_replacing_messages")
            )
        }
        if (progress != null && progress.rowsCopied > 0L) {
            Text(
                stringResource(R.string.backup_restore_rows, progress.rowsCopied),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.testTag("restore_records")
            )
        }
        if (progress != null && progress.completedBytes > 0) {
            val completed = Formatter.formatShortFileSize(context, progress.completedBytes)
            Text(
                if (progress.totalBytes > 0) {
                    stringResource(R.string.backup_progress_bytes, completed, Formatter.formatShortFileSize(context, progress.totalBytes))
                } else {
                    stringResource(R.string.backup_progress_read, completed)
                },
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.testTag("restore_bytes")
            )
        }
        if (inspecting) {
            Text(stringResource(R.string.backup_preview_safe), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("restore_inspecting"))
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
    val scroll = rememberScrollState()
    // The Personal data checkbox is at the bottom. Bring newly required input into view.
    val needsPassword = state.encryptBackup && !state.canBackup && state.selection.sections.isNotEmpty()
    androidx.compose.runtime.LaunchedEffect(needsPassword) {
        if (needsPassword) scroll.scrollTo(0)
    }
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
            Column(Modifier.verticalScroll(scroll)) {
                if (state.encryptBackup) BackupPasswordField(state, onPasswordChange)
                BackupProtectionNotice(state.encryptBackup)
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
    val mediaLabels = mapOf(
        CompleteBackupSection.STUDIO_IMAGES to stringResource(R.string.backup_studio_images),
        CompleteBackupSection.STUDIO_MODELS to stringResource(R.string.backup_studio_models),
        CompleteBackupSection.REPLY_HIGHLIGHTS to stringResource(R.string.backup_reply_highlights)
    )
    val mediaDescription = stringResource(R.string.backup_media_section)
    fun describe(section: CompleteBackupSection): Pair<String, String> {
        mediaLabels[section]?.let { return it to mediaDescription }
        if (state.restorePreview?.favoritesOnly == true) {
            if (section == CompleteBackupSection.CONVERSATIONS) return "Favourites" to "Mark matching messages as favourites."
            if (section == CompleteBackupSection.SETTINGS) return "Favourite groups" to "Restore groups and saved message assignments."
        }
        return backupSectionDescription(section)
    }
    fun change(group: CompleteBackupGroup?, checked: Boolean) {
        if (onGroupChange != null) {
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
            Text(stringResource(R.string.backup_select_all), fontWeight = FontWeight.SemiBold)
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
                            Text(
                                if (availableSections == null) group.description else sections.joinToString { describe(it).first },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("backup_group_expand_${group.name}")) {
                            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, stringResource(if (expanded) R.string.backup_collapse_category else R.string.backup_expand_category))
                        }
                    }
                    AnimatedVisibility(visible = expanded) {
                        Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) {
                            sections.forEach { section ->
                                val description = describe(section)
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
                                        state.restorePreview?.mediaBytes?.get(section)?.let { bytes ->
                                            Text(Formatter.formatShortFileSize(LocalContext.current, bytes), style = MaterialTheme.typography.labelSmall)
                                        }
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
                stringResource(R.string.backup_preview_dependencies)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

/** Every row maps to an existing archive section; no decorative selection controls. */
internal fun backupSectionDescription(section: CompleteBackupSection): Pair<String, String> = when (section) {
    CompleteBackupSection.SETTINGS -> "Appearance & preferences" to "Theme, reading comfort, overview, plugin switches, intelligence preferences and app behavior."
    CompleteBackupSection.CONVERSATIONS -> "Chats & favorites" to "Conversation folders, prompts, responses and favorite messages."
    CompleteBackupSection.PLATFORMS -> "AI profiles & provider settings" to "Models, prompts and profile configurations. API secrets are selected separately."
    CompleteBackupSection.TOOLS -> "Plugins & MCP connections" to "Tool configuration, enabled plugins and connection definitions."
    CompleteBackupSection.GITHUB_WORKSPACE -> "GitHub workspace drafts" to "Encrypted saved file edits and programmer drafts; requires encryption. Restoring never commits changes."
    CompleteBackupSection.CREDENTIALS -> "API keys & connection secrets" to "GitHub API tokens, sign-in sessions and other connection credentials; requires encryption."
    CompleteBackupSection.MEMORY -> "Saved memory" to "Local memory and learned facts; requires encryption."
    CompleteBackupSection.LOCAL_MODELS -> "Downloaded local model files" to "Installed model assets. Large files can make the backup substantially larger."
    CompleteBackupSection.STUDIO_IMAGES -> "Studio images" to "Completed renders only. Requires encryption."
    CompleteBackupSection.STUDIO_MODELS -> "3D Studio results" to "Saved 3D outputs only. Requires encryption."
    CompleteBackupSection.REPLY_HIGHLIGHTS -> "Reply highlights" to "Saved colours and selections. Requires encryption."
    CompleteBackupSection.ATTACHMENTS -> "Chat attachments" to "Images and files associated with saved conversations. Includes chats."
    CompleteBackupSection.AGENT_HISTORY -> "AI runs & tool activity" to "Execution records, tool calls and response history. Includes chats."
    CompleteBackupSection.STATISTICS -> "Usage & execution statistics" to "Recorded usage and tool statistics. Includes chats, AI profiles and run history."
    CompleteBackupSection.AMAZON_DATA -> "Shopping data" to "Saved Amazon data and product information."
    CompleteBackupSection.HEALTH_DATA -> "Imported health history" to "Locally imported Health Connect records; requires encryption."
    CompleteBackupSection.RESEARCH_ARCHIVE -> "Research archive" to "Saved studies and archive entries; requires encryption."
    CompleteBackupSection.CHAT_RESEARCH -> "Chat research evidence" to "Retained research sources linked to conversations. Includes chats; requires encryption."
    CompleteBackupSection.RESEARCH_APPRAISALS -> "Article appraisals" to "Saved evaluations of research articles; requires encryption."
}
