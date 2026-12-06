package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GatewayCursorSubscriptionTest {
    @Test fun reconnectKeepsTheLastAcceptedCursorAndOneOwnerAfterTransportBackoff() = runTest {
        val owner = GatewayJobPollCoordinator({ testScheduler.currentTime }, { 0L })
        owner.read("route", "saved", { "runtime" }) { received ->
            received(GatewayJobPollResponse(202, null))
            GatewayJobResult("saved", "running")
        }
        assertTrue(owner.beginStream("route", "saved", "runtime"))
        assertFalse(owner.beginStream("route", "saved", "runtime"))
        owner.streamState("route", "saved", "runtime", GatewayJobStreamState.ACTIVE)
        owner.observeProgress("route", "saved", GatewayProgress(jobId = "saved", generation = "generation", sequence = 11, event = "waiting_heartbeat"))
        owner.streamState("route", "saved", "runtime", GatewayJobStreamState.LOST)
        advanceTimeBy(3_999)
        assertFalse(owner.beginStream("route", "saved", "runtime"))
        advanceTimeBy(1)
        assertTrue(owner.beginStream("route", "saved", "runtime"))
        assertEquals(11 to "generation", owner.cursor("route", "saved", 0))
        assertEquals(null, owner.snapshot("route", "saved", "runtime").progressRevision)
        assertFalse(owner.beginStream("route", "saved", "runtime"))
    }

    @Test fun aCompletedSliceCanRenewWithoutAnAutonomousReader() = runTest {
        val owner = GatewayJobPollCoordinator({ testScheduler.currentTime }, { 0L })
        owner.read("route", "saved", { "runtime" }) { received ->
            received(GatewayJobPollResponse(202, null))
            GatewayJobResult("saved", "running")
        }
        assertTrue(owner.beginStream("route", "saved", "runtime"))
        owner.streamState("route", "saved", "runtime", GatewayJobStreamState.SLICE_COMPLETE)
        advanceTimeBy(1_999)
        assertFalse(owner.beginStream("route", "saved", "runtime"))
        advanceTimeBy(1)
        assertEquals(GatewayJobStreamState.SLICE_COMPLETE, owner.snapshot("route", "saved", "runtime").streamState)
        assertTrue(owner.beginStream("route", "saved", "runtime"))
    }

    @Test fun retryAfterLeavesTimeForResultReconciliationBeforeReopeningTheStream() = runTest {
        val owner = GatewayJobPollCoordinator({ testScheduler.currentTime }, { 0L })
        owner.read("route", "saved", { "runtime" }) { received ->
            received(GatewayJobPollResponse(202, null))
            GatewayJobResult("saved", "running")
        }
        assertTrue(owner.beginStream("route", "saved", "runtime"))
        owner.streamResponse("route", "saved", "10")
        owner.streamState("route", "saved", "runtime", GatewayJobStreamState.LOST)
        advanceTimeBy(10_000)
        assertEquals(0L, owner.remaining("route", "saved"))
        assertFalse(owner.beginStream("route", "saved", "runtime"))
        advanceTimeBy(2_000)
        assertTrue(owner.beginStream("route", "saved", "runtime"))
    }

    @Test fun authorityLossAndTerminalResultsCannotRenewTheOldStream() = runTest {
        val owner = GatewayJobPollCoordinator({ testScheduler.currentTime }, { 0L })
        owner.read("route", "saved", { "runtime" }) { received ->
            received(GatewayJobPollResponse(202, null))
            GatewayJobResult("saved", "running")
        }
        assertTrue(owner.beginStream("route", "saved", "runtime"))
        owner.streamState("route", "saved", "runtime", GatewayJobStreamState.AUTHORITY_CHANGED)
        advanceTimeBy(120_000)
        assertFalse(owner.beginStream("route", "saved", "runtime"))
        assertTrue(owner.beginStream("route", "saved", "new-runtime"))
        owner.streamState("route", "saved", "new-runtime", GatewayJobStreamState.ENDED)
        owner.read("route", "saved", { "new-runtime" }) { received ->
            received(GatewayJobPollResponse(200, null))
            GatewayJobResult("saved", "completed", terminal = true, continuationAllowed = false)
        }
        advanceTimeBy(120_000)
        assertFalse(owner.beginStream("route", "saved", "new-runtime"))
    }
}
