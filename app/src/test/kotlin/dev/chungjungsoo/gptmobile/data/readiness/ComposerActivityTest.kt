package dev.chungjungsoo.gptmobile.data.readiness

import org.junit.Assert.assertEquals
import org.junit.Test

class ComposerActivityTest {
    @Test fun pausedPrivateOrReplacedChatDoesNotWarmPreviousProfiles() {
        ReadinessHints.selectProfiles(listOf("recent"))
        ReadinessHints.openConversation("first")
        try {
            assertEquals(emptyMap<String, String>(), ReadinessHints.selectedModels.value?.byProfile)
            ReadinessHints.updateConversation("first", mapOf("selected" to "override", "empty" to ""))
            assertEquals(mapOf("selected" to "override"), ReadinessHints.selectedModels.value?.byProfile)
            ReadinessHints.openConversation("second")
            ReadinessHints.updateConversation("first", mapOf("stale" to "stale"))
            ReadinessHints.closeConversation("first")
            assertEquals(emptyMap<String, String>(), ReadinessHints.selectedModels.value?.byProfile)
        } finally {
            ReadinessHints.closeConversation("second")
            ReadinessHints.closeConversation("first")
        }
        assertEquals(null, ReadinessHints.selectedModels.value)
    }

    @Test fun focusAndDraftSignalsNeverExposeTheDraft() {
        ReadinessHints.clearComposer()
        ReadinessHints.composerDraftChanged(true)
        assertEquals(ComposerActivity.IDLE, ReadinessHints.composerActivity.value)
        ReadinessHints.composerFocusChanged(true)
        assertEquals(ComposerActivity.TYPING, ReadinessHints.composerActivity.value)
        assertEquals(true, ReadinessHints.composerEngaged.value)
        ReadinessHints.composerDraftChanged(false)
        assertEquals(ComposerActivity.FOCUSED, ReadinessHints.composerActivity.value)
        assertEquals(true, ReadinessHints.composerEngaged.value)
        ReadinessHints.composerFocusChanged(false)
        assertEquals(ComposerActivity.IDLE, ReadinessHints.composerActivity.value)
        assertEquals(false, ReadinessHints.composerEngaged.value)
        ReadinessHints.clearComposer()
    }

    @Test fun selectedProfilesAreStableDeduplicatedAndBounded() {
        ReadinessHints.selectProfiles(listOf("next", "first", "next", "second", "third", "fourth"))
        assertEquals(listOf("next", "first", "second", "third"), ReadinessHints.profiles.value)
        ReadinessHints.selectProfiles(emptyList())
    }
}
