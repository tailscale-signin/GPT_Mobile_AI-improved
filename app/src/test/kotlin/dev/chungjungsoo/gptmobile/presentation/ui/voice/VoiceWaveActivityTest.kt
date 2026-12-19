package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceInputLevel
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceWaveActivityTest {
    @Test fun quietSpeechHasClearlyStrongerMovementOnBothMeasuredAudioRoutes() {
        val listening = VoiceState(phase = VoicePhase.LISTENING)
        val speaking = VoiceState(phase = VoicePhase.SPEAKING)
        val input = voiceWaveLevel(listening, VoiceInputLevel(.16f, true), null)
        val output = voiceWaveLevel(speaking, null, .04f)
        assertTrue(input >= .16f * 3f)
        assertTrue(output >= .2f * 2f)
        assertEquals(1f, voiceWaveLevel(listening, VoiceInputLevel(1f, true), null), 0f)
        assertEquals(1f, voiceWaveLevel(speaking, null, 1f), 0f)
    }

    @Test fun silenceUnavailableMetersAndRefillNeverInventAudioActivity() {
        val listening = VoiceState(phase = VoicePhase.LISTENING)
        val speaking = VoiceState(phase = VoicePhase.SPEAKING)
        for (level in listOf(null, 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(0f, voiceWaveLevel(speaking, VoiceInputLevel(1f, true), level), 0f)
        }
        assertEquals(0f, voiceWaveLevel(listening, VoiceInputLevel(1f, false), 1f), 0f)
        assertEquals(0f, voiceWaveLevel(listening, null, 1f), 0f)
        for (phase in VoicePhase.entries.filter { it !in setOf(VoicePhase.LISTENING, VoicePhase.SPEAKING) }) {
            assertEquals(0f, voiceWaveLevel(VoiceState(phase = phase, level = 1f, hasAudioLevel = true), VoiceInputLevel(1f, true), 1f), 0f)
        }
    }

    @Test fun liveRippleMovesAcrossBarsAndReducedMotionKeepsOnlyTheMeasuredLevel() {
        assertNotEquals(voiceWaveBarLevel(.6f, 12, 0f, true), voiceWaveBarLevel(.6f, 12, .25f, true))
        for (phase in listOf(0f, .25f, .5f, .75f)) {
            for (index in 0 until 32) {
                assertEquals(0f, voiceWaveBarLevel(0f, index, phase, true), 0f)
                assertEquals(.6f, voiceWaveBarLevel(.6f, index, phase, false), 0f)
                assertTrue(voiceWaveBarLevel(.6f, index, phase, true) in 0.33f..0.6f)
            }
        }
    }

    @Test fun platformSpeechUsesAnActivityIndicatorOnlyWhenTheRouteHasNoMeter() {
        val speaking = VoiceState(phase = VoicePhase.SPEAKING)
        assertTrue(voiceWaveLevel(speaking, null, null, hasOutputMeter = false) > 0f)
        assertEquals(0f, voiceWaveLevel(speaking, null, null, hasOutputMeter = true), 0f)
        assertEquals(0f, voiceWaveLevel(speaking, null, 0f, hasOutputMeter = true), 0f)
        assertEquals(0f, voiceWaveLevel(VoiceState(phase = VoicePhase.PREPARING), null, null, hasOutputMeter = false), 0f)
        assertEquals(0f, voiceWaveLevel(VoiceState(phase = VoicePhase.LISTENING), null, null, hasOutputMeter = false), 0f)
    }
}
