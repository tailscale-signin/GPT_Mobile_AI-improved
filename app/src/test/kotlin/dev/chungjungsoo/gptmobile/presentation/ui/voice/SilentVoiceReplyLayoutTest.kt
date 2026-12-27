package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w420dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SilentVoiceReplyLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun addingAFormattedWordDoesNotRecenterTheVisiblePrefix() {
        compose.mainClock.autoAdvance = false
        var session by mutableStateOf(VoiceState(phase = VoicePhase.THINKING, reply = "Nexus ", awaitingReply = true, captionPresentationId = 2L))
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(onSurface = Color.White)) {
                CompositionLocalProvider(LocalReadingMotionEnabled provides true) {
                    Box(Modifier.width(360.dp).background(Color.Black).testTag("reader")) {
                        VoiceLiveCaptions(session, compact = true, modifier = Modifier, cursor = null, replyOnly = true)
                    }
                }
            }
        }
        fun capture(ms: Long): Pair<Int, Long> {
            repeat((ms / 16).toInt()) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            val image = compose.onNodeWithTag("reader").captureToImage().asAndroidBitmap()
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            var left = image.width
            var ink = 0L
            pixels.forEachIndexed { index, pixel ->
                val intensity = pixel and 255
                if (intensity > 0) left = minOf(left, index % image.width)
                ink += intensity
            }
            return left to ink
        }

        val before = capture(480)
        assertTrue(before.second > 0)
        compose.runOnIdle { session = session.copy(reply = "Nexus **reply** ") }
        val start = capture(32)
        compose.onNodeWithTag("voice_caption_text").assertTextEquals("Nexus reply ")
        assertEquals(before.first, start.first)
        val mid = capture(128)
        assertEquals(before.first, mid.first)
        assertTrue(mid.second > start.second)
        compose.runOnIdle { session = session.copy(replyComplete = true, awaitingReply = false) }
        val end = capture(480)
        assertEquals(before.first, end.first)
        assertTrue(end.second > mid.second)
        assertEquals(end, capture(160))
    }
}
