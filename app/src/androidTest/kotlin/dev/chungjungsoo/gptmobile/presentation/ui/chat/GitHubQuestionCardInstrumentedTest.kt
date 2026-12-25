package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GitHubQuestionCardInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val answers = mutableListOf<Pair<Int?, String?>>()

    private fun showQuestions(count: Int = 1) {
        val questions = List(count) { index ->
            GitHubChatDecision(
                id = "question-$index",
                chatId = 1,
                sourceMessageId = index + 1,
                profileUid = "test",
                workspace = "test",
                question = "Which branch?",
                context = "",
                options = listOf(GitHubDecisionOption("First"), GitHubDecisionOption("Second")),
                recommended = 0
            )
        }
        compose.setContent {
            MaterialTheme {
                GitHubDecisionQueue(questions) { decision ->
                    GitHubDecisionCard(
                        decision = decision,
                        waiting = true,
                        onAnswer = { option, text -> answers.add(option to text) },
                        onResume = { error("Unexpected resume") },
                        onStop = { error("Unexpected cancellation") },
                        compact = true
                    )
                }
            }
        }
    }

    @Test
    fun selectingRequiresExplicitSend() {
        showQuestions()
        compose.onNodeWithText("1 of 1").assertExists()
        compose.onNodeWithTag("github_decision_send").assertIsNotEnabled()
        compose.onNodeWithTag("github_decision_option_1").performClick().assertIsSelected()
        compose.runOnIdle { assertTrue(answers.isEmpty()) }
        compose.onNodeWithTag("github_decision_send").performClick()
        compose.runOnIdle { assertEquals(listOf(1 to null), answers) }
    }

    @Test
    fun customAnswerReplacesSelectionAndSurvivesMinimizeAndNavigation() {
        showQuestions(2)
        compose.onNodeWithTag("github_decision_option_0").performClick()
        compose.onNodeWithTag("github_decision_custom").performTextInput("My branch")
        compose.onNodeWithText("Later").performClick()
        compose.onNodeWithTag("github_decision_next").performClick()
        compose.onNodeWithTag("github_decision_send").assertIsNotEnabled()
        compose.onNodeWithTag("github_decision_previous").performClick()
        compose.onNodeWithText("Resume question").performClick()
        compose.onNodeWithTag("github_decision_custom").assertTextContains("My branch")
        compose.runOnIdle { assertTrue(answers.isEmpty()) }
        compose.onNodeWithTag("github_decision_send").performClick()
        compose.runOnIdle { assertEquals(listOf(null to "My branch"), answers) }
    }
}
