package dev.chungjungsoo.gptmobile.data.context

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparationReplayFenceTest {
    @Test fun memoryChangesRebuildOnceBeforePhysicalWork() {
        val fence = PreparationReplayFence()
        val stale = IllegalArgumentException("MEMORY_STALE: revoked or edited fact")
        assertTrue(fence.canRebuild(stale, 0))
        assertFalse(fence.canRebuild(stale, 1))
        fence.dispatched()
        assertFalse(fence.canRebuild(stale, 0))
    }

    @Test fun policyChangesRebuildUpToThreeTimesButNeverAfterDispatch() {
        val fence = PreparationReplayFence()
        val stale = IllegalStateException("DISPATCH_POLICY_CHANGED: permissions changed")
        assertTrue(fence.canRebuild(stale, 0))
        assertTrue(fence.canRebuild(stale, 1))
        assertTrue(fence.canRebuild(stale, 2))
        assertFalse(fence.canRebuild(stale, 3))
        fence.dispatched()
        assertFalse(fence.canRebuild(stale, 0))
    }

    @Test fun wrappedCatalogRejectionRebuildsOnlyBeforeAnyAttemptAndOnlyFromTypedEvidence() {
        val fence = PreparationReplayFence()
        fun wrapped(cause: Throwable) = java.io.IOException("DISPATCH_POLICY_CHANGED: failed authorization", cause)
        val stale = DispatchPolicyChangedException(listOf("tools"))
        assertTrue(fence.canRebuild(wrapped(stale), 0))
        assertFalse(fence.canRebuild(wrapped(stale), 3))
        assertFalse(fence.canRebuild(wrapped(kotlinx.coroutines.CancellationException()), 0))
        assertFalse(fence.canRebuild(wrapped(DispatchPolicyChangedException(listOf("providerPermissions"))), 0))
        assertFalse(fence.canRebuild(java.io.IOException("GATEWAY_OUTCOME_UNKNOWN: response lost", stale), 0))
        val delivered = DispatchPolicyChangedException(listOf("delegation"), blockedStage = "delivery")
        assertFalse(fence.canRebuild(delivered, 0))
        assertFalse(fence.canRebuild(wrapped(delivered), 0))
        fence.dispatched()
        assertFalse(fence.canRebuild(wrapped(stale), 0))
    }

    @Test fun arbitraryInputErrorsAndPermissionDenialsNeverReplay() {
        val fence = PreparationReplayFence()
        assertFalse(fence.canRebuild(IllegalArgumentException("invalid input"), 0))
        assertFalse(fence.canRebuild(IllegalStateException("PERMISSION_DENIED"), 0))
        assertFalse(fence.canRebuild(IllegalStateException("MEMORY_STALE: wrong error type"), 0))
    }

    @Test fun gatewayOutcomeUnknownNeverStartsConfigurationRebuildOrChecklistResume() {
        val fence = PreparationReplayFence()
        val failure = java.io.IOException("GATEWAY_OUTCOME_UNKNOWN: connection reset")
        for (dispatched in listOf(false, true)) {
            if (dispatched) fence.dispatched()
            assertFalse(fence.canRebuild(failure, 0))
            assertFalse(fence.canResumeGitHubChecklist(failure, 0, durableChecklist = true))
        }
    }
}
