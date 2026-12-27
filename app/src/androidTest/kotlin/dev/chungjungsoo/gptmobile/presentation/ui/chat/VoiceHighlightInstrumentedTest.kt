package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoiceMessageControls
import dev.chungjungsoo.gptmobile.presentation.ui.voice.SavedSpokenHighlights
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceAnswerPresentation
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMessageControls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class VoiceHighlightInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun spokenSelectionKeepsItsOffsetsWhenReopenedInSavedText() {
        val text = "<think>Not spoken</think>Short answer. <details>Extra facts.</details>"
        val spoken = VoiceSpeechText.project(text)
        var saved by mutableStateOf(false)
        lateinit var highlights: ResponseHighlights
        lateinit var isolation: HighlightIsolation
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReadingMotionEnabled provides false) {
                    HighlightIsolationHost {
                        isolation = checkNotNull(LocalHighlightIsolation.current)
                        ResponseActionHost("voice", emptyList(), persistentChatId = null, allowHighlight = true, startHighlight = true) {
                            highlights = checkNotNull(LocalResponseHighlights.current)
                            Column {
                                if (saved) {
                                    SavedSpokenHighlights("<!-- chat_subject: Test -->$text", "saved", emptyList()) { Text("Original answer") }
                                } else {
                                    CompositionLocalProvider(LocalVoiceMessageControls provides VoiceMessageControls(null, VoicePhase.PAUSED, true, { _, _ -> }, {}, {})) {
                                        VoiceAnswerPresentation(text, VoiceSpeechText.richDetails(text), "live", false, emptyList()) { Text("Details") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("response_highlight_editor").performClick()
            .performSemanticsAction(SemanticsActions.SetSelection) { it(0, 5, false) }
        compose.onNodeWithText("Highlight").performTouchInput { click() }
        compose.onNodeWithTag("highlighter_pen_B29AFF").performScrollTo().performClick()
        compose.onNodeWithTag("highlighter_done").performClick()
        compose.runOnIdle {
            assertEquals("Short", highlights.pages.single().text.substring(0, highlights.marks.single().end))
            saved = true
        }
        compose.onNodeWithText("Original answer").assertIsDisplayed()
        compose.onNodeWithText("Not spoken", substring = true).assertDoesNotExist()
        val body = compose.onNodeWithTag("voice_spoken_answer").assertTextEquals(spoken)
        val hit = compose.runOnIdle { highlights.pages.single().fragments.first().rect.center }
        body.performTouchInput { click(hit) }
        compose.runOnIdle { assertEquals(0xFFB29AFF.toInt(), isolation.color) }
        body.performTouchInput { click(hit) }
        compose.runOnIdle { assertNull(isolation.color) }
    }
}
