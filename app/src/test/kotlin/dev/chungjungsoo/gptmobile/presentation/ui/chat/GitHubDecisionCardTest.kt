package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GitHubDecisionCardTest {
    @get:Rule val compose = createComposeRule()
    private val question = GitHubChatDecision("test", 1, 2, "profile", "repo", "Which layout?", "Choose how to present repository activity.", listOf(GitHubDecisionOption("Compact", "More results on screen"), GitHubDecisionOption("Spacious", "Larger previews")), 0)

    @Test fun laterKeepsOneYellowQuestionAndReviewCannotSendOrEditTheAnswer() {
        val current = androidx.compose.runtime.mutableStateOf(question)
        val request = androidx.compose.runtime.mutableStateOf<Pair<String, Int>?>(null)
        var submissions = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    val decision = current.value
                    GitHubChoicePreview(listOf(decision), false, {}, {}, { id -> request.value = id to 1 })
                    GitHubDecisionQueue(listOf(decision).filter { it.requiresAnswer }, request.value) {
                        GitHubDecisionCard(
                            it,
                            true,
                            { _, answer ->
                                submissions++
                                current.value = decision.copy(answer = answer, delivered = true)
                            },
                            {},
                            {},
                            reopen = request.value
                        )
                    }
                }
            }
        }
        val row = compose.onNodeWithTag("github_choice_receipt_test")
        val status = androidx.compose.ui.semantics.SemanticsProperties.StateDescription
        compose.onNodeWithTag("github_decision_custom").performScrollTo().performTextInput("My own layout")
        compose.onNodeWithText("Later").performClick()
        compose.onNodeWithTag("github_decision_custom").assertDoesNotExist()
        assertEquals("Awaiting answer", row.fetchSemanticsNode().config[status])
        row.performClick()
        compose.onNodeWithText("My own layout").assertExists()
        compose.onNodeWithTag("github_decision_send").performClick()
        assertEquals("Answered", row.fetchSemanticsNode().config[status])
        compose.onNodeWithText("?").assertExists()
        row.performClick()
        compose.onNodeWithText(question.question).assertExists()
        compose.onNodeWithText("My own layout").performScrollTo().assertExists()
        compose.onNodeWithTag("github_decision_send").assertDoesNotExist()
        compose.onNodeWithTag("github_decision_custom").assertDoesNotExist()
        compose.onNodeWithText("Stop this task").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.runOnIdle { assertEquals(1, submissions) }
    }

    @Test fun savedChoicesArePreviewLinesWithoutRepeatingTheQuestion() {
        val answered = question.copy(answer = "Spacious", selectedOption = 1, delivered = true)
        compose.setContent {
            MaterialTheme { GitHubChoicePreview(listOf(answered), busy = false, onContinue = {}, onStop = {}) }
        }
        compose.onNodeWithText("Choice: Spacious").assertExists()
        compose.onNodeWithText(question.question).assertDoesNotExist()
        compose.onNodeWithText("Continue").assertDoesNotExist()
    }

    @Test fun undeliveredChoiceKeepsRecoveryControlsInThePreview() {
        val answered = question.copy(answer = "Compact", selectedOption = 0)
        var resumed = ""
        compose.setContent {
            MaterialTheme { GitHubChoicePreview(listOf(answered), busy = false, onContinue = { resumed = it }, onStop = {}) }
        }
        compose.onNodeWithText("Choice: Compact").assertExists()
        compose.onNodeWithText("Continue").performClick()
        compose.runOnIdle { assertEquals(answered.id, resumed) }
    }

    @Test fun savedReceiptOpensItsExactQuestionAndAnswerWithoutContinuing() {
        val first = question.copy(answer = "Spacious", selectedOption = 1, answeredAtMillis = 1234, expectedHeadSha = "a".repeat(40))
        val second = first.copy(id = "second-head", answer = "Compact", selectedOption = 0, expectedHeadSha = "b".repeat(40))
        var resumes = 0
        var stops = 0
        compose.setContent {
            MaterialTheme {
                GitHubTurnDecisions(listOf(requireNotNull(first.bubble()), requireNotNull(second.bubble())), onContinue = { resumes++ }, onStop = { stops++ })
            }
        }
        compose.onNodeWithTag("github_choice_receipt_test").performClick()
        compose.onNodeWithTag("github_choice_details_test").assertExists()
        compose.onNodeWithText(question.question).assertExists()
        compose.onNodeWithText("Source revision aaaaaaaaaaaa").performScrollTo().assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("github_choice_receipt_second-head").performClick()
        compose.onNodeWithTag("github_choice_details_second-head").assertExists()
        compose.onNodeWithText("Source revision bbbbbbbbbbbb").performScrollTo().assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.runOnIdle {
            assertEquals(0, resumes)
            assertEquals(0, stops)
        }
    }

    @Test fun acceptedChoiceRemovesTheQuestionAndRetainsAnExplicitRecoveryAction() {
        val decision = androidx.compose.runtime.mutableStateOf(question)
        var resumes = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    GitHubDecisionQueue(listOf(decision.value).filter { it.requiresAnswer }) { offered ->
                        GitHubDecisionCard(offered, false, { option, _ -> decision.value = offered.copy(answer = offered.options[requireNotNull(option)].label) }, {}, {})
                    }
                    GitHubSavedDecisionActions(listOf(decision.value).filter { it.awaitingDelivery }, false, { resumes++ }, {})
                }
            }
        }
        compose.onNodeWithTag("github_decision_option_0").performClick()
        compose.runOnIdle { assertEquals(null, decision.value.answer) }
        compose.onNodeWithTag("github_decision_send").performClick()
        compose.onNodeWithTag("github_decision_queue").assertDoesNotExist()
        compose.onNodeWithText("Which layout?").assertDoesNotExist()
        compose.onNodeWithText("Continue").performClick()
        compose.runOnIdle { assertEquals(1, resumes) }
    }

    @Test fun suggestedChoiceDoesNotPreselectAndButtonsReturnTheSelectedOption() {
        var selected: Int? = null
        compose.setContent { MaterialTheme { Column { GitHubDecisionCard(question, true, { option, _ -> selected = option }, {}, {}) } } }
        compose.onNodeWithTag("github_decision_send").assertIsNotEnabled()
        compose.onNodeWithTag("github_decision_option_1").assertIsEnabled().performScrollTo().performClick()
        // Choosing an option is not an answer until Send.
        compose.runOnIdle { assertEquals(null, selected) }
        compose.onNodeWithTag("github_decision_send").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, selected) }
    }

    @Test fun customAnswerAndStopRemainAvailableInDarkTheme() {
        var answer: String? = null
        var stops = 0
        compose.setContent { MaterialTheme(colorScheme = darkColorScheme()) { Column { GitHubDecisionCard(question, true, { _, text -> answer = text }, {}, { stops++ }) } } }
        compose.onNodeWithTag("github_decision_custom").performScrollTo().performTextInput("Compact with expandable details")
        compose.onNodeWithTag("github_decision_send").performClick()
        compose.runOnIdle { assertEquals("Compact with expandable details", answer) }
        compose.onNodeWithText("Stop this task").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, stops) }
    }

    @Test fun switchingQueuedChoicesKeepsEachDraftWithItsOwnQuestion() {
        val second = question.copy(id = "second", question = "Which colour?")
        val submitted = mutableListOf<Pair<String, String?>>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    GitHubDecisionQueue(listOf(question, second)) { current ->
                        GitHubDecisionCard(current, true, { _, text -> submitted.add(current.id to text) }, {}, {}, compact = true)
                    }
                }
            }
        }
        fun click(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.onNodeWithTag("github_decision_custom").performScrollTo().performTextInput("Keep it compact")
        click("github_decision_next")
        compose.onNodeWithTag("github_decision_send").assertIsNotEnabled()
        compose.onNodeWithText("Keep it compact").assertDoesNotExist()
        compose.onNodeWithTag("github_decision_custom").performScrollTo().performTextInput("Use teal")
        click("github_decision_previous")
        click("github_decision_send")
        click("github_decision_next")
        click("github_decision_send")
        compose.runOnIdle { assertEquals(listOf(question.id to "Keep it compact", second.id to "Use teal"), submitted) }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun compactQueueShowsOneChoiceAndKeepsDetailsAndAllChoicesReachableAtLargeFont() {
        val first = question.copy(question = "How should the project activity appear while a job is waiting for your decision?")
        val second = question.copy(id = "second", question = "Which colour?")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                MaterialTheme {
                    Column(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                        GitHubDecisionQueue(listOf(first, second)) { decision -> GitHubDecisionCard(decision, true, { _, _ -> }, {}, {}, compact = true) }
                    }
                }
            }
        }
        val firstOption = compose.onNodeWithTag("github_decision_option_0").fetchSemanticsNode()
        val secondOption = compose.onNodeWithTag("github_decision_option_1").fetchSemanticsNode()
        // Options share one compact group but never overlap.
        assertTrue(secondOption.positionInRoot.y >= firstOption.positionInRoot.y + firstOption.size.height)
        val customAnswer = compose.onNodeWithTag("github_decision_custom").fetchSemanticsNode()
        assertTrue(customAnswer.positionInRoot.y >= secondOption.positionInRoot.y + secondOption.size.height)
        compose.onNodeWithTag("github_decision_send").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Stop this task").assertDoesNotExist()
        compose.onNodeWithText("1 of 2").assertExists()
        compose.onNodeWithTag("github_decision_test").assertExists()
        compose.onNodeWithTag("github_decision_second").assertDoesNotExist()
        compose.onNodeWithText(question.context).assertDoesNotExist()
        compose.onNodeWithTag("github_decision_details").performScrollTo().performClick()
        compose.onNodeWithText(question.context).assertExists()
        compose.onNodeWithText("Stop this task").assertExists()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(first.question).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse(layouts.single().hasVisualOverflow)
        compose.onNodeWithTag("github_decision_next").performScrollTo().performClick()
        compose.onNodeWithTag("github_decision_second").assertExists()
        compose.onNodeWithTag("github_decision_test").assertDoesNotExist()
    }
}
