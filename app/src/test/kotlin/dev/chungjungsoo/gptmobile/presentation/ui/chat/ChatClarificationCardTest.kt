package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChatClarificationCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun choosingAndroidReplacesTheRecommendationAndWaitsForSend() {
        val question = requireNotNull(
            parseChatClarification(
                "Which phones? Choose one:\n1. **iPhone vs Android** — Geekbench (recommended)\n2. Android only\n3. iPhones only\n4. Overall comparison\n\nScores differ by platform."
            )
        )
        val sent = mutableListOf<List<Int>>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                ChatClarificationCard(question, 320.dp, { sent.add(it) }, { error("Unexpected dismissal") })
            }
        }
        compose.onNodeWithText("Recommended").assertExists()
        compose.onNodeWithTag("clarification_send").assertIsNotEnabled()
        compose.onNodeWithTag("clarification_option_0").assertIsNotSelected().performClick()
        compose.onNodeWithTag("clarification_option_1").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_option_0").assertIsNotSelected()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("clarification_option_1").assertIsSelected()
        compose.onNodeWithText("Scores differ by platform.").performScrollTo()
        compose.runOnIdle { assertTrue(sent.isEmpty()) }
        compose.onNodeWithTag("clarification_send").performClick()
        compose.runOnIdle { assertEquals(listOf(listOf(1)), sent) }
    }

    @Test fun multipleChoicesToggleIndependentlyAndSendInDisplayOrder() {
        val question = requireNotNull(parseChatClarification("Which details? Select one or more:\n1. Colour\n2. Layout\n3. Type"))
        val sent = mutableListOf<List<Int>>()
        var dismissed = 0
        compose.setContent {
            MaterialTheme { ChatClarificationCard(question, 360.dp, { sent.add(it) }, { dismissed++ }) }
        }
        compose.onNodeWithTag("clarification_option_2").performClick().assertIsOn()
        compose.onNodeWithTag("clarification_option_0").performClick().assertIsOn()
        compose.onNodeWithTag("clarification_option_1").performClick().performClick().assertIsOff()
        compose.runOnIdle { assertTrue(sent.isEmpty()) }
        compose.onNodeWithTag("clarification_send").performClick()
        compose.onNodeWithText("Type instead").performClick()
        compose.onNodeWithTag("clarification_close").performClick()
        compose.runOnIdle {
            assertEquals(listOf(listOf(0, 2)), sent)
            assertEquals(2, dismissed)
        }
    }

    @Test fun designPromptCanSendTheOriginalEvenAfterASelection() {
        val prompt = requireNotNull(designClarification("Design a dashboard", QuestionFrequency.MORE))
        var original = 0
        compose.setContent {
            MaterialTheme {
                ChatClarificationCard(prompt, 300.dp, { error("Unexpected choice") }, { error("Unexpected dismissal") }, { original++ })
            }
        }
        compose.onNodeWithTag("clarification_option_0").performClick()
        compose.onNodeWithText("Send as written").performClick()
        compose.runOnIdle { assertEquals(1, original) }
    }
}
