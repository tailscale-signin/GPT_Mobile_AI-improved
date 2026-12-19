package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedWriterPresentationTest {
    private val profile = PlatformV2(name = "Writer", compatibleType = ClientType.CUSTOM, systemPrompt = "Keep the requested facts.")

    @Test fun newlyFrozenPresentationKeepsTheSavedProfileAndDoesNotDuplicateInstructions() {
        val prepared = profile.withCombinedVisualPresentation("Compare benchmark results", null)
        assertEquals("Keep the requested facts.", profile.systemPrompt)
        assertNotEquals(profile.systemPrompt, prepared.systemPrompt)
        assertTrue(prepared.systemPrompt.orEmpty().contains("gptmobile-visual"))
        assertEquals(prepared, prepared.withCombinedVisualPresentation("Compare benchmark results", null))
    }

    @Test fun voiceAndExplicitTextOnlyRepliesKeepTheirOriginalPresentation() {
        assertEquals(profile, profile.withCombinedVisualPresentation("Compare benchmark results", VoiceResponsePolicy.RESPONSIVE))
        assertEquals(profile, profile.withCombinedVisualPresentation("Compare benchmark results in plain text only", null))
    }

    @Test fun simpleConversationDoesNotAddAVisualContract() {
        assertEquals(profile, profile.withCombinedVisualPresentation("Hello", null))
    }
}
