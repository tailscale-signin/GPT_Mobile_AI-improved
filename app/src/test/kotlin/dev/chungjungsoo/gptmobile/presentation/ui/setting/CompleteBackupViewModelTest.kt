package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.net.Uri
import dev.chungjungsoo.gptmobile.data.backup.BackupProtection
import dev.chungjungsoo.gptmobile.data.backup.BackupRestorePreview
import dev.chungjungsoo.gptmobile.data.backup.BackupRestoreResult
import dev.chungjungsoo.gptmobile.data.backup.BackupStatus
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupManager
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSection
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSelection
import dev.chungjungsoo.gptmobile.data.backup.RestorePhase
import dev.chungjungsoo.gptmobile.data.backup.RestoreRequirement
import dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CompleteBackupViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val manager = mockk<CompleteBackupManager>(relaxed = true)
    private lateinit var viewModel: SettingViewModelV2
    private val preview = BackupRestorePreview(CompleteBackupSelection.ALL, 1, 100L, false, false, "a".repeat(64))

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        val settings = mockk<SettingRepository>(relaxed = true)
        every { settings.observePlatformV2s() } returns flowOf(emptyList())
        every { settings.observeDebugMode() } returns flowOf(false)
        every { settings.observeProviderConnections() } returns flowOf(emptyList())
        every { settings.observeLocalRuntimeBackend() } returns flowOf(LocalRuntimeBackend.DEFAULT)
        every { settings.observeFeatureSettings() } returns flowOf(dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings())
        coEvery { settings.getLocalRuntimeBackend() } returns LocalRuntimeBackend.DEFAULT
        coEvery { manager.getBackupStatus() } returns BackupStatus()
        coEvery { manager.savedProtection() } returns BackupProtection()
        coEvery { manager.savedSelection() } returns CompleteBackupSelection.ALL
        coEvery { manager.restoreRequirement(any()) } returns RestoreRequirement.NONE
        coEvery { manager.previewRestore(any(), any(), any()) } returns preview
        viewModel = SettingViewModelV2(settings, manager, dev.chungjungsoo.gptmobile.data.localruntime.FakeLocalRuntime())
        dispatcher.scheduler.advanceUntilIdle()
    }

    @After
    fun cleanup() {
        Dispatchers.resetMain()
    }

    @Test
    fun pickerCancellationUnlocksActionsAndNeverRunsBackup() = runTest(dispatcher) {
        viewModel.clearBackupSections()
        viewModel.updateBackupSection(CompleteBackupSection.CONVERSATIONS, true)
        assertTrue(viewModel.prepareBackupPicker(restoring = false))
        assertFalse(viewModel.prepareBackupPicker(restoring = true))
        viewModel.backupDestinationSelected(null)
        assertTrue(viewModel.backupUi.value.canBackup)
        coVerify(exactly = 0) { manager.backup(any()) }
    }

    @Test
    fun unencryptedBackupDoesNotRequireRecoveryKeyAndRestoreUsesSameManager() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        // ALL includes sensitive sections and must never take the plaintext path.
        val selection = CompleteBackupSelection(setOf(CompleteBackupSection.SETTINGS))
        viewModel.clearBackupSections()
        viewModel.updateBackupSection(CompleteBackupSection.SETTINGS, true)
        assertEquals(selection, viewModel.backupUi.value.selection)
        assertFalse(selection.requiresEncryption)
        coEvery { manager.backup(uri, selection, null, encrypt = false) } returns BackupRestoreResult(true, "Saved")
        coEvery { manager.restoreReviewedWithProgress(uri, null, CompleteBackupSelection.ALL.forExport(), null, preview, any()) } returns BackupRestoreResult(true, "Restored")

        assertTrue(viewModel.prepareBackupPicker(restoring = false))
        viewModel.backupDestinationSelected(uri)
        advanceUntilIdle()
        assertFalse(viewModel.backupUi.value.isWorking)
        coVerify(exactly = 1) { manager.backup(uri, selection, null, encrypt = false) }
        assertEquals("Saved", viewModel.backupUi.value.message)

        viewModel.selectAllBackupSections()
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        assertEquals(uri, viewModel.backupUi.value.restoreUri)
        assertFalse(viewModel.backupUi.value.requiresLegacyPassword)

        viewModel.confirmRestore()
        advanceUntilIdle()
        coVerify(exactly = 1) { manager.restoreReviewedWithProgress(uri, null, CompleteBackupSelection.ALL.forExport(), null, preview, any()) }
        assertFalse(viewModel.backupUi.value.isBusy)
        assertEquals("Restored", viewModel.backupUi.value.message)
    }

    @Test
    fun healthBackupRequiresPasswordBeforePickingDestination() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        viewModel.clearBackupSections()
        viewModel.updateBackupSection(CompleteBackupSection.HEALTH_DATA, true)
        assertTrue(viewModel.backupUi.value.encryptBackup)
        assertFalse(viewModel.prepareBackupPicker(restoring = false))
        viewModel.updateBackupPassword("        ")
        assertFalse(viewModel.prepareBackupPicker(restoring = false))
        viewModel.backupDestinationSelected(uri)
        advanceUntilIdle()
        coVerify(exactly = 0) { manager.backup(any(), any(), any(), any(), any()) }
        assertFalse(viewModel.backupUi.value.isBusy)
        viewModel.updateBackupPassword("health-password")
        assertTrue(viewModel.prepareBackupPicker(restoring = false))
    }

    @Test
    fun olderRecoveryKeyBackupStillRequiresTheMatchingKeyBeforePreviewAndConfirmation() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        val key = mockk<Uri>()
        coEvery { manager.restoreRequirement(uri) } returns RestoreRequirement.RECOVERY_KEY
        coEvery { manager.restoreReviewedWithProgress(uri, null, CompleteBackupSelection.ALL.forExport(), key, preview, any()) } returns BackupRestoreResult(true, "Restored")
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        assertTrue(viewModel.backupUi.value.requiresRecoveryKey)
        viewModel.restoreRecoveryKeySelected(null)
        viewModel.confirmRestore()
        coVerify(exactly = 0) { manager.previewRestore(any(), any(), any()) }
        coVerify(exactly = 0) { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) }
        viewModel.restoreRecoveryKeySelected(key)
        advanceUntilIdle()
        coVerify(exactly = 1) { manager.previewRestore(uri, null, key) }
        viewModel.confirmRestore()
        advanceUntilIdle()
        coVerify(exactly = 1) { manager.restoreReviewedWithProgress(uri, null, CompleteBackupSelection.ALL.forExport(), key, preview, any()) }
        assertFalse(viewModel.backupUi.value.isBusy)
    }

    @Test
    fun healthBackupWithPasswordDoesNotRequireRecoveryKey() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        val selection = CompleteBackupSelection(setOf(CompleteBackupSection.HEALTH_DATA))
        viewModel.clearBackupSections()
        viewModel.updateBackupSection(CompleteBackupSection.HEALTH_DATA, true)
        viewModel.updateBackupPasswordProtection(true)
        viewModel.updateBackupPassword("health-password")
        advanceUntilIdle()
        coEvery { manager.backup(uri, selection, "health-password", encrypt = true) } returns BackupRestoreResult(true, "Health saved")

        assertTrue(viewModel.prepareBackupPicker(restoring = false))
        viewModel.backupDestinationSelected(uri)
        advanceUntilIdle()
        coVerify(exactly = 1) { manager.backup(uri, selection, "health-password", encrypt = true) }
        assertFalse(viewModel.backupUi.value.isWorking)
        assertFalse(viewModel.backupUi.value.isBusy)
        assertEquals("Health saved", viewModel.backupUi.value.message)
    }

    @Test
    fun sensitiveSectionsNeverFallBackToUnencryptedBackup() = runTest(dispatcher) {
        val destination = mockk<Uri>()
        viewModel.selectAllBackupSections()
        assertFalse(viewModel.prepareBackupPicker(restoring = false))
        viewModel.backupDestinationSelected(destination)
        advanceUntilIdle()
        assertTrue(viewModel.backupUi.value.isError)
        assertFalse(viewModel.backupUi.value.isBusy)
        coVerify(exactly = 0) { manager.backup(any(), any(), any(), any(), any()) }
    }

    @Test
    fun savedExportPasswordSurvivesToggleAndDialogReopeningButNeverUnlocksRestore() = runTest(dispatcher) {
        coEvery { manager.savedProtection() } returns BackupProtection(true, "saved-password")
        viewModel.openBackupRestoreDialog()
        advanceUntilIdle()
        assertEquals("saved-password", viewModel.backupUi.value.backupPassword)
        viewModel.updateBackupPasswordProtection(false)
        advanceUntilIdle()
        assertEquals("saved-password", viewModel.backupUi.value.backupPassword)
        coVerify { manager.saveProtection(BackupProtection(false, "saved-password")) }
        viewModel.closeBackupRestoreDialog()
        assertEquals("saved-password", viewModel.backupUi.value.backupPassword)
        viewModel.openBackupRestoreDialog()
        advanceUntilIdle()
        val uri = mockk<Uri>()
        coEvery { manager.restoreRequirement(uri) } returns RestoreRequirement.PASSWORD
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        assertEquals("", viewModel.backupUi.value.legacyPassword)
        assertTrue(viewModel.backupUi.value.requiresLegacyPassword)
        viewModel.inspectRestore()
        viewModel.confirmRestore()
        advanceUntilIdle()
        coVerify(exactly = 0) { manager.previewRestore(any(), any(), any()) }
        coVerify(exactly = 0) { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) }
        viewModel.updateLegacyBackupPassword("wrong-password")
        coEvery { manager.previewRestore(uri, "wrong-password", null) } throws IllegalArgumentException("Wrong password")
        viewModel.inspectRestore()
        advanceUntilIdle()
        assertTrue(viewModel.backupUi.value.isError)
        assertFalse(viewModel.backupUi.value.isBusy)
        assertEquals("", viewModel.backupUi.value.legacyPassword)
        viewModel.updateLegacyBackupPassword("saved-password")
        viewModel.inspectRestore()
        advanceUntilIdle()
        assertEquals(preview, viewModel.backupUi.value.restorePreview)
        viewModel.cancelBackupPicker()
        assertEquals("", viewModel.backupUi.value.legacyPassword)
        assertEquals(null, viewModel.backupUi.value.restorePreview)
    }

    @Test
    fun encryptedBackupUsesSavedPasswordAndInvalidPasswordCannotOpenPicker() = runTest(dispatcher) {
        viewModel.updateBackupPasswordProtection(true)
        assertFalse(viewModel.prepareBackupPicker(restoring = false))
        viewModel.updateBackupPassword("new-password")
        advanceUntilIdle()
        val uri = mockk<Uri>()
        coEvery { manager.backup(uri, CompleteBackupSelection.ALL.forExport(), "new-password", encrypt = true) } returns BackupRestoreResult(true, "Saved")
        assertTrue(viewModel.prepareBackupPicker(restoring = false))
        viewModel.backupDestinationSelected(uri)
        advanceUntilIdle()
        coVerify { manager.saveProtection(BackupProtection(true, "new-password")) }
        coVerify { manager.backup(uri, CompleteBackupSelection.ALL.forExport(), "new-password", encrypt = true) }
        assertFalse(viewModel.backupUi.value.isBusy)
    }

    @Test
    fun restoreShowsOpeningTaskAndResetsProgressOnCompletion() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        coEvery { manager.restoreReviewedWithProgress(uri, null, CompleteBackupSelection.ALL.forExport(), null, preview, any()) } returns BackupRestoreResult(true, "Restored")

        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        assertEquals(uri, viewModel.backupUi.value.restoreUri)
        viewModel.confirmRestore()

        val during = viewModel.backupUi.value
        assertTrue(during.isBusy)
        assertTrue(during.isRestoring)
        assertEquals(RestorePhase.READING, during.restoreProgress?.phase)
        assertEquals(null, during.restoreProgress?.fraction)

        advanceUntilIdle()
        coVerify(exactly = 1) { manager.restoreReviewedWithProgress(uri, null, CompleteBackupSelection.ALL.forExport(), null, preview, any()) }
        assertFalse(viewModel.backupUi.value.isWorking)
        assertFalse(viewModel.backupUi.value.isRestoring)
        assertEquals(null, viewModel.backupUi.value.restoreProgress)
        assertEquals("Restored", viewModel.backupUi.value.message)
    }

    @Test
    fun legacyEncryptedRestorePromptsOnlyAfterFileInspection() = runTest(dispatcher) {
        viewModel.selectAllBackupSections()
        val uri = mockk<Uri>()
        coEvery { manager.restoreRequirement(uri) } returns RestoreRequirement.PASSWORD
        coEvery { manager.restoreReviewedWithProgress(uri, "legacy-pass", CompleteBackupSelection.ALL.forExport(), null, preview, any()) } returns BackupRestoreResult(true, "Legacy restored")

        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()

        assertTrue(viewModel.backupUi.value.requiresLegacyPassword)
        viewModel.confirmRestore()
        assertTrue(viewModel.backupUi.value.isError)

        viewModel.updateLegacyBackupPassword("legacy-pass")
        viewModel.inspectRestore()
        advanceUntilIdle()
        viewModel.confirmRestore()
        advanceUntilIdle()

        coVerify(exactly = 1) { manager.restoreReviewedWithProgress(uri, "legacy-pass", CompleteBackupSelection.ALL.forExport(), null, preview, any()) }
        assertEquals("Legacy restored", viewModel.backupUi.value.message)
    }

    @Test
    fun failedPreviewNeverAllowsRestorationAndShowsAnActionableError() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        coEvery { manager.previewRestore(uri, null, null) } throws IllegalArgumentException("This backup requires a newer app version.")
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        assertEquals(null, viewModel.backupUi.value.restorePreview)
        assertTrue(viewModel.backupUi.value.isError)
        assertFalse(viewModel.backupUi.value.isBusy)
        viewModel.confirmRestore()
        advanceUntilIdle()
        coVerify(exactly = 0) { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun cancellingDuringPreviewDoesNotResurrectTheSelectedFileOrAuthorizeRestore() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        val result = CompletableDeferred<BackupRestorePreview>()
        coEvery { manager.previewRestore(uri, null, null) } coAnswers { result.await() }
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        viewModel.restoreSourceSelected(uri)
        runCurrent()
        assertTrue(viewModel.backupUi.value.isInspectingRestore)
        viewModel.cancelBackupPicker()
        result.complete(preview)
        advanceUntilIdle()
        assertEquals(null, viewModel.backupUi.value.restoreUri)
        assertEquals(null, viewModel.backupUi.value.restorePreview)
        assertFalse(viewModel.backupUi.value.isBusy)
        coVerify(exactly = 0) { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun selectingOnlyMissingSectionsCannotReportSuccessfulRestore() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        coEvery { manager.previewRestore(uri, null, null) } returns preview.copy(available = CompleteBackupSelection(setOf(CompleteBackupSection.SETTINGS)))
        viewModel.clearBackupSections()
        viewModel.updateBackupSection(CompleteBackupSection.CONVERSATIONS, true)
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        viewModel.confirmRestore()
        assertTrue(viewModel.backupUi.value.isError)
        coVerify(exactly = 0) { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun stalledHeaderTimesOutAndAnotherFileCanBeSelected() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        val header = CompletableDeferred<RestoreRequirement>()
        coEvery { manager.restoreRequirement(uri) } coAnswers { header.await() }
        viewModel.restoreSourceSelected(uri)
        runCurrent()
        assertTrue(viewModel.backupUi.value.isInspectingRestore)
        assertEquals(uri, viewModel.backupUi.value.restoreUri)
        advanceUntilIdle()
        assertFalse(viewModel.backupUi.value.isBusy)
        assertTrue(viewModel.backupUi.value.isError)
        assertEquals(null, viewModel.backupUi.value.restoreUri)
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        header.complete(RestoreRequirement.NONE)
        advanceUntilIdle()
        coVerify(exactly = 0) { manager.previewRestore(any(), any(), any()) }
    }

    @Test
    fun cancellationBeforeApplyingReleasesTheScreenAndInvalidatesLateResults() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        val result = CompletableDeferred<BackupRestoreResult>()
        coEvery { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) } coAnswers { result.await() }
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        viewModel.confirmRestore()
        runCurrent()
        assertTrue(viewModel.backupUi.value.canCancelRestore)
        viewModel.cancelRestorePreparation()
        assertFalse(viewModel.backupUi.value.isWorking)
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        result.complete(BackupRestoreResult(true, "Stale result"))
        advanceUntilIdle()
        assertTrue(viewModel.backupUi.value.isBusy)
        assertEquals(null, viewModel.backupUi.value.message)
    }

    @Test
    fun oldSelectAllDoesNotReintroduceLocalFilesAndOlderMediaIsRestoreOnly() = runTest(dispatcher) {
        assertEquals(CompleteBackupSelection.ALL.forExport(), viewModel.backupUi.value.selection)
        viewModel.selectAllBackupSections()
        assertFalse(viewModel.backupUi.value.selection.includes(CompleteBackupSection.ATTACHMENTS))
        assertFalse(viewModel.backupUi.value.selection.includes(CompleteBackupSection.LOCAL_MODELS))
        viewModel.restoreSourceSelected(mockk<Uri>())
        advanceUntilIdle()
        viewModel.updateBackupSection(CompleteBackupSection.ATTACHMENTS, true)
        assertTrue(viewModel.backupUi.value.selection.includes(CompleteBackupSection.ATTACHMENTS))
        viewModel.cancelBackupPicker()
        assertFalse(viewModel.backupUi.value.selection.includes(CompleteBackupSection.ATTACHMENTS))
    }

    @Test
    fun cancelledProviderCannotBlockReopeningOrReplaceNewerProtection() = runTest(dispatcher) {
        val stalled = CompletableDeferred<BackupRestoreResult>()
        coEvery { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) } coAnswers {
            withContext(NonCancellable) { stalled.await() }
        }
        viewModel.openBackupRestoreDialog()
        runCurrent()
        viewModel.restoreSourceSelected(mockk<Uri>())
        runCurrent()
        viewModel.confirmRestore()
        runCurrent()
        viewModel.cancelRestorePreparation()
        viewModel.closeBackupRestoreDialog()
        coEvery { manager.savedProtection() } returns BackupProtection(true, "newer-password")
        viewModel.openBackupRestoreDialog()
        runCurrent()
        try {
            assertTrue(viewModel.dialogState.value.isBackupRestoreDialogOpen)
            assertFalse(viewModel.backupUi.value.isBusy)
            assertEquals("newer-password", viewModel.backupUi.value.backupPassword)
            viewModel.updateBackupPassword("changed-password")
        } finally {
            stalled.complete(BackupRestoreResult(true, "Stale result"))
            advanceUntilIdle()
        }
        assertEquals("changed-password", viewModel.backupUi.value.backupPassword)
    }

    @Test
    fun closingWhileLoadingProtectionUnlocksUiAndRejectsStaleInput() = runTest(dispatcher) {
        val pending = CompletableDeferred<BackupProtection>()
        coEvery { manager.savedProtection() } coAnswers { withContext(NonCancellable) { pending.await() } }
        viewModel.openBackupRestoreDialog()
        runCurrent()
        assertTrue(viewModel.backupUi.value.isLoadingProtection)
        viewModel.closeBackupRestoreDialog()
        assertFalse(viewModel.dialogState.value.isBackupRestoreDialogOpen)
        assertFalse(viewModel.backupUi.value.isBusy)
        pending.complete(BackupProtection(true, "stale-password"))
        advanceUntilIdle()
        assertEquals("", viewModel.backupUi.value.backupPassword)
    }
}
