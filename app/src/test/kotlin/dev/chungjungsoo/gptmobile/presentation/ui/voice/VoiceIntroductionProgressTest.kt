package dev.chungjungsoo.gptmobile.presentation.ui.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceIntroductionProgressTest {
    @Test fun firstUseStartsWithTheWelcomeAndNoCompletion() {
        val progress = VoiceIntroductionProgress.restore(emptyMap<String, Any>(), hasExistingSetup = false)
        assertEquals(VoiceIntroductionPage.WELCOME, progress.page)
        assertFalse(progress.completed)
    }

    @Test fun legacyAndRestoredExistingSetupsOpenReadyWithoutRepeatingATutorial() {
        val progress = VoiceIntroductionProgress.restore(mapOf("language" to "pt-PT"), hasExistingSetup = true)
        assertEquals(VoiceIntroductionPage.READY, progress.page)
        assertTrue(progress.completed)
    }

    @Test fun interruptedTutorialResumesTheRecordedPageEvenAfterSetupIsConfigured() {
        for (page in VoiceIntroductionPage.entries) {
            val progress = VoiceIntroductionProgress.restore(mapOf("voice_intro_page" to page.name, "voice_intro_completed" to false), hasExistingSetup = true)
            assertEquals(page, progress.page)
            assertFalse(progress.completed)
        }
    }

    @Test fun finishingOrSkippingKeepsLaterEntriesOnTheReadyPage() {
        val finished = VoiceIntroductionProgress(VoiceIntroductionPage.PERSONALIZE).finish()
        assertEquals(VoiceIntroductionPage.READY, finished.page)
        assertTrue(finished.completed)
        assertEquals(finished, VoiceIntroductionProgress.restore(mapOf("voice_intro_page" to finished.page.name, "voice_intro_completed" to true), hasExistingSetup = true))
    }

    @Test fun changingSettingsAfterCompletionDoesNotRestartTheTutorial() {
        val settings = VoiceIntroductionProgress().finish().show(VoiceIntroductionPage.PERSONALIZE)
        assertTrue(settings.completed)
        assertEquals(VoiceIntroductionPage.PERSONALIZE, settings.page)
        assertEquals(VoiceIntroductionPage.READY, settings.back())
    }

    @Test fun malformedProgressDoesNotInferCompletionFromConfiguredModels() {
        val progress = VoiceIntroductionProgress.restore(mapOf("voice_intro_page" to 42, "voice_intro_completed" to "true"), hasExistingSetup = true)
        assertEquals(VoiceIntroductionPage.WELCOME, progress.page)
        assertFalse(progress.completed)
    }

    @Test fun recordedCompletionSuppressesAStaleWelcomePage() {
        val progress = VoiceIntroductionProgress.restore(mapOf("voice_intro_page" to "WELCOME", "voice_intro_completed" to true), hasExistingSetup = true)
        assertEquals(VoiceIntroductionPage.READY, progress.page)
        assertTrue(progress.completed)
    }

    @Test fun backFromUnfinishedSetupReturnsToWelcomeWithoutLosingCompletionState() {
        val progress = VoiceIntroductionProgress().show(VoiceIntroductionPage.SETUP)
        assertEquals(VoiceIntroductionPage.WELCOME, progress.back())
        assertFalse(progress.completed)
        assertEquals(VoiceIntroductionPage.PERSONALIZE, progress.show(VoiceIntroductionPage.READY).back())
    }
}
