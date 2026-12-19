package dev.chungjungsoo.gptmobile.presentation.ui.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceQuickReplyTest {
    @Test fun suggestionsUseAnswerContext() {
        assertEquals(emptyList<VoiceQuickReply>(), voiceQuickReplies(" "))
        val code = voiceQuickReplies("This function returns a value.")
        assertEquals(listOf("Expand", "Show code", "Explain the code"), code.map { it.label })
        val health = voiceQuickReplies("The treatment has risks.")
        assertEquals(listOf("Expand", "Risks", "Alternatives"), health.map { it.label })
        assertTrue(code.first().prompt.contains("Avoid repeating"))
        assertTrue((code.size in 2..4) && (health.size in 2..4))
    }
}
