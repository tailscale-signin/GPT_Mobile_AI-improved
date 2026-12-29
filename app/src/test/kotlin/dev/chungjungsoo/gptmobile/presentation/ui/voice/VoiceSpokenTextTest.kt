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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionCursor
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class VoiceSpokenTextTest {
    @get:Rule val compose = createComposeRule()

    @Test fun mapsTheSpokenOccurrenceAcrossPreambleAndLiteralIdentifierChanges() {
        val passage = "Sure. Get item number 21, then get item number 21."
        val source = "Get_item #21, then get_item #21."
        val projection = VoiceSpokenProjection(source, passage)
        val at = source.lastIndexOf("item")
        val start = passage.lastIndexOf("item")
        assertEquals(start until start + 4, projection.range(at until at + 4))
        val digits = source.lastIndexOf("21")
        assertEquals("21", passage.substring(requireNotNull(projection.range(digits..digits + 1))))
        assertNull(projection.range(-1..0))
        assertNull(projection.range(source.length..source.length))
        assertNull(VoiceSpokenProjection("🚀", "🚀").range(0..0))
        assertNull(VoiceSpokenProjection("alpha beta", "alpha gamma").range(6..9))
        assertNull(VoiceSpokenProjection("go", "now go and go").range(0..1))
    }

    @Test fun stylesAreChosenFromTheDisplayedPalette() {
        NexusPalettes.profiles.forEach { profile ->
            val palette = profile.palette
            val expected = when {
                profile in NexusPalettes.light -> SpokenInk.UNDERLINE
                palette.background == 0xFF000000L -> SpokenInk.MONOCHROME
                palette.background == 0xFF140F21L -> SpokenInk.PHRASE
                else -> SpokenInk.FILL
            }
            assertEquals(expected, spokenInk(Color(palette.background), Color(palette.primary)))
        }
    }

    @Test fun theSamePassageMovesOnlyItsInkAndRejectsAnOldPlaybackAndOtherRevision() {
        val reply = "First word then last"
        val primary = Color(0xFF8EE8DD)
        val background = Color(0xFF040A0E)
        val owner = VoiceMessageIdentity(5, "run", 1)
        val controls = VoiceMessageControls(owner, VoicePhase.SPEAKING, true, { _, _ -> }, {}, {})
        val session = VoiceState(phase = VoicePhase.SPEAKING, reply = reply, captionPresentationId = 7L)
        var row by mutableStateOf(owner)
        val stream = MutableStateFlow(VoiceCaptionCursor(0..4, reply, null, 7L))
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = primary, background = background, onSurface = Color.White)) {
                VoiceTranscriptFollow(session, controls, stream) {
                    CompositionLocalProvider(LocalVoiceMessageControls provides controls, LocalSpokenMessage provides row) {
                        Box(Modifier.width(360.dp).background(background).testTag("passage")) {
                            VoiceAnswerPresentation(reply, reply, "test", false, emptyList(), animateResponse = false) {}
                        }
                    }
                }
            }
        }
        fun snapshot(): Pair<Int, Int> {
            compose.waitForIdle()
            compose.onNodeWithTag("voice_spoken_answer").assertTextEquals(reply)
            val image = compose.onNodeWithTag("passage").captureToImage().asAndroidBitmap()
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            return image.height to pixels.indexOfFirst { it == primary.toArgb() }.let { if (it < 0) -1 else it % image.width }
        }
        val first = snapshot()
        assertTrue(first.second >= 0)
        val lastRange = reply.indexOf("last")..reply.lastIndex
        compose.runOnIdle { stream.value = VoiceCaptionCursor(lastRange, reply, null, 7L) }
        val last = snapshot()
        assertEquals(first.first, last.first)
        assertTrue(last.second > first.second)
        compose.runOnIdle { stream.value = VoiceCaptionCursor(null, reply, null, 7L) }
        assertEquals(last, snapshot())
        compose.runOnIdle { stream.value = VoiceCaptionCursor(0..4, reply, null, 6L) }
        assertEquals(-1, snapshot().second)
        compose.runOnIdle {
            row = VoiceMessageIdentity(5, "run", 2)
            stream.value = VoiceCaptionCursor(0..4, reply, null, 7L)
        }
        assertEquals(-1, snapshot().second)
    }
}
