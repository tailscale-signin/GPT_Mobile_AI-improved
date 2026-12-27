package dev.chungjungsoo.gptmobile.util

import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.presentation.ui.setting.voiceAlerts
import dev.chungjungsoo.gptmobile.presentation.ui.setting.voiceTopic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceHighlightTapTest {
    @Test
    fun externalIntentCannotStartSpeechAndRealTapIsConsumedExactlyOnce() {
        val id = VoiceHighlightTap.arm("one", 100)
        VoiceHighlightTap.accept("other", 101)
        assertNull(VoiceHighlightTap.pending.value)
        VoiceHighlightTap.accept(id, 105)
        val request = requireNotNull(VoiceHighlightTap.pending.value)
        assertEquals("one", request.delivery)
        assertTrue(VoiceHighlightTap.consume(request, 106))
        assertFalse(VoiceHighlightTap.consume(request, 107))
        VoiceHighlightTap.accept(id, 108)
        assertNull(VoiceHighlightTap.pending.value)
    }

    @Test
    fun staleOrSupersededTapCannotReplayAfterUnlockOrNavigation() {
        val old = VoiceHighlightTap.arm("a", 5)
        val current = VoiceHighlightTap.arm("b", 10)
        VoiceHighlightTap.accept(old, 11)
        assertNull(VoiceHighlightTap.pending.value)
        VoiceHighlightTap.accept(current, 15_011)
        assertNull(VoiceHighlightTap.pending.value)
        val delivered = VoiceHighlightTap.arm("c", 25_000)
        VoiceHighlightTap.accept(delivered, 25_010)
        assertFalse(VoiceHighlightTap.consume(requireNotNull(VoiceHighlightTap.pending.value), 41_000))
        assertNull(VoiceHighlightTap.pending.value)
    }

    @Test
    fun optingInDoesNotGrantLearningOverlayOrRemoteSpeechAndTurningOffRevokesBoth() {
        val before = AssistPreferences(showHighlights = false, showBubbles = false, publicChecks = false)
        val enabled = before.voiceAlerts(true)
        assertTrue(enabled.voiceHighlights && enabled.showHighlights && enabled.showBubbles)
        assertFalse(enabled.publicChecks || enabled.learning || enabled.voiceRemoteSpeech || enabled.voiceOverlay)
        val muted = enabled.voiceTopic("topic", false).voiceTopic("topic", false)
        assertEquals(listOf("topic"), muted.voiceMuted)
        assertTrue(muted.voiceTopic("topic", true).voiceMuted.isEmpty())
        val disabled = muted.copy(voiceOverlay = true, voiceRemoteSpeech = true).voiceAlerts(false)
        assertFalse(disabled.voiceHighlights || disabled.voiceOverlay || disabled.voiceRemoteSpeech)
    }
}
