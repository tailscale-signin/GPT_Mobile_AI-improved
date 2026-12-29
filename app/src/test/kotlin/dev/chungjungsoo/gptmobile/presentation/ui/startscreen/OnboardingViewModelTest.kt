package dev.chungjungsoo.gptmobile.presentation.ui.startscreen

import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupManager
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.dto.Platform
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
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
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = mockk<OnboardingStore>()
    private val settings = mockk<SettingRepository>(relaxed = true)
    private val chats = mockk<ChatRoomV2Dao>(relaxed = true)
    private val backups = mockk<CompleteBackupManager>(relaxed = true)
    private var progress = OnboardingProgress()

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        coEvery { store.read() } answers { progress }
        coEvery { store.update(any()) } answers { firstArg<(OnboardingProgress) -> OnboardingProgress>().invoke(progress).also { progress = it } }
    }

    @After fun cleanup() {
        Dispatchers.resetMain()
    }

    @Test fun failedSaveNeverNavigatesAndRetryFinishesAfterTheDurableWrite() = runTest(dispatcher) {
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        var exits = 0
        coEvery { store.update(any()) } throws IllegalStateException("Storage unavailable")
        model.finish { exits++ }
        advanceUntilIdle()
        assertEquals(0, exits)
        assertFalse(progress.completed)
        assertNotNull(model.state.value.error)
        coEvery { store.update(any()) } answers { firstArg<(OnboardingProgress) -> OnboardingProgress>().invoke(progress).also { progress = it } }
        model.finish { exits++ }
        advanceUntilIdle()
        assertEquals(1, exits)
        assertEquals(true, progress.completed)
    }

    @Test fun competingFinishEventsCannotNavigateTwiceWhileProgressIsSaving() = runTest(dispatcher) {
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        val written = CompletableDeferred<Unit>()
        coEvery { store.update(any()) } coAnswers {
            written.await()
            firstArg<(OnboardingProgress) -> OnboardingProgress>().invoke(progress).also { progress = it }
        }
        var exits = 0
        model.finish { exits++ }
        runCurrent()
        model.finish { exits++ }
        written.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, exits)
    }

    @Test fun openingRestoreOnlyRecordsItsBaselineAndSuccessfulSettingsOnlyRestoreRoutesToSetup() = runTest(dispatcher) {
        coEvery { backups.lastCommittedRestoreIdentity() } returns "before"
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        var opened = 0
        model.openBackupRestore { opened++ }
        advanceUntilIdle()
        assertEquals(1, opened)
        assertFalse(progress.completed)
        assertEquals("before", progress.restoreBaseline)
        var destination: WelcomeDestination? = null
        model.restored { destination = it }
        advanceUntilIdle()
        assertEquals(WelcomeDestination.SETUP, destination)
        assertEquals(true, progress.completed)
    }

    @Test fun committedRestoreDuringResumeReloadRoutesOnceAfterTheReloadFinishes() = runTest(dispatcher) {
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        model.openBackupRestore {}
        advanceUntilIdle()
        val read = CompletableDeferred<OnboardingProgress>()
        coEvery { store.read() } coAnswers { read.await() }
        model.reload()
        runCurrent()
        val destinations = mutableListOf<WelcomeDestination>()
        model.restored { destinations.add(it) }
        model.restored { destinations.add(it) }
        runCurrent()
        assertFalse(progress.completed)
        assertEquals(emptyList<WelcomeDestination>(), destinations)

        coEvery { settings.hasSavedPlatformV2() } returns true
        coEvery { settings.hasEnabledPlatformV2() } returns true
        read.complete(progress)
        advanceUntilIdle()
        assertEquals(listOf(WelcomeDestination.HOME), destinations)
        assertEquals(true, progress.completed)
        assertFalse(progress.restorePending)
        assertFalse(model.state.value.saving)
    }

    @Test fun restoredDisabledProfileCountsAsLocalDataButNeedsSetup() = runTest(dispatcher) {
        coEvery { settings.hasSavedPlatformV2() } returns true
        coEvery { settings.hasEnabledPlatformV2() } returns false
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        assertEquals(true, model.state.value.hasLocalData)
        coVerify(exactly = 0) { settings.fetchPlatformV2s() }
        var destination: WelcomeDestination? = null
        model.restored { destination = it }
        advanceUntilIdle()
        assertEquals(WelcomeDestination.SETUP, destination)
    }

    @Test fun enabledRestoredProfileGoesHomeWithoutReadingLegacyCredentials() = runTest(dispatcher) {
        coEvery { settings.hasSavedPlatformV2() } returns true
        coEvery { settings.hasEnabledPlatformV2() } returns true
        coEvery { settings.fetchPlatforms() } throws IllegalStateException("Unavailable vault")
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        val destinations = mutableListOf<WelcomeDestination>()
        model.restored { destinations.add(it) }
        advanceUntilIdle()
        assertEquals(listOf(WelcomeDestination.HOME), destinations)
        coVerify(exactly = 0) { settings.fetchPlatforms() }
        coVerify(exactly = 0) { settings.fetchPlatformV2s() }
    }

    @Test fun restoredLegacyCredentialsStillOpenMigration() = runTest(dispatcher) {
        val legacy = mockk<Platform>()
        every { legacy.enabled } returns false
        every { legacy.token } returns "saved"
        coEvery { settings.fetchPlatforms() } returns listOf(legacy)
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        var destination: WelcomeDestination? = null
        model.restored { destination = it }
        advanceUntilIdle()
        assertEquals(WelcomeDestination.MIGRATION, destination)
        assertEquals(true, progress.completed)
    }

    @Test fun stalledLegacyLookupAfterCommitCannotBlockExitOrRouteTwice() = runTest(dispatcher) {
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        val release = CompletableDeferred<Unit>()
        coEvery { settings.fetchPlatforms() } coAnswers {
            withContext(NonCancellable) { release.await() }
            emptyList()
        }
        val destinations = mutableListOf<WelcomeDestination>()
        try {
            model.restored { destinations.add(it) }
            advanceUntilIdle()
            assertEquals(true, progress.completed)
            assertFalse(model.state.value.saving)
            assertNotNull(model.state.value.error)
            assertEquals(emptyList<WelcomeDestination>(), destinations)
        } finally {
            release.complete(Unit)
            advanceUntilIdle()
        }
        assertEquals(emptyList<WelcomeDestination>(), destinations)
        model.finishAndRoute { destinations.add(it) }
        advanceUntilIdle()
        assertEquals(listOf(WelcomeDestination.SETUP), destinations)
    }

    @Test fun restoreQueuedBehindUnresponsiveResumeProbeStillCompletes() = runTest(dispatcher) {
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        model.openBackupRestore {}
        advanceUntilIdle()
        val release = CompletableDeferred<Unit>()
        coEvery { settings.hasSavedPlatformV2() } coAnswers {
            withContext(NonCancellable) { release.await() }
            false
        }
        val destinations = mutableListOf<WelcomeDestination>()
        try {
            model.reload()
            runCurrent()
            model.restored { destinations.add(it) }
            advanceUntilIdle()
            assertEquals(true, progress.completed)
            assertFalse(progress.restorePending)
            assertFalse(model.state.value.saving)
            assertNotNull(model.state.value.error)
            assertEquals(emptyList<WelcomeDestination>(), destinations)
        } finally {
            release.complete(Unit)
            advanceUntilIdle()
        }
        assertEquals(true, model.state.value.hasLocalData)
        assertEquals(emptyList<WelcomeDestination>(), destinations)
        coEvery { settings.hasSavedPlatformV2() } returns true
        coEvery { settings.hasEnabledPlatformV2() } returns true
        model.finishAndRoute { destinations.add(it) }
        advanceUntilIdle()
        assertEquals(listOf(WelcomeDestination.HOME), destinations)
    }

    @Test fun turningTheOnlyFreeProfileOffReturnsToSetup() = runTest(dispatcher) {
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        coEvery { settings.hasSavedPlatformV2() } returns true
        coEvery { settings.hasEnabledPlatformV2() } returns false
        var destination: WelcomeDestination? = null
        model.finishAndRoute { destination = it }
        advanceUntilIdle()
        assertEquals(WelcomeDestination.SETUP, destination)
    }

    @Test fun aProfileConnectedDuringTheTourOpensChatWithoutRepeatingSetup() = runTest(dispatcher) {
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        coEvery { settings.hasSavedPlatformV2() } returns true
        coEvery { settings.hasEnabledPlatformV2() } returns true
        var destination: WelcomeDestination? = null
        model.finishAndRoute { destination = it }
        advanceUntilIdle()
        assertEquals(WelcomeDestination.HOME, destination)
        assertEquals(true, progress.completed)
    }

    @Test fun finishingWithoutProfilesKeepsSetupAndDoesNotCompleteOnFailedPersistence() = runTest(dispatcher) {
        val model = OnboardingViewModel(store, settings, chats, backups)
        advanceUntilIdle()
        coEvery { store.update(any()) } throws IllegalStateException("Storage unavailable")
        var destination: WelcomeDestination? = null
        model.finishAndRoute { destination = it }
        advanceUntilIdle()
        assertEquals(null, destination)
        assertFalse(progress.completed)
        coEvery { store.update(any()) } answers { firstArg<(OnboardingProgress) -> OnboardingProgress>().invoke(progress).also { progress = it } }
        model.finishAndRoute { destination = it }
        advanceUntilIdle()
        assertEquals(WelcomeDestination.SETUP, destination)
    }
}
