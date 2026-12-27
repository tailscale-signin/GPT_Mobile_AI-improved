package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun highlightingAnOpenClarificationRevealsEditableQuestionText() {
        var choicesOpen by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReadingComfort provides ReadingComfortSettings(alwaysShowActions = true, reduceDecorativeEffects = true)) {
                    OpponentChatBubble(
                        canRetry = false,
                        isLoading = false,
                        text = "Which phones?",
                        onShowQuestionText = if (choicesOpen) ({ choicesOpen = false }) else null
                    )
                }
            }
        }
        compose.onNodeWithText("View question as text").assertExists()
        compose.onNodeWithTag("response_highlight_start").performClick()
        compose.runOnIdle { assertFalse(choicesOpen) }
        compose.onNodeWithText("View question as text").assertDoesNotExist()
        compose.waitUntil(5_000L) {
            compose.onAllNodesWithTag("response_highlight_editor").fetchSemanticsNodes().isNotEmpty()
        }
    }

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
                ChatClarificationCard(question, 320.dp, { indices, _ -> sent.add(indices) }, { error("Unexpected dismissal") })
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

    @Test fun designPalettePreviewsUseTheActualDemoThemesAndSendOnlyTheChosenName() {
        val prompt = requireNotNull(designClarification("Design a colour palette for my dashboard", QuestionFrequency.MORE))
        val sent = mutableListOf<String?>()
        compose.setContent {
            MaterialTheme {
                ChatClarificationCard(prompt, 340.dp, { indices, detail -> sent.add(prompt.choiceText(indices, detail)) }, {})
            }
        }
        for (theme in listOf("mint", "paper", "lilac", "amber", "ink")) {
            compose.onNodeWithTag("clarification_theme_$theme", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithTag("clarification_option_2").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_option_2").assertIsSelected()
        compose.runOnIdle { assertTrue(sent.isEmpty()) }
        compose.onNodeWithTag("clarification_send").performClick()
        compose.runOnIdle { assertEquals(listOf("Lilac"), sent) }
    }

    @Test fun multipleChoicesToggleIndependentlyAndSendInDisplayOrder() {
        val question = requireNotNull(parseChatClarification("Which details? Select one or more:\n1. Colour\n2. Layout\n3. Type"))
        val sent = mutableListOf<List<Int>>()
        var dismissed = 0
        compose.setContent {
            MaterialTheme { ChatClarificationCard(question, 360.dp, { indices, _ -> sent.add(indices) }, { dismissed++ }) }
        }
        compose.onNodeWithTag("clarification_option_2").performClick().assertIsOn()
        compose.onNodeWithTag("clarification_option_0").performClick().assertIsOn()
        compose.onNodeWithTag("clarification_option_1").performClick().performClick().assertIsOff()
        compose.runOnIdle { assertTrue(sent.isEmpty()) }
        compose.onNodeWithTag("clarification_send").performClick()
        compose.onNodeWithText("View as text").performClick()
        compose.onNodeWithTag("clarification_close").performClick()
        compose.runOnIdle {
            assertEquals(listOf(listOf(0, 2)), sent)
            assertEquals(2, dismissed)
        }
    }

    @Test fun typingWithoutChoosingRequiresAnExplicitSendAndDoesNotPersistTheText() {
        val prompt = requireNotNull(parseChatClarification("Which style? Choose one:\n1. Classic\n2. Modern"))
        val sent = mutableListOf<Pair<List<Int>, String>>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                ChatClarificationCard(prompt, 300.dp, { indices, detail -> sent.add(indices to detail) }, { error("Unexpected dismissal") })
            }
        }
        compose.onNodeWithText("Type instead").performClick()
        compose.onNodeWithTag("clarification_text").assertIsFocused().performTextInput("  ")
        compose.onNodeWithTag("clarification_send").assertIsNotEnabled()
        compose.onNodeWithTag("clarification_text").performTextReplacement("a".repeat(501))
        compose.onNodeWithTag("clarification_send").assertIsNotEnabled()
        compose.onNodeWithTag("clarification_text").performTextReplacement("  Art Deco  ")
        compose.runOnIdle { assertTrue(sent.isEmpty()) }
        compose.onNodeWithTag("clarification_send").performClick()
        compose.runOnIdle { assertEquals(listOf(emptyList<Int>() to "Art Deco"), sent) }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("clarification_text").assertDoesNotExist()
        compose.onNodeWithTag("clarification_send").assertIsNotEnabled()
    }

    @Test fun detailsCanAccompanySeveralChoicesOrReplaceThem() {
        val prompt = requireNotNull(designClarification("Design a settings screen", QuestionFrequency.MORE))
        val sent = mutableListOf<Pair<List<Int>, String>>()
        compose.setContent {
            MaterialTheme {
                ChatClarificationCard(prompt, 340.dp, { indices, detail -> sent.add(indices to detail) }, {}, {})
            }
        }
        compose.onNodeWithTag("clarification_option_2").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_option_0").performScrollTo().performClick()
        compose.onNodeWithText("Add details").performClick()
        compose.onNodeWithTag("clarification_text").performTextInput("Use large labels")
        compose.onNodeWithText("Send (2)").performClick()
        compose.onNodeWithTag("clarification_clear_choices").performClick()
        compose.onNodeWithTag("clarification_send").performClick()
        compose.onNodeWithTag("clarification_remove_text").performClick()
        compose.onNodeWithTag("clarification_send").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(listOf(listOf(0, 2) to "Use large labels", emptyList<Int>() to "Use large labels"), sent)
        }
    }

    @Test fun designPromptCanSendTheOriginalEvenAfterASelection() {
        val prompt = requireNotNull(designClarification("Design a dashboard", QuestionFrequency.MORE))
        var original = 0
        compose.setContent {
            MaterialTheme {
                ChatClarificationCard(prompt, 300.dp, { _, _ -> error("Unexpected choice") }, { error("Unexpected dismissal") }, { original++ })
            }
        }
        compose.onNodeWithTag("clarification_option_0").performClick()
        compose.onNodeWithText("Send as written").performClick()
        compose.runOnIdle { assertEquals(1, original) }
    }

    @Test fun selectAllIsExplicitAndKeepsTheTypedDetailWhenCleared() {
        val question = requireNotNull(parseChatClarification("Which details? Select one or more:\n1. Colour\n2. Layout\n3. Type"))
        val sent = mutableListOf<Pair<List<Int>, String>>()
        compose.setContent {
            MaterialTheme { ChatClarificationCard(question, 420.dp, { indices, detail -> sent.add(indices to detail) }, {}) }
        }
        compose.onNodeWithTag("clarification_write").performClick()
        compose.onNodeWithTag("clarification_text").performTextInput("Readable labels")
        compose.onNodeWithTag("clarification_toggle_all").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_option_1").assertIsOn()
        compose.onNodeWithText("Clear all choices").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_option_1").assertIsOff()
        compose.onNodeWithText("Readable labels").assertExists()
        compose.onNodeWithTag("clarification_toggle_all").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(sent.isEmpty()) }
        compose.onNodeWithTag("clarification_send").performClick()
        compose.runOnIdle { assertEquals(listOf(listOf(0, 1, 2) to "Readable labels"), sent) }
    }

    @Test fun boundedRangesGuideTheUserWithoutOfferingAnInvalidSelectAll() {
        val question = requireNotNull(parseChatClarification("Which details? Pick 2–3:\n1. Colour\n2. Layout\n3. Type\n4. Icons"))
        val sent = mutableListOf<List<Int>>()
        compose.setContent {
            MaterialTheme { ChatClarificationCard(question, 400.dp, { indices, _ -> sent.add(indices) }, {}) }
        }
        compose.onNodeWithText("Choose 2 to 3").assertExists()
        compose.onNodeWithTag("clarification_toggle_all").assertDoesNotExist()
        compose.onNodeWithTag("clarification_option_0").performClick()
        compose.onNodeWithTag("clarification_send").assertIsNotEnabled()
        compose.onNodeWithTag("clarification_option_1").performClick()
        compose.onNodeWithTag("clarification_send").assertIsEnabled()
        compose.onNodeWithTag("clarification_option_2").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_option_3").assertIsNotEnabled()
        compose.onNodeWithTag("clarification_send").performClick()
        compose.runOnIdle { assertEquals(listOf(listOf(0, 1, 2)), sent) }
    }

    @Test fun exactChoiceCountBlocksPartialAndExcessSelectionsButAllowsChangingYourMind() {
        val prompt = requireNotNull(parseChatClarification("Which features? Choose exactly two:\n1. Search\n2. Filters\n3. Sorting"))
        val replies = mutableListOf<List<Int>>()
        compose.setContent {
            MaterialTheme {
                ChatClarificationCard(prompt, 320.dp, { indices, _ -> replies.add(indices) }, {})
            }
        }
        compose.onNodeWithText("Choose exactly 2").assertExists()
        compose.onNodeWithTag("clarification_option_1").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_send").assertIsNotEnabled()
        compose.onNodeWithTag("clarification_option_2").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_option_0").assertIsNotEnabled()
        compose.onNodeWithTag("clarification_option_1").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_option_0").assertIsEnabled().performScrollTo().performClick()
        compose.runOnIdle { assertTrue(replies.isEmpty()) }
        compose.onNodeWithText("Send (2/2)").performClick()
        compose.runOnIdle { assertEquals(listOf(listOf(0, 2)), replies) }
    }

    @Test fun compactReviewKeepsTheEditorAndReviewActionReachable() {
        val prompt = requireNotNull(parseChatClarification("Which details? Select up to 2:\n1. CPU\n2. GPU\n3. Battery"))
        var sent = ""
        compose.setContent {
            MaterialTheme {
                ChatClarificationCard(prompt, 166.dp, { indices, text -> sent = requireNotNull(prompt.choiceText(indices, text)) }, {}, {}, reviewPlan = true)
            }
        }
        compose.onNodeWithText("Keep original").assertIsDisplayed()
        compose.onNodeWithText("Review plan").assertIsNotEnabled()
        compose.onNodeWithTag("clarification_option_2").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_write").performScrollTo().performClick()
        compose.onNodeWithTag("clarification_text").performScrollTo().performTextInput("Under load")
        compose.onNodeWithTag("clarification_send").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("Battery\nUnder load", sent) }
    }

    @Test fun unsentChoicesStayWithTheirOwnTabAndResetWhenTheAnswerChanges() {
        val body = "Which features? Select one or more:\n1. Charts\n2. Tables"
        val user = MessageV2(id = 1, chatId = 7, content = "Compare phones", platformType = null)
        val first = MessageV2(id = 2, chatId = 7, content = body, platformType = "first", linkedMessageId = 1)
        val second = first.copy(id = 3, platformType = "second")
        var current by mutableStateOf(first)
        fun awaitCard() {
            compose.waitUntil(5_000L) { compose.onAllNodesWithTag("clarification_card").fetchSemanticsNodes().isNotEmpty() }
        }
        compose.setContent {
            MaterialTheme {
                val offer = rememberReplyQuestion(user, current, visible = true)
                if (offer != null) ChatClarificationCard(offer.prompt, 340.dp, { _, _ -> error("Unexpected send") }, {}, input = offer.input)
            }
        }
        awaitCard()
        compose.onNodeWithTag("clarification_option_1").performClick()
        compose.onNodeWithTag("clarification_write").performClick()
        compose.onNodeWithTag("clarification_text").performTextInput("Only for the first model")
        compose.runOnIdle { current = second }
        awaitCard()
        compose.onNodeWithTag("clarification_option_1").assertIsOff()
        compose.onNodeWithTag("clarification_text").assertDoesNotExist()
        compose.onNodeWithTag("clarification_option_0").performClick()
        compose.runOnIdle { current = first }
        awaitCard()
        compose.onNodeWithTag("clarification_option_0").assertIsOff()
        compose.onNodeWithTag("clarification_option_1").assertIsOn()
        compose.onNodeWithText("Only for the first model").assertExists()
        compose.runOnIdle { current = first.copy(ownershipFence = 9) }
        awaitCard()
        compose.onNodeWithTag("clarification_text").assertDoesNotExist()
        compose.onNodeWithTag("clarification_send").assertIsNotEnabled()
    }
}
