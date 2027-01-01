package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import dev.chungjungsoo.gptmobile.data.backup.BackupRestorePreview
import dev.chungjungsoo.gptmobile.data.backup.BackupStatus
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSection
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSelection
import dev.chungjungsoo.gptmobile.data.backup.RestoreNotice
import dev.chungjungsoo.gptmobile.data.backup.RestorePhase
import dev.chungjungsoo.gptmobile.data.backup.RestoreProgress
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w320dp-h480dp")
class CompleteBackupDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun restoreContentsUseOneScrollContainerWithoutCrashing() {
        compose.setContent {
            MaterialTheme {
                AlertDialog(
                    onDismissRequest = {},
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            BackupSelectionContent(SettingViewModelV2.BackupUiState(), onSectionChange = { _, _ -> })
                        }
                    },
                    confirmButton = { Text("Restore") }
                )
            }
        }
        compose.onNodeWithText("Settings & tools").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun passwordFieldOnlyExistsWhenEncryptionIsEnabled() {
        compose.setContent {
            MaterialTheme {
                var state by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(SettingViewModelV2.BackupUiState()) }
                CompleteBackupDialog(
                    state = state,
                    backupStatus = BackupStatus(),
                    onBackup = {},
                    onRestore = {},
                    onPasswordProtectionChange = { state = state.copy(passwordProtectionEnabled = it) },
                    onDismiss = {}
                )
            }
        }
        compose.onNodeWithTag("backup_password").assertDoesNotExist()
        compose.onNodeWithTag("backup_encrypt").performScrollTo().performClick()
        compose.onNodeWithTag("backup_password").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("backup_encrypt").performScrollTo().performClick()
        compose.onNodeWithTag("backup_password").assertDoesNotExist()
    }

    @Test
    fun personalDataRevealsRequiredPasswordOnSmallScreens() {
        compose.setContent {
            MaterialTheme {
                var state by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(SettingViewModelV2.BackupUiState()) }
                CompleteBackupDialog(
                    state = state,
                    backupStatus = BackupStatus(),
                    onBackup = {},
                    onRestore = {},
                    onGroupChange = { group, enabled ->
                        state = state.copy(selection = state.selection.toggled(requireNotNull(group), enabled))
                    },
                    onPasswordChange = { state = state.copy(backupPassword = it) },
                    onDismiss = {}
                )
            }
        }
        compose.onNodeWithTag("backup_all").performScrollTo().performClick()
        compose.onNodeWithTag("backup_group_select_HEALTH_DATA").performScrollTo().performClick()
        compose.onNodeWithText("Backup").assertIsNotEnabled()
        compose.onNodeWithTag("backup_password").assertIsDisplayed().performTextInput("test-password")
        compose.onNodeWithText("Backup").assertIsEnabled()
    }

    @Test
    fun largeTextKeepsBackupRestoreAndContentsAccessible() {
        var backups = 0
        var restores = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)
                ) {
                    CompleteBackupDialog(
                        state = SettingViewModelV2.BackupUiState(),
                        backupStatus = BackupStatus(),
                        onBackup = { backups++ },
                        onRestore = { restores++ },
                        onDismiss = {}
                    )
                }
            }
        }

        compose.onNodeWithTag("backup_all").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Cancel").performClick()
        // Restore has its own tab beside Backup.
        compose.onNodeWithText("Restore").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("restore_all").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("backup_all").assertDoesNotExist()

        assertEquals(0, backups)
        assertEquals(0, restores)
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land")
    fun landscapeRestoreHidesActionButtonsWhileWorking() {
        compose.setContent {
            MaterialTheme {
                CompleteBackupDialog(
                    state = SettingViewModelV2.BackupUiState(isBusy = true, isWorking = true),
                    backupStatus = BackupStatus(),
                    onBackup = {},
                    onRestore = {},
                    onDismiss = {}
                )
            }
        }
        compose.onNodeWithTag("backup_all").assertDoesNotExist()
        compose.onNodeWithTag("restore_all").assertDoesNotExist()
    }

    @Test
    fun backupShowsCompletedWritesAndKeepsHideSeparateFromCancel() {
        var cancelled = 0
        var hidden = 0
        compose.setContent {
            MaterialTheme {
                CompleteBackupDialog(
                    state = SettingViewModelV2.BackupUiState(isBusy = true, isWorking = true, bytesWritten = 8192L),
                    backupStatus = BackupStatus(),
                    onBackup = {},
                    onRestore = {},
                    onCancelExport = { cancelled++ },
                    onDismiss = { hidden++ }
                )
            }
        }
        compose.onNodeWithTag("backup_written").assertIsDisplayed()
        compose.onNodeWithTag("backup_cancel").performClick()
        assertEquals(1, cancelled)
        assertEquals(0, hidden)
        compose.onNodeWithTag("backup_hide").performClick()
        assertEquals(1, hidden)
    }

    @Test
    fun restorePopupShowsCurrentTaskAndRealPercentageWithoutExtraActions() {
        compose.setContent {
            MaterialTheme {
                CompleteBackupDialog(
                    state = SettingViewModelV2.BackupUiState(
                        isBusy = true,
                        isWorking = true,
                        isRestoring = true,
                        restoreProgress = RestoreProgress(RestorePhase.EXTRACTING, 128, 256)
                    ),
                    backupStatus = BackupStatus(),
                    onBackup = {},
                    onRestore = {},
                    onDismiss = {}
                )
            }
        }
        compose.onNodeWithTag("restore_progress_panel").assertIsDisplayed()
        compose.onNodeWithText("Extracting files").assertIsDisplayed()
        compose.onNodeWithText("50%").assertIsDisplayed()
        compose.onNodeWithTag("restore_all").assertDoesNotExist()
        compose.onNodeWithTag("backup_all").assertDoesNotExist()
    }

    @Test
    fun replacingMessagesShowsSeparateProgressBeforeTheFirstCopy() {
        var progress by androidx.compose.runtime.mutableStateOf(RestoreProgress(RestorePhase.APPLYING, messagesCleared = 128))
        compose.setContent {
            MaterialTheme { RestoreWorkingContent(progress) }
        }
        compose.onNodeWithTag("restore_replacing_messages").assertIsDisplayed()
        compose.onNodeWithTag("restore_records").assertDoesNotExist()
        compose.onNodeWithTag("restore_percentage").assertDoesNotExist()
        compose.runOnIdle { progress = RestoreProgress(RestorePhase.APPLYING, rowsCopied = 256) }
        compose.onNodeWithTag("restore_replacing_messages").assertDoesNotExist()
        compose.onNodeWithTag("restore_records").assertIsDisplayed()
    }

    @Test
    fun restorePhaseWithoutMeasuredBytesRetainsAnimatedBarWithoutFakePercentage() {
        compose.setContent {
            MaterialTheme {
                RestoreWorkingContent(RestoreProgress(RestorePhase.PREPARING))
            }
        }
        compose.onNodeWithText("Preparing conversations").assertIsDisplayed()
        compose.onNodeWithTag("restore_loading_bar").assertIsDisplayed()
        compose.onNodeWithTag("restore_percentage").assertDoesNotExist()
    }

    @Test
    fun expandedCategoryLetsUserChangeOneSectionWithoutSelectingTheWholeCategory() {
        var changed: CompleteBackupSection? = null
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BackupSelectionContent(SettingViewModelV2.BackupUiState(), onSectionChange = { section, _ -> changed = section })
                }
            }
        }
        compose.onNodeWithTag("backup_section_CREDENTIALS").assertDoesNotExist()
        compose.onNodeWithTag("backup_group_expand_AI_PLATFORMS").performScrollTo().performClick()
        compose.onNodeWithTag("backup_section_CREDENTIALS").performScrollTo().performClick()
        assertEquals(CompleteBackupSection.CREDENTIALS, changed)
        compose.onNodeWithTag("backup_group_expand_AI_PLATFORMS").performScrollTo().performClick()
        compose.onNodeWithTag("backup_section_CREDENTIALS").assertDoesNotExist()
    }

    @Test
    fun onlyPreparationCanBeCancelledAndFinalApplicationStaysVisible() {
        var cancelled = 0
        var phase by androidx.compose.runtime.mutableStateOf(RestorePhase.READING)
        compose.setContent {
            MaterialTheme {
                CompleteBackupDialog(
                    state = SettingViewModelV2.BackupUiState(isBusy = true, isWorking = true, isRestoring = true, restoreProgress = RestoreProgress(phase)),
                    backupStatus = BackupStatus(),
                    onBackup = {},
                    onRestore = {},
                    onDismiss = {},
                    onCancelPreparation = { cancelled++ }
                )
            }
        }
        compose.onNodeWithTag("restore_cancel").performScrollTo().performClick()
        assertEquals(1, cancelled)
        compose.runOnIdle { phase = RestorePhase.WAITING }
        compose.onNodeWithTag("restore_cancel").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { phase = RestorePhase.APPLYING }
        compose.onNodeWithTag("restore_cancel").assertDoesNotExist()
        compose.onNodeWithText("Restoring selected data").assertIsDisplayed()
    }

    @Test
    fun loadingProtectionKeepsCloseAvailable() {
        var closed = false
        compose.setContent {
            MaterialTheme {
                CompleteBackupDialog(
                    state = SettingViewModelV2.BackupUiState(isBusy = true, isLoadingProtection = true),
                    backupStatus = BackupStatus(),
                    onBackup = {},
                    onRestore = {},
                    onDismiss = { closed = true }
                )
            }
        }
        compose.onNodeWithTag("backup_close").performScrollTo().performClick()
        assertEquals(true, closed)
    }

    @Test
    fun inspectionReportsBytesWithoutGuessingTotalAndAllowsCancellation() {
        var cancelled = 0
        compose.setContent {
            MaterialTheme {
                CompleteBackupDialog(
                    state = SettingViewModelV2.BackupUiState(
                        isBusy = true,
                        isInspectingRestore = true,
                        restoreProgress = RestoreProgress(RestorePhase.READING, 512)
                    ),
                    backupStatus = BackupStatus(),
                    onBackup = {},
                    onRestore = {},
                    onDismiss = {},
                    onCancelPreparation = { cancelled++ }
                )
            }
        }
        compose.onNodeWithTag("restore_bytes").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("restore_percentage").assertDoesNotExist()
        compose.onNodeWithTag("restore_inspecting").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("restore_confirm").assertDoesNotExist()
        compose.onNodeWithTag("restore_cancel").performScrollTo().performClick()
        assertEquals(1, cancelled)
    }

    @Test
    fun restoreOnlyKeepsErrorsAndPickerAccessibleWithoutExportSettings() {
        var picked = 0
        compose.setContent {
            MaterialTheme {
                CompleteBackupDialog(
                    state = SettingViewModelV2.BackupUiState(isError = true, message = "Please choose the file again."),
                    backupStatus = BackupStatus(),
                    restoreOnly = true,
                    onBackup = {},
                    onRestore = { picked++ },
                    onDismiss = {}
                )
            }
        }
        compose.onNodeWithText("Please choose the file again.").assertIsDisplayed()
        compose.onNodeWithTag("backup_encrypt").assertDoesNotExist()
        compose.onNodeWithTag("backup_all").assertDoesNotExist()
        compose.onNodeWithTag("restore_all").performScrollTo().performClick()
        assertEquals(1, picked)
    }

    @Test
    fun optionalLegacyPasswordAllowsBlankButRequiredPasswordNeedsUserInputBeforePreview() {
        var state by androidx.compose.runtime.mutableStateOf(SettingViewModelV2.BackupUiState(optionalLegacyPassword = true))
        var previews = 0
        showReview(state = { state }, onPasswordChange = { state = state.copy(legacyPassword = it) }, onPreview = { previews++ })
        compose.onNodeWithTag("restore_password").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("restore_inspect").assertIsEnabled().performClick()
        assertEquals(1, previews)
        compose.runOnIdle {
            state = state.copy(optionalLegacyPassword = false, requiresLegacyPassword = true, backupPassword = "saved-export")
        }
        compose.onNodeWithTag("restore_confirm").assertDoesNotExist()
        compose.onNodeWithTag("restore_inspect").assertIsNotEnabled()
        compose.onNodeWithTag("restore_password").performScrollTo().performTextInput("original-password")
        compose.onNodeWithTag("restore_inspect").assertIsEnabled().performClick()
        assertEquals(2, previews)
    }

    @Test
    fun failedKeyInspectionOffersAnotherKeyOrAnotherBackupWithoutConfirming() {
        var keys = 0
        var backups = 0
        showReview(
            state = { SettingViewModelV2.BackupUiState(requiresRecoveryKey = true, isError = true, message = "Choose the matching key.") },
            onChooseKey = { keys++ },
            onChooseAnother = { backups++ }
        )
        compose.onNodeWithTag("restore_error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("restore_password").assertDoesNotExist()
        compose.onNodeWithTag("restore_confirm").assertDoesNotExist()
        compose.onNodeWithTag("restore_inspect").performClick()
        compose.onNodeWithTag("restore_pick_another").performScrollTo().performClick()
        assertEquals(1, keys)
        assertEquals(1, backups)
    }

    @Test
    fun reviewScopesSectionsAndAllowsSkippingBothLargeFileTypesBeforeConfirmation() {
        val available = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.ATTACHMENTS, CompleteBackupSection.LOCAL_MODELS))
        val preview = BackupRestorePreview(available, 3, 8192, false, true, "a".repeat(64))
        var state by androidx.compose.runtime.mutableStateOf(SettingViewModelV2.BackupUiState(restorePreview = preview, selection = available))
        var confirmed = 0
        showReview(
            state = { state },
            onSectionChange = { section, enabled -> state = state.copy(selection = state.selection.toggled(section, enabled)) },
            onRestore = { confirmed++ }
        )
        compose.onNodeWithTag("restore_skip_large_files").performScrollTo().performClick()
        compose.onNodeWithTag("restore_skip_models").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("restore_skip_attachments").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("backup_group_select_RESEARCH").assertDoesNotExist()
        assertEquals(setOf(CompleteBackupSection.CONVERSATIONS), state.selection.sections)
        compose.onNodeWithTag("restore_confirm").assertIsEnabled().performClick()
        assertEquals(1, confirmed)
        compose.runOnIdle { state = state.copy(selection = CompleteBackupSelection(emptySet())) }
        compose.onNodeWithTag("restore_confirm").assertIsNotEnabled()
    }

    @Test
    fun partsThatStayOnTheDeviceAreNamedOnlyWhileTheirSectionIsSelected() {
        val available = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.STATISTICS))
        val notice = "Benchmark results stay as they are."
        val preview = BackupRestorePreview(available, 1, 150, false, true, "a".repeat(64), notices = listOf(RestoreNotice(CompleteBackupSection.STATISTICS, notice)))
        var state by androidx.compose.runtime.mutableStateOf(SettingViewModelV2.BackupUiState(restorePreview = preview, selection = available))
        showReview(state = { state })
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("restore_confirm").assertIsEnabled()
        compose.runOnIdle { state = state.copy(selection = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS))) }
        compose.onNodeWithTag("restore_notice").assertDoesNotExist()
    }

    @Test
    fun previewSeparatesSkippedChatWarningFromFavouritesOnlyUpdates() {
        val available = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS))
        val preview = BackupRestorePreview(available, 1, 150, true, true, "a".repeat(64), skippedChatCount = 2)
        var state by androidx.compose.runtime.mutableStateOf(SettingViewModelV2.BackupUiState(restorePreview = preview, selection = available))
        showReview(state = { state })
        compose.onNodeWithTag("restore_skipped_chats").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("restore_favourites").assertDoesNotExist()
        compose.runOnIdle { state = state.copy(restorePreview = preview.copy(skippedChatCount = 0, favoritesOnly = true)) }
        compose.onNodeWithTag("restore_favourites").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("restore_skipped_chats").assertDoesNotExist()
        compose.onNodeWithText("Restoring chats replaces", substring = true).assertDoesNotExist()
    }

    private fun showReview(
        state: () -> SettingViewModelV2.BackupUiState,
        onPasswordChange: (String) -> Unit = {},
        onPreview: () -> Unit = {},
        onChooseKey: () -> Unit = {},
        onChooseAnother: () -> Unit = {},
        onSectionChange: (CompleteBackupSection, Boolean) -> Unit = { _, _ -> },
        onRestore: () -> Unit = { error("Restore requires explicit confirmation") }
    ) {
        compose.setContent {
            MaterialTheme {
                RestoreReviewDialog(
                    state = state(),
                    onPasswordChange = onPasswordChange,
                    onChooseKey = onChooseKey,
                    onSectionChange = onSectionChange,
                    onGroupChange = { _, _ -> },
                    onPreview = onPreview,
                    onRestore = onRestore,
                    onCancel = {},
                    onChooseAnother = onChooseAnother
                )
            }
        }
    }

    @Test
    fun committedPageCountAppearsWhileTheDatabaseIsBeingCopied() {
        compose.setContent {
            MaterialTheme {
                RestoreWorkingContent(RestoreProgress(RestorePhase.APPLYING, rowsCopied = 128L))
            }
        }
        compose.onNodeWithTag("restore_records").assertIsDisplayed()
        compose.onNodeWithText("128 records copied").assertIsDisplayed()
        compose.onNodeWithTag("restore_percentage").assertDoesNotExist()
    }
}
