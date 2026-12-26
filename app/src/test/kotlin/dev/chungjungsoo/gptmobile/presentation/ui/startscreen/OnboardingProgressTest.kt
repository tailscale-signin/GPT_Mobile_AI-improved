package dev.chungjungsoo.gptmobile.presentation.ui.startscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingProgressTest {
    @Test fun aFreshInstallStartsAtTheRestoreLanding() {
        val fresh = OnboardingProgress()
        assertEquals(0, fresh.page)
        assertEquals(WelcomeDestination.INTRODUCTION, welcomeDestination(fresh, false, false))
    }

    @Test fun completionSurvivesDeletingEveryProfileAndRoutesToSetup() {
        val completed = OnboardingProgress().atPage(2).complete()
        assertEquals(WelcomeDestination.HOME, welcomeDestination(completed, true, false))
        assertEquals(WelcomeDestination.SETUP, welcomeDestination(completed, false, false))
        assertEquals(WelcomeDestination.MIGRATION, welcomeDestination(completed, false, true))
    }

    @Test fun tourProgressDoesNotPretendThatSetupOrRestoreFinished() {
        val progressed = OnboardingProgress().atPage(3)
        assertFalse(progressed.completed)
        assertEquals(WelcomeDestination.INTRODUCTION, welcomeDestination(progressed, false, false))
    }

    @Test fun aSavedIncompleteJournalKeepsTheTourEvenWhenProfilesExist() {
        val saved = OnboardingProgress.restore(1, 2, 0)
        assertEquals(saved, saved.initializeForStartup(existingInstallation = true))
        assertEquals(2, saved.page)
        assertEquals(WelcomeDestination.INTRODUCTION, welcomeDestination(saved, true, false))
        assertEquals(WelcomeDestination.INTRODUCTION, welcomeDestination(saved, false, true))
    }

    @Test fun establishedInstallationsMigrateOnlyWhileTheJournalIsAbsent() {
        val migrated = OnboardingProgress().initializeForStartup(existingInstallation = true)
        assertTrue(migrated.initialized)
        assertTrue(migrated.completed)
        assertEquals(WelcomeDestination.MIGRATION, welcomeDestination(migrated, false, true))
        assertEquals(migrated, migrated.initializeForStartup(existingInstallation = false))
        assertEquals(WelcomeDestination.SETUP, welcomeDestination(migrated, false, false))
        assertEquals(WelcomeDestination.HOME, welcomeDestination(OnboardingProgress().initializeForStartup(existingInstallation = true), true, false))

        val freshJournal = OnboardingProgress().initializeForStartup(existingInstallation = false)
        assertTrue(freshJournal.initialized)
        assertFalse(freshJournal.completed)
        assertEquals(freshJournal, freshJournal.initializeForStartup(existingInstallation = true))
        assertEquals(WelcomeDestination.INTRODUCTION, welcomeDestination(freshJournal, true, true))
    }

    @Test fun selectingOrCancellingAFileNeverCompletesTheTour() {
        val attempt = OnboardingProgress().awaitingRestore("previous-commit")
        assertFalse(attempt.completed)
        assertEquals(attempt, attempt.reconcileRestore(null))
        assertEquals(attempt, attempt.reconcileRestore("previous-commit"))
    }

    @Test fun aNewCommittedRestoreCompletesExactlyOnceAfterProcessRecovery() {
        val pending = OnboardingProgress().atPage(1).awaitingRestore("old")
        val recovered = pending.reconcileRestore("new")
        assertTrue(recovered.completed)
        assertFalse(recovered.restorePending)
        assertEquals(null, recovered.restoreBaseline)
        assertEquals(recovered, recovered.reconcileRestore("new"))
        assertEquals(WelcomeDestination.SETUP, welcomeDestination(recovered, false, false))
        assertEquals(WelcomeDestination.HOME, welcomeDestination(recovered, true, false))
    }

    @Test fun unrelatedRestoreHistoryDoesNotSilentlyCompleteAnUnstartedTour() {
        val fresh = OnboardingProgress()
        assertEquals(fresh, fresh.reconcileRestore("unrelated-commit"))
    }

    @Test fun savedPagesAreBoundedAndTourVersionsDoNotDowngradeCompletion() {
        assertEquals(0, OnboardingProgress.restore(1, -6, 0).page)
        assertEquals(OnboardingProgress.LAST_PAGE, OnboardingProgress.restore(1, 90, 0).page)
        assertEquals(0, OnboardingProgress.restore(2, 2, 0).page)
        assertEquals(5, OnboardingProgress.restore(5, 2, 5).complete().completedVersion)
    }

    @Test fun updatingBeforeFirstLaunchOrClearingAppDataDoesNotSkipTheTour() {
        assertFalse(hadSettingsBeforeUpdate(100L, 100L, 100L))
        assertFalse(hadSettingsBeforeUpdate(100L, 200L, 0L))
        assertFalse(hadSettingsBeforeUpdate(100L, 200L, 201L))
        assertTrue(hadSettingsBeforeUpdate(100L, 200L, 150L))
    }

    @Test fun anOrdinaryUpgradeDoesNotShowFirstRunForAnEstablishedEmptyInstallation() {
        val upgraded = OnboardingProgress().initializeForStartup(existingInstallation = true)
        assertTrue(upgraded.completed)
        assertEquals(WelcomeDestination.SETUP, welcomeDestination(upgraded, false, false))
        val incomplete = OnboardingProgress().atPage(4)
        assertEquals(incomplete, incomplete.initializeForStartup(existingInstallation = true))
    }

    @Test fun extendingTheOptionalTourPreservesPriorCompletionAndResumesNewPages() {
        val alreadyCompleted = OnboardingProgress.restore(1, 3, 1)
        assertTrue(alreadyCompleted.completed)
        assertEquals(WelcomeDestination.HOME, welcomeDestination(alreadyCompleted, true, false))
        for (page in 0..OnboardingProgress.LAST_PAGE) {
            val paused = OnboardingProgress().atPage(page)
            assertEquals(page, OnboardingProgress.restore(paused.version, paused.page, paused.completedVersion).page)
            assertFalse(paused.completed)
        }
    }
}
