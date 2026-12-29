package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.test.platform.app.InstrumentationRegistry
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HighlightEditorInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val blue = 0xFF64B5F6.toInt()
    private val marks = List(6) { index ->
        val mark = ResponseMark("page", index * 10, index * 10 + 9)
        if (index == 2) mark.copy(color = blue, label = "Blue") else mark
    }
    private val entries = marks.mapIndexed { index, mark -> HighlightEntry(mark, "Passage $index") }
    private val prefsName = "highlighter-test-${java.util.UUID.randomUUID()}"
    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int) =
            super.getSharedPreferences(if (name == "highlight_palette") prefsName else name, mode)
    }
    private var saved = emptyList<ResponseMark>()
    private var erased = emptyList<ResponseMark>()
    private var target: ResponseMark? = null

    @After fun cleanUp() {
        context.deleteSharedPreferences(prefsName)
    }

    private fun mount(list: Boolean = false, retainPalette: Boolean = false) {
        val visible = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalContext provides context) {
                    if (visible.value) {
                        HighlightEditorSheet(
                            entries,
                            0,
                            isNew = false,
                            showList = list,
                            onDismiss = { visible.value = false },
                            onSave = { edits, removed ->
                                saved = edits
                                erased = removed
                                visible.value = false
                            },
                            onJump = {
                                target = it
                                visible.value = false
                            },
                            retainPalette = retainPalette
                        )
                    }
                }
            }
        }
    }

    private fun control(id: String) = compose.onNodeWithTag("highlighter_$id")

    private fun field(id: String): SemanticsNodeInteraction {
        val node = control(id)
        if (id == "hue" || id == "lightness") {
            // System IME insets can still be changing after Compose is idle.
            compose.waitUntil(timeoutMillis = 5_000) { node.performScrollTo().isDisplayed() }
        } else {
            node.performScrollTo()
        }
        return node.assertIsDisplayed()
    }

    private fun enterHexForSliders(value: String) {
        val hex = field("custom_hex")
        hex.performTextReplacement(value)
        hex.performImeAction()
        hex.assertIsNotFocused().assertTextEquals(value)
    }

    private fun tapPassageControl(action: String, index: Int) {
        // At large font scales the list may not have composed this passage yet.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
        control("${action}_$index").assertIsDisplayed().performClick()
    }

    private fun tapFirstGlyph(text: String, scroll: ScrollState = ScrollState(0)) {
        compose.setContent {
            MaterialTheme {
                ResponseActionHost("palette", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true) {
                    ResponseDocument("palette") {
                        Box(Modifier.width(220.dp).horizontalScroll(scroll).width(560.dp)) {
                            ResponsePage("body", AnnotatedString(text), MaterialTheme.typography.bodyLarge) { value, ink, report ->
                                Text(value, ink, onTextLayout = report)
                            }
                        }
                    }
                }
            }
        }
        val field = compose.onNodeWithTag("response_highlight_editor")
        val glyph = field.editorLayout().getBoundingBox(0)
        field.performTouchInput { click(Offset(glyph.left + glyph.width * .75f, glyph.center.y)) }
    }

    private fun SemanticsNodeInteraction.editorLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
        return layouts.single()
    }

    private fun mountScrollableReply(vararg passages: String, scroll: ScrollState = ScrollState(0), codeAt: Int? = null): ResponseHighlights {
        lateinit var reply: ResponseHighlights
        compose.setContent {
            MaterialTheme {
                Column(Modifier.testTag("reply_scroll").height(320.dp).verticalScroll(scroll)) {
                    ResponseActionHost("drag", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true) {
                        reply = checkNotNull(LocalResponseHighlights.current)
                        ResponseDocument("drag") {
                            Column(Modifier.width(184.dp)) {
                                passages.forEachIndexed { index, text ->
                                    val style = MaterialTheme.typography.bodyMedium
                                    val page = if (index == codeAt) "code:$index" else "prose:$index:0"
                                    ResponsePage(page, AnnotatedString(text), style) { value, ink, report ->
                                        Text(value, ink, style = style, onTextLayout = report)
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(480.dp))
                }
            }
        }
        compose.waitForIdle()
        return reply
    }

    private fun assertYellowMarks(reply: ResponseHighlights, vararg expected: ResponseMark) {
        compose.onNodeWithTag("highlight_quick_FFD600").assertIsDisplayed().performTouchInput { click() }
        compose.runOnIdle { assertEquals(expected.toList(), reply.marks) }
    }

    private fun dragAcrossSentences(separator: String, reverse: Boolean) {
        val text = "First. Orange trees bloom.${separator}Bees return in spring! Last."
        val scroll = ScrollState(0)
        val reply = mountScrollableReply(text, scroll = scroll)
        val field = compose.onNodeWithTag("response_highlight_editor")
        val layout = field.editorLayout()
        val start = text.indexOf("Orange")
        val end = if (reverse) text.indexOf('!') else text.indexOf('!') + 1
        assertTrue(layout.getLineForOffset(start) < layout.getLineForOffset(end - 1))
        // Start inside a word, move horizontally past touch slop, then change lines.
        val anchor = if (reverse) end - 2 else start + 1
        val across = if (reverse) text.indexOf("spring") else start + "Orange".lastIndex
        val target = if (reverse) start + 1 else end - 1
        field.performTouchInput {
            down(layout.getBoundingBox(anchor).center)
            moveTo(layout.getBoundingBox(across).center)
            moveTo(layout.getBoundingBox(target).center)
            up()
        }
        val selected = field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertEquals(TextRange(start, end), TextRange(selected.min, selected.max))
        compose.runOnIdle { assertEquals(0, scroll.value) }
        assertYellowMarks(reply, ResponseMark(sharedHighlightPageKey("prose:0:0", text), start, end))
    }

    @Test fun forwardDragSelectsWrappedSentencesThroughPunctuation() = dragAcrossSentences(" ", reverse = false)

    @Test fun reverseDragSelectsAcrossBlankLines() = dragAcrossSentences("\n\n", reverse = true)

    @Test fun briefHoldThenVerticalDragShowsPaletteOnlyAfterRelease() {
        val text = "First.\nOrange trees\nBees hum\nSpring flowers."
        val scroll = ScrollState(0)
        val reply = mountScrollableReply(text, scroll = scroll)
        val field = compose.onNodeWithTag("response_highlight_editor")
        val layout = field.editorLayout()
        val start = text.indexOf("Orange")
        val end = text.indexOf("Spring") + "Spring".length
        val middle = text.indexOf("Bees")
        field.performTouchInput {
            down(layout.getBoundingBox(start + 1).center)
            advanceEventTime(200)
            moveTo(layout.getBoundingBox(middle + 1).center)
            moveTo(layout.getBoundingBox(middle + 2).center)
            moveTo(layout.getBoundingBox(end - 2).center)
        }
        compose.onNodeWithTag("highlight_quick_actions").assertDoesNotExist()
        assertEquals(TextRange(start, end), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        field.performTouchInput { up() }
        compose.runOnIdle { assertEquals(0, scroll.value) }
        assertYellowMarks(reply, ResponseMark(sharedHighlightPageKey("prose:0:0", text), start, end))
    }

    @Test fun edgeHoldContinuesSelectionWhileScrolling() {
        val text = "Skip.\n" + List(22) { "Orange" }.joinToString("\n")
        val scroll = ScrollState(0)
        val reply = mountScrollableReply(text, scroll = scroll)
        val field = compose.onNodeWithTag("response_highlight_editor")
        val layout = field.editorLayout()
        val start = text.indexOf("Orange")
        val anchor = layout.getBoundingBox(start + 1).center
        val viewport = compose.onNodeWithTag("reply_scroll").fetchSemanticsNode().boundsInRoot
        val bottom = viewport.bottom - field.fetchSemanticsNode().boundsInRoot.top
        val initialEnd = layout.getLineEnd(layout.getLineForVerticalPosition(bottom - 1f), visibleEnd = true)
        assertTrue(initialEnd < text.length)
        compose.mainClock.autoAdvance = false
        try {
            field.performTouchInput {
                down(anchor)
                moveTo(layout.getBoundingBox(start + "Orange".lastIndex).center)
                moveTo(anchor.copy(y = bottom - 10.dp.toPx()))
            }
            // Allow layout to catch up while the finger stays still at the edge.
            repeat(10) {
                compose.mainClock.advanceTimeBy(96)
                compose.waitForIdle()
            }
            val held = field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
            field.performTouchInput { up() }
            // The parent scrollable applies the last queued frame after UP. Once delivered,
            // the held edge must not schedule another step or extend the selection.
            compose.mainClock.advanceTimeByFrame()
            val released = field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
            val atRelease = compose.runOnIdle { scroll.value }
            assertTrue(atRelease > 0)
            assertEquals(start, held.start)
            assertTrue(held.end > initialEnd)
            compose.mainClock.advanceTimeBy(400)
            compose.runOnIdle { assertEquals(atRelease, scroll.value) }
            assertEquals(released, field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        } finally {
            compose.mainClock.autoAdvance = true
        }
        val selected = field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertTrue(selected.end > initialEnd)
        assertEquals(layout.getLineEnd(layout.getLineForOffset(selected.end - 1), visibleEnd = true), selected.end)
        assertYellowMarks(reply, ResponseMark(sharedHighlightPageKey("prose:0:0", text), start, selected.end))
    }

    @Test fun cancelledDragDiscardsThePartialSelection() {
        val text = "Orange trees\nSpring flowers."
        val reply = mountScrollableReply(text)
        val field = compose.onNodeWithTag("response_highlight_editor")
        val layout = field.editorLayout()
        val next = text.indexOf("Spring")
        val target = layout.getBoundingBox(next + 1).center
        field.performTouchInput {
            down(layout.getBoundingBox(1).center)
            moveTo(layout.getBoundingBox("Orange".lastIndex).center)
            moveTo(target)
        }
        assertEquals(TextRange(0, next + "Spring".length), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        field.performTouchInput { cancel() }
        compose.onNodeWithTag("highlight_quick_actions").assertDoesNotExist()
        assertTrue(field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange].collapsed)
        compose.runOnIdle { assertTrue(reply.marks.isEmpty()) }
        field.performTouchInput { click(target) }
        assertYellowMarks(reply, ResponseMark(sharedHighlightPageKey("prose:0:0", text), next, next + "Spring".length))
    }

    @Test fun verticalSwipeOnTextScrollsWithoutSelecting() {
        val text = "First\nSecond\nThird\nFourth"
        val scroll = ScrollState(0)
        val reply = mountScrollableReply(text, scroll = scroll)
        val field = compose.onNodeWithTag("response_highlight_editor")
        val layout = field.editorLayout()
        val start = layout.getBoundingBox(text.indexOf("Fourth")).center
        field.performTouchInput {
            down(start)
            moveTo(start.copy(y = layout.getBoundingBox(text.indexOf("Third")).center.y))
            moveTo(start.copy(y = layout.getBoundingBox(0).center.y))
            up()
        }
        compose.onNodeWithTag("highlight_quick_actions").assertDoesNotExist()
        assertTrue(field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange].collapsed)
        compose.runOnIdle {
            assertTrue(scroll.value > 0)
            assertTrue(reply.marks.isEmpty())
        }
    }

    private inner class ThreeParagraphReply {
        private val first = "Skip. Orange trees."
        private val middle = "Bees gather."
        private val last = "Spring flowers. Stop."
        private val scroll = ScrollState(0)
        val reply = mountScrollableReply(first, middle, last, scroll = scroll)
        val fields = compose.onAllNodesWithTag("response_highlight_editor")
        val viewport = compose.onNodeWithTag("reply_scroll")
        val orange = first.indexOf("Orange")
        val flowers = last.indexOf("flowers")

        fun glyph(page: Int, offset: Int): Offset {
            val field = fields[page]
            val origin = viewport.fetchSemanticsNode().boundsInRoot.topLeft
            val position = field.fetchSemanticsNode().boundsInRoot.topLeft - origin
            return position + field.editorLayout().getBoundingBox(offset).center
        }

        fun scrollPastFirstParagraph() {
            val distance = fields[1].fetchSemanticsNode().boundsInRoot.top - viewport.fetchSemanticsNode().boundsInRoot.top
            compose.runOnIdle { scroll.dispatchRawDelta(distance) }
            fields[0].assertIsNotDisplayed()
            fields[1].assertIsDisplayed()
            fields[2].assertIsDisplayed()
        }

        fun assertOrangeThroughFlowers(includePeriod: Boolean = false) {
            assertYellowMarks(
                reply,
                ResponseMark(sharedHighlightPageKey("prose:0:0", first), orange, first.length),
                ResponseMark(sharedHighlightPageKey("prose:1:0", middle), 0, middle.length),
                ResponseMark(sharedHighlightPageKey("prose:2:0", last), 0, last.indexOf('.') + if (includePeriod) 1 else 0)
            )
        }
    }

    @Test fun dragBetweenParagraphsSavesOnlyTheSpannedText() = with(ThreeParagraphReply()) {
        val anchor = glyph(0, orange + 1)
        val across = glyph(0, orange + "Orange".lastIndex)
        val between = glyph(1, 1)
        val target = glyph(2, flowers + 2)
        fun dragPassage() {
            viewport.performTouchInput {
                down(anchor)
                moveTo(across)
                moveTo(between)
                moveTo(target)
                up()
            }
        }
        dragPassage()
        assertOrangeThroughFlowers()
        val mint = compose.runOnIdle {
            reply.marks.map { it.copy(color = 0xFF138C78.toInt(), label = "Mint", opacity = 83) }.also {
                reply.marks = it
                reply.editing = true
            }
        }
        dragPassage()
        compose.onNodeWithTag("highlight_quick_138C78").assertIsDisplayed().assertIsSelected().performTouchInput { click() }
        compose.runOnIdle { assertEquals(mint, reply.marks) }
    }

    private fun extendSelection() {
        compose.onNodeWithTag("highlight_extend").assertIsDisplayed().performTouchInput { click() }
        compose.onNodeWithTag("highlight_extend_cancel").assertIsDisplayed()
    }

    @Test fun combinedSourceDialogKeepsSelectionInItsOwnWindow() {
        val visible = mutableStateOf(true)
        val wording = CombinedWordingPresentation(emptyList(), emptyMap())
        compose.setContent {
            MaterialTheme {
                ResponseActionHost("combined", emptyList(), persistentChatId = null, allowHighlight = true) {
                    ResponseDocument("combined") {
                        Text("Reply behind the dialog")
                        if (visible.value) {
                            CombinedOriginalSourceDialog("Selected passage", setOf("profile"), wording) { visible.value = false }
                        }
                    }
                }
            }
        }
        val passage = compose.onNodeWithText("Selected passage")
        passage.assertIsDisplayed().performTouchInput { longClick() }
        compose.onNodeWithText("Close").performClick()
        passage.assertDoesNotExist()
        compose.onNodeWithText("Reply behind the dialog").assertIsDisplayed().performTouchInput { longClick() }
        compose.runOnIdle { visible.value = true }
        passage.assertIsDisplayed().performTouchInput { longClick() }
    }

    @Test fun toolbarHighlightKeepsPopupTextOutOfTheReplyAcrossModeChanges() {
        val text = "One\ntwo\nthree"
        lateinit var reply: ResponseHighlights
        compose.setContent {
            MaterialTheme {
                ResponseActionHost("reply", emptyList(), persistentChatId = null, allowHighlight = true, reserveToolbar = true) {
                    reply = checkNotNull(LocalResponseHighlights.current)
                    ResponseDocument("reply") {
                        Column(Modifier.fillMaxWidth()) {
                            Text("Heading", Modifier.testTag("reply_heading"))
                            ResponsePage("body", AnnotatedString(text), MaterialTheme.typography.bodyMedium) { value, ink, report ->
                                Text(value, ink.testTag("reply_body"), onTextLayout = report)
                            }
                            // A non-focusable window stays mounted when switching between reading
                            // and editing. Its text must never become a second reply editor.
                            WithoutResponseSelection {
                                Popup(alignment = Alignment.TopEnd) {
                                    ResponsePage("menu", AnnotatedString("Menu"), MaterialTheme.typography.bodyMedium) { value, ink, report ->
                                        Text(value, ink.testTag("popup_label"), onTextLayout = report)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        val heading = compose.onNodeWithTag("reply_heading")
        val start = compose.onNodeWithTag("response_highlight_start")
        val field = compose.onNodeWithTag("response_highlight_editor")
        val label = compose.onNodeWithTag("popup_label")
        label.assertIsDisplayed()
        heading.performTouchInput { click() }
        start.assertIsDisplayed().performTouchInput { click() }
        compose.onAllNodesWithTag("response_highlight_editor").assertCountEquals(1)
        label.assertIsDisplayed()
        val first = field.editorLayout().getBoundingBox(1).center
        field.performTouchInput { click(first) }
        extendSelection()
        val last = field.editorLayout().getBoundingBox(text.lastIndex - 1).center
        field.performTouchInput { click(last) }
        compose.onNodeWithTag("highlight_quick_64B5F6").assertIsDisplayed().performTouchInput { click() }
        compose.closeHighlighter()
        field.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(ResponseMark(sharedHighlightPageKey("body", text), 0, text.length, blue, "Blue"), reply.marks.single())
        }
        // Sorting the normal text selection while the other window is attached used to crash.
        heading.performTouchInput { longClick() }
        label.assertIsDisplayed()
        start.assertIsDisplayed().performClick()
        field.assertIsDisplayed()
        compose.onNodeWithTag("highlight_quick_actions").assertDoesNotExist()
        label.assertIsDisplayed()
    }

    @Test fun multilineExtendAndColourStayIndependentOfDocumentSelection() {
        val text = "One\ntwo\nthree"
        lateinit var reply: ResponseHighlights
        compose.setContent {
            MaterialTheme {
                ResponseActionHost("windows", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true) {
                    reply = checkNotNull(LocalResponseHighlights.current)
                    ResponseDocument("windows") {
                        Column {
                            Text("Heading", Modifier.testTag("document_heading"))
                            ResponsePage("body", AnnotatedString(text), MaterialTheme.typography.bodyMedium) { value, ink, report ->
                                Text(value, ink, onTextLayout = report)
                            }
                        }
                    }
                }
            }
        }
        val field = compose.onNodeWithTag("response_highlight_editor")
        val heading = compose.onNodeWithTag("document_heading")
        field.selectHighlightRange(0, 7)
        compose.onNodeWithTag("highlight_quick_actions").assertIsDisplayed()
        // A long press on a regular Text used to sort popup labels against the
        // document's layout coordinates. Exercise both independent windows.
        heading.performTouchInput { longClick() }
        extendSelection()
        heading.performTouchInput { longClick() }
        val last = field.editorLayout().getBoundingBox(text.lastIndex - 1).center
        field.performTouchInput { click(last) }
        compose.onNodeWithTag("highlight_extend_cancel").assertDoesNotExist()
        compose.onAllNodesWithTag("highlight_quick_actions").assertCountEquals(1)
        compose.onNodeWithTag("highlight_quick_66BB6A").assertIsDisplayed().performTouchInput { click() }
        compose.closeHighlighter()
        compose.runOnIdle {
            val expected = ResponseMark(sharedHighlightPageKey("body", text), 0, text.length, 0xFF66BB6A.toInt(), "Green")
            assertEquals(listOf(expected), reply.marks)
            assertTrue(!reply.editing)
        }
        field.assertDoesNotExist()
        compose.onNodeWithText(text).assertExists()
    }

    @Test fun leavingExtendDiscardsTheDetachedAnchorAndAllowsANewColour() {
        val text = "One\ntwo"
        val reply = mountScrollableReply(text)
        val field = compose.onNodeWithTag("response_highlight_editor")
        field.selectHighlightRange(0, 3)
        val previous = compose.onNodeWithTag("highlight_quick_64B5F6").fetchSemanticsNode()
        val delayed = checkNotNull(previous.config[SemanticsActions.OnClick].action)
        extendSelection()
        val anchor = compose.runOnIdle {
            val stroke = reply.selectionOwner as HighlightStroke
            assertTrue(stroke.extending && stroke.target.placement != null && stroke.target.layout != null)
            reply.editing = false
            stroke.target
        }
        compose.onNodeWithTag("highlight_extend_cancel").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(reply.selectionOwner == null && anchor.placement == null && anchor.layout == null)
            reply.editing = true
        }
        field.selectHighlightRange(4, 7)
        compose.runOnIdle { assertTrue(!delayed() && reply.marks.isEmpty()) }
        compose.onNodeWithTag("highlight_quick_64B5F6").assertIsDisplayed().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(ResponseMark(sharedHighlightPageKey("prose:0:0", text), 4, 7, blue, "Blue"), reply.marks.single())
        }
    }

    @Test fun extendTapAcrossThreeParagraphsPreservesTheChosenEndpoints() = with(ThreeParagraphReply()) {
        val anchor = glyph(0, orange + 1)
        viewport.performTouchInput { click(anchor) }
        extendSelection()
        scrollPastFirstParagraph()
        val target = glyph(2, flowers + 2)
        viewport.performTouchInput { click(target) }
        compose.onNodeWithTag("highlight_extend_cancel").assertDoesNotExist()
        assertOrangeThroughFlowers()
    }

    @Test fun reverseDragKeepsOnePaletteAfterTheEndpointScrollsAway() = with(ThreeParagraphReply()) {
        val anchor = glyph(2, flowers + "flowers".lastIndex)
        val across = glyph(2, flowers)
        val between = glyph(1, 1)
        val target = glyph(0, orange + 1)
        viewport.performTouchInput {
            down(anchor)
            moveTo(across)
            moveTo(between)
            moveTo(target)
            up()
        }
        compose.onNodeWithTag("highlight_quick_actions").assertIsDisplayed()
        scrollPastFirstParagraph()
        compose.onAllNodesWithTag("highlight_quick_actions").assertCountEquals(1)
        compose.onNodeWithTag("highlight_quick_actions").assertIsDisplayed()
        assertOrangeThroughFlowers()
    }

    @Test fun cancellingExtendRestoresThePaletteAndOrdinaryWordTaps() {
        val text = "Orange trees bloom."
        val reply = mountScrollableReply(text)
        val field = compose.onNodeWithTag("response_highlight_editor")
        val layout = field.editorLayout()
        field.performTouchInput { click(layout.getBoundingBox(1).center) }
        extendSelection()
        compose.onNodeWithTag("highlight_extend_cancel").performTouchInput { click() }
        compose.onNodeWithTag("highlight_extend_cancel").assertDoesNotExist()
        compose.onNodeWithTag("highlight_quick_actions").assertIsDisplayed()
        assertEquals(TextRange(0, "Orange".length), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        val start = text.indexOf("bloom")
        field.performTouchInput { click(layout.getBoundingBox(start + 1).center) }
        assertYellowMarks(reply, ResponseMark(sharedHighlightPageKey("prose:0:0", text), start, start + "bloom".length))
    }

    @Test fun extendIgnoresCodeThenGrowsBackwardAndForwardAcrossLines() {
        val text = "Skip. Orange\ntrees bloom. Stop."
        val reply = mountScrollableReply(text, "print(123)", codeAt = 1)
        val fields = compose.onAllNodesWithTag("response_highlight_editor")
        val layout = fields[0].editorLayout()
        fun tapWord(word: String) {
            fields[0].performTouchInput { click(layout.getBoundingBox(text.indexOf(word) + 1).center) }
        }
        tapWord("trees")
        extendSelection()
        val code = fields[1].editorLayout().getBoundingBox(1).center
        fields[1].performTouchInput { click(code) }
        compose.onNodeWithTag("highlight_extend_cancel").assertIsDisplayed()
        tapWord("Orange")
        assertEquals(
            TextRange(text.indexOf("trees") + "trees".length, text.indexOf("Orange")),
            fields[0].fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        )
        extendSelection()
        tapWord("bloom")
        assertYellowMarks(reply, ResponseMark(sharedHighlightPageKey("prose:0:0", text), text.indexOf("Orange"), text.indexOf(". Stop")))
    }

    @Test fun slowSwipeDuringExtendScrollsAndKeepsTheFirstWord() {
        val text = List(25) { "Orange trees" }.joinToString("\n")
        val scroll = ScrollState(0)
        val reply = mountScrollableReply(text, scroll = scroll)
        val field = compose.onNodeWithTag("response_highlight_editor")
        val layout = field.editorLayout()
        val anchor = layout.getBoundingBox(1).center
        field.performTouchInput { click(anchor) }
        extendSelection()
        val viewport = compose.onNodeWithTag("reply_scroll")
        val height = viewport.fetchSemanticsNode().boundsInRoot.height
        viewport.performTouchInput {
            down(Offset(anchor.x, height * .75f))
            advanceEventTime(200)
            moveTo(Offset(anchor.x, height * .6f), 100)
            moveTo(Offset(anchor.x, height * .25f), 200)
            advanceEventTime(200)
            up()
        }
        compose.onNodeWithTag("highlight_extend_cancel").assertIsDisplayed()
        val distance = compose.runOnIdle { scroll.value }
        assertTrue(distance > layout.getLineBottom(0))
        val line = layout.getLineForVerticalPosition(distance + height / 2f)
        val target = layout.getBoundingBox(layout.getLineStart(line) + 1).center
        viewport.performTouchInput { click(target.copy(y = target.y - distance)) }
        val end = layout.getLineStart(line) + "Orange".length
        assertYellowMarks(reply, ResponseMark(sharedHighlightPageKey("prose:0:0", text), 0, end))
    }

    @Test fun sentenceActionIncludesPunctuationWithoutSurroundingSpaces() {
        val sentence = "Orange trees bloom in spring!"
        val text = "First.  $sentence  Last."
        val reply = mountScrollableReply(text)
        val field = compose.onNodeWithTag("response_highlight_editor")
        val word = field.editorLayout().getBoundingBox(text.indexOf("bloom") + 1).center
        field.performTouchInput { click(word) }
        compose.onNodeWithTag("highlight_sentence").assertIsDisplayed().performTouchInput { click() }
        val start = text.indexOf(sentence)
        assertYellowMarks(reply, ResponseMark(sharedHighlightPageKey("prose:0:0", text), start, start + sentence.length))
    }

    @Test fun extendToMixedDirectionWordIncludesBothVisualEdges() {
        val text = "Start here\nHi שלום!"
        val reply = mountScrollableReply(text)
        val field = compose.onNodeWithTag("response_highlight_editor")
        val layout = field.editorLayout()
        val start = text.indexOf("here")
        val end = text.indexOf('!')
        fun tap(index: Int, fraction: Float) {
            val box = layout.getBoundingBox(index)
            field.performTouchInput { click(box.center.copy(x = box.left + box.width * fraction)) }
        }
        tap(end - 1, .1f)
        assertEquals(TextRange(text.indexOf("שלום"), end), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        tap(start + 1, .5f)
        extendSelection()
        tap(text.indexOf("שלום"), .9f)
        assertYellowMarks(reply, ResponseMark(sharedHighlightPageKey("prose:0:0", text), start, end))
    }

    @Test fun joinedEmojiAndAdjacentWordsKeepSeparateEndpoints() {
        val developer = "👩‍💻"
        val astronaut = "👩🏻‍🚀"
        val text = "go${developer}up\nHi $astronaut"
        val reply = mountScrollableReply(text)
        val field = compose.onNodeWithTag("response_highlight_editor")
        val layout = field.editorLayout()
        fun select(token: String) {
            val start = text.indexOf(token)
            val point = layout.getBoundingBox(start).center
            field.performTouchInput {
                // These are three independent word selections, not a double or triple tap.
                advanceEventTime(500)
                click(point)
            }
            assertEquals(TextRange(start, start + token.length), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        }
        select("go")
        select("up")
        select(developer)
        extendSelection()
        field.performTouchInput { click(layout.getBoundingBox(text.indexOf(astronaut)).center) }
        assertYellowMarks(reply, ResponseMark(sharedHighlightPageKey("prose:0:0", text), text.indexOf(developer), text.length))
    }

    @Test fun extendingBackwardThenChoosingSentencePreservesEveryParagraph() = with(ThreeParagraphReply()) {
        val start = glyph(2, flowers + 1)
        viewport.performTouchInput { click(start) }
        extendSelection()
        val end = glyph(0, orange + 1)
        viewport.performTouchInput { click(end) }
        compose.onNodeWithTag("highlight_sentence").assertIsDisplayed().performTouchInput { click() }
        assertOrangeThroughFlowers(includePeriod = true)
    }

    @Test fun tapSelectsWholeSupplementaryCharacter() {
        tapFirstGlyph("💝 Smile")
        val field = compose.onNodeWithTag("response_highlight_editor")
        assertEquals(TextRange(0, 2), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        compose.onNodeWithTag("highlight_quick_actions").assertIsDisplayed()
    }

    @Test fun paletteTracksSelectionAcrossHorizontalScroll() {
        val scroll = ScrollState(0)
        tapFirstGlyph("Word followed by more text in a wide cell", scroll)
        val palette = compose.onNodeWithTag("highlight_quick_actions")
        palette.assertIsDisplayed()
        compose.runOnIdle { scroll.dispatchRawDelta(scroll.maxValue.toFloat()) }
        palette.assertDoesNotExist()
        compose.runOnIdle { scroll.dispatchRawDelta(-scroll.maxValue.toFloat()) }
        palette.assertIsDisplayed()
    }

    @Test fun quickColourOnCollapsedReplyKeepsTheFullRangeWhenExpanded() {
        val text = buildAnnotatedString {
            withStyle(ParagraphStyle()) { append("Shown") }
            withStyle(ParagraphStyle()) { append("Hidden") }
        }
        val expanded = mutableStateOf(false)
        lateinit var state: ResponseHighlights
        compose.setContent {
            MaterialTheme {
                ResponseActionHost("clipped", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true) {
                    state = checkNotNull(LocalResponseHighlights.current)
                    ResponseDocument("clipped") {
                        ResponsePage("body", text, MaterialTheme.typography.bodyLarge) { value, ink, report ->
                            Text(value, ink, maxLines = if (expanded.value) Int.MAX_VALUE else 1, onTextLayout = report)
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("response_highlight_editor").selectHighlightRange(1, text.length)
        compose.onNodeWithTag("highlight_quick_64B5F6").performTouchInput { click() }
        compose.closeHighlighter()
        compose.runOnIdle {
            assertEquals(ResponseMark(sharedHighlightPageKey("body", text.text), 1, text.length, blue, "Blue"), state.marks.single())
            val page = state.pages.single()
            assertTrue(page.fragments.isNotEmpty())
            assertEquals(1, page.fragments.map { it.rect.top }.distinct().size)
            expanded.value = true
        }
        compose.runOnIdle {
            assertEquals(2, state.pages.single().fragments.map { it.rect.top }.distinct().size)
            assertEquals(text.length, state.marks.single().end)
        }
    }

    @Test fun partialEmojiSelectionDoesNotOpenPaletteAndNextValidSelectionCanRecolour() {
        tapFirstGlyph("💝 Smile")
        val field = compose.onNodeWithTag("response_highlight_editor")
        field.selectHighlightRange(0, 1)
        compose.onNodeWithTag("highlight_quick_actions").assertDoesNotExist()
        field.selectHighlightRange(2, 0)
        compose.onNodeWithTag("highlight_quick_64B5F6").performTouchInput { click() }
        compose.closeHighlighter()
        field.assertDoesNotExist()
        compose.onNodeWithText("💝 Smile").assertExists()
    }

    @Test fun lineBreakAloneHasNoPaletteAndTheNextWordCanBeHighlighted() {
        tapFirstGlyph("One\nTwo")
        val field = compose.onNodeWithTag("response_highlight_editor")
        field.selectHighlightRange(3, 4)
        compose.onNodeWithTag("highlight_quick_actions").assertDoesNotExist()
        field.selectHighlightRange(4, 7)
        compose.onNodeWithTag("highlight_quick_64B5F6").performTouchInput { click() }
        compose.closeHighlighter()
        field.assertDoesNotExist()
        compose.onNodeWithText("One\nTwo").assertExists()
    }

    @Test fun invalidSliderProgressKeepsTheDraftAndAllowsFurtherColourChanges() {
        mount()
        field("opacity").performSemanticsAction(SemanticsActions.SetProgress) { it(73f) }
        field("opacity").performSemanticsAction(SemanticsActions.SetProgress) { it(Float.NaN) }
        field("custom").performClick()
        enterHexForSliders("#FF0000")
        field("hue").performSemanticsAction(SemanticsActions.SetProgress) { it(Float.NaN) }
        field("lightness").performSemanticsAction(SemanticsActions.SetProgress) { it(Float.NaN) }
        control("custom_hex").assertTextEquals("#FF0000")
        field("hue").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(120f)) }
        field("lightness").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.25f)) }
        control("custom_hex").assertTextEquals("#008000")
        control("use_colour").performClick()
        control("done").performClick()
        compose.runOnIdle {
            assertEquals(0xFF008000.toInt(), saved.first().color)
            assertEquals(73, saved.first().opacity)
            assertEquals(marks.drop(1), saved.drop(1))
        }
    }

    @Test fun penAndOpacityOnlyAffectMatchingColourWhenScopeIsEnabled() {
        mount()
        field("pen_B29AFF").performClick().assertIsSelected()
        field("opacity").performSemanticsAction(SemanticsActions.SetProgress) { it(83f) }
        field("bulk").performClick()
        val expected = marks.map { if (it.color == blue) it else it.copy(color = 0xFFB29AFF.toInt(), label = "Lavender", opacity = 83) }
        control("done").performSemanticsAction(SemanticsActions.OnClick) { click ->
            assertTrue(click())
            assertEquals("Save must hand off the draft before the next animation frame", expected, saved)
        }
        control("sheet").assertDoesNotExist()
        compose.runOnIdle { assertEquals(expected, saved) }
    }

    @Test fun validateNamedCustomColourAndSaveItForReuse() {
        mount(retainPalette = true)
        field("custom").performClick()
        field("custom_hex").performTextReplacement("#12")
        control("use_colour").assertIsNotEnabled()
        field("custom_hex").performTextReplacement("#11223344")
        control("custom_hex").assertTextEquals("#11223344")
        control("use_colour").assertIsNotEnabled()
        field("custom_hex").performTextReplacement("ABC123")
        field("custom_name").performTextReplacement("Lime")
        control("use_colour").performClick()
        val palette = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        compose.waitUntil(timeoutMillis = 5_000) { palette.contains("Lime") }
        assertEquals(0xFFABC123.toInt(), palette.getInt("Lime", 0))
        control("done").performClick()
        compose.runOnIdle {
            assertEquals(marks.first().copy(color = 0xFFABC123.toInt(), label = "Lime"), saved.first())
            assertEquals(marks.drop(1), saved.drop(1))
        }
    }

    @Test fun changingLightnessPreservesGreyUntilHueIsAdjusted() {
        mount()
        field("custom").performClick()
        enterHexForSliders("#808080")
        field("lightness").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.25f)) }
        control("custom_hex").assertTextEquals("#404040")
        field("hue").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(120f)) }
        control("use_colour").performClick()
        control("done").performClick()
        compose.runOnIdle {
            val colour = Color(saved.first().color)
            assertTrue(colour.green > colour.red && colour.green > colour.blue)
        }
    }

    @Test fun temporaryReplyCanUseACustomColourWithoutRetainingItsName() {
        mount(retainPalette = false)
        field("custom").performClick()
        field("custom_hex").performTextReplacement("#ABC123")
        field("custom_name").performTextReplacement("Private note")
        control("use_colour").performClick()
        control("done").performClick()
        compose.runOnIdle { assertEquals("Private note", saved.first().label) }
        assertTrue(context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).all.isEmpty())
    }

    private fun recolourThenEraseNext(group: Boolean) {
        val reply = ResponseHighlights(readOnly = false)
        reply.marks = marks
        reply.otherPassage = { "Passage ${marks.indexOf(it)}" }
        reply.open(marks[2])
        var commits = 0
        var count = 0
        reply.commit = { result, removed ->
            saved = result
            count = removed
            commits++
        }
        compose.setContent { MaterialTheme { HighlightSheetForReply(reply) } }
        field("pen_FFD600").performClick()
        field("opacity").performSemanticsAction(SemanticsActions.SetProgress) { it(72f) }
        field("next").performClick()
        compose.onNodeWithText("Passage 3").assertExists()
        if (group) field("bulk").performClick()
        control("erase").performClick()
        if (group) {
            compose.runOnIdle { assertEquals(0, commits) }
            control("confirm_erase").performClick()
        }
        compose.runOnIdle {
            val retained = marks[2].copy(color = marks[0].color, label = "Yellow", opacity = 72)
            val expected = if (group) listOf(retained) else (marks - marks[3]).map { if (it == marks[2]) retained else it }
            assertEquals(1, commits)
            assertEquals(marks.size - expected.size, count)
            assertEquals(expected, saved)
        }
    }

    @Test fun erasingOnePassageKeepsAnotherPassagesNewColour() = recolourThenEraseNext(group = false)

    @Test fun erasingAColourUsesTheOriginalGroupAndKeepsStagedChanges() = recolourThenEraseNext(group = true)

    @Test fun navigationWrapsAndGroupEraseRequiresConfirmation() {
        mount()
        field("previous").performClick()
        compose.onNodeWithText("Passage 5").assertExists()
        field("next").performClick()
        compose.onNodeWithText("Passage 0").assertExists()
        field("bulk").performClick()
        control("erase").performClick()
        compose.runOnIdle { assertTrue(erased.isEmpty()) }
        control("confirm_erase").performClick()
        compose.runOnIdle { assertEquals(marks.filterNot { it.color == blue }, erased) }
    }

    @Test fun browseThenJumpToOriginalPassage() {
        mount(list = true)
        tapPassageControl("jump", 2)
        compose.runOnIdle { assertEquals(marks[2], target) }
    }

    @Test fun browseAndEditPreservesOtherMarks() {
        mount(list = true)
        tapPassageControl("edit", 2)
        field("pen_64B5F6").assertIsSelected()
        field("pen_66BB6A").performClick()
        control("done").performClick()
        compose.runOnIdle {
            assertEquals(marks.map { if (it.color == blue) it.copy(color = 0xFF66BB6A.toInt(), label = "Green") else it }, saved)
        }
    }

    @Test fun clearAllRequiresConfirmation() {
        mount(list = true)
        control("clear_all").performClick()
        compose.runOnIdle { assertTrue(erased.isEmpty()) }
        control("confirm_erase").performClick()
        compose.runOnIdle { assertEquals(marks, erased) }
    }
}
