package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.backup.BackupRestorePreview
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupGroup
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSection

/** Shared picker and restore workflow for Settings and the first-run tour. */
@Composable
fun BackupRestoreHost(settingViewModel: SettingViewModelV2, onRestored: () -> Unit = {}, restoreOnly: Boolean = false) {
    val dialogState by settingViewModel.dialogState.collectAsState()
    val backupStatus by settingViewModel.backupStatus.collectAsState()
    val backupUi by settingViewModel.backupUi.collectAsState()
    val context = LocalContext.current

    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
        onResult = settingViewModel::backupDestinationSelected
    )
    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = settingViewModel::restoreSourceSelected
    )

    val recoveryKeyRestoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
        settingViewModel::restoreRecoveryKeySelected
    )
    LaunchedEffect(settingViewModel) {
        settingViewModel.uiEvent.collect { event ->
            when (event) {
                is SettingViewModelV2.UiEvent.ShowToast ->
                    Toast.makeText(context, event.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    val restoredCallback by androidx.compose.runtime.rememberUpdatedState(onRestored)
    LaunchedEffect(settingViewModel) {
        settingViewModel.restoreCompleted.collect { result ->
            if (result != null && settingViewModel.consumeRestoreCompletion(result)) {
                settingViewModel.closeBackupRestoreDialog()
                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                restoredCallback()
            }
        }
    }
    // Only one modal owns the window and dim layer at a time.
    if (!dialogState.isBackupRestoreDialogOpen) return
    val chooseBackup: () -> Unit = {
        if (settingViewModel.prepareBackupPicker(restoring = true)) {
            try {
                restoreLauncher.launch(arrayOf("*/*"))
            } catch (_: RuntimeException) {
                settingViewModel.cancelBackupPicker()
                Toast.makeText(context, R.string.backup_picker_unavailable, Toast.LENGTH_LONG).show()
            }
        }
    }
    if (backupUi.isWorking || backupUi.isInspectingRestore || backupUi.restoreUri == null) {
        CompleteBackupDialog(
            state = backupUi,
            restoreOnly = restoreOnly,
            backupStatus = backupStatus,
            onDismiss = settingViewModel::closeBackupRestoreDialog,
            onCancelExport = settingViewModel::cancelExport,
            onCancelPreparation = if (backupUi.isInspectingRestore) settingViewModel::cancelBackupPicker else settingViewModel::cancelRestorePreparation,
            onBackup = {
                if (settingViewModel.prepareBackupPicker(restoring = false)) {
                    try {
                        backupLauncher.launch("nexus_ai_${System.currentTimeMillis()}.gptbackup")
                    } catch (_: RuntimeException) {
                        settingViewModel.cancelBackupPicker()
                        Toast.makeText(context, R.string.backup_picker_unavailable, Toast.LENGTH_LONG).show()
                    }
                }
            },
            onRestore = chooseBackup,
            onRecentRestore = settingViewModel::restoreRecentBackup,
            onSectionChange = settingViewModel::updateBackupSection,
            onGroupChange = settingViewModel::updateBackupGroup,
            onPasswordProtectionChange = settingViewModel::updateBackupPasswordProtection,
            onPasswordChange = settingViewModel::updateBackupPassword
        )
    } else {
        RestoreReviewDialog(
            state = backupUi,
            onPasswordChange = settingViewModel::updateLegacyBackupPassword,
            onChooseKey = {
                try {
                    recoveryKeyRestoreLauncher.launch(arrayOf("*/*"))
                } catch (_: RuntimeException) {
                    Toast.makeText(context, R.string.backup_picker_unavailable, Toast.LENGTH_LONG).show()
                }
            },
            onSectionChange = settingViewModel::updateBackupSection,
            onGroupChange = settingViewModel::updateBackupGroup,
            onPreview = settingViewModel::inspectRestore,
            onRestore = settingViewModel::confirmRestore,
            onCancel = settingViewModel::cancelBackupPicker,
            onChooseAnother = {
                settingViewModel.cancelBackupPicker()
                chooseBackup()
            }
        )
    }
}

@Composable
internal fun RestoreReviewDialog(
    state: SettingViewModelV2.BackupUiState,
    onPasswordChange: (String) -> Unit,
    onChooseKey: () -> Unit,
    onSectionChange: (CompleteBackupSection, Boolean) -> Unit,
    onGroupChange: (CompleteBackupGroup?, Boolean) -> Unit,
    onPreview: () -> Unit,
    onRestore: () -> Unit,
    onCancel: () -> Unit,
    onChooseAnother: () -> Unit
) {
    val preview = state.restorePreview
    val selectingKey = preview == null && state.requiresRecoveryKey
    val hasContents = preview == null || preview.available.sections.isNotEmpty()
    val canContinue = !state.isBusy &&
        !state.isWorking &&
        (!state.requiresLegacyPassword || state.legacyPassword.isNotBlank()) &&
        (preview == null || preview.selectedSections(state.selection).isNotEmpty()) &&
        (!state.requiresRecoveryKey || selectingKey || state.recoveryKeyUri != null)
    AlertDialog(
        title = {
            val title = when {
                preview != null -> R.string.backup_preview_title
                state.requiresLegacyPassword || selectingKey -> R.string.backup_preview_unlock
                else -> R.string.backup_preview_open
            }
            Text(stringResource(title))
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.isError) {
                    state.message?.let {
                        Text(
                            it,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("restore_error").semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                }
                when {
                    preview != null -> RestoreContents(preview, state, onSectionChange, onGroupChange)
                    selectingKey -> Text(stringResource(R.string.backup_preview_key_help))
                    state.requiresLegacyPassword || state.optionalLegacyPassword -> {
                        Text(
                            stringResource(
                                if (state.requiresLegacyPassword) R.string.complete_backup_legacy_password_required else R.string.backup_preview_optional_password
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = state.legacyPassword,
                            onValueChange = onPasswordChange,
                            label = { Text(stringResource(R.string.complete_backup_legacy_password)) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth().testTag("restore_password")
                        )
                    }
                }
                if (state.isError || !hasContents) {
                    TextButton(onClick = onChooseAnother, enabled = !state.isBusy, modifier = Modifier.testTag("restore_pick_another")) {
                        Text(stringResource(R.string.backup_preview_choose_another))
                    }
                }
            }
        },
        onDismissRequest = onCancel,
        confirmButton = {
            if (hasContents) {
                val action = when {
                    preview != null -> R.string.backup_preview_restore
                    selectingKey && state.recoveryKeyUri != null -> R.string.backup_preview_key_replace
                    selectingKey -> R.string.backup_preview_key_choose
                    state.requiresLegacyPassword -> R.string.backup_unlock
                    state.isError -> R.string.backup_preview_retry
                    else -> R.string.backup_preview_action
                }
                Button(
                    enabled = canContinue,
                    onClick = when {
                        preview != null -> onRestore
                        selectingKey -> onChooseKey
                        else -> onPreview
                    },
                    modifier = Modifier.testTag(if (preview == null) "restore_inspect" else "restore_confirm")
                ) {
                    Text(stringResource(action))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.testTag("restore_cancel")) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
private fun RestoreContents(
    preview: BackupRestorePreview,
    state: SettingViewModelV2.BackupUiState,
    onSectionChange: (CompleteBackupSection, Boolean) -> Unit,
    onGroupChange: (CompleteBackupGroup?, Boolean) -> Unit
) {
    val available = preview.available.sections
    val selected = preview.selectedSections(state.selection)
    if (preview.skippedChatCount > 0) {
        Text(stringResource(R.string.backup_preview_skipped_chats, preview.skippedChatCount), modifier = Modifier.testTag("restore_skipped_chats"))
    }
    if (available.isEmpty()) {
        Text(stringResource(R.string.backup_preview_empty))
        return
    }
    Text(
        stringResource(R.string.backup_preview_count, selected.size, available.size),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.testTag("restore_preview").semantics { liveRegion = LiveRegionMode.Polite }
    )
    if (preview.convertedLegacy) {
        Text(stringResource(R.string.backup_preview_legacy), style = MaterialTheme.typography.bodySmall)
    } else {
        Text(
            stringResource(R.string.backup_preview_contents, preview.fileCount, Formatter.formatShortFileSize(LocalContext.current, preview.expandedBytes)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (selected.isEmpty()) {
        Text(stringResource(R.string.backup_preview_select))
    } else if (preview.favoritesOnly) {
        if (CompleteBackupSection.CONVERSATIONS in selected) Text(stringResource(R.string.backup_preview_favourites), modifier = Modifier.testTag("restore_favourites"))
        if (CompleteBackupSection.SETTINGS in selected) Text(stringResource(R.string.backup_preview_replace_settings))
    } else {
        Text(stringResource(R.string.complete_restore_confirmation), style = MaterialTheme.typography.bodyMedium)
    }
    preview.notices.filter { it.section in selected }.map { it.text }.distinct().forEach { notice ->
        Text(
            notice,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.testTag("restore_notice")
        )
    }
    if (CompleteBackupSection.CONVERSATIONS in selected && !preview.favoritesOnly && CompleteBackupSection.ATTACHMENTS !in selected) {
        Text(stringResource(R.string.backup_preview_without_attachments), style = MaterialTheme.typography.bodySmall)
    }
    if (CompleteBackupSection.ATTACHMENTS in available && CompleteBackupSection.ATTACHMENTS !in selected) {
        Text(stringResource(R.string.backup_preview_attachments_skipped), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("restore_skip_attachments"))
    }
    if (CompleteBackupSection.LOCAL_MODELS in available && CompleteBackupSection.LOCAL_MODELS !in selected) {
        Text(stringResource(R.string.backup_preview_models_skipped), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("restore_skip_models"))
    }
    val largeFiles = selected.intersect(setOf(CompleteBackupSection.ATTACHMENTS, CompleteBackupSection.LOCAL_MODELS, CompleteBackupSection.STUDIO_IMAGES, CompleteBackupSection.STUDIO_MODELS))
    if (largeFiles.isNotEmpty()) {
        Text(stringResource(R.string.backup_preview_heavy_selected), style = MaterialTheme.typography.bodySmall)
        TextButton(
            onClick = { largeFiles.forEach { onSectionChange(it, false) } },
            enabled = !state.isBusy,
            modifier = Modifier.testTag("restore_skip_large_files")
        ) {
            Text(stringResource(R.string.backup_preview_skip_heavy))
        }
    }
    BackupSelectionContent(state, onGroupChange, onSectionChange, available)
    if (selected.any { it == CompleteBackupSection.CREDENTIALS || it == CompleteBackupSection.PLATFORMS || it == CompleteBackupSection.TOOLS }) {
        Text(stringResource(R.string.backup_preview_accounts), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
