package dev.chungjungsoo.gptmobile.presentation.ui.main

import androidx.lifecycle.SavedStateHandle
import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupManager
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.presentation.StartupRecoveryGate
import dev.chungjungsoo.gptmobile.presentation.ui.startscreen.OnboardingProgress
import dev.chungjungsoo.gptmobile.presentation.ui.startscreen.OnboardingStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupAndNavigationTest {
    @Test fun firstLaunchOpensTheTourBeforeConsultingAnyStarterProfiles() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            StartupRecoveryGate.start(backgroundScope) {}
            StartupRecoveryGate.await()
            val repository = mockk<SettingRepository>()
            coEvery { repository.fetchPlatforms() } returns emptyList()
            coEvery { repository.fetchPlatformV2s() } returns listOf(PlatformV2(uid = "starter", name = "Starter"))
            val onboarding = mockk<OnboardingStore>()
            var progress = OnboardingProgress()
            coEvery { onboarding.read() } answers { progress }
            coEvery { onboarding.isExistingInstallation() } returns false
            coEvery { onboarding.update(any()) } answers { firstArg<(OnboardingProgress) -> OnboardingProgress>()(progress).also { progress = it } }
            val vm = MainViewModel(javax.inject.Provider { repository }, SavedStateHandle(), onboarding, mockk())
            assertTrue(vm.isReady.value)
            assertTrue(progress.initialized)
            assertFalse(progress.completed)
            assertEquals(0, progress.page)
            assertEquals(dev.chungjungsoo.gptmobile.presentation.common.Route.GET_STARTED, vm.event.replayCache.single().startDestination)
            coVerify(exactly = 0) { repository.fetchPlatformV2s() }
            progress = progress.complete()
            val restarted = MainViewModel(javax.inject.Provider { repository }, SavedStateHandle(), onboarding, mockk())
            assertEquals(listOf(MainViewModel.SplashEvent.OpenHome), restarted.event.replayCache)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun upgradedInstallationWithoutProfilesDoesNotReplayFirstLaunchTutorial() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            StartupRecoveryGate.start(backgroundScope) {}
            StartupRecoveryGate.await()
            val repository = mockk<SettingRepository>()
            coEvery { repository.fetchPlatforms() } returns emptyList()
            coEvery { repository.fetchPlatformV2s() } returns emptyList()
            val onboarding = mockk<OnboardingStore>()
            var progress = OnboardingProgress()
            coEvery { onboarding.read() } answers { progress }
            coEvery { onboarding.isExistingInstallation() } returns true
            coEvery { onboarding.update(any()) } answers { firstArg<(OnboardingProgress) -> OnboardingProgress>()(progress).also { progress = it } }
            val vm = MainViewModel(javax.inject.Provider { repository }, SavedStateHandle(), onboarding, mockk())
            assertTrue(vm.isReady.value)
            assertTrue(progress.completed)
            assertEquals(listOf(MainViewModel.SplashEvent.OpenSetup), vm.event.replayCache)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun restartingWithOnlyDisabledProfilesReturnsToSetupWithoutReplayingTheTour() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            StartupRecoveryGate.start(backgroundScope) {}
            StartupRecoveryGate.await()
            val repository = mockk<SettingRepository>()
            coEvery { repository.fetchPlatforms() } returns emptyList()
            coEvery { repository.fetchPlatformV2s() } returns listOf(PlatformV2(name = "Free", enabled = false))
            val onboarding = mockk<OnboardingStore>()
            coEvery { onboarding.read() } returns OnboardingProgress().complete()
            val vm = MainViewModel(javax.inject.Provider { repository }, SavedStateHandle(), onboarding, mockk())
            assertTrue(vm.isReady.value)
            assertEquals(listOf(MainViewModel.SplashEvent.OpenSetup), vm.event.replayCache)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun anExplicitlyIncompleteWelcomeJournalIsNotCompletedByAnExistingProfile() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            StartupRecoveryGate.start(backgroundScope) {}
            StartupRecoveryGate.await()
            val repository = mockk<SettingRepository>()
            coEvery { repository.fetchPlatforms() } returns emptyList()
            coEvery { repository.fetchPlatformV2s() } returns listOf(PlatformV2(uid = "saved", name = "Saved profile"))
            val onboarding = mockk<OnboardingStore>()
            coEvery { onboarding.read() } returns OnboardingProgress.restore(1, 2, 0)
            val vm = MainViewModel(javax.inject.Provider { repository }, SavedStateHandle(), onboarding, mockk())
            assertTrue(vm.isReady.value)
            assertEquals(listOf(MainViewModel.SplashEvent.OpenIntro), vm.event.replayCache)
            coVerify(exactly = 0) { onboarding.update(any()) }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun consumedNotificationDoesNotReplayAndPendingNotificationSurvivesRecreation() {
        val state = SavedStateHandle()
        val first = NotificationNavigationQueue(state)
        first.enqueue("chat_room/1")
        val event = first.pending.value.single()
        first.consume(event)
        NotificationNavigationQueue(state).enqueue("chat_room/1", event.substringBefore('|'))
        assertTrue(NotificationNavigationQueue(state).pending.value.isEmpty())
        first.enqueue("chat_room/2")
        val restored = NotificationNavigationQueue(SavedStateHandle(mapOf("pendingNavigation" to first.pending.value)))
        assertEquals("chat_room/2", restored.pending.value.single().substringAfter('|'))
        restored.consume(restored.pending.value.single())
        restored.enqueue("chat_room/1")
        assertNotEquals(event, restored.pending.value.single())
    }

    @Test fun profileReadFailureIsActionableAndRetryCanReachHome() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            StartupRecoveryGate.start(backgroundScope) {}
            StartupRecoveryGate.await()
            val repository = mockk<SettingRepository>()
            var fail = true
            coEvery { repository.fetchPlatforms() } returns emptyList()
            coEvery { repository.fetchPlatformV2s() } answers { if (fail) error("Profile read failed") else listOf(PlatformV2(uid = "saved", name = "Saved profile")) }
            val onboarding = mockk<OnboardingStore>()
            coEvery { onboarding.read() } returns OnboardingProgress().complete()
            val vm = MainViewModel(javax.inject.Provider { repository }, SavedStateHandle(), onboarding, mockk())
            assertFalse(vm.isReady.value)
            assertTrue(vm.startupError.value.orEmpty().contains("Profile read failed"))
            fail = false
            vm.retryStartup()
            assertTrue(vm.isReady.value)
            assertNull(vm.startupError.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun committedRestoreDoesNotWaitForLegacyCredentialsWhenCurrentProfileIsEnabled() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            StartupRecoveryGate.start(backgroundScope) {}
            StartupRecoveryGate.await()
            val repository = mockk<SettingRepository>()
            coEvery { repository.fetchPlatformV2s() } returns listOf(PlatformV2(name = "Restored profile"))
            coEvery { repository.fetchPlatforms() } throws IllegalStateException("Credential lookup unavailable")
            val onboarding = mockk<OnboardingStore>()
            var progress = OnboardingProgress().awaitingRestore("previous")
            coEvery { onboarding.read() } answers { progress }
            coEvery { onboarding.update(any()) } answers { firstArg<(OnboardingProgress) -> OnboardingProgress>()(progress).also { progress = it } }
            val backups = mockk<CompleteBackupManager>()
            coEvery { backups.lastCommittedRestoreIdentity() } returns "restored"
            val vm = MainViewModel(javax.inject.Provider { repository }, SavedStateHandle(), onboarding, javax.inject.Provider { backups })
            advanceUntilIdle()
            assertTrue(progress.completed)
            assertFalse(progress.restorePending)
            assertEquals(listOf(MainViewModel.SplashEvent.OpenHome), vm.event.replayCache)
            coVerify(exactly = 0) { repository.fetchPlatforms() }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun blockedProfileReadExposesRetryWithoutGuessingSetupOrPublishingALateRoute() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        try {
            StartupRecoveryGate.start(backgroundScope) {}
            StartupRecoveryGate.await()
            val repository = mockk<SettingRepository>()
            coEvery { repository.fetchPlatformV2s() } returns emptyList()
            coEvery { repository.fetchPlatforms() } coAnswers {
                withContext(NonCancellable) { release.await() }
                emptyList()
            }
            val onboarding = mockk<OnboardingStore>()
            coEvery { onboarding.read() } returns OnboardingProgress().complete()
            val vm = MainViewModel(javax.inject.Provider { repository }, SavedStateHandle(), onboarding, mockk())
            advanceUntilIdle()
            assertFalse(vm.isReady.value)
            assertTrue(vm.startupError.value.orEmpty().contains("profile", ignoreCase = true))
            assertTrue(vm.event.replayCache.isEmpty())

            vm.retryStartup()
            advanceUntilIdle()
            coVerify(exactly = 1) { repository.fetchPlatforms() }
            release.complete(Unit)
            advanceUntilIdle()
            assertTrue(vm.event.replayCache.isEmpty())

            coEvery { repository.fetchPlatformV2s() } returns listOf(PlatformV2(name = "Recovered"))
            vm.retryStartup()
            advanceUntilIdle()
            assertTrue(vm.isReady.value)
            assertNull(vm.startupError.value)
            assertEquals(listOf(MainViewModel.SplashEvent.OpenHome), vm.event.replayCache)
        } finally {
            release.complete(Unit)
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }
}
