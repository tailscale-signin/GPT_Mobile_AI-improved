package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w420dp-h780dp-xhdpi")
@OptIn(ExperimentalTestApi::class)
class GhostWriterTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fadesInOrderWithoutChangingTextMeasurementOrSemantics() {
        compose.mainClock.autoAdvance = false
        val message = "MMMMMMMMMMMMMMMMMMMMMM"
        lateinit var layout: TextLayoutResult
        var measures = 0
        compose.setContent {
            val writer = rememberGhostWriter("reply", message, streaming = true, enabled = true)
            val ghost = rememberGhostText(0, message.length, writer)
            Box(Modifier.width(170.dp).background(Color.Black).testTag("surface")) {
                Text(
                    message,
                    modifier = Modifier.testTag("answer").then(ghost.modifier),
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 24.sp,
                    onTextLayout = {
                        layout = it
                        measures++
                        ghost.layout(it)
                    }
                )
            }
        }
        fun ink(index: Int): Long {
            val image = compose.onNodeWithTag("surface").captureToImage().asAndroidBitmap()
            val box = layout.getBoundingBox(index)
            var sum = 0L
            for (y in box.top.toInt() until box.bottom.toInt().coerceAtMost(image.height)) {
                for (x in box.left.toInt() until box.right.toInt().coerceAtMost(image.width)) {
                    sum += image.getPixel(x, y) and 255
                }
            }
            return sum
        }
        compose.waitForIdle()
        compose.onNodeWithTag("answer").assertTextEquals(message)
        val initialMeasures = measures
        assertTrue(layout.lineCount > 1)
        val start = ink(0)
        compose.mainClock.advanceTimeBy(96)
        val middle = ink(0)
        assertTrue(middle > start)
        assertTrue(middle > ink(5))
        assertEquals(0L, ink(message.lastIndex))
        compose.mainClock.advanceTimeBy(500)
        assertTrue(ink(0) > middle)
        assertTrue(ink(message.lastIndex) > 0L)
        assertEquals(initialMeasures, measures)
    }

    @Test fun completionCorrectionsAndReducedMotionNeverReplayOldLetters() {
        compose.mainClock.autoAdvance = false
        var live by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        var message by mutableStateOf("Saved")
        var current: GhostWriter? = null
        compose.setContent {
            current = rememberGhostWriter("reply", message, live, enabled)
        }
        compose.waitForIdle()
        assertEquals(null, current)
        fun advance(ms: Long, change: () -> Unit) {
            compose.runOnIdle(change)
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(ms)
            compose.waitForIdle()
        }
        advance(64) {
            live = true
            message += " text"
        }
        val partial = checkNotNull(current)
        assertEquals(1f, partial.reveal.alpha(0, partial.now()))
        assertTrue(partial.reveal.alpha(5, partial.now()) < 1f)
        advance(500) { live = false }
        assertEquals(1f, partial.reveal.alpha(9, partial.now()))
        advance(32) {
            live = true
            message = "Replacement"
        }
        assertEquals(null, current)
        advance(48) { message += " content" }
        assertTrue(current != null)
        advance(32) { enabled = false }
        assertEquals(null, current)
        advance(32) { enabled = true }
        assertEquals(null, current)
    }
}
