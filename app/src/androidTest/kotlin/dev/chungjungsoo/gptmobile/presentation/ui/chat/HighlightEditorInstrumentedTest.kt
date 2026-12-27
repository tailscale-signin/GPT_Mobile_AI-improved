package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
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
                            entries, 0, isNew = false, showList = list,
                            onDismiss = { visible.value = false },
                            onSave = {
                                saved = it
                                visible.value = false
                            },
                            onErase = {
                                erased = it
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
