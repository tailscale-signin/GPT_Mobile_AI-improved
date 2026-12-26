package dev.chungjungsoo.gptmobile.presentation.ui.setting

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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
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
        settingViewModel.restoreCompleted.collect {
            settingViewModel.closeBackupRestoreDialog()
            restoredCallback()
        }
    }
    // Only one modal owns the window and dim layer at a time.
    if (dialogState.isBackupRestoreDialogOpen && backupUi.restoreUri == null) {
        CompleteBackupDialog(
            state = backupUi,
            restoreOnly = restoreOnly,
            backupStatus = backupStatus,
            onDismiss = settingViewModel::closeBackupRestoreDialog,
            onCancelPreparation = settingViewModel::cancelRestorePreparation,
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
            onRestore = {
                if (settingViewModel.prepareBackupPicker(restoring = true)) {
                    try {
                        restoreLauncher.launch(arrayOf("*/*"))
                    } catch (_: RuntimeException) {
                        settingViewModel.cancelBackupPicker()
                        Toast.makeText(context, R.string.backup_picker_unavailable, Toast.LENGTH_LONG).show()
                    }
                }
            },
            onRecentRestore = settingViewModel::restoreRecentBackup,
            onSectionChange = settingViewModel::updateBackupSection,
            onGroupChange = settingViewModel::updateBackupGroup,
            onPasswordProtectionChange = settingViewModel::updateBackupPasswordProtection,
            onPasswordChange = settingViewModel::updateBackupPassword
        )
    }

    if (dialogState.isBackupRestoreDialogOpen && backupUi.restoreUri != null && !backupUi.isWorking) {
        AlertDialog(
            title = { Text(stringResource(R.string.complete_restore_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (backupUi.requiresRecoveryKey) {
                        Text("This older backup uses a separate recovery key. Choose the .gptkey file saved with it.")
                        Button(enabled = !backupUi.isBusy, onClick = {
                            try {
                                recoveryKeyRestoreLauncher.launch(arrayOf("*/*"))
                            } catch (_: RuntimeException) {
                                Toast.makeText(context, R.string.backup_picker_unavailable, Toast.LENGTH_LONG).show()
                            }
                        }) {
                            Text(if (backupUi.recoveryKeyUri == null) "Choose recovery key" else "Recovery key selected")
                        }
                    }
                    if (backupUi.requiresLegacyPassword && backupUi.restorePreview == null) {
                        Text(
                            text = stringResource(R.string.complete_backup_legacy_password_required),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = backupUi.legacyPassword,
                            onValueChange = settingViewModel::updateLegacyBackupPassword,
                            label = { Text(stringResource(R.string.complete_backup_legacy_password)) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            enabled = !backupUi.isBusy,
                            modifier = Modifier.fillMaxWidth().testTag("restore_password")
                        )
                    }
                    if (backupUi.isInspectingRestore) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.backup_preview_checking))
                    }
                    backupUi.restorePreview?.let { preview ->
                        Text(stringResource(R.string.backup_preview_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("restore_preview"))
                        Text(
                            stringResource(R.string.backup_preview_contents, preview.fileCount, android.text.format.Formatter.formatShortFileSize(context, preview.expandedBytes)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (preview.convertedLegacy) Text(stringResource(R.string.backup_preview_legacy), style = MaterialTheme.typography.bodySmall)
                        if (preview.available.sections.isEmpty()) {
                            Text(stringResource(R.string.backup_preview_empty))
                        } else {
                            val selected = preview.selectedSections(backupUi.selection)
                            if (CompleteBackupSection.CONVERSATIONS in selected && CompleteBackupSection.ATTACHMENTS !in selected) {
                                Text(
                                    stringResource(R.string.backup_preview_without_attachments),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            BackupSelectionContent(
                                backupUi,
                                onSectionChange = settingViewModel::updateBackupSection,
                                availableSections = preview.available.sections
                            )
                            Text(stringResource(R.string.complete_restore_confirmation))
                            Text(stringResource(R.string.backup_preview_accounts), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (backupUi.isError) backupUi.message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            onDismissRequest = settingViewModel::cancelBackupPicker,
            confirmButton = {
                Button(
                    enabled = !backupUi.isBusy &&
                        (backupUi.restorePreview == null || backupUi.restorePreview?.selectedSections(backupUi.selection)?.isNotEmpty() == true) &&
                        (!backupUi.requiresLegacyPassword || backupUi.legacyPassword.isNotBlank()) &&
                        (!backupUi.requiresRecoveryKey || backupUi.recoveryKeyUri != null),
                    onClick = { if (backupUi.restorePreview == null) settingViewModel.inspectRestore() else settingViewModel.confirmRestore() }
                ) {
                    Text(
                        stringResource(
                            when {
                                backupUi.restorePreview != null -> R.string.backup_preview_restore
                                backupUi.requiresLegacyPassword -> R.string.backup_unlock
                                else -> R.string.backup_preview_action
                            }
                        )
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = settingViewModel::cancelBackupPicker) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}
