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

    @Test fun onlyForegroundEditorAndVisibleSoftKeyboardRevealTheBand() {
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
            compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        }
        compose.runOnIdle { editing.value = ComposerEditingState(true, true) }
        compose.onNodeWithTag("chat_intelligence_slider").assertIsDisplayed()
        compose.runOnIdle { editing.value = ComposerEditingState(true, false) }
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, selected) }
    }

    @Test fun completedGesturePersistsOnceAndHardwareSettingsRemainAvailable() {
        val effort = mutableStateOf<IntelligenceEffort?>(IntelligenceEffort.BALANCED)
        val editing = mutableStateOf(ComposerEditingState(true, true))
        val selected = mutableListOf<IntelligenceEffort>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalComposerEditing provides editing.value) {
                    IntelligenceEffortControls(effort.value, {
                        effort.value = it
                        selected += it
                    }, {}, {})
                }
            }
        }
        compose.onNodeWithTag("chat_intelligence_slider").performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        compose.runOnIdle { assertEquals(listOf(IntelligenceEffort.PRO), selected) }
        compose.onNodeWithTag("chat_intelligence_apply").assertDoesNotExist()
        compose.runOnIdle { editing.value = ComposerEditingState(focused = true) }
        compose.onNodeWithTag("chat_intelligence_panel").assertDoesNotExist()
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        compose.onNodeWithTag("chat_effort_setting_fast").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertEquals(listOf(IntelligenceEffort.PRO, IntelligenceEffort.FAST), selected) }
    }

    @Test fun answerLengthChangeKeepsProfileDefaultEffort() {
        var effortChanges = 0
        val length = mutableStateOf(dev.chungjungsoo.gptmobile.data.agent.ResponseDetail.NORMAL)
        compose.setContent {
            MaterialTheme {
                IntelligenceEffortControls(null, { effortChanges++ }, {}, {}, answerDetail = length.value, onSelectAnswerDetail = { length.value = it })
            }
        }
        compose.onNodeWithTag("chat_intelligence_effort").performClick()
        compose.onNodeWithTag("chat_answer_detail_detailed").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle {
            assertEquals(0, effortChanges)
            assertEquals(dev.chungjungsoo.gptmobile.data.agent.ResponseDetail.DETAILED, length.value)
        }
    }
}
