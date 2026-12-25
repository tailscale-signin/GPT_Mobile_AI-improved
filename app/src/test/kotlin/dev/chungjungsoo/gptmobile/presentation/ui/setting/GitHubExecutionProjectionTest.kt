package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringAcceptance
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringJob
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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

    @Test fun dashboardLayoutsPrioritizeRelevantEvidence() {
        val visible = DashboardSection.entries.toSet()
        fun sections(layout: DashboardLayout, failed: Boolean = false, operations: Boolean = false, job: Boolean = false) =
            dashboardSectionOrder(layout, visible, failed, operations, job)

        assertEquals(DashboardSection.CI, sections(DashboardLayout.ADAPTIVE, failed = true, job = true).first())
        assertEquals(DashboardSection.GATEWAY, sections(DashboardLayout.ADAPTIVE, job = true).first())
        assertEquals(DashboardSection.TIMELINE, sections(DashboardLayout.ADAPTIVE, operations = true).first())
        assertEquals(DashboardSection.MISSION, sections(DashboardLayout.MISSION_CONTROL, failed = true).first())
        assertEquals(DashboardSection.TIMELINE, sections(DashboardLayout.TIMELINE).first())
        assertTrue(sections(DashboardLayout.COMPACT).isEmpty())
        assertEquals(
            listOf(DashboardSection.FINDINGS),
            dashboardSectionOrder(DashboardLayout.ADAPTIVE, setOf(DashboardSection.FINDINGS), true, true, true)
        )
        val ordered = sections(DashboardLayout.ADAPTIVE, failed = true)
        assertEquals(ordered.size, ordered.distinct().size)
        assertFalse(DashboardSection.OVERVIEW in ordered)
    }

    @Test fun queuedLocalRunIsNotReportedAsRunning() {
        val state = GitHubProgrammerState(chatId = 1, context = context, runs = listOf(run("queued", status = AgentRunStatus.QUEUED)))
        assertEquals(ExecutionState.QUEUED, projectExecutionDashboard(state, null, context.commitSha).status)
    }

    @Test fun gatewayPhaseDoesNotInventExecutionOrCompletion() {
        assertEquals(ExecutionState.QUEUED, gatewayDashboardStatus("QUEUED"))
        assertEquals(ExecutionState.RUNNING, gatewayDashboardStatus("VERIFY"))
        assertEquals(ExecutionState.WAITING, gatewayDashboardStatus("VERIFY", paused = true))
        assertEquals(ExecutionState.WAITING, gatewayDashboardStatus("MERGE_READY"))
        assertEquals(ExecutionState.WAITING, gatewayDashboardStatus("CANCELLING"))
        assertEquals(ExecutionState.COMPLETED, gatewayDashboardStatus("COMPLETED"))
        assertEquals(ExecutionState.FAILED, gatewayDashboardStatus("FAILED"))
        assertEquals(ExecutionState.CANCELLED, gatewayDashboardStatus("CANCELLED"))
        assertEquals(ExecutionState.UNKNOWN, gatewayDashboardStatus("FUTURE_PHASE"))
    }

    @Test fun conflictingVerificationAndWrongBranchCannotCreditRequirements() {
        val state = GitHubProgrammerState(chatId = 1, context = context)
        val verification = Json.parseToJsonElement(
            """{"head_sha":"${context.commitSha}","requirements":[{"id":"r1","status":"BEHAVIOR_VERIFIED"},{"id":"r1","status":"FAILED"},{"id":"r2","status":"BEHAVIOR_VERIFIED"}]}"""
        ).jsonObject
        val job = GatewayEngineeringJob(
            id = "job", repository = "owner/repo", branch = "branch", chatId = 1,
            state = "VERIFY", revision = 1, createdAt = 1.0, deadline = 10.0, message = "verify",
            headSha = context.commitSha,
            acceptance = listOf(
                GatewayEngineeringAcceptance("r1", listOf("a.kt"), listOf("check")),
                GatewayEngineeringAcceptance("r2", listOf("b.kt"), listOf("check")),
                GatewayEngineeringAcceptance("r3", listOf("c.kt"), listOf("check"))
            ),
            completionVerification = verification
        )
        val result = projectExecutionDashboard(state, job, context.commitSha)
        assertEquals(1, result.verifiedRequirements)
        assertEquals(3, result.totalRequirements)
        assertEquals(
            listOf(DashboardRequirementStatus.CONFLICTING, DashboardRequirementStatus.VERIFIED, DashboardRequirementStatus.UNOBSERVED),
            result.requirements.map { it.status }
        )
        val wrongBranch = projectExecutionDashboard(state, job.copy(branch = "other"), context.commitSha)
        assertNull(wrongBranch.verifiedRequirements)
        assertTrue(wrongBranch.requirements.isEmpty())
        val stale = projectExecutionDashboard(state, job, "b".repeat(40))
        assertNull(stale.verifiedRequirements)
        assertTrue(stale.requirements.all { it.status == DashboardRequirementStatus.UNBOUND })
    }

    @Test fun statusReadIdentityRejectsEverySupersededDimension() {
        val current = GitHubStatusReadIdentity("connection:endpoint:owner/repo:branch", 4L, 9L, "CURRENT")
        assertEquals(current, current.copy())
        assertFalse(current == current.copy(scope = "connection:endpoint:owner/repo:other"))
        assertFalse(current == current.copy(scope = "connection:other-endpoint:owner/repo:branch"))
        assertFalse(current == current.copy(observer = 3L))
        assertFalse(current == current.copy(request = 8L))
        assertFalse(current == current.copy(filter = "HISTORY"))
    }

    @Test fun switchingAwayAndBackDoesNotReviveAnOldRead() {
        val original = GitHubStatusReadIdentity("repo-a", 1L, 1L, "CURRENT")
        val switched = original.copy(scope = "repo-b", observer = 2L)
        val returned = switched.copy(scope = "repo-a", observer = 3L)
        assertFalse(original == switched)
        assertFalse(original == returned)
        assertFalse(original == original.copy(request = 3L))
    }

    @Test fun resourceCpuUsesProcessTimeWithoutSingleCoreClamping() {
        assertEquals(50.0, dashboardProcessCpuPercent(100L, 600L, 2000L, 3000L))
        assertEquals(200.0, dashboardProcessCpuPercent(100L, 2100L, 2000L, 3000L))
        assertEquals(0.0, dashboardProcessCpuPercent(100L, 100L, 2000L, 3000L))
        assertNull(dashboardProcessCpuPercent(100L, 99L, 2000L, 3000L))
        assertNull(dashboardProcessCpuPercent(100L, 600L, 2000L, 2000L))
    }

    @Test fun resourceMemoryRejectsMissingAndImpossibleMeasurements() {
        assertEquals(.75f, dashboardMemoryUsedFraction(100L, 25L))
        assertEquals(0f, dashboardMemoryUsedFraction(100L, 100L))
        assertEquals(1f, dashboardMemoryUsedFraction(100L, 0L))
        assertNull(dashboardMemoryUsedFraction(0L, 0L))
        assertNull(dashboardMemoryUsedFraction(100L, 101L))
        assertNull(dashboardMemoryUsedFraction(100L, -1L))
    }

    @Test fun headMovementMarksEvidenceStale() {
        val state = GitHubProgrammerState(chatId = 1, context = context)
        assertTrue(projectExecutionDashboard(state, null, "b".repeat(40)).stale)
        assertFalse(projectExecutionDashboard(state, null, context.commitSha).stale)
        assertFalse(projectExecutionDashboard(state, null, "").stale)
    }
}
