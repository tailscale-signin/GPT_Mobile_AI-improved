package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoiceMessageControls
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMessageControls
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RestoredHighlightsTest {
    @get:Rule val compose = createComposeRule()

    private fun show(text: String, parts: List<AssistantTimelineItem>, voice: Boolean = false) {
        val controls = if (voice) VoiceMessageControls(null, VoicePhase.PAUSED, true, { _, _ -> }, {}, {}) else null
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalReadingComfort provides ReadingComfortSettings(alwaysShowActions = true, reduceDecorativeEffects = true),
                    LocalVoiceMessageControls provides controls
                ) {
                    OpponentChatBubble(
                        canRetry = false,
                        isLoading = false,
                        text = text,
                        timeline = parts,
                        onFavoriteClick = {},
                        showSourceBar = false
                    )
                }
            }
        }
    }

    @Test fun restoredVoiceAnswerKeepsItsEditorButProgressIsNeverEditable() {
        val progress = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Checking sources", statusSummary = true)
        val answer = AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Saved answer")
        show("", listOf(progress, answer), voice = true)
        compose.onNodeWithTag("response_highlight_start").performClick()
        compose.waitUntil(10_000L) {
            compose.onAllNodesWithTag("response_highlight_editor").fetchSemanticsNodes().any {
                it.config[SemanticsProperties.EditableText].text == answer.content
            }
        }
        val field = compose.onNodeWithTag("response_highlight_editor").fetchSemanticsNode()
        assertEquals(answer.content, field.config[SemanticsProperties.EditableText].text)
        compose.onNodeWithText("Spoken answer").assertDoesNotExist()
    }

    @Test fun legacyTimelineWithoutASavedAggregateHasNoEmptyEditor() {
        val order = AssistantTimelineItem(AssistantTimelineItemType.LEGACY_ORDER)
        show("", listOf(order, AssistantTimelineItem(AssistantTimelineItemType.TEXT, "Stale passage")))
        compose.onNodeWithTag("response_highlight_start").assertDoesNotExist()
        compose.onNodeWithText("Stale passage").assertDoesNotExist()
    }

    @Test fun reasoningByItselfHasNoHighlightAction() {
        show("<think>Private</think>", emptyList())
        compose.onNodeWithTag("response_highlight_start").assertDoesNotExist()
        compose.onNodeWithText("Private").assertDoesNotExist()
    }
}
