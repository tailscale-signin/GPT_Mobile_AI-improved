package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneAction
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.microphoneAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceMicrophoneAppearanceTest {
    private val neutral = Color(0xffe5e1e6)
    private val highlight = Color(0xff6750a4)

    @Test fun idleAndUnavailableCaptureStatesKeepTheNeutralMicrophone() {
        for (phase in listOf(VoicePhase.PAUSED, VoicePhase.REVIEWING, VoicePhase.ERROR, VoicePhase.CLOSED)) {
            val action = VoiceState(phase = phase).microphoneAction
            assertEquals(VoiceMicrophoneAction.LISTEN, action)
            assertEquals(neutral, voiceMicrophoneContainerColor(action, neutral, highlight, 0f))
            assertEquals(neutral, voiceMicrophoneContainerColor(action, neutral, highlight, 1f))
        }
    }

    @Test fun onlyActualListeningPulsesWhileStartingRemainsHighlighted() {
        val action = VoiceState(phase = VoicePhase.LISTENING).microphoneAction
        assertEquals(VoiceMicrophoneAction.FINISH_CAPTURE, action)
        assertEquals(highlight, voiceMicrophoneContainerColor(action, neutral, highlight, 1f, listening = true))
        val quiet = voiceMicrophoneContainerColor(action, neutral, highlight, 0f, listening = true)
        assertNotEquals(highlight, quiet)
        assertNotEquals(neutral, quiet)
        assertTrue(quiet.luminance() > highlight.luminance())
        assertTrue(quiet.luminance() < neutral.luminance())
        val starting = VoiceState(phase = VoicePhase.STARTING).microphoneAction
        for (pulse in listOf(0f, .5f, 1f)) assertEquals(highlight, voiceMicrophoneContainerColor(starting, neutral, highlight, pulse))
    }

    @Test fun queuedGeneratingAndPlayingRepliesKeepTheStopHighlightStatic() {
        val states = listOf(
            VoiceState(awaitingReply = true),
            VoiceState(submittedDraftRequestId = "queued"),
            VoiceState(phase = VoicePhase.LISTENING, awaitingReply = true)
        ) + listOf(VoicePhase.FINALIZING, VoicePhase.THINKING, VoicePhase.PREPARING, VoicePhase.SPEAKING).map { VoiceState(phase = it) }
        for (state in states) {
            assertEquals(VoiceMicrophoneAction.STOP, state.microphoneAction)
            for (pulse in listOf(0f, .5f, 1f)) assertEquals(highlight, voiceMicrophoneContainerColor(state.microphoneAction, neutral, highlight, pulse))
        }
    }

    @Test fun listeningScaleHasThreeTimesThePreviousPulseAmplitudeAndOtherStatesStayStill() {
        assertEquals(1f, voiceMicrophonePulseScale(0f, pulsing = true), 0f)
        assertEquals(1.12f, voiceMicrophonePulseScale(.5f, pulsing = true), .0001f)
        assertEquals(1.24f, voiceMicrophonePulseScale(1f, pulsing = true), .0001f)
        for (pulse in listOf(-1f, 0f, .5f, 1f, 2f, Float.NaN)) {
            assertEquals(1f, voiceMicrophonePulseScale(pulse, pulsing = false), 0f)
            assertTrue(voiceMicrophonePulseScale(pulse, pulsing = true) in 1f..1.24f)
        }
    }

    @Test fun listeningFadeRetainsOpaqueIconContrastInLightAndDarkThemes() {
        for (scheme in listOf(lightColorScheme(), darkColorScheme())) {
            for (pulse in listOf(0f, .5f, 1f)) {
                val background = voiceMicrophoneContainerColor(VoiceMicrophoneAction.FINISH_CAPTURE, scheme.surfaceContainerHigh, scheme.primary, pulse, listening = true)
                val luminances = listOf(background.luminance(), scheme.onPrimary.luminance())
                val contrast = (luminances.max() + .05f) / (luminances.min() + .05f)
                assertTrue("The microphone must retain at least 3:1 contrast: $contrast", contrast >= 3f)
                assertEquals(1f, background.alpha, 0f)
            }
        }
    }

    @Test fun capturePreparationAndQueuedRepliesStayColorfulWhileIdleStatesAreNeutral() {
        for (phase in VoicePhase.entries) {
            val active = phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.THINKING, VoicePhase.PREPARING, VoicePhase.SPEAKING)
            assertEquals("Activity for $phase", active, voiceActivityActive(VoiceState(phase = phase)))
        }
        assertTrue(voiceActivityActive(VoiceState(awaitingReply = true)))
        assertTrue(voiceActivityActive(VoiceState(submittedDraftRequestId = "queued")))
    }

    @Test fun neutralColorsKeepThemeLuminanceAndActiveColorsReturnExactly() {
        for (scheme in listOf(lightColorScheme(), darkColorScheme())) {
            val neutralScheme = voiceActivityColorScheme(scheme, 0f)
            val activeScheme = voiceActivityColorScheme(scheme, 1f)
            for (color in listOf(scheme.background, scheme.primary, scheme.secondary, scheme.onSurface, scheme.onSurfaceVariant, scheme.error, scheme.onPrimary, scheme.onSecondaryContainer, scheme.onErrorContainer)) {
                val grayscale = voiceActivityColor(color, 0f)
                assertEquals(grayscale.red, grayscale.green, .001f)
                assertEquals(grayscale.red, grayscale.blue, .001f)
                assertEquals(color.luminance(), grayscale.luminance(), .004f)
                assertEquals(color.alpha, grayscale.alpha, 0f)
                assertEquals(color, voiceActivityColor(color, 1f))
            }
            assertEquals(voiceActivityColor(scheme.background, 0f), neutralScheme.background)
            assertEquals(scheme.background, activeScheme.background)
            assertEquals(scheme.primary, activeScheme.primary)
            assertEquals(voiceActivityColor(scheme.error, 0f), neutralScheme.error)
            assertEquals(voiceActivityColor(scheme.onPrimary, 0f), neutralScheme.onPrimary)
            assertEquals(voiceActivityColor(scheme.onSecondaryContainer, 0f), neutralScheme.onSecondaryContainer)
            assertEquals(voiceActivityColor(scheme.onErrorContainer, 0f), neutralScheme.onErrorContainer)
        }
    }
}
