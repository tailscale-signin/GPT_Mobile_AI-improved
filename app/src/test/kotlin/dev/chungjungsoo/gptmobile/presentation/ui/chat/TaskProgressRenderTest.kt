package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjector
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class TaskProgressRenderTest {
    @get:Rule val compose = createComposeRule()

    private fun input(vararg notices: AssistantTimelineItem, active: Boolean = false, status: String? = null) =
        PreviewTaskInput("run", notices.toList(), emptyList(), runStatus = status, active = active)

    private fun finding(text: String) = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, text, progressCheckpoint = true, statusSummary = true, modelAuthored = true)

    @Test fun collapsedTerminalStateSurvivesWithoutPublicCheckpointText() {
        var status by mutableStateOf(AgentRunStatus.INTERRUPTED)
        compose.setContent {
            MaterialTheme { UniversalChatActivityFeed(input(status = status), animate = false, expanded = false) }
        }
        compose.onNodeWithText("Work interrupted").assertIsDisplayed()
        compose.runOnIdle { status = AgentRunStatus.COMPLETED }
        compose.onNodeWithTag("task_progress_outcome").assertDoesNotExist()
        compose.onNodeWithTag("preview_task_row").assertDoesNotExist()
    }

    @Test fun publicFindingRemainsVisibleWithTheLatestCountAndTypedWait() {
        val finding = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, "Two sources agree; device confirmation is still pending.", progressCheckpoint = true, statusSummary = true)
        val counts = listOf("Checks: 1 / 9", "Checks: 3 / 9").map { finding.copy(content = it, statusSummary = false) }
        val wait = requireNotNull(PreviewTaskProjector.wait(AgentRunStatus.WAITING_PROVIDER_LIMIT, ProviderWaitKind.PROVIDER))
        compose.setContent {
            MaterialTheme {
                UniversalChatActivityFeed(
                    input(finding, *counts.toTypedArray(), active = true, status = AgentRunStatus.WAITING_PROVIDER_LIMIT).copy(wait = wait, stepNotices = true),
                    animate = false,
                    expanded = false
                )
            }
        }
        compose.onNodeWithTag("preview_task_text", useUnmergedTree = true).assertTextEquals(wait.text)
        compose.onNodeWithText("Work in progress").assertDoesNotExist()
        compose.onNodeWithTag("preview_task_row").performClick()
        compose.onNodeWithText(finding.content).assertIsDisplayed()
        compose.onNodeWithText("Checks: 3 / 9").assertIsDisplayed()
        compose.onNodeWithText("Checks: 1 / 9").assertDoesNotExist()
    }

    @Test fun findingsRemainAfterTheRunWithoutACompletionLabel() {
        val text = "Two sources agree on the value. Device confirmation is still pending."
        compose.setContent {
            MaterialTheme { UniversalChatActivityFeed(input(finding(text), status = AgentRunStatus.COMPLETED), animate = false, expanded = false) }
        }
        compose.onNodeWithTag("preview_task_summary").assertTextEquals(text)
        compose.onNodeWithText("Response finished").assertDoesNotExist()
        compose.onNodeWithText("activities", substring = true).assertDoesNotExist()
    }

    @Test fun ordinaryChatsShowTheExactSummary() {
        compose.setContent {
            MaterialTheme {
                UniversalChatActivityFeed(
                    input(finding("### Findings\nThe first check passed. A response included Bearer example-token-value"), status = AgentRunStatus.PARTIAL).copy(privateChat = false),
                    animate = false,
                    expanded = true
                )
            }
        }
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
        compose.onAllNodesWithText("example-token-value", substring = true).onFirst().assertExists()
    }

    @Test fun visibleSummariesHideCredentialsInAPrivateChat() {
        compose.setContent {
            MaterialTheme {
                UniversalChatActivityFeed(
                    input(finding("### Findings\nThe first check passed. A response included Bearer private-token-value"), status = AgentRunStatus.PARTIAL),
                    animate = false,
                    expanded = true
                )
            }
        }
        compose.onNodeWithTag("preview_task_summary").assertIsDisplayed()
        compose.onNodeWithText("private-token-value", substring = true).assertDoesNotExist()
    }

    @Test fun promotedFindingDoesNotRepeatWhenPausedHistoryIsExpanded() {
        val text = "Two sources agree. Both name the same cause."
        val wait = requireNotNull(PreviewTaskProjector.wait(AgentRunStatus.WAITING_PROVIDER_LIMIT, ProviderWaitKind.PROVIDER))
        var expanded by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                UniversalChatActivityFeed(
                    input(finding(text), finding("Two   sources agree. Both name the same cause..."), status = AgentRunStatus.WAITING_PROVIDER_LIMIT).copy(wait = wait),
                    animate = false,
                    expanded = expanded
                )
            }
        }
        for (open in listOf(false, true)) {
            compose.runOnIdle { expanded = open }
            compose.onAllNodesWithTag("preview_task_summary").assertCountEquals(1)
            // Two short sentences get a line each.
            compose.onNodeWithTag("preview_task_summary").assertTextEquals("Two sources agree.\nBoth name the same cause.")
            // The finished work keeps its row, and the wait has its own.
            compose.onAllNodesWithTag("preview_task_row").assertCountEquals(2)
            compose.onNodeWithText(wait.text).assertIsDisplayed()
        }
    }
}
