package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class TaskProgressRenderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun collapsedTerminalStateSurvivesWithoutPublicCheckpointText() {
        var status by mutableStateOf(AgentRunStatus.INTERRUPTED)
        compose.setContent {
            MaterialTheme { UniversalChatActivityFeed(null, emptyList(), emptyList(), active = false, animate = false, expanded = false, runStatus = status) }
        }
        compose.onNodeWithText("Work interrupted").assertIsDisplayed()
        compose.runOnIdle { status = AgentRunStatus.COMPLETED }
        compose.onNodeWithTag("task_progress_outcome").assertDoesNotExist()
    }

    @Test fun publicFindingRemainsVisibleWithTheLatestCountAndTypedWait() {
        val finding = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, "Two sources agree; device confirmation is still pending.", progressCheckpoint = true, statusSummary = true)
        val counter = finding.copy(content = "Checks: 3 / 9")
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalTaskWaitKind provides ProviderWaitKind.PROVIDER) {
                    UniversalChatActivityFeed("Compare sources", listOf(finding, counter), emptyList(), active = true, animate = false, expanded = false, runStatus = AgentRunStatus.WAITING_PROVIDER_LIMIT)
                }
            }
        }
        compose.onNodeWithText("Waiting for the provider").assertDoesNotExist()
        compose.onNodeWithText(finding.content).assertIsDisplayed()
        compose.onNodeWithText("Work in progress").assertDoesNotExist()
    }

    @Test fun richPublicSummaryKeepsTheExistingCredentialRedactionBoundary() {
        val finding = AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            "### Findings\nA response included Bearer private-token-value",
            progressCheckpoint = true,
            statusSummary = true
        )
        compose.setContent {
            MaterialTheme { UniversalChatActivityFeed(null, listOf(finding), emptyList(), active = false, animate = false, expanded = true, runStatus = AgentRunStatus.PARTIAL) }
        }
        // Markdown is parsed off the main thread, so check for the credential after the finding is drawn.
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Findings", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("private-token-value", substring = true).assertDoesNotExist()
    }

    @Test fun promotedFindingDoesNotRepeatWhenPausedHistoryIsExpanded() {
        val earlier = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, "A different source is still unavailable.", progressCheckpoint = true, statusSummary = true)
        val original = earlier.copy(content = "Two sources agree.")
        val repeated = original.copy(content = "Two   sources agree...", modelAuthored = true)
        val counter = earlier.copy(content = "Checks: 3 / 9")
        var expanded by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalTaskWaitKind provides ProviderWaitKind.PROVIDER) {
                    UniversalChatActivityFeed(
                        "Compare sources",
                        listOf(earlier, original, repeated, counter),
                        emptyList(),
                        active = true,
                        animate = false,
                        expanded = expanded,
                        runStatus = AgentRunStatus.WAITING_PROVIDER_LIMIT
                    )
                }
            }
        }
        compose.onNodeWithText("Waiting for the provider").assertDoesNotExist()
        compose.onNodeWithTag("github_activity_summary").assertTextEquals(repeated.content)
        compose.onNodeWithText(original.content).assertDoesNotExist()
        // Public history is readable without expanding private diagnostics.
        compose.onNodeWithText(earlier.content).assertIsDisplayed()
        compose.onNodeWithText(counter.content).assertIsDisplayed()
        compose.runOnIdle { expanded = true }
        compose.onAllNodesWithTag("github_activity_summary").assertCountEquals(1)
        compose.onNodeWithTag("github_activity_summary").assertTextEquals(repeated.content)
        compose.onNodeWithText(original.content).assertDoesNotExist()
        compose.onNodeWithText(earlier.content).assertIsDisplayed()
        compose.onNodeWithText(counter.content).assertIsDisplayed()
        compose.onAllNodesWithTag("github_previous_preview").assertCountEquals(2)
        compose.onAllNodesWithTag("github_latest_preview").assertCountEquals(0)
    }
}
