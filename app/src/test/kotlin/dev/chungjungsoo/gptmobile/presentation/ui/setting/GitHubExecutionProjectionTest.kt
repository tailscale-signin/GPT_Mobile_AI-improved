package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubExecutionProjectionTest {
    private val context = GitHubConversationContext("connection", "owner", "repo", "branch", "a".repeat(40), "profile")

    private fun run(id: String, chat: Int = 1, message: Int = 2, status: String = AgentRunStatus.RUNNING) =
        AgentRun(id, chat, message, 3, "profile", "provider", "model", status, createdAt = message.toLong())

    private fun event(id: String, run: String, call: String, sequence: Int, status: String) =
        ToolEvent(id, run, sequence, call, null, null, "github_read", "github_read", "{}", null, null, status)

    @Test fun isolatesLatestTaskAndConversation() {
        val state = GitHubProgrammerState(
            chatId = 1,
            context = context,
            runs = listOf(run("old", message = 1), run("current"), run("other", chat = 2, message = 9)),
            events = listOf(
                event("old", "old", "a", 0, ToolEventStatus.COMPLETED),
                event("current", "current", "b", 0, ToolEventStatus.RUNNING),
                event("other", "other", "c", 0, ToolEventStatus.FAILED)
            )
        )
        val result = projectExecutionDashboard(state, null, context.commitSha)
        assertEquals(listOf("current"), result.runs.map { it.runId })
        assertEquals(listOf("current"), result.operations.map { it.evidenceId })
        assertEquals(ExecutionState.RUNNING, result.status)
    }

    @Test fun repeatedCallIsGroupedButDistinctAttemptsRemainVisible() {
        val state = GitHubProgrammerState(
            chatId = 1,
            context = context,
            runs = listOf(run("run", status = AgentRunStatus.PARTIAL)),
            events = listOf(
                event("first", "run", "a", 0, ToolEventStatus.FAILED),
                event("duplicate", "run", "a", 0, ToolEventStatus.FAILED),
                event("retry", "run", "b", 1, ToolEventStatus.COMPLETED)
            )
        )
        val result = projectExecutionDashboard(state, null, context.commitSha)
        assertEquals(2, result.operations.size)
        assertEquals(1, result.failedCalls)
        assertEquals(1, result.completedCalls)
        assertEquals(ExecutionState.BLOCKED, result.status)
        assertNull(result.verifiedRequirements)
        assertNull(result.inputTokens)
    }

    @Test fun headMovementMarksEvidenceStale() {
        val state = GitHubProgrammerState(chatId = 1, context = context)
        assertTrue(projectExecutionDashboard(state, null, "b".repeat(40)).stale)
        assertFalse(projectExecutionDashboard(state, null, context.commitSha).stale)
        assertFalse(projectExecutionDashboard(state, null, "").stale)
    }
}
