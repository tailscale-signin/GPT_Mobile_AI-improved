package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueuePolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class GatewayHandoffQueuePolicyTest {
    @Test fun newInstructionWaitsWhileOriginalResultsArePendingOrRunning() {
        for (waiting in listOf(true, false)) {
            assertEquals(Action.WAIT, GatewayHandoffQueuePolicy.action(false, false, "original", "original", true, waiting))
        }
    }

    @Test fun recoveryReturnsOnlyExactOriginalTaskResults() {
        assertEquals(Action.RETURN_RESULTS, GatewayHandoffQueuePolicy.action(true, false, "original", "original", true, true))
        assertEquals(Action.WAIT, GatewayHandoffQueuePolicy.action(true, false, "another", "original", true, true))
        assertEquals(Action.WAIT, GatewayHandoffQueuePolicy.action(true, false, "original", "original", false, true))
        assertEquals(Action.WAIT, GatewayHandoffQueuePolicy.action(true, false, "original", "original", true, false))
        assertEquals(Action.WAIT, GatewayHandoffQueuePolicy.action(true, false, null, "original", true, true))
    }

    @Test fun lostAcknowledgementReadsTerminalProofBeforeRetiringRecoveryAndAdmittingNewInstruction() {
        assertEquals(Action.WAIT, GatewayHandoffQueuePolicy.action(false, false, null, "original", true, false))
        assertEquals(Action.RETIRE_RECOVERY, GatewayHandoffQueuePolicy.action(true, true, null, "original", true, false))
        assertEquals(Action.DISPATCH_NEW, GatewayHandoffQueuePolicy.action(false, true, null, "original", true, false))
        assertEquals(Action.WAIT, GatewayHandoffQueuePolicy.action(false, true, "another", "original", true, false))
    }

    @Test fun duplicateContinueHasOneDurableIdentityWhileOtherJobsRemainDistinct() {
        assertEquals(GatewayHandoffQueuePolicy.recoveryId("run", "job"), GatewayHandoffQueuePolicy.recoveryId("run", "job"))
        assertNotEquals(GatewayHandoffQueuePolicy.recoveryId("run", "job"), GatewayHandoffQueuePolicy.recoveryId("run", "other"))
        assertNotEquals(GatewayHandoffQueuePolicy.recoveryId("run", "job"), GatewayHandoffQueuePolicy.recoveryId("new-owner", "job"))
    }
}
