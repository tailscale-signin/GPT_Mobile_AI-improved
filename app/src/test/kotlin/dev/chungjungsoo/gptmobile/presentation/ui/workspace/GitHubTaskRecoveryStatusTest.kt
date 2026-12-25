package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitOwnerState
import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitOwnership
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTaskRecoveryStatusTest {
    private val run = AgentRun("run", 1, 2, 3, "profile", "provider", "model", AgentRunStatus.WAITING_PROVIDER_LIMIT, ownershipFence = 7)
    private val deadline = ProviderWaitDeadline("run", 7, 30_000)
    private val waiting = GitHubWorkflowSnapshot(
        "run", "Waiting", GitHubAcceptanceStatus.NOT_TESTED,
        listOf(GitHubAcceptanceItem("Read the missing CI result", GitHubAcceptanceStatus.NOT_TESTED, "Waiting for the service")),
        emptyList(), emptyList(), 0, true, true, true, null, emptyList(), "The saved task is waiting.",
        effectiveRecoveryAction = "WAIT_PROVIDER_DEADLINE", providerRetrySchedulable = true
    )

    @Test fun savedDeadlineWithoutLiveSchedulerDoesNotClaimAutomaticResume() {
        val status = GitHubTaskRecoveryStatus.project(run, waiting, deadline, null)
        assertFalse(status.automaticResume)
        assertEquals(GitHubRecoveryOwner.UNCONFIRMED, status.owner)
        assertEquals("Read the missing CI result", status.nextRequirement)
    }

    @Test fun exactLiveSchedulerOwnershipCanShowScheduledResume() {
        val owner = ProviderWaitOwnership("run", 7, 30_000, ProviderWaitOwnerState.ENQUEUED)
        val status = GitHubTaskRecoveryStatus.project(run, waiting, deadline, owner)
        assertTrue(status.automaticResume)
        assertEquals("Resume is scheduled", status.title)
        assertFalse(GitHubTaskRecoveryStatus.project(run, waiting, deadline, owner.copy(fence = 8)).automaticResume)
        assertFalse(GitHubTaskRecoveryStatus.project(run, waiting, deadline, owner.copy(retryAt = 40_000)).automaticResume)
    }

    @Test fun cancelledOrMissingWorkOffersReschedulingInsteadOfClaimingProgress() {
        val owner = ProviderWaitOwnership("run", 7, 30_000, ProviderWaitOwnerState.NOT_SCHEDULED)
        val status = GitHubTaskRecoveryStatus.project(run, waiting, deadline, owner)
        assertEquals(GitHubRecoveryOwner.USER, status.owner)
        assertEquals("Schedule this saved task", status.title)
        assertTrue(waiting.providerRetrySchedulable)
    }

    @Test fun approvalAndUncertainOutcomesWinOverAWorkerObservation() {
        val owner = ProviderWaitOwnership("run", 7, 30_000, ProviderWaitOwnerState.RUNNING)
        val uncertain = GitHubTaskRecoveryStatus.project(run, waiting.copy(reconciliationRequired = true), deadline, owner)
        assertFalse(uncertain.automaticResume)
        assertEquals("Review the saved operation", uncertain.title)
        val approval = GitHubTaskRecoveryStatus.project(run, waiting.copy(effectiveRecoveryAction = "WAITING_FOR_APPROVAL"), deadline, owner)
        assertEquals("Your decision is needed", approval.title)
        assertFalse(approval.automaticResume)
        val pendingProposal = GitHubTaskRecoveryStatus.project(run, waiting.copy(approvalRequired = true), deadline, owner)
        assertEquals("Your decision is needed", pendingProposal.title)
        assertFalse(pendingProposal.automaticResume)
    }

    @Test fun unreadableEvidenceCannotInheritAnAutomaticResumeClaim() {
        val status = GitHubTaskRecoveryStatus.project(run, waiting.copy(evidenceComplete = false, providerRetrySchedulable = false), deadline, ProviderWaitOwnership("run", 7, 30_000, ProviderWaitOwnerState.ENQUEUED))
        assertEquals("Check the saved evidence", status.title)
        assertEquals(GitHubRecoveryOwner.USER, status.owner)
        assertFalse(status.automaticResume)
    }

    @Test fun unavailableEvidenceWinsOverAContradictorySavedPass() {
        val status = GitHubTaskRecoveryStatus.project(run.copy(status = AgentRunStatus.COMPLETED), waiting.copy(acceptance = GitHubAcceptanceStatus.PASS, evidenceComplete = false), null, null)
        assertEquals("Check the saved evidence", status.title)
        assertEquals(GitHubRecoveryOwner.USER, status.owner)
    }

    @Test fun persistedActiveStatusCannotEstablishALiveRunner() {
        for (saved in listOf(AgentRunStatus.RUNNING, AgentRunStatus.QUEUED)) {
            val status = GitHubTaskRecoveryStatus.project(run.copy(status = saved), waiting, null, null)
            assertEquals("Last saved status: ${saved.lowercase()}", status.title)
            assertEquals(GitHubRecoveryOwner.UNCONFIRMED, status.owner)
            assertFalse(status.automaticResume)
        }
    }

    @Test fun stoppingTheTaskDoesNotLeaveAnAutomaticResumeClaim() {
        val status = GitHubTaskRecoveryStatus.project(run.copy(status = AgentRunStatus.CANCELED), waiting, deadline, ProviderWaitOwnership("run", 7, 30_000, ProviderWaitOwnerState.ENQUEUED))
        assertFalse(status.automaticResume)
        assertEquals(GitHubRecoveryOwner.NONE, status.owner)
        assertEquals("Task stopped", status.title)
    }
}
