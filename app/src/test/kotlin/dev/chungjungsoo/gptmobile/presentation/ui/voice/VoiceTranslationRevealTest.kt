package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.presentation.ui.chat.GhostWriter
import org.junit.Assert.assertEquals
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
        compose.setContent { writer = rememberTranslationWriter(session, enabled = true) }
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
                writer = rememberTranslationWriter(session, enabled)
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

    private fun advance(change: () -> Unit) {
        compose.runOnIdle(change)
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(48)
        compose.waitForIdle()
    }
}
