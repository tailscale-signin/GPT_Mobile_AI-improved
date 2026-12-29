package dev.chungjungsoo.gptmobile.presentation.ui.startscreen

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OnboardingStoreTest {
    @Test fun anAbsentJournalIsMigratedOnceAndSavedIncompleteProgressIsAuthoritative() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val preferences = context.getSharedPreferences("welcome-test-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val initial = OnboardingStore { preferences }
        assertFalse(initial.read().initialized)
        val started = initial.update { it.initializeForStartup(existingInstallation = false) }
        assertTrue(started.initialized)
        assertFalse(started.completed)
        val recreated = OnboardingStore { preferences }
        assertEquals(started, recreated.read())
        assertEquals(started, recreated.update { it.initializeForStartup(existingInstallation = true) })
        assertEquals(WelcomeDestination.INTRODUCTION, welcomeDestination(recreated.read(), true, true))
    }

    @Test fun aRecreatedStoreRetainsThePageAndPendingRestoreBaselineWithoutCompletingIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val preferences = context.getSharedPreferences("welcome-test-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val first = OnboardingStore { preferences }
        first.update { it.atPage(2).awaitingRestore("previous-commit") }
        val restarted = OnboardingStore { preferences }
        assertEquals(2, restarted.read().page)
        assertEquals("previous-commit", restarted.read().restoreBaseline)
        assertFalse(restarted.read().completed)
        restarted.update { it.reconcileRestore("next-commit") }
        assertTrue(OnboardingStore { preferences }.read().completed)
        assertFalse(OnboardingStore { preferences }.read().restorePending)
    }

    @Test fun replayReadingAndProfileRemovalDoNotEraseCompletionOrUnrelatedPreferences() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val preferences = context.getSharedPreferences("welcome-test-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        preferences.edit().putString("future_field", "preserved").commit()
        val store = OnboardingStore { preferences }
        val completed = store.update { it.complete() }
        repeat(3) { assertEquals(completed, OnboardingStore { preferences }.read()) }
        assertEquals(WelcomeDestination.SETUP, welcomeDestination(store.read(), false, false))
        assertEquals("preserved", preferences.getString("future_field", null))
    }
}
