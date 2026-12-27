package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ReplySuggestionsInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val question = "How can I verify the Android backup?"
    private val answer = mutableStateOf("Android backup stores the archive.\n\nNext questions:\n- **Verify backup:** $question")
    private val effort = mutableStateOf(IntelligenceEffort.BALANCED)
    private val available = mutableStateOf(false)
    private val sent = mutableListOf<String>()

    private fun show() {
        compose.setContent {
            MaterialTheme {
                Column {
                    ReplySuggestions(
                        contentIdentity = answer.value,
                        displayedText = answer.value,
                        replyPrompt = "How does Android backup work?",
                        eligible = available.value,
                        effort = effort.value,
                        completed = true,
                        onContinueClick = { sent.add("continue") },
                        onActionClick = { sent.add(it) }
                    )
                }
            }
        }
    }

    private fun awaitLabel(label: String) {
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun finishedTurnSendsTheFullQuestionOnlyOnce() {
        show()
        compose.onNodeWithText("Verify Backup").assertDoesNotExist()
        compose.runOnIdle { available.value = true }
        awaitLabel("Verify Backup")
        val click = requireNotNull(compose.onNodeWithContentDescription(question).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.runOnIdle {
            click()
            click()
            assertEquals(listOf(question), sent)
        }
    }

    @Test fun changingTheReplyDropsOldQuestionsAndLeavesOneContinuation() {
        show()
        compose.runOnIdle { available.value = true }
        awaitLabel("Verify Backup")
        compose.runOnIdle { answer.value = "End of part 1 of 2." }
        awaitLabel("Continue")
        compose.onNodeWithText("Verify Backup").assertDoesNotExist()
        compose.onNodeWithText("Continue").performClick()
        compose.runOnIdle { assertEquals(listOf("continue"), sent) }
    }

    @Test fun changingEffortReranksTheSameAnswerWithoutSubmittingOrRevivingDismissedChips() {
        answer.value = """
            Android backup stores the archive.
            Next questions:
            - **Backup example:** What is a minimal Android backup example?
            - **Backup assumptions:** What assumptions affect Android backup?
        """.trimIndent()
        effort.value = IntelligenceEffort.INSTANT
        available.value = true
        show()
        awaitLabel("Backup Example")
        compose.onNodeWithText("Backup Assumptions").assertDoesNotExist()
        compose.runOnIdle { effort.value = IntelligenceEffort.ULTRA }
        awaitLabel("Backup Assumptions")
        compose.runOnIdle { assertEquals(emptyList<String>(), sent) }
        compose.onNodeWithText("Backup Assumptions").performClick()
        compose.runOnIdle { effort.value = IntelligenceEffort.INSTANT }
        compose.onNodeWithText("Backup Example").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("What assumptions affect Android backup?"), sent) }
    }

    @Test fun previewRequiresExplicitSendAndCancelLeavesTheQuestionAvailable() {
        available.value = true
        show()
        awaitLabel("Verify Backup")
        val button = compose.onNodeWithContentDescription(question)
        button.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText(question).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), sent) }
        button.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText("Send").performClick()
        compose.runOnIdle { assertEquals(listOf(question), sent) }
    }

    @Test fun askAllPreviewShowsBothQuestionsBeforeSendingOneBatch() {
        val second = "What assumptions affect Android backup?"
        answer.value += "\n- **Backup assumptions:** $second"
        effort.value = IntelligenceEffort.ULTRA
        available.value = true
        show()
        awaitLabel("Backup Assumptions")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        compose.onNodeWithText("Ask all").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText("• $second\n\n• $question").assertExists()
        compose.runOnIdle { assertEquals(emptyList<String>(), sent) }
        compose.onNodeWithText("Send all").performClick()
        compose.runOnIdle { assertEquals(listOf("Please address each of these: $second; $question"), sent) }
    }

    @Test fun changingEffortWhilePreviewingCannotSendTheRetiredQuestion() {
        answer.value = """
            Android backup stores the archive.
            Next questions:
            - **Backup example:** What is a minimal Android backup example?
            - **Backup assumptions:** What assumptions affect Android backup?
        """.trimIndent()
        effort.value = IntelligenceEffort.ULTRA
        available.value = true
        show()
        awaitLabel("Backup Assumptions")
        compose.onNodeWithText("Backup Assumptions").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText("Preview reply").assertExists()
        compose.runOnIdle { effort.value = IntelligenceEffort.INSTANT }
        awaitLabel("Backup Example")
        compose.onNodeWithText("Preview reply").assertDoesNotExist()
        compose.onNodeWithText("Backup Assumptions").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<String>(), sent) }
        compose.onNodeWithText("Backup Example").performClick()
        compose.runOnIdle { assertEquals(listOf("What is a minimal Android backup example?"), sent) }
    }

    @Test fun pendingClicksAreInvalidatedWhenTheEffortChangesOrTheRowLeavesComposition() {
        lateinit var current: () -> Boolean
        available.value = true
        compose.setContent {
            if (available.value) current = rememberReplyValidity(answer.value, effort.value)
        }
        val previous = compose.runOnIdle { current }
        compose.runOnIdle { effort.value = IntelligenceEffort.INSTANT }
        val active = compose.runOnIdle {
            assertEquals(false, previous())
            assertEquals(true, current())
            current
        }
        compose.runOnIdle { available.value = false }
        compose.runOnIdle { assertEquals(false, active()) }
    }
}
