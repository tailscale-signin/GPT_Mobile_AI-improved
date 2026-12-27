package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.presentation.ui.chat.GhostWriter
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalGhostDelivery
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberGhostDelivery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@OptIn(ExperimentalTestApi::class)
class VoiceTranslationRevealTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyLiveTranslationsFadeAndPlaybackUpdatesKeepTheSameClock() {
        var session by mutableStateOf(VoiceState(reply = "Oui", captionPresentationId = 1L, replyComplete = true))
        var writer: GhostWriter? = null
        compose.mainClock.autoAdvance = false
        compose.setContent { writer = rememberVoiceReplyWriter(session, enabled = true) }
        compose.waitForIdle()
        assertNull(writer)

        advance { session = VoiceState(reply = "Oui", captionPresentationId = 2L, awaitingReply = true) }
        val first = checkNotNull(writer)
        advance { session = session.copy(spokenRange = 0..2) }
        assertSame(first, writer)
        advance { session = session.copy(reply = "Oui.") }
        val appended = checkNotNull(writer)
        assertTrue(appended.reveal.alpha(0, appended.now()) > appended.reveal.alpha(3, appended.now()))
        advance { session = session.copy(captionPresentationId = 3L) }
        assertNotSame(appended, checkNotNull(writer))
        advance { session = session.copy(reply = "") }
        assertNull(writer)
    }

    @Test fun disabledMotionAndHiddenCaptionsNeverReplayExistingWords() {
        var enabled by mutableStateOf(false)
        var motion by mutableStateOf(true)
        var reduced by mutableStateOf(false)
        var session by mutableStateOf(VoiceState(reply = "Oui", awaitingReply = true))
        var writer: GhostWriter? = null
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalReadingMotionEnabled provides motion,
                LocalReadingComfort provides ReadingComfortSettings(reduceDecorativeEffects = reduced)
            ) {
                writer = rememberVoiceReplyWriter(session, enabled)
            }
        }
        compose.waitForIdle()
        assertNull(writer)
        advance { enabled = true }
        assertNull(writer)
        advance {
            motion = false
            session = session.copy(reply = "Oui,")
        }
        assertNull(writer)
        advance {
            motion = true
            reduced = true
            session = session.copy(reply = "Oui, merci")
        }
        assertNull(writer)
        advance {
            reduced = false
            session = session.copy(reply = "Oui, merci.")
        }
        val active = checkNotNull(writer)
        assertEquals(1f, active.reveal.alpha(0, active.now()))
        assertTrue(active.reveal.alpha(session.reply.lastIndex, active.now()) < 1f)
    }

    @Test fun silentReplyUsesProjectedOffsetsAndYieldsImmediatelyToSpeech() {
        var session by mutableStateOf(VoiceState(phase = VoicePhase.THINKING, reply = "**Olá**", awaitingReply = true))
        var projected by mutableStateOf("Olá")
        var timed by mutableStateOf(false)
        var writer: GhostWriter? = null
        compose.mainClock.autoAdvance = false
        compose.setContent {
            writer = rememberVoiceReplyWriter(session, session.isSilentReply(replyOnly = true, hasTiming = timed), projected)
        }
        compose.waitForIdle()
        assertEquals("Olá", checkNotNull(writer).source)
        advance {
            session = session.copy(reply = "**Olá**\nmundo")
            projected = "Olá\nmundo"
        }
        val active = checkNotNull(writer)
        assertEquals(projected, active.source)
        assertTrue(active.reveal.alpha(0, active.now()) > active.reveal.alpha(projected.lastIndex, active.now()))
        advance { timed = true }
        assertNull(writer)
        advance { timed = false }
        assertNull(writer)
        assertFalse(session.isSilentReply(replyOnly = false, hasTiming = false))
        assertFalse(session.copy(phase = VoicePhase.SPEAKING).isSilentReply(true, false))
        assertFalse(session.copy(spokenRange = 0..2).isSilentReply(true, false))
        assertFalse(session.copy(playbackCaption = "Olá").isSilentReply(true, false))
    }

    @Test fun silentOneShotReplyFadesOnlyAfterAnObservedWait() {
        var session by mutableStateOf(VoiceState(awaitingReply = true, captionPresentationId = 1L))
        var writer: GhostWriter? = null
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val delivery = rememberGhostDelivery(session.captionPresentationId, session.awaitingReply && !session.replyComplete, session.reply.isNotBlank())
            if (session.reply.isNotBlank()) {
                CompositionLocalProvider(LocalGhostDelivery provides delivery) {
                    writer = rememberVoiceReplyWriter(session, enabled = true)
                }
            }
        }
        compose.waitForIdle()
        advance { session = session.copy(awaitingReply = false, replyComplete = true, reply = "Uma resposta") }
        val arriving = checkNotNull(writer)
        assertTrue(arriving.reveal.alpha(0, arriving.now()) in 0.001f..0.999f)
        assertEquals(0f, arriving.reveal.alpha(session.reply.lastIndex, arriving.now()))
        advance { session = session.copy(captionPresentationId = 2L) }
        assertNull(writer)
    }

    private fun advance(change: () -> Unit) {
        compose.runOnIdle(change)
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(48)
        compose.waitForIdle()
    }
}
