package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskProgressPresentationTest {
    @Test fun transportWaitHasReadSpecificTextAndDoesNotClaimAProviderQuota() {
        val transport = taskProgressPresentation(AgentRunStatus.WAITING_PROVIDER_LIMIT, active = true, waitKind = dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind.GITHUB_TRANSPORT)
        assertEquals("Waiting for the GitHub connection", transport.headline)
        assertTrue(transport.detail.orEmpty().contains("accepted task deadline"))
        assertFalse(transport.working)
        val provider = taskProgressPresentation(AgentRunStatus.WAITING_PROVIDER_LIMIT, active = false, waitKind = dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind.PROVIDER)
        assertEquals("Waiting for the provider", provider.headline)
        assertEquals("Waiting to resume", taskProgressPresentation(AgentRunStatus.WAITING_PROVIDER_LIMIT, active = false).headline)
    }

    @Test fun memoryWaitKeepsSavedWorkPausedEvenWithAnOldFailure() {
        val wait = taskProgressPresentation(AgentRunStatus.WAITING_MEMORY, active = true, hasError = true, waitKind = dev.chungjungsoo.gptmobile.data.agent.ProviderWaitKind.LOCAL_MEMORY)
        assertEquals("Waiting for available memory", wait.headline)
        assertTrue(wait.detail.orEmpty().contains("Completed tool results"))
        assertFalse(wait.working)
        assertFalse(wait.needsAttention)
        assertTrue(wait.showCollapsed)
    }

    @Test fun savedRunningStateDoesNotAnimateWhenNoAttemptIsActive() {
        for (status in listOf(AgentRunStatus.RUNNING, AgentRunStatus.QUEUED)) {
            val presentation = taskProgressPresentation(status, active = false)
            assertFalse(presentation.working)
            assertTrue(presentation.needsAttention)
            assertTrue(presentation.showCollapsed)
            assertEquals("No active execution observed", presentation.headline)
        }
        assertTrue(taskProgressPresentation(AgentRunStatus.RUNNING, active = true).working)
    }

    @Test fun typedWaitsRemainPausedEvenWhileTheConversationIsLoading() {
        val waits = listOf(AgentRunStatus.WAITING_MEMORY, AgentRunStatus.WAITING_PROVIDER_LIMIT, AgentRunStatus.WAITING_FOR_APPROVAL, AgentRunStatus.WAITING_REMOTE_JOB)
        waits.forEach { state ->
            val presentation = taskProgressPresentation(state, active = true)
            assertFalse(presentation.working)
            assertFalse(presentation.needsAttention)
            assertTrue(presentation.showCollapsed)
            assertTrue(presentation.headline.startsWith("Waiting"))
        }
    }

    @Test fun partialInterruptedAndMissingEvidenceNeverBecomeSuccessfulCompletion() {
        val states = listOf(AgentRunStatus.PARTIAL, AgentRunStatus.INTERRUPTED, AgentRunStatus.EVIDENCE_MISSING, AgentRunStatus.BLOCKED, AgentRunStatus.FAILED)
        val headings = states.map { status ->
            val presentation = taskProgressPresentation(status, active = false)
            assertTrue(presentation.needsAttention)
            assertTrue(presentation.showCollapsed)
            assertFalse(presentation.working)
            presentation.headline
        }
        assertEquals(states.size, headings.distinct().size)
        assertFalse(taskProgressPresentation(AgentRunStatus.COMPLETED, active = false).showCollapsed)
        assertTrue(taskProgressPresentation(AgentRunStatus.COMPLETED, active = false, hasError = true).needsAttention)
    }

    @Test fun unknownOutcomeAndCancellationDoNotClaimCompletionOrContinuation() {
        assertEquals("Saved activity", taskProgressPresentation(null, active = false).headline)
        assertEquals("Saved activity", taskProgressPresentation("IMPORTED", active = false).headline)
        val stopped = taskProgressPresentation(AgentRunStatus.CANCELED, active = false)
        assertEquals("Work stopped", stopped.headline)
        assertFalse(stopped.working)
        assertTrue(stopped.showCollapsed)
    }
}
