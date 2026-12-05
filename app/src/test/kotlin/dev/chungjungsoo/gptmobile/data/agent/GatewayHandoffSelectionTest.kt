package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GatewayHandoffSelectionTest {
    private val original = GatewayHandoffSelection.Owner("original", 7, "profile", 1, 2, "saved-job", 10, 1)
    private fun select(vararg owners: GatewayHandoffSelection.Owner, includeCurrent: Boolean = false) = GatewayHandoffSelection.forTask(owners.toList(), 7, "profile", 1, setOf(2, 4), "current", includeCurrent)

    @Test fun laterFailedUnboundAttemptsCannotHideOriginalPendingJob() {
        val failed = original.copy(runId = "failed-new-request", jobId = null, createdAt = 20, ownershipFence = 2)
        val continued = failed.copy(runId = "failed-continue", userMessageId = 3, assistantMessageId = 4, createdAt = 30)
        assertEquals(original, select(original, failed, continued))
    }

    @Test fun selectionNeverCrossesChatProfileOrTaskIdentity() {
        assertNull(select(original.copy(chatId = 8), original.copy(profileUid = "other"), original.copy(userMessageId = 9, assistantMessageId = 10)))
        assertNull(select(original.copy(jobId = "")))
    }

    @Test fun newestBoundOwnerMustBeReconciledEvenWhenItsLocalOutcomeIsTerminal() {
        val later = original.copy(runId = "terminal-owner", jobId = "later-job", createdAt = 20)
        assertEquals(later, select(original, later))
    }

    @Test fun currentBoundContinuationKeepsItsOriginalJobAndNeverAdoptsAnotherTask() {
        val current = original.copy(runId = "current", createdAt = 20)
        assertEquals(current, select(original, current, includeCurrent = true))
        assertEquals(original, select(original, current))
        assertEquals(original, select(original, current.copy(userMessageId = 99, assistantMessageId = 100), includeCurrent = true))
    }

    @Test fun duplicateContinueSelectsTheSameSavedIdentityRegardlessOfReadOrder() {
        val retry = original.copy(runId = "retry", createdAt = 10, ownershipFence = 2)
        assertEquals(retry, select(original, retry))
        assertEquals(retry, select(retry, original))
    }
}
