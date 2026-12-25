package dev.chungjungsoo.gptmobile.presentation.ui.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceQuickReplyTest {
    @Test fun suggestionsUseAnswerContext() {
        assertEquals(emptyList<VoiceQuickReply>(), voiceQuickReplies(" "))
        val code = voiceQuickReplies("This function returns a value.")
        assertEquals(listOf("Expand", "Explain Further", "Summarize", "Show code", "Explain the code"), code.map { it.label })
        val health = voiceQuickReplies("The treatment has risks.")
        assertEquals(listOf("Expand", "Explain Further", "Summarize", "Risks", "Alternatives"), health.map { it.label })
        assertTrue(code.first().prompt.contains("Avoid repeating"))
        assertTrue(code[1].prompt.contains("step by step"))
        assertTrue(code[2].prompt.contains("important caveats"))
        assertTrue(code.all { it.prompt.contains("Do not take external actions") })
        assertTrue((code.size in 2..5) && (health.size in 2..5))
    }

    @Test fun contextualOptionsWorkAcrossPortugueseAndFrenchTurns() {
        assertEquals("Show code", voiceQuickReplies("Esta função é útil.")[3].label)
        assertEquals("Sources", voiceQuickReplies("Les études récentes indiquent…")[3].label)
        assertEquals("Compare", voiceQuickReplies("Há várias opções.")[3].label)
        assertEquals("Risks", voiceQuickReplies("Les symptômes sont variables.")[3].label)
    }
}
