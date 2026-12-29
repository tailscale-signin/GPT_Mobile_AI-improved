package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.os.Looper
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.data.conversation.responsePageKey
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.presentation.ui.home.FavoriteCardPreview
import dev.chungjungsoo.gptmobile.presentation.ui.home.FavoritePreview
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

// Static phase names survive a transport disconnect without recording any reply text.
private const val SELECTION_TRACE = "ResponseSelection"

// The read-only editor uses source offsets. Selecting transformed offsets also creates
// platform selection handles, which can cover the action as focus changes paragraphs.
internal fun SemanticsNodeInteraction.selectHighlightRange(start: Int, end: Int) {
    // Focus the intended field directly. A centre tap can land beyond a short line.
    Log.i(SELECTION_TRACE, "Requesting focus")
    performSemanticsAction(SemanticsActions.RequestFocus) { request -> assertTrue(request()) }
    assertIsFocused()
    Log.i(SELECTION_TRACE, "Setting selection")
    performSemanticsAction(SemanticsActions.SetSelection) { select ->
        assertTrue(select(start, end, true))
    }
    assertEquals(TextRange(start, end), fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
}

/** A quick colour keeps the palette open for another change. Its close button ends the selection. */
internal fun SemanticsNodeInteractionsProvider.closeHighlighter() {
    onNodeWithTag("highlight_quick_actions").assertIsDisplayed()
    onNode(hasContentDescription("Cancel") and hasAnyAncestor(hasTestTag("highlight_quick_actions")))
        .performSemanticsAction(SemanticsActions.OnClick) { close -> assertTrue(close()) }
    onNodeWithTag("highlight_quick_actions").assertDoesNotExist()
}

class ResponseActionsInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val identity = mutableStateOf("revision 1")
    private var nestedClicks = 0
    private var actionClicks = 0

    @Test fun favoritePreviewRendersTheOriginalResponseInsteadOfTheSearchSnippet() {
        val original = "Full response " + "word ".repeat(60) + "highlighted ending"
        val chatId = kotlin.random.Random.nextInt(1_000_000_000, Int.MAX_VALUE)
        val snippet = MessageV2(id = 42, chatId = chatId, platformType = "profile", content = original.take(240))
        val plain = snippet.copy(id = 43, content = "Unmarked search snippet")
        val root = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir
        val owner = "${snippet.id}:::${snippet.activeRevisionIndex}:"
        val store = ResponseHighlightStore.forResponse(root, chatId, owner, editIndex = 0)
        val page = responsePageKey("shared-response-v2", "prose:0:0", original)
        val marks = listOf(ResponseMark(page, original.indexOf("highlighted ending"), original.length))
        // Only a saved highlight warrants loading the full reply for a card.
        store.save(emptyList(), marks)
        try {
            compose.setContent {
                MaterialTheme {
                    Column {
                        FavoriteCardPreview(plain) { error("An unmarked card should keep its snippet") }
                        FavoriteCardPreview(snippet) {
                            FavoritePreview(snippet.copy(content = original), persistHighlights = true)
                        }
                    }
                }
            }
            // Highlight lookup and Markdown preparation run outside the Compose clock.
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText(original, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(plain.content).assertIsDisplayed()
            compose.onNodeWithText(original, substring = true).assertIsDisplayed()
        } finally {
            store.save(marks, emptyList())
        }
    }

    @Test fun promptTapShowsItsOwnTimeWithoutMovingEitherBubbleLayer() {
        val sentAt = 1_700_000_000_000L
        compose.setContent {
            MaterialTheme {
                UserChatBubble(text = "Choose a palette", timestamp = sentAt)
            }
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val backing = bounds("user_prompt_backing")
        val face = bounds("user_prompt_face")
        assertTrue(backing.left < face.left && backing.right > face.right)
        assertTrue(backing.bottom - face.bottom > face.top - backing.top)
        val time = formatMessageTimestamp(sentAt)
        compose.onNodeWithText(time).assertDoesNotExist()
        compose.onNodeWithText("Choose a palette").performTouchInput { click() }
        compose.onNodeWithText(time).assertIsDisplayed()
        assertEquals(backing, bounds("user_prompt_backing"))
        assertEquals(face, bounds("user_prompt_face"))
        assertTrue(bounds("response_time").top >= backing.bottom)
        compose.onNodeWithText("Choose a palette").performTouchInput { click() }
        compose.onNodeWithText(time).assertDoesNotExist()
    }

    private fun showReply() {
        compose.setContent {
            MaterialTheme {
                ResponseActionHost(
                    identity.value,
                    listOf(BubbleAction("Edit reply", Icons.Rounded.Edit) { actionClicks++ }),
                    persistentChatId = null,
                    allowHighlight = true
                ) {
                    Column {
                        ResponseDocument(identity.value) {
                            ResponsePage("body", AnnotatedString("Word Word"), MaterialTheme.typography.bodyLarge) { text, ink, report ->
                                Text(text, Modifier.fillMaxWidth().testTag("body").then(ink), onTextLayout = report)
                            }
                        }
                        TextButton(onClick = { nestedClicks++ }) { Text("Citation") }
                    }
                }
            }
        }
    }

    @Test fun shortTapRevealsActionButChildTapAndLongPressDoNot() {
        showReply()
        compose.onNodeWithTag("response_actions").assertDoesNotExist()
        compose.onNodeWithText("Citation").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, nestedClicks) }
        compose.onNodeWithTag("response_actions").assertDoesNotExist()
        compose.onNodeWithTag("body").performTouchInput {
            down(center)
            advanceEventTime(1200)
            up()
        }
        compose.onNodeWithTag("response_actions").assertDoesNotExist()
        compose.onNodeWithTag("body").performTouchInput { click() }
        compose.onNodeWithContentDescription("Edit reply").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, actionClicks) }
        compose.onNodeWithTag("response_actions").assertDoesNotExist()
    }

    @Test fun markingOnlySecondOccurrencePreservesTextAndChangingRevisionClearsTemporaryMark() {
        showReply()
        compose.onNodeWithTag("body").performTouchInput { click() }
        compose.onNodeWithContentDescription("Highlight").performClick()
        compose.onNodeWithTag("response_highlight_editor").selectHighlightRange(5, 9)
        // Exercise focus transfer through pointer down/up, not just the semantics callback.
        compose.onNodeWithText("Highlight").performTouchInput { click() }
        compose.onNodeWithTag("highlighter_sheet").assertIsDisplayed()
        compose.onNodeWithTag("highlighter_done").performClick()
        val marked = compose.onNodeWithTag("body").fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertEquals("Word Word", marked.text)
        assertEquals(5, marked.spanStyles.single().start)
        assertEquals(9, marked.spanStyles.single().end)
        compose.runOnIdle { identity.value = "revision 2" }
        compose.onNodeWithTag("response_actions").assertDoesNotExist()
        val clean = compose.onNodeWithTag("body").fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertEquals(0, clean.spanStyles.size)
    }

    @Test fun movingBetweenParagraphsKeepsOnlyTheLatestSelectionAction() {
        val passages = listOf("First passage", "Next passage")
        val rendered = passages.map { AtomicReference<AnnotatedString?>() }
        Log.i(SELECTION_TRACE, "Mounting document")
        compose.setContent {
            MaterialTheme {
                ResponseActionHost("reply", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true) {
                    // The selection container positions its direct children at the same origin.
                    // Match the single layout root that ChatMarkdown supplies to the document.
                    ResponseDocument("reply") {
                        Column(Modifier.fillMaxWidth()) {
                            passages.forEachIndexed { index, body ->
                                ResponsePage(body, AnnotatedString(body), MaterialTheme.typography.bodyLarge) { text, ink, report ->
                                    Text(text, ink.testTag("rendered_passage_$index"), onTextLayout = { layout ->
                                        report(layout)
                                        rendered[index].set(layout.layoutInput.text)
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
        val fields = compose.onAllNodesWithTag("response_highlight_editor")
        fun assertSeparatePassages() {
            val first = fields[0].assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val next = fields[1].assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("The second editor must be below the first", first.bottom <= next.top)
        }
        repeat(2) { index ->
            assertSeparatePassages()
            Log.i(SELECTION_TRACE, "Selecting paragraph $index")
            fields[index].selectHighlightRange(0, 4)
            compose.onNodeWithText("Highlight").assertIsDisplayed()
        }
        Log.i(SELECTION_TRACE, "Opening editor")
        compose.onNodeWithText("Highlight").performTouchInput { click() }
        compose.onNodeWithTag("highlighter_preview").assertTextEquals("Next")
        // Ignore text measured before edit mode started. Wait for both actual
        // Text layouts without repeatedly asking Espresso to idle the dialog.
        rendered.forEach { it.set(null) }
        val finished = CountDownLatch(1)
        val runner = Thread.currentThread()
        thread(isDaemon = true, name = "selection-test-sample") {
            if (!finished.await(8, TimeUnit.SECONDS)) {
                // One bounded sample survives a lost ADB connection. No text or arguments.
                for (target in listOf(Looper.getMainLooper().thread, runner)) {
                    val frames = target.stackTrace.take(14).joinToString { "${it.className}.${it.methodName}" }
                    Log.i(SELECTION_TRACE, "Pending selection ${target.state} $frames")
                }
            }
        }
        try {
            Log.i(SELECTION_TRACE, "Saving selection")
            compose.onNodeWithTag("highlighter_done").performClick()
            Log.i(SELECTION_TRACE, "Waiting for both passage layouts")
            compose.waitUntil(timeoutMillis = 10_000) { rendered.all { it.get() != null } }
            Log.i(SELECTION_TRACE, "Checking rendered spans")
            compose.onNodeWithTag("highlighter_sheet").assertDoesNotExist()
            compose.onNodeWithTag("response_highlight_editor").assertDoesNotExist()
            val texts = passages.mapIndexed { index, passage ->
                val node = compose.onNodeWithTag("rendered_passage_$index", useUnmergedTree = true)
                val text = node.assertTextEquals(passage).fetchSemanticsNode().config[SemanticsProperties.Text].single()
                assertEquals(requireNotNull(rendered[index].get()).spanStyles, text.spanStyles)
                text
            }
            assertTrue(texts.first().spanStyles.isEmpty())
            assertEquals(0, texts.last().spanStyles.single().start)
            assertEquals(4, texts.last().spanStyles.single().end)
            Log.i(SELECTION_TRACE, "Verified both passages")
        } catch (failure: Throwable) {
            Log.i(SELECTION_TRACE, "Selection failure ${failure.javaClass.simpleName}")
            throw failure
        } finally {
            finished.countDown()
        }
    }

    @Test fun repeatedParagraphStaysWithItsTextPartWhenCitationCardsAreHidden() {
        val saved = mutableStateOf(false)
        val line = "Repeated passage"
        val offset = line.length + 2
        compose.setContent {
            MaterialTheme {
                ResponseActionHost("same-reply", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true) {
                    Column {
                        // Part zero and the second citation block of part one both
                        // contain this line at the same absolute position.
                        repeat(3) { index ->
                            val start = if (index == 2 && !saved.value) offset else 0
                            val local = if (index == 1) 0 else offset - start
                            CompositionLocalProvider(
                                LocalHighlightPart provides if (index == 0) 0 else 1,
                                LocalHighlightStart provides start
                            ) {
                                ResponseDocument(if (saved.value) "favourite" else "chat:$index") {
                                    MarkdownResponsePage({ base -> "prose:${base + local}:0" }, AnnotatedString(line), MaterialTheme.typography.bodyLarge) { text, ink, report ->
                                        Text(text, Modifier.testTag("part_$index").then(ink), onTextLayout = report)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.onAllNodesWithTag("response_highlight_editor")[2].selectHighlightRange(0, 8)
        compose.onNodeWithText("Highlight").performTouchInput { click() }
        compose.onNodeWithTag("highlighter_done").performClick()
        repeat(2) { pass ->
            if (pass == 1) compose.runOnIdle { saved.value = true }
            repeat(3) { index ->
                val text = compose.onNodeWithTag("part_$index").fetchSemanticsNode().config[SemanticsProperties.Text].single()
                assertEquals(line, text.text)
                assertEquals(if (index == 2) 1 else 0, text.spanStyles.size)
                if (index == 2) assertEquals(8, text.spanStyles.single().end)
            }
        }
    }

    @Test fun tapWordAndQuickColourMarkOnlyTheTouchedOccurrenceEvenOnAFullToolbar() {
        lateinit var state: ResponseHighlights
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(320.dp)) {
                    ResponseActionHost(
                        "quick",
                        List(8) { BubbleAction("Action $it", Icons.Rounded.Edit) {} },
                        persistentChatId = null,
                        allowHighlight = true,
                        reserveToolbar = true,
                        timestamp = "02:10 PM"
                    ) {
                        state = checkNotNull(LocalResponseHighlights.current)
                        ResponseDocument("quick") {
                            ResponsePage("body", AnnotatedString("Word Word"), MaterialTheme.typography.bodyLarge) { text, ink, report ->
                                Text(text, ink.fillMaxWidth().testTag("quick_body"), onTextLayout = report)
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("quick_body").performTouchInput { click() }
        compose.onNodeWithTag("response_action_overflow").assertIsDisplayed()
        compose.onNodeWithContentDescription("Highlight").assertIsDisplayed().performClick()
        val field = compose.onNodeWithTag("response_highlight_editor")
        val layouts = mutableListOf<TextLayoutResult>()
        field.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
        val target = layouts.single().getBoundingBox(7).center
        field.performTouchInput { click(target) }
        assertEquals(TextRange(5, 9), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        compose.onNodeWithContentDescription("Highlight in Blue").assertIsDisplayed().performTouchInput { click() }
        compose.onNodeWithTag("highlighter_sheet").assertDoesNotExist()
        compose.closeHighlighter()
        compose.onNodeWithTag("response_highlight_editor").assertDoesNotExist()
        compose.runOnIdle {
            val mark = state.marks.single()
            assertEquals(5, mark.start)
            assertEquals(9, mark.end)
            assertEquals(0xFF64B5F6.toInt(), mark.color)
        }
        // The marker still adds another passage on a reply that already has ink.
        compose.onNodeWithContentDescription("Highlight").assertIsDisplayed().performClick()
        field.selectHighlightRange(0, 4)
        compose.onNodeWithContentDescription("Highlight in Pink").performClick()
        compose.runOnIdle { assertEquals(setOf("Pink", "Blue"), state.marks.map { it.label }.toSet()) }
    }

    @Test fun selectedCustomInkStaysVisibleAndEditingPreservesItsStrength() {
        lateinit var state: ResponseHighlights
        val mint = ResponseMark(sharedHighlightPageKey("body", "Mint word"), 0, 9, 0xFF138C78.toInt(), "Mint", 83)
        val recent = mint.copy(page = "elsewhere", color = 0xFF663311.toInt(), label = "Mint", opacity = 22)
        compose.setContent {
            MaterialTheme {
                HighlightIsolationHost {
                    ResponseActionHost("edit", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true) {
                        state = checkNotNull(LocalResponseHighlights.current)
                        ResponseDocument("edit") {
                            ResponsePage("body", AnnotatedString("Mint word"), MaterialTheme.typography.bodyLarge) { text, ink, report ->
                                Text(text, ink, onTextLayout = report)
                            }
                        }
                    }
                }
            }
        }
        compose.runOnIdle { state.marks = listOf(mint, recent) }
        compose.onNodeWithTag("response_highlight_editor").selectHighlightRange(0, 4)
        compose.onNodeWithTag("highlight_quick_138C78").assertIsSelected().assertIsDisplayed()
        compose.onNodeWithText("Highlight").performTouchInput { click() }
        compose.runOnIdle { assertEquals(mint.copy(end = 4), state.sheet?.entries?.single()?.mark) }
        compose.onNodeWithTag("highlighter_done").performClick()
        compose.runOnIdle {
            assertEquals(listOf(mint, recent), state.marks)
            state.editing = true
        }
        compose.onNodeWithTag("response_highlight_editor").selectHighlightRange(0, 4)
        compose.onNodeWithContentDescription("Highlight in #663311 · Mint").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(recent, mint.copy(start = 4), mint.copy(end = 4, color = recent.color, label = recent.label)), state.marks)
        }
    }

    @Test fun quickColourCanBeUndoneWithoutLeavingTheReply() {
        lateinit var state: ResponseHighlights
        compose.setContent {
            MaterialTheme {
                HighlightIsolationHost {
                    ResponseActionHost("undo", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true) {
                        state = checkNotNull(LocalResponseHighlights.current)
                        ResponseDocument("undo") {
                            ResponsePage("body", AnnotatedString("Green word"), MaterialTheme.typography.bodyLarge) { text, ink, report ->
                                Text(text, ink.testTag("undo_body"), onTextLayout = report)
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("response_highlight_editor").selectHighlightRange(0, 5)
        // Keep the short-lived Undo action on screen while the toolbar exits.
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription("Highlight in Green").performClick()
            repeat(20) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            compose.runOnIdle { assertEquals("Green", state.marks.single().label) }
            compose.onNodeWithText("Undo").assertIsDisplayed().performClick()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.runOnIdle { assertTrue(state.marks.isEmpty()) }
        compose.closeHighlighter()
        compose.onNodeWithTag("undo_body").assertTextEquals("Green word")
        compose.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test fun switchingRepliesClosesTheOldPaletteAndSelection() {
        val replies = arrayOfNulls<ResponseHighlights>(2)
        compose.setContent {
            MaterialTheme {
                HighlightIsolationHost {
                    Column {
                        repeat(2) { index ->
                            ResponseActionHost(
                                "reply-$index",
                                emptyList(),
                                persistentChatId = null,
                                allowHighlight = true,
                                startHighlight = index == 0,
                                pinRevisions = true
                            ) {
                                replies[index] = checkNotNull(LocalResponseHighlights.current)
                                ResponseDocument("reply-$index") {
                                    ResponsePage("body", AnnotatedString("Word $index"), MaterialTheme.typography.bodyLarge) { text, ink, report ->
                                        Text(text, ink.fillMaxWidth(), onTextLayout = report)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        val editor = compose.onNodeWithTag("response_highlight_editor")
        editor.selectHighlightRange(0, 4)
        compose.onNodeWithContentDescription("Highlight in Green").assertIsDisplayed()
        compose.onNodeWithTag("response_highlight_start").performClick()
        compose.runOnIdle {
            assertTrue(replies[0]?.editing == false)
            assertTrue(replies[0]?.selectionOwner == null)
            assertTrue(replies[1]?.editing == true)
        }
        compose.onNodeWithContentDescription("Highlight in Green").assertDoesNotExist()
        editor.selectHighlightRange(0, 4)
        compose.onNodeWithContentDescription("Highlight in Blue").performClick()
        compose.runOnIdle {
            assertTrue(checkNotNull(replies[0]).marks.isEmpty())
            assertEquals("Blue", checkNotNull(replies[1]).marks.single().label)
        }
    }

    @Test fun replacingAnIsolatedReplyClearsOnlyItsOwnShade() {
        val identity = mutableStateOf("first")
        val enabled = mutableStateOf(true)
        lateinit var state: ResponseHighlights
        lateinit var isolation: HighlightIsolation
        compose.setContent {
            MaterialTheme {
                HighlightIsolationHost {
                    isolation = checkNotNull(LocalHighlightIsolation.current)
                    ResponseActionHost(identity.value, emptyList(), persistentChatId = null, allowHighlight = enabled.value) {
                        state = checkNotNull(LocalResponseHighlights.current)
                        Text(identity.value)
                    }
                }
            }
        }
        val green = 0xFF66BB6A.toInt()
        compose.runOnIdle { isolation.enter(green, state.owner) }
        compose.runOnIdle {
            assertEquals(green, isolation.color)
            identity.value = "second"
        }
        compose.runOnIdle {
            assertTrue(isolation.color == null && isolation.shade.value == 0f)
            isolation.enter(green, Any())
        }
        compose.runOnIdle { identity.value = "third" }
        compose.runOnIdle {
            assertEquals(green, isolation.color)
            isolation.exit()
        }
        compose.runOnIdle { isolation.enter(green, state.owner) }
        compose.runOnIdle { enabled.value = false }
        compose.runOnIdle { assertTrue(isolation.color == null && isolation.shade.value == 0f) }
    }

    private fun showPinEditor(): ResponseHighlights {
        lateinit var state: ResponseHighlights
        compose.setContent {
            MaterialTheme {
                HighlightIsolationHost {
                    ResponseActionHost("pin", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true, pinRevisions = true) {
                        state = checkNotNull(LocalResponseHighlights.current)
                        ResponseDocument("pin") {
                            ResponsePage("body", AnnotatedString("One Two Three"), MaterialTheme.typography.bodyLarge) { text, ink, report ->
                                Text(text, ink, onTextLayout = report)
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        return state
    }

    @Test fun undoPreservesTheNextPinnedSelection() {
        val state = showPinEditor()
        val field = compose.onNodeWithTag("response_highlight_editor")
        field.selectHighlightRange(0, 3)
        compose.onNodeWithContentDescription("Keep highlighter open").performClick()
        compose.onNodeWithContentDescription("Highlight in Green").performClick()
        compose.runOnIdle { assertEquals("Green", state.marks.single().label) }
        field.selectHighlightRange(4, 7)
        compose.onNodeWithText("Undo").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(state.marks.isEmpty() && state.editing && state.keepOpen) }
        assertEquals(TextRange(4, 7), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        compose.onNodeWithContentDescription("Highlight in Blue").performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf("Blue"), state.marks.map { it.label })
            assertEquals(4, state.marks.single().start)
            assertEquals(7, state.marks.single().end)
        }
    }

    @Test fun staleColourActionCannotPaintAfterTheSelectionMoves() {
        val state = showPinEditor()
        val field = compose.onNodeWithTag("response_highlight_editor")
        field.selectHighlightRange(0, 3)
        val oldDot = compose.onNodeWithContentDescription("Highlight in Blue").fetchSemanticsNode()
        val delayed = checkNotNull(oldDot.config[SemanticsActions.OnClick].action)
        field.selectHighlightRange(4, 7)
        compose.runOnIdle { assertTrue(!delayed()) }
        compose.runOnIdle { assertTrue(state.editing && state.marks.isEmpty()) }
        compose.onNodeWithContentDescription("Highlight in Green").performTouchInput { click() }
        compose.runOnIdle {
            assertEquals("Green", state.marks.single().label)
            assertEquals(4, state.marks.single().start)
            assertEquals(7, state.marks.single().end)
        }
    }

    @Test fun pinningThePaletteMarksSeveralWordsAndResetsOnDone() {
        val state = showPinEditor()
        val field = compose.onNodeWithTag("response_highlight_editor")
        val pin = compose.onNodeWithContentDescription("Keep highlighter open")
        field.selectHighlightRange(0, 3)
        pin.assertIsDisplayed().assertIsOff().performClick()
        pin.assertIsOn()
        compose.onNodeWithContentDescription("Highlight in Green").performTouchInput { click() }
        compose.onNodeWithTag("highlight_quick_actions").assertIsDisplayed()
        field.assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        field.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
        field.performTouchInput { click(layouts.single().getBoundingBox(5).center) }
        pin.assertIsOn()
        compose.onNodeWithContentDescription("Highlight in Blue").performClick()
        compose.runOnIdle {
            assertEquals(listOf("Green", "Blue"), state.marks.map { it.label })
            assertEquals(listOf(0, 4), state.marks.map { it.start })
        }
        field.selectHighlightRange(0, 7)
        compose.onNodeWithText("Erase 2").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(state.marks.isEmpty() && state.editing) }
        compose.onNodeWithText("Done").performClick()
        field.assertDoesNotExist()
        compose.onNodeWithTag("response_highlight_start").performClick()
        field.selectHighlightRange(8, 13)
        pin.assertIsOff()
        compose.onNodeWithContentDescription("Highlight in Pink").performClick()
        compose.closeHighlighter()
        field.assertDoesNotExist()
        compose.runOnIdle { assertEquals("Pink", state.marks.single().label) }
    }

    @Test fun aColouredPassageCanBeInvertedAndRecolouredBeforeThePaletteCloses() {
        val state = showPinEditor()
        val field = compose.onNodeWithTag("response_highlight_editor")
        field.selectHighlightRange(0, 3)
        compose.onNodeWithContentDescription("Highlight in Green").performTouchInput { click() }
        compose.onNodeWithContentDescription("Invert selected text colour").performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf("Green" to true), state.marks.map { it.label to it.invert }) }
        compose.onNodeWithContentDescription("Highlight in Blue").performTouchInput { click() }
        compose.closeHighlighter()
        field.assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(Triple("Blue", 0, 3)), state.marks.map { Triple(it.label, it.start, it.end) }) }
        // Done in the options sheet still ends the selection without the close button.
        compose.onNodeWithTag("response_highlight_start").performClick()
        field.selectHighlightRange(8, 13)
        compose.onNodeWithText("Highlight").performTouchInput { click() }
        compose.onNodeWithTag("highlighter_done").performClick()
        field.assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, state.marks.size) }
    }

    @Test fun revokingTheOpenReplyClearsItsInkAndIsolation() {
        val root = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir
        val chat = kotlin.random.Random.nextInt(1_000_000_000, Int.MAX_VALUE)
        val mark = ResponseMark(sharedHighlightPageKey("body", "Saved text"), 0, 5)
        val store = ResponseHighlightStore.forResponse(root, chat, "saved")
        store.save(emptyList(), listOf(mark))
        lateinit var state: ResponseHighlights
        lateinit var isolation: HighlightIsolation
        try {
            compose.setContent {
                MaterialTheme {
                    HighlightIsolationHost {
                        isolation = checkNotNull(LocalHighlightIsolation.current)
                        ResponseActionHost("saved", emptyList(), persistentChatId = chat, allowHighlight = true, initialIsolationColor = mark.color) {
                            state = checkNotNull(LocalResponseHighlights.current)
                            ResponseDocument("saved") {
                                ResponsePage("body", AnnotatedString("Saved text"), MaterialTheme.typography.bodyLarge) { text, ink, report ->
                                    Text(text, ink.testTag("saved_body"), onTextLayout = report)
                                }
                            }
                        }
                    }
                }
            }
            compose.waitUntil(10_000) { isolation.color == mark.color }
            compose.waitForIdle()
            assertTrue(ResponseHighlightStore.deleteChat(root, chat))
            compose.waitUntil(10_000) { state.store == null }
            compose.runOnIdle {
                assertTrue(state.marks.isEmpty())
                assertTrue(state.sheet == null && !state.editing)
                assertTrue(isolation.color == null && isolation.shade.value == 0f)
            }
            val rendered = compose.onNodeWithTag("saved_body").fetchSemanticsNode().config[SemanticsProperties.Text].single()
            assertTrue(rendered.spanStyles.isEmpty())
        } finally {
            ResponseHighlightStore.deleteChat(root, chat)
        }
    }

    @Test fun savedSourceExpandsOnlyTheMatchingPartAndReopensOnJump() {
        val code = "graph TD"
        val state = ResponseHighlights(false)
        val mark = ResponseMark(textPartPageKey(1, "code:104", code), 0, 5, block = 3)
        val expanded = arrayOfNulls<MutableState<Boolean>>(2)
        lateinit var scope: CoroutineScope
        compose.setContent {
            MaterialTheme {
                scope = rememberCoroutineScope()
                CompositionLocalProvider(LocalResponseHighlights provides state, LocalHighlightBlock provides 3, LocalHighlightStart provides 100) {
                    ResponseDocument("reader") {
                        Column {
                            repeat(2) { part ->
                                CompositionLocalProvider(LocalHighlightPart provides part) {
                                    val show = rememberHighlightSourceExpanded(code, 4)
                                    expanded[part] = show
                                    if (show.value) {
                                        MarkdownResponsePage({ start -> "code:${start + 4}" }, AnnotatedString(code), MaterialTheme.typography.bodyLarge) { text, ink, report ->
                                            Text(text, ink.testTag("source_$part"), onTextLayout = report)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.runOnIdle { state.marks = listOf(mark) }
        compose.onNodeWithTag("source_0").assertDoesNotExist()
        compose.onNodeWithTag("source_1").assertIsDisplayed()
        compose.runOnIdle { checkNotNull(expanded[1]).value = false }
        compose.onNodeWithTag("source_1").assertDoesNotExist()
        val found = AtomicBoolean(false)
        compose.runOnIdle { scope.launch { found.set(state.jump(listOf(mark))) } }
        compose.waitUntil(10_000) { found.get() }
        compose.onNodeWithTag("source_0").assertDoesNotExist()
        compose.onNodeWithTag("source_1").assertIsDisplayed()
    }
}
