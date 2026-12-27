package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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

    @Test fun rapidAppendsShareOneFrameLoopAndAnIdleReplyStopsIt() {
        compose.mainClock.autoAdvance = false
        var text by mutableStateOf("A")
        var enabled by mutableStateOf(true)
        var starts = 0
        var stops = 0
        var current: GhostWriter? = null
        compose.setContent {
            current = rememberGhostWriter("burst", text, streaming = true, enabled = enabled) {
                starts++
                val finish: () -> Unit = { stops++ }
                finish
            }
        }
        fun step() {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.waitForIdle()
        repeat(30) {
            compose.runOnIdle { text += "next " }
            step()
            step()
        }
        assertEquals(1, starts)
        assertEquals(0, stops)
        val writer = checkNotNull(current)
        assertEquals(text, writer.source)
        assertEquals(1f, writer.reveal.alpha(0, writer.now()))
        assertTrue(writer.reveal.alpha(text.lastIndex - 1, writer.now()) < 1f)
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals(1, stops)
        assertEquals(1f, writer.reveal.alpha(text.lastIndex - 1, writer.now()))
        compose.runOnIdle { text += "again" }
        step()
        step()
        assertEquals(2, starts)
        compose.runOnIdle { enabled = false }
        step()
        step()
        assertEquals(2, stops)
        assertEquals(null, current)
    }

    @Test fun onlyTheLastLineChangesWhileALongParagraphFades() {
        compose.mainClock.autoAdvance = false
        val prefix = "Existing text\n".repeat(12)
        var message by mutableStateOf(prefix)
        var layoutCount = 0
        compose.setContent {
            val writer = rememberGhostWriter("paragraph", message, streaming = true, enabled = true)
            val ghost = rememberGhostText(0, message.length, writer)
            Box(Modifier.width(300.dp).background(Color.Black).testTag("surface")) {
                Text(
                    message,
                    ghost.modifier,
                    color = Color.White,
                    fontSize = 16.sp,
                    lineHeight = 24.sp,
                    onTextLayout = {
                        layoutCount++
                        ghost.layout(it)
                    }
                )
            }
        }
        fun capture(frames: Int): Pair<IntArray, Long> {
            repeat(frames) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            val image = compose.onNodeWithTag("surface").captureToImage().asAndroidBitmap()
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            val boundary = pixels.size * 11 / 13
            return pixels.copyOf(boundary) to (boundary until pixels.size).sumOf { (pixels[it] and 255).toLong() }
        }
        val base = capture(30)
        assertTrue(base.first.any { it and 255 > 0 })
        compose.runOnIdle { message += "Appearing" }
        val start = capture(2)
        val count = layoutCount
        val mid = capture(8)
        val end = capture(25)
        assertTrue(base.first.contentEquals(start.first) && start.first.contentEquals(mid.first) && mid.first.contentEquals(end.first))
        assertTrue(start.second < mid.second && mid.second < end.second)
        assertEquals(count, layoutCount)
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

    @Test fun finalDeliveryAfterWaitingFadesButOpeningHistoryIsImmediate() {
        compose.mainClock.autoAdvance = false
        var message by mutableStateOf("")
        var id by mutableStateOf("live")
        var current: GhostWriter? = null
        compose.setContent {
            val arrived = rememberGhostDelivery(id, pending = message.isBlank(), hasText = message.isNotBlank())
            CompositionLocalProvider(LocalGhostDelivery provides arrived) {
                if (message.isNotBlank()) current = rememberGhostWriter(id, message, streaming = false, enabled = true)
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { message = "Answer" }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(80)
        compose.waitForIdle()
        val fresh = checkNotNull(current)
        assertTrue(fresh.reveal.alpha(0, fresh.now()) in 0.001f..0.999f)
        assertEquals(0f, fresh.reveal.alpha(5, fresh.now()))
        compose.mainClock.advanceTimeBy(480)
        compose.waitForIdle()
        assertEquals(1f, fresh.reveal.alpha(5, fresh.now()))
        compose.runOnIdle { id = "saved" }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(48)
        compose.waitForIdle()
        assertEquals(null, current)
    }

    @Test fun returningFromHistoryOnlyFadesNewText() {
        compose.mainClock.autoAdvance = false
        var visible by mutableStateOf(true)
        var message by mutableStateOf("Already seen")
        var current: GhostWriter? = null
        compose.setContent {
            val items = rememberSaveableStateHolder()
            if (visible) {
                items.SaveableStateProvider("reply") {
                    current = rememberGhostWriter("reply", message, streaming = true, enabled = true)
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { visible = false }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            message += " new"
            visible = true
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        compose.waitForIdle()
        val restored = checkNotNull(current)
        assertEquals(1f, restored.reveal.alpha(11, restored.now()))
        assertTrue(restored.reveal.alpha(message.lastIndex, restored.now()) < 1f)
    }

    @Test fun addingLinkDestinationDoesNotDimItsMatchingLabel() {
        compose.mainClock.autoAdvance = false
        var markdown by mutableStateOf("[docs]")
        var current: GhostWriter? = null
        compose.setContent {
            val links = if (markdown.endsWith(')')) listOf(markdown.indices) else emptyList()
            val writer = rememberGhostWriter("reply", markdown, streaming = true, enabled = true, links = links)
            current = writer
            val ghost = rememberGhostText(0, markdown.length, writer)
            Text("docs", Modifier.background(Color.Black).testTag("link").then(ghost.modifier), color = Color.White, onTextLayout = ghost.layout)
        }
        fun ink(): Long {
            val bitmap = compose.onNodeWithTag("link").captureToImage().asAndroidBitmap()
            return (0 until bitmap.height).sumOf { y -> (0 until bitmap.width).sumOf { x -> (bitmap.getPixel(x, y) and 255).toLong() } }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        val before = ink()
        assertTrue(before > 0)
        compose.runOnIdle { markdown += "(https://example.org/docs)" }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(64)
        compose.waitForIdle()
        assertEquals(markdown, checkNotNull(current).source)
        assertEquals(before, ink())
    }
}
