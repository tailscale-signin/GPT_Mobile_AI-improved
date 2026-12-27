package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent
import dev.chungjungsoo.gptmobile.data.model.UiDemoSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UiDemoCardRenderTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun previewChoiceIsVisibleAndReversibleBeforeSending() {
        val prompt = "Design a settings popup"
        val draft = TextFieldState(prompt)
        compose.setContent { MaterialTheme { UiDemoDraftChoice(draft) } }
        compose.onNodeWithTag("chat_interactive_preview").performClick()
        compose.runOnIdle { assertFalse(UiDemoIntent.requested(draft.text.toString())) }
        compose.onNodeWithTag("chat_interactive_preview").performClick()
        compose.runOnIdle { assertEquals(prompt, draft.text.toString()) }
    }

    @Test
    fun localDialogAndRevisionSelectionDoNotMutateOtherDesigns() {
        val source = """{"type":"nexus-ui","version":1,"title":"Voice","summary":"Try it","theme":"mint","elements":[
            {"type":"switch","id":"audio","label":"Audio","initial":false},
            {"type":"button","id":"show","label":"Review","dialog":"confirm"}
            ],"dialogs":[{"id":"confirm","title":"Simulate?","body":"No changes","confirm":"Yes","result":"Done"}]}"""
        val original = requireNotNull(UiDemoSpec.parse(source))
        val edited = requireNotNull(UiDemoSpec.parse(source.replace("mint", "lilac")))
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    UiDemoCard(edited, "chat/message/2", false, original)
                }
            }
        }
        fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
        tap("Audio")
        compose.onNodeWithText("Audio").assertIsOn()
        tap("Original")
        compose.onNodeWithText("Audio").assertIsOff()
        tap("Revised")
        compose.onNodeWithText("Audio").assertIsOn()
        tap("Review")
        tap("Cancel")
        compose.onNodeWithText("Demo · Done").assertDoesNotExist()
        tap("Review")
        tap("Yes")
        compose.onNodeWithText("Demo · Done").assertExists()
        tap("Reset")
        compose.onNodeWithText("Audio").assertIsOff()
    }
}
