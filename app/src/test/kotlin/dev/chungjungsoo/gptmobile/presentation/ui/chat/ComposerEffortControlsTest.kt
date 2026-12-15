package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ComposerEffortControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyForegroundEditorAndVisibleSoftKeyboardRevealTheSelector() {
        val editing = mutableStateOf(ComposerEditingState())
        var selected = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalComposerEditing provides editing.value) {
                    IntelligenceEffortControls(IntelligenceEffort.BALANCED, { selected++ }, {}, {})
                }
            }
        }
        for (state in listOf(ComposerEditingState(), ComposerEditingState(focused = true), ComposerEditingState(imeVisible = true), ComposerEditingState(true, true, false))) {
            compose.runOnIdle { editing.value = state }
            compose.onNodeWithTag("chat_intelligence_effort").assertDoesNotExist()
            compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        }
        compose.runOnIdle { editing.value = ComposerEditingState(true, true) }
        compose.onNodeWithTag("chat_intelligence_effort").assertIsDisplayed()
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        compose.onNodeWithTag("chat_intelligence_slider").assertIsDisplayed()
        compose.runOnIdle { editing.value = ComposerEditingState(true, false) }
        compose.onNodeWithTag("chat_intelligence_effort").assertDoesNotExist()
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.runOnIdle { editing.value = ComposerEditingState(true, true) }
        compose.onNodeWithTag("chat_intelligence_effort").assertIsDisplayed()
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, selected) }
    }

    @Test fun dropdownGesturePersistsOnceWithoutOpeningAMessageDialog() {
        val effort = mutableStateOf<IntelligenceEffort?>(IntelligenceEffort.BALANCED)
        val selected = mutableListOf<IntelligenceEffort>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalComposerEditing provides ComposerEditingState(true, true)) {
                    IntelligenceEffortControls(effort.value, {
                        effort.value = it
                        selected += it
                    }, {}, {})
                }
            }
        }
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        compose.onNodeWithTag("chat_intelligence_slider").performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        compose.runOnIdle { assertEquals(listOf(IntelligenceEffort.PRO), selected) }
        compose.onNodeWithText("Message settings").assertDoesNotExist()
        compose.onNodeWithTag("chat_intelligence_apply").assertDoesNotExist()
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        compose.onNodeWithTag("chat_intelligence_slider").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(IntelligenceEffort.PRO), selected) }
    }

    @Test fun secondarySettingsKeepExplicitLengthAcrossEffortChangesAndAllowAutomaticReset() {
        val effort = mutableStateOf<IntelligenceEffort?>(null)
        val length = mutableStateOf<ResponseDetail?>(null)
        compose.setContent {
            MaterialTheme {
                ConversationResponseSettings(effort.value, { effort.value = it }, length.value, { length.value = it })
            }
        }
        compose.onNodeWithTag("chat_answer_detail_detailed").performClick()
        compose.runOnIdle {
            assertEquals(null, effort.value)
            assertEquals(ResponseDetail.DETAILED, length.value)
        }
        compose.onNodeWithTag("chat_effort_setting_instant").performClick()
        compose.runOnIdle { assertEquals(ResponseDetail.DETAILED, length.value) }
        compose.onNodeWithTag("chat_answer_detail_auto").performClick()
        compose.runOnIdle {
            assertEquals(IntelligenceEffort.INSTANT, effort.value)
            assertEquals(null, length.value)
        }
        compose.onNodeWithTag("chat_effort_default").performClick()
        compose.runOnIdle { assertEquals(null, effort.value) }
    }

    @Test fun inlineLengthFollowsEffortUntilAnExplicitPreferenceExists() {
        val effort = mutableStateOf<IntelligenceEffort?>(IntelligenceEffort.INSTANT)
        val length = mutableStateOf<ResponseDetail?>(null)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalComposerEditing provides ComposerEditingState(true, true)) {
                    IntelligenceEffortControls(effort.value, { effort.value = it }, {}, {}, answerDetail = length.value)
                }
            }
        }
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        compose.onNodeWithText("Concise answer").assertIsDisplayed()
        compose.onNodeWithTag("chat_intelligence_slider").performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        compose.onNodeWithText("Detailed answer").assertIsDisplayed()
        compose.runOnIdle { length.value = ResponseDetail.CONCISE }
        compose.onNodeWithText("Concise answer").assertIsDisplayed()
        compose.onNodeWithTag("chat_intelligence_slider").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        compose.onNodeWithText("Concise answer").assertIsDisplayed()
    }
}
