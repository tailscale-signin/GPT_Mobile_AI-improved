package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.data.conversation.responsePageKey
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HighlightIsolationInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val state = ResponseHighlights(readOnly = false)
    private lateinit var isolation: HighlightIsolation
    private lateinit var scroll: ScrollState
    private var clicks = 0
    private val first = "Highlight several words across lines."
    private val text = "$first Other"
    private val key = responsePageKey("shared-response-v2", "body", text)
    private val yellow = ResponseMark(key, 0, first.length)
    private val blue = ResponseMark(key, first.length + 1, text.length, 0xFF64B5F6.toInt(), "Blue")
    private val other = "Also yellow"
    private val matching = ResponseMark(responsePageKey("shared-response-v2", "next", other), 0, other.length, opacity = 75)

    private fun reader() {
        state.marks = listOf(yellow, blue, matching)
        compose.setContent {
            MaterialTheme {
                HighlightIsolationHost {
                    isolation = checkNotNull(LocalHighlightIsolation.current)
                    scroll = rememberScrollState()
                    Column(Modifier.fillMaxSize().background(Color.White)) {
                        Spacer(Modifier.fillMaxWidth().height(52.dp).testTag("header").clickable { clicks++ })
                        Column(Modifier.width(172.dp).verticalScroll(scroll).testTag("pages")) {
                            CompositionLocalProvider(LocalResponseHighlights provides state) {
                                ResponseDocument("reply") {
                                    ResponsePage("body", AnnotatedString(text), MaterialTheme.typography.bodyLarge) { value, modifier, layout ->
                                        Text(value, Modifier.testTag("body").then(modifier), onTextLayout = layout)
                                    }
                                    ResponsePage("next", AnnotatedString(other), MaterialTheme.typography.bodyLarge) { value, modifier, layout ->
                                        Text(value, modifier, onTextLayout = layout)
                                    }
                                    Spacer(Modifier.height(1700.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun advanceFrames(count: Int) {
        repeat(count) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }

    @Test fun recolouringTheSameWordReplacesItsIsolationTarget() {
        lateinit var reply: ResponseHighlights
        compose.setContent {
            MaterialTheme {
                HighlightIsolationHost {
                    isolation = checkNotNull(LocalHighlightIsolation.current)
                    ResponseActionHost("colour", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true, pinRevisions = true) {
                        reply = checkNotNull(LocalResponseHighlights.current)
                        ResponseDocument("colour") {
                            ResponsePage("body", AnnotatedString("Word Word"), MaterialTheme.typography.bodyLarge) { value, ink, layout ->
                                Text(value, ink.testTag("body"), onTextLayout = layout)
                            }
                        }
                    }
                }
            }
        }
        val field = compose.onNodeWithTag("response_highlight_editor")
        val body = compose.onNodeWithTag("body")
        val word = blue.copy(page = sharedHighlightPageKey("body", "Word Word"), start = 5, end = 9)
        val green = word.copy(color = 0xFF66BB6A.toInt(), label = "Green")
        for (mark in listOf(word, green)) {
            if (mark == green) compose.onNodeWithTag("response_highlight_start").performClick()
            val layouts = mutableListOf<TextLayoutResult>()
            field.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
            val glyph = layouts.single().getBoundingBox(6).center
            field.performTouchInput { click(glyph) }
            compose.onNodeWithContentDescription("Highlight in ${mark.label}").performTouchInput { click() }
            compose.closeHighlighter()
            val point = compose.runOnIdle {
                assertEquals(listOf(mark), reply.marks)
                val page = isolation.pages.single()
                assertEquals(reply.pages.single(), page)
                assertEquals(listOf(mark), page.fragments.map { it.mark }.distinct())
                page.fragments.first().rect.center
            }
            body.performTouchInput { click(point) }
            compose.runOnIdle {
                assertEquals(mark.color, isolation.color)
                assertNull(isolation.feedback.currentSnackbarData)
            }
            body.performTouchInput { click(point) }
            compose.runOnIdle {
                assertNull(isolation.color)
                assertNull(reply.sheet)
                assertEquals(0f, isolation.shade.value, .001f)
            }
        }
    }

    @Test fun isolationActionsFollowTheVisiblePortionOfAWideLine() {
        val line = "Blue in a wide cell"
        val mark = blue.copy(page = sharedHighlightPageKey("body", line), start = 0, end = 4)
        state.marks = listOf(mark)
        compose.setContent {
            MaterialTheme {
                HighlightIsolationHost {
                    isolation = checkNotNull(LocalHighlightIsolation.current)
                    scroll = rememberScrollState()
                    CompositionLocalProvider(LocalResponseHighlights provides state) {
                        ResponseDocument("wide") {
                            Box(Modifier.fillMaxSize()) {
                                Box(Modifier.width(220.dp).horizontalScroll(scroll).width(560.dp)) {
                                    ResponsePage("body", AnnotatedString(line), MaterialTheme.typography.bodyLarge) { value, ink, layout ->
                                        Text(value, ink.fillMaxWidth().testTag("wide_line"), onTextLayout = layout)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        fun actions() = compose.onNodeWithTag("wide_line").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val delayed = actions().single { it.label == "Isolate Blue highlights" }
        compose.runOnIdle {
            assertTrue(scroll.maxValue > 0)
            scroll.dispatchRawDelta(scroll.maxValue.toFloat())
        }
        assertEquals(listOf("Edit highlight"), actions().map { it.label })
        compose.runOnIdle {
            assertTrue(!delayed.action())
            assertNull(isolation.color)
            assertEquals(listOf(mark), state.marks)
            scroll.dispatchRawDelta(-scroll.maxValue.toFloat())
        }
        val restored = actions().single { it.label == delayed.label }
        compose.runOnIdle {
            assertTrue(restored.action())
            assertEquals(mark.color, isolation.color)
        }
    }

    @Test fun delayedEditCannotOpenASheetOverIsolation() {
        reader()
        val actions = compose.onNodeWithTag("body").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val edit = actions.single { it.label == "Edit highlight" }
        val isolate = actions.single { it.label == "Isolate Blue highlights" }
        compose.runOnIdle {
            assertTrue(isolate.action())
            assertTrue(!edit.action())
            assertTrue(!isolate.action())
            assertNull(state.sheet)
            assertEquals(blue.color, isolation.color)
        }
    }

    @Test fun savedJumpNeedsVisibleInkEvenWhenTheClippedTextHasALayout() {
        val clipped = mutableStateOf(true)
        val mark = ResponseMark(sharedHighlightPageKey("body", "Mint"), 0, 4)
        state.marks = listOf(mark)
        lateinit var scope: CoroutineScope
        compose.setContent {
            MaterialTheme {
                scope = rememberCoroutineScope()
                CompositionLocalProvider(LocalResponseHighlights provides state) {
                    ResponseDocument("saved") {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxWidth().height(96.dp).clipToBounds()) {
                                ResponsePage("body", AnnotatedString("Mint"), MaterialTheme.typography.bodyLarge) { value, ink, layout ->
                                    Text(value, Modifier.offset(y = if (clipped.value) 180.dp else 0.dp).then(ink), onTextLayout = layout)
                                }
                            }
                        }
                    }
                }
            }
        }
        for (hidden in listOf(true, false)) {
            compose.runOnIdle { clipped.value = hidden }
            val result = AtomicReference<Boolean?>()
            compose.runOnIdle {
                val page = state.pages.single()
                assertTrue(page.fragments.isNotEmpty())
                assertEquals(!hidden, page.fragments.any(page::isVisible))
                scope.launch { result.set(state.jump(listOf(mark))) }
            }
            compose.waitUntil(10_000L) { result.get() != null }
            assertEquals(!hidden, result.get())
            compose.runOnIdle { assertTrue(state.requestedMarks.isEmpty()) }
        }
    }

    @Test fun delayedExitCannotDismissANewerIsolationOfTheSameColour() {
        reader()
        fun actions() = compose.onNodeWithTag("body").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        fun enterBlue() {
            val isolate = actions().single { it.label == "Isolate Blue highlights" }
            compose.runOnIdle { assertTrue(isolate.action()) }
        }
        enterBlue()
        val previous = actions().single()
        compose.onNodeWithTag("header").performTouchInput { click() }
        compose.runOnIdle { assertNull(isolation.color) }
        enterBlue()
        val current = actions().single()
        compose.runOnIdle {
            assertTrue(!previous.action())
            assertEquals(blue.color, isolation.color)
            assertTrue(!isolation.exiting)
            assertTrue(current.action())
        }
        compose.runOnIdle { assertNull(isolation.color) }
    }

    @Test fun collapsedParagraphKeepsItsMarkButCannotIsolateInvisibleInk() {
        val passage = buildAnnotatedString {
            withStyle(ParagraphStyle()) { append("Shown") }
            withStyle(ParagraphStyle()) { append("Hidden") }
        }
        val expanded = mutableStateOf(true)
        val hidden = blue.copy(page = sharedHighlightPageKey("body", passage.text), start = 5, end = passage.length)
        state.marks = listOf(hidden)
        compose.setContent {
            MaterialTheme {
                HighlightIsolationHost {
                    isolation = checkNotNull(LocalHighlightIsolation.current)
                    CompositionLocalProvider(LocalResponseHighlights provides state) {
                        ResponseDocument("reply") {
                            ResponsePage("body", passage, MaterialTheme.typography.bodyLarge) { value, ink, layout ->
                                Text(value, ink.testTag("body"), maxLines = if (expanded.value) Int.MAX_VALUE else 1, onTextLayout = layout)
                            }
                        }
                    }
                }
            }
        }
        fun actions() = compose.onNodeWithTag("body").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val original = actions().single { it.label == "Isolate Blue highlights" }
        compose.runOnIdle { expanded.value = false }
        assertEquals(listOf("Edit highlight"), actions().map { it.label })
        compose.runOnIdle {
            assertTrue(state.pages.single().fragments.isEmpty())
            assertTrue(!original.action())
            assertNull(isolation.color)
            assertEquals(listOf(hidden), state.marks)
            expanded.value = true
        }
        val restored = actions().single { it.label == "Isolate Blue highlights" }
        compose.runOnIdle {
            assertTrue(restored.action())
            assertEquals(hidden.color, isolation.color)
        }
    }

    @Test fun accessibilityCanIsolateTheLastOfManyIdenticallyNamedColours() {
        reader()
        // A space at a soft wrap can have zero width. Give all 33 colours a visible glyph.
        val offsets = text.indices.filterNot { text[it].isWhitespace() }
        val marks = List(33) { index ->
            val start = offsets[index]
            yellow.copy(start = start, end = start + 1, color = 0xFF138C00.toInt() + index, label = "Mint")
        }
        compose.runOnIdle { state.marks = marks }
        compose.runOnIdle { assertEquals(marks, state.pages.single().fragments.map { it.mark }) }
        val actions = compose.onNodeWithTag("body").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(2, actions.size)
        compose.runOnIdle { assertTrue(actions.single { it.label == "Isolate highlights by colour" }.action()) }
        compose.onNodeWithTag("highlight_isolation_colours").performScrollToIndex(marks.lastIndex)
        compose.onNodeWithText("Mint · #138C20").performClick()
        compose.runOnIdle { assertEquals(marks.last().color, isolation.color) }
        val exit = compose.onNodeWithTag("body").fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        compose.runOnIdle { assertTrue(exit.action()) }
        compose.runOnIdle { assertNull(isolation.color) }
    }

    @Test fun tapIsolatesOnlyMatchingGlyphsAcrossLinesAndPagesAndConsumesTheExitTap() {
        reader()
        val page = state.pages.single { it.text == text }
        val pieces = page.fragments.filter { it.mark == yellow }
        assertTrue(pieces.size > 1)
        val before = compose.onRoot().captureToImage().toPixelMap()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("body").performTouchInput { click(pieces.first().rect.center) }
        advanceFrames(62)
        compose.waitForIdle()
        assertEquals(yellow.color, isolation.color)
        assertTrue(isolation.shade.value in 0.25f..0.50f)
        advanceFrames(69)
        compose.waitForIdle()
        assertEquals(.75f, isolation.shade.value, .001f)
        val during = compose.onRoot().captureToImage().toPixelMap()
        assertEquals(.25f, during[8, 8].red, .02f)
        state.pages.forEach { drawn ->
            val origin = checkNotNull(drawn.placement).origin
            drawn.fragments.forEach { fragment ->
                val center = fragment.rect.center + origin
                val x = center.x.toInt()
                val y = center.y.toInt()
                if (fragment.mark.color == yellow.color) {
                    assertEquals(before[x, y].toArgb(), during[x, y].toArgb())
                } else {
                    assertEquals(before[x, y].blue * .25f, during[x, y].blue, .025f)
                }
            }
        }
        compose.onNodeWithTag("header").performTouchInput { click() }
        advanceFrames(62)
        compose.waitForIdle()
        assertTrue(isolation.shade.value in 0.25f..0.50f)
        assertEquals(yellow.color, isolation.color)
        advanceFrames(69)
        compose.waitForIdle()
        assertNull(isolation.color)
        assertEquals(0, clicks)
        assertEquals(0f, isolation.shade.value, .001f)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("header").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun draggingScrollsWithoutLeavingIsolation() {
        reader()
        val p = state.pages.single { it.text == text }
        compose.onNodeWithTag("body").performTouchInput { click(p.fragments.first().rect.center) }
        compose.waitForIdle()
        compose.onNodeWithTag("pages").performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertTrue(scroll.value > 0)
            assertEquals(yellow.color, isolation.color)
            assertNull(state.sheet)
        }
    }

    @Test fun holdEditsOnlyTheTouchedPassageAndWhitespaceDoesNotHitAMark() {
        reader()
        val p = state.pages.single { it.text == text }
        val spot = p.fragments.first { it.mark == blue }.rect.center
        assertNull(p.hit(Offset(-1f, spot.y)))
        compose.onNodeWithTag("body").performTouchInput { longClick(spot) }
        compose.runOnIdle {
            val edit = checkNotNull(state.sheet)
            assertEquals(blue, edit.entries[edit.index].mark)
            assertEquals("Other", edit.entries[edit.index].text)
            assertNull(isolation.color)
        }
    }
}
