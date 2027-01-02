package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubProgrammerState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GitHubTaskOverviewRenderingTest {
    @get:Rule val compose = createComposeRule()
    private val run = AgentRun("run", 13, 2, 3, "profile", "provider", "model", AgentRunStatus.RUNNING)
    private val target = buildJsonObject {
        put("schema", "github.task-target.v1")
        put("repository", "owner/accepted")
        put("binding", "b".repeat(64))
        put("request_digest", "c".repeat(64))
        put("execution_authority", false)
        put("state", "BOUND")
        put("branch", "fix/accepted")
        put("pull_number", 42)
        put("head_sha", "a".repeat(40))
    }

    @Test fun changingTheWorkspacePickerCannotRelabelAnActiveTaskAndWaitsStopAnimation() {
        val context = GitHubConversationContext("connection", "owner", "picker", "main", "d".repeat(40), "profile")
        var state by mutableStateOf(GitHubProgrammerState(chatId = 13, context = context, runs = listOf(run), eventCountsByRun = mapOf("run" to 0)))
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    GitHubWorkflowExecutionContent(state, GitHubWorkflowEvidence(taskTargets = mapOf("run" to target)), {}, {})
                }
            }
        }
        compose.onNodeWithText("owner/accepted").assertIsDisplayed()
        compose.onNodeWithText("PR #42 · fix/accepted").assertIsDisplayed()
        compose.onNodeWithText("Accepted commit aaaaaaaaaaaa").assertIsDisplayed()
        compose.onNodeWithTag("github-task-working").assertExists()
        compose.runOnIdle { state = state.copy(context = context.copy(repo = "new-picker", ref = "other")) }
        compose.onNodeWithText("owner/accepted").assertIsDisplayed()
        compose.onNodeWithText("owner/new-picker").assertDoesNotExist()
        compose.runOnIdle { state = state.copy(runs = listOf(run.copy(status = AgentRunStatus.WAITING_MEMORY))) }
        compose.onNodeWithTag("github-task-working").assertDoesNotExist()
        compose.onNodeWithText("Verification: Untested").assertExists()
    }

    @Test fun reducedMotionPreservesTheTargetAndDetailedCommitWithoutAnActivePulse() {
        val state = GitHubProgrammerState(chatId = 13, runs = listOf(run), eventCountsByRun = mapOf("run" to 0), responseAnimation = false)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    GitHubWorkflowExecutionContent(state, GitHubWorkflowEvidence(taskTargets = mapOf("run" to target)), {}, {})
                }
            }
        }
        compose.onNodeWithTag("github-task-working").assertDoesNotExist()
        compose.onNodeWithText("PR #42 · fix/accepted").assertIsDisplayed()
        compose.onNodeWithText("View details").performScrollTo().performClick()
        compose.onNodeWithText("Accepted commit: ${"a".repeat(40)}").performScrollTo().assertIsDisplayed()
    }

    @Test fun awaitingLatestSelectionDoesNotDisplayAStaleBranchOrCommit() {
        val pending = JsonObject(target + ("state" to JsonPrimitive("AWAITING_PULL_SELECTION")))
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    GitHubWorkflowExecutionContent(GitHubProgrammerState(chatId = 13, runs = listOf(run)), GitHubWorkflowEvidence(taskTargets = mapOf("run" to pending)), {}, {})
                }
            }
        }
        compose.onNodeWithText("Selecting the latest PR…").assertIsDisplayed()
        compose.onNodeWithText("PR #42 · fix/accepted").assertDoesNotExist()
        compose.onNodeWithText("Accepted commit aaaaaaaaaaaa").assertDoesNotExist()
    }
}
