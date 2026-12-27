package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

    private fun field(id: String) = control(id).performScrollTo().assertIsDisplayed()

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
        val layouts = mutableListOf<TextLayoutResult>()
        field.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
        val glyph = layouts.single().getBoundingBox(0)
        field.performTouchInput { click(Offset(glyph.left + glyph.width * .75f, glyph.center.y)) }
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
        field.assertDoesNotExist()
        compose.onNodeWithText("One\nTwo").assertExists()
    }

    @Test fun invalidSliderProgressKeepsTheDraftAndAllowsFurtherColourChanges() {
        mount()
        field("opacity").performSemanticsAction(SemanticsActions.SetProgress) { it(73f) }
        field("opacity").performSemanticsAction(SemanticsActions.SetProgress) { it(Float.NaN) }
        field("custom").performClick()
        field("custom_hex").performTextReplacement("#FF0000")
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
        field("custom_hex").performTextReplacement("#808080")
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
