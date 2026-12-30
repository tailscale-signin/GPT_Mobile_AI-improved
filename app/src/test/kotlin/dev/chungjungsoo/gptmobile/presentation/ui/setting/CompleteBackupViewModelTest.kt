package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.net.Uri
import dev.chungjungsoo.gptmobile.data.backup.BackupFailure
import dev.chungjungsoo.gptmobile.data.backup.BackupProtection
import dev.chungjungsoo.gptmobile.data.backup.BackupRestorePreview
import dev.chungjungsoo.gptmobile.data.backup.BackupRestoreResult
import dev.chungjungsoo.gptmobile.data.backup.BackupStatus
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupManager
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSection
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSelection
import dev.chungjungsoo.gptmobile.data.backup.RestorePhase
import dev.chungjungsoo.gptmobile.data.backup.RestoreProgress
import dev.chungjungsoo.gptmobile.data.backup.RestoreRequirement
import dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
        coEvery { manager.previewRestore(any(), any(), any(), any()) } returns preview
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
        coVerify(exactly = 0) { manager.backup(any(), any(), any(), any(), any(), any()) }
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
        coEvery { manager.backup(uri, selection, null, encrypt = false, onBytesWritten = any()) } returns BackupRestoreResult(true, "Saved")
        coEvery { manager.restoreReviewedWithProgress(uri, null, CompleteBackupSelection.ALL.forExport(), null, preview, any()) } returns BackupRestoreResult(true, "Restored")

        assertTrue(viewModel.prepareBackupPicker(restoring = false))
        viewModel.backupDestinationSelected(uri)
        advanceUntilIdle()
        assertFalse(viewModel.backupUi.value.isWorking)
        coVerify(exactly = 1) { manager.backup(uri, selection, null, encrypt = false, onBytesWritten = any()) }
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
    fun personalDataTimeoutBeforeFirstWriteAllowsEncryptedRetry() = runTest(dispatcher) {
        val first = mockk<Uri>()
        val second = mockk<Uri>()
        viewModel.clearBackupSections()
        viewModel.updateBackupGroup(dev.chungjungsoo.gptmobile.data.backup.CompleteBackupGroup.HEALTH_DATA, true)
        viewModel.updateBackupPassword("test-password")
        coEvery { manager.backup(first, any(), any(), any(), any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        coEvery { manager.backup(second, any(), "test-password", any(), true, any()) } returns BackupRestoreResult(true, "Saved")
        assertTrue(viewModel.prepareBackupPicker(restoring = false))
        viewModel.backupDestinationSelected(first)
        advanceTimeBy(180_001L)
        assertTrue(viewModel.backupUi.value.isError)
        assertTrue(viewModel.backupUi.value.message.orEmpty().contains("preparation"))
        assertTrue(viewModel.backupUi.value.canBackup)
        assertTrue(viewModel.prepareBackupPicker(restoring = false))
        viewModel.backupDestinationSelected(second)
        advanceUntilIdle()
        assertEquals("Saved", viewModel.backupUi.value.message)
    }

    @Test
    fun stalledDestinationReleasesActionsAndLateSuccessCannotReplaceANewOperation() = runTest(dispatcher) {
        val stale = CompletableDeferred<BackupRestoreResult>()
        val first = mockk<Uri>()
        val second = mockk<Uri>()
        viewModel.clearBackupSections()
        viewModel.updateBackupSection(CompleteBackupSection.SETTINGS, true)
        coEvery { manager.backup(first, any(), any(), any(), any(), any()) } coAnswers {
            val progress = arg<(Long) -> Unit>(5)
            progress(0L)
            kotlinx.coroutines.delay(150_000L)
            progress(8192L)
            withContext(NonCancellable) { stale.await() }
        }
        coEvery { manager.backup(second, any(), any(), any(), any(), any()) } returns BackupRestoreResult(true, "Saved locally")
        viewModel.backupDestinationSelected(first)
        advanceTimeBy(190_000L)
        assertTrue(viewModel.backupUi.value.isWorking)
        assertEquals(8192L, viewModel.backupUi.value.bytesWritten)
        advanceTimeBy(150_000L)
        assertTrue(viewModel.backupUi.value.canBackup)
        assertTrue(viewModel.backupUi.value.isError)
        viewModel.backupDestinationSelected(second)
        runCurrent()
        stale.complete(BackupRestoreResult(true, "Old destination"))
        advanceUntilIdle()
        assertEquals("Saved locally", viewModel.backupUi.value.message)
        assertEquals(null, viewModel.backupUi.value.bytesWritten)
    }

    @Test
    fun cancellingAnExportAllowsAnotherRestoreImmediately() = runTest(dispatcher) {
        viewModel.clearBackupSections()
        viewModel.updateBackupSection(CompleteBackupSection.CONVERSATIONS, true)
        coEvery { manager.backup(any(), any(), any(), any(), any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        viewModel.backupDestinationSelected(mockk<Uri>())
        runCurrent()
        assertTrue(viewModel.backupUi.value.isWorking)
        viewModel.cancelExport()
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        viewModel.restoreSourceSelected(mockk<Uri>())
        advanceUntilIdle()
        assertEquals(preview, viewModel.backupUi.value.restorePreview)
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
        coVerify(exactly = 0) { manager.backup(any(), any(), any(), any(), any(), any()) }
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
        coVerify(exactly = 0) { manager.previewRestore(any(), any(), any(), any()) }
        coVerify(exactly = 0) { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) }
        viewModel.restoreRecoveryKeySelected(key)
        advanceUntilIdle()
        coVerify(exactly = 1) { manager.previewRestore(uri, null, key, any()) }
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
        coEvery { manager.backup(uri, selection, "health-password", encrypt = true, onBytesWritten = any()) } returns BackupRestoreResult(true, "Health saved")

        assertTrue(viewModel.prepareBackupPicker(restoring = false))
        viewModel.backupDestinationSelected(uri)
        advanceUntilIdle()
        coVerify(exactly = 1) { manager.backup(uri, selection, "health-password", encrypt = true, onBytesWritten = any()) }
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
        coVerify(exactly = 0) { manager.backup(any(), any(), any(), any(), any(), any()) }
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
        coVerify(exactly = 0) { manager.previewRestore(any(), any(), any(), any()) }
        coVerify(exactly = 0) { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) }
        viewModel.updateLegacyBackupPassword("wrong-password")
        coEvery { manager.previewRestore(uri, "wrong-password", null, any()) } throws IllegalArgumentException("Wrong password")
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
        coEvery { manager.backup(uri, CompleteBackupSelection.ALL.forExport(), "new-password", encrypt = true, onBytesWritten = any()) } returns BackupRestoreResult(true, "Saved")
        assertTrue(viewModel.prepareBackupPicker(restoring = false))
        viewModel.backupDestinationSelected(uri)
        advanceUntilIdle()
        coVerify { manager.saveProtection(BackupProtection(true, "new-password")) }
        coVerify { manager.backup(uri, CompleteBackupSelection.ALL.forExport(), "new-password", encrypt = true, onBytesWritten = any()) }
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
        coEvery { manager.previewRestore(uri, null, null, any()) } throws IllegalArgumentException("This backup requires a newer app version.")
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
        coEvery { manager.previewRestore(uri, null, null, any()) } coAnswers { result.await() }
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
        coEvery { manager.previewRestore(uri, null, null, any()) } returns preview.copy(available = CompleteBackupSelection(setOf(CompleteBackupSection.SETTINGS)))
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
        coVerify(exactly = 0) { manager.previewRestore(any(), any(), any(), any()) }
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
    fun slowSavedPasswordDoesNotBlockSelectingABackupOrDisableEncryption() = runTest(dispatcher) {
        val pending = CompletableDeferred<BackupProtection>()
        coEvery { manager.savedProtection() } coAnswers { withContext(NonCancellable) { pending.await() } }
        viewModel.openBackupRestoreDialog()
        advanceTimeBy(15_001L)
        val state = viewModel.backupUi.value
        assertFalse(state.isBusy)
        assertFalse(state.isLoadingProtection)
        assertTrue(state.passwordProtectionEnabled)
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        pending.complete(BackupProtection(false, "stale"))
        runCurrent()
        assertEquals("", viewModel.backupUi.value.backupPassword)
        assertTrue(viewModel.backupUi.value.isBusy)
        viewModel.cancelBackupPicker()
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

    @Test
    fun firstGenerationBackupAcceptsNoPasswordOrTheOriginalShortPassword() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        coEvery { manager.restoreRequirement(uri) } returns RestoreRequirement.OPTIONAL_PASSWORD
        coEvery { manager.previewRestore(uri, null, null, any()) } throws IllegalStateException("Check the original password.")
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        assertTrue(viewModel.backupUi.value.optionalLegacyPassword)
        assertFalse(viewModel.backupUi.value.requiresLegacyPassword)
        coVerify(exactly = 0) { manager.previewRestore(any(), any(), any(), any()) }
        viewModel.inspectRestore()
        advanceUntilIdle()
        assertTrue(viewModel.backupUi.value.isError)
        viewModel.updateLegacyBackupPassword("old")
        viewModel.inspectRestore()
        advanceUntilIdle()
        coVerify(exactly = 1) { manager.previewRestore(uri, "old", null, any()) }
        assertEquals(preview, viewModel.backupUi.value.restorePreview)
        coVerify(exactly = 0) { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun restoreGroupsAffectOnlyAvailableSectionsAndNeverChangeExportSettings() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        val export = viewModel.backupUi.value.selection
        val contents = CompleteBackupSelection(setOf(CompleteBackupSection.CONVERSATIONS, CompleteBackupSection.ATTACHMENTS))
        coEvery { manager.previewRestore(uri, null, null, any()) } returns preview.copy(available = contents)
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        assertEquals(setOf(CompleteBackupSection.CONVERSATIONS), viewModel.backupUi.value.selection.sections)
        viewModel.clearBackupSections()
        viewModel.updateBackupGroup(dev.chungjungsoo.gptmobile.data.backup.CompleteBackupGroup.CONVERSATIONS, true)
        assertEquals(contents, viewModel.backupUi.value.selection)
        viewModel.cancelBackupPicker()
        advanceUntilIdle()
        assertEquals(export, viewModel.backupUi.value.selection)
        coVerify(exactly = 0) { manager.saveSelection(any()) }
    }

    @Test
    fun inspectionContinuesWhileProgressAdvancesAndOnlyTimesOutWhenIdle() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        coEvery { manager.previewRestore(uri, null, null, any()) } coAnswers {
            val report = arg<(RestoreProgress) -> Unit>(3)
            repeat(4) {
                kotlinx.coroutines.delay(75_000L)
                report(RestoreProgress(RestorePhase.DECRYPTING, (it + 1L) * 10L, 100L))
            }
            kotlinx.coroutines.awaitCancellation()
        }
        viewModel.restoreSourceSelected(uri)
        advanceTimeBy(305_000L)
        assertEquals(40L, viewModel.backupUi.value.restoreProgress?.completedBytes)
        assertTrue(viewModel.backupUi.value.isInspectingRestore)
        advanceUntilIdle()
        assertFalse(viewModel.backupUi.value.isBusy)
        assertTrue(viewModel.backupUi.value.isError)
        assertEquals(null, viewModel.backupUi.value.restoreUri)
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
    }

    @Test
    fun checkingALargeBackupOnThisDeviceIsNotMistakenForAStoppedProvider() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        coEvery { manager.previewRestore(uri, null, null, any()) } coAnswers {
            arg<(RestoreProgress) -> Unit>(3)(RestoreProgress(RestorePhase.VERIFYING))
            kotlinx.coroutines.awaitCancellation()
        }
        viewModel.restoreSourceSelected(uri)
        advanceTimeBy(600_000L)
        assertTrue(viewModel.backupUi.value.isInspectingRestore)
        advanceUntilIdle()
        assertFalse(viewModel.backupUi.value.isBusy)
        assertEquals("This device needed too long to check the backup. Close other apps and try again.", viewModel.backupUi.value.message)
    }

    @Test
    fun aFailedStepIsShownWithDebugModeOff() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        coEvery { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) } returns
            BackupRestoreResult(false, "The saved database could not be opened or upgraded.", failure = BackupFailure.DATABASE, failedAt = RestorePhase.PREPARING)
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        viewModel.confirmRestore()
        advanceUntilIdle()
        assertTrue(viewModel.backupUi.value.isError)
        assertEquals("The saved database could not be opened or upgraded.\nStopped at: Preparing conversations (database).", viewModel.backupUi.value.message)
    }

    @Test
    fun interruptedHeaderAndPreviewReleaseThePickerForRetry() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        coEvery { manager.restoreRequirement(uri) } throws CancellationException("Interrupted open")
        viewModel.restoreSourceSelected(uri)
        runCurrent()
        assertFalse(viewModel.backupUi.value.isBusy)
        assertFalse(viewModel.backupUi.value.isInspectingRestore)
        assertTrue(viewModel.backupUi.value.isError)
        assertEquals(null, viewModel.backupUi.value.restoreUri)
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        coEvery { manager.restoreRequirement(uri) } returns RestoreRequirement.NONE
        coEvery { manager.previewRestore(uri, null, null, any()) } throws CancellationException("Interrupted preview")
        viewModel.restoreSourceSelected(uri)
        runCurrent()
        assertFalse(viewModel.backupUi.value.isBusy)
        assertFalse(viewModel.backupUi.value.isInspectingRestore)
        assertTrue(viewModel.backupUi.value.isError)
        assertEquals(null, viewModel.backupUi.value.restoreProgress)
        assertEquals(null, viewModel.backupUi.value.restorePreview)
        assertTrue(viewModel.prepareBackupPicker(restoring = true))
        coVerify(exactly = 0) { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun commitDoesNotWaitForProtectionAndRecreatedHostConsumesTheResultOnce() = runTest(dispatcher) {
        viewModel.openBackupRestoreDialog()
        runCurrent()
        val uri = mockk<Uri>()
        val result = BackupRestoreResult(true, "Restored conversations. Statistics were skipped.")
        coEvery { manager.savedProtection() } coAnswers { kotlinx.coroutines.awaitCancellation() }
        coEvery { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) } coAnswers {
            arg<(RestoreProgress) -> Unit>(5)(RestoreProgress(RestorePhase.FINALIZING))
            result
        }
        viewModel.restoreSourceSelected(uri)
        runCurrent()
        viewModel.confirmRestore()
        runCurrent()
        assertFalse(viewModel.backupUi.value.isBusy)
        assertFalse(viewModel.backupUi.value.isWorking)
        assertEquals(result.message, viewModel.backupUi.value.message)
        coVerify(exactly = 1) { manager.savedProtection() }
        // No collector existed during the commit. A replacement host must see the full
        // result, including warnings, even if the previous collector disappeared.
        assertEquals(result, viewModel.restoreCompleted.first())
        assertEquals(result, viewModel.restoreCompleted.first())
        assertTrue(viewModel.consumeRestoreCompletion(result))
        assertFalse(viewModel.consumeRestoreCompletion(result))
        assertEquals(null, viewModel.restoreCompleted.first())
    }

    @Test
    fun debugOffShowsQuietWritesUntilRealProgressAndStillWaitsForCommit() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        val completed = CompletableDeferred<BackupRestoreResult>()
        lateinit var report: (RestoreProgress) -> Unit
        coEvery { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) } coAnswers {
            report = arg<(RestoreProgress) -> Unit>(5)
            report(RestoreProgress(RestorePhase.APPLYING, messagesCleared = 128))
            completed.await()
        }
        viewModel.restoreSourceSelected(uri)
        runCurrent()
        viewModel.confirmRestore()
        runCurrent()
        assertFalse(viewModel.debugMode.value)
        assertFalse(viewModel.backupUi.value.restoreQuiet)
        advanceTimeBy(15_001L)
        assertTrue(viewModel.backupUi.value.restoreQuiet)
        assertFalse(viewModel.backupUi.value.canCancelRestore)
        report(RestoreProgress(RestorePhase.APPLYING, messagesCleared = 128))
        assertTrue(viewModel.backupUi.value.restoreQuiet)
        report(RestoreProgress(RestorePhase.APPLYING, rowsCopied = 128))
        runCurrent()
        assertFalse(viewModel.backupUi.value.restoreQuiet)
        assertEquals(null, viewModel.restoreCompleted.value)
        advanceTimeBy(15_001L)
        assertTrue(viewModel.backupUi.value.restoreQuiet)
        val result = BackupRestoreResult(true, "Restored")
        completed.complete(result)
        advanceUntilIdle()
        assertFalse(viewModel.backupUi.value.restoreQuiet)
        assertFalse(viewModel.backupUi.value.isBusy)
        assertEquals(result, viewModel.restoreCompleted.value)
    }

    @Test
    fun confirmedRestoreTimesOutOnlyBeforeTheLiveTransaction() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        coEvery { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) } coAnswers {
            kotlinx.coroutines.awaitCancellation()
        }
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        viewModel.confirmRestore()
        advanceUntilIdle()
        assertTrue(viewModel.backupUi.value.isError)
        assertFalse(viewModel.backupUi.value.isBusy)
        val completed = CompletableDeferred<BackupRestoreResult>()
        coEvery { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) } coAnswers {
            arg<(RestoreProgress) -> Unit>(5)(RestoreProgress(RestorePhase.APPLYING))
            completed.await()
        }
        viewModel.restoreSourceSelected(uri)
        advanceUntilIdle()
        viewModel.confirmRestore()
        advanceTimeBy(400_000L)
        viewModel.cancelRestorePreparation()
        assertTrue(viewModel.backupUi.value.isWorking)
        assertFalse(viewModel.backupUi.value.canCancelRestore)
        completed.complete(BackupRestoreResult(true, "Done"))
        advanceUntilIdle()
        assertEquals("Done", viewModel.backupUi.value.message)
    }

    @Test
    fun blockedDatabaseAdmissionCanBeCancelledOrTimeOutWithoutReportingSuccess() = runTest(dispatcher) {
        val uri = mockk<Uri>()
        coEvery { manager.restoreReviewedWithProgress(any(), any(), any(), any(), any(), any()) } coAnswers {
            arg<(RestoreProgress) -> Unit>(5)(RestoreProgress(RestorePhase.WAITING))
            kotlinx.coroutines.awaitCancellation()
        }
        for (timeout in listOf(false, true)) {
            viewModel.restoreSourceSelected(uri)
            runCurrent()
            viewModel.confirmRestore()
            runCurrent()
            assertTrue(viewModel.backupUi.value.canCancelRestore)
            if (timeout) advanceUntilIdle() else viewModel.cancelRestorePreparation()
            runCurrent()
            assertFalse(viewModel.backupUi.value.isBusy)
            assertEquals(timeout, viewModel.backupUi.value.isError)
            assertEquals(null, viewModel.restoreCompleted.value)
        }
    }
}
