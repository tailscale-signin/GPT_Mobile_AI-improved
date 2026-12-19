package dev.chungjungsoo.gptmobile.data.queue

import dev.chungjungsoo.gptmobile.data.github.GatewayQueueObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayQueuePresentationTest {
    @Test fun localRankUsesEligibleHeadsAcrossChatsAndNeverTheMessagesInOneChat() {
        val prompts = (0..11).map { GatewayLocalQueueEntry("chat-a-$it", 1, it.toLong()) } + GatewayLocalQueueEntry("chat-b", 2, 12)
        val ranks = GatewayLocalQueueOrder.positions(prompts.reversed(), prompts.map { it.id }.toSet())
        assertEquals(mapOf("chat-a-0" to 1, "chat-b" to 2), ranks)
        assertEquals(mapOf("chat-b" to 1), GatewayLocalQueueOrder.positions(prompts, setOf("chat-a-1", "chat-b")))
    }

    @Test fun cancellationAndEligibilityChangesRecomputeOrderFromPersistedSequence() {
        val prompts = listOf(GatewayLocalQueueEntry("a", 1, 10), GatewayLocalQueueEntry("b", 2, 20), GatewayLocalQueueEntry("c", 3, 30))
        assertEquals(mapOf("a" to 1, "c" to 2), GatewayLocalQueueOrder.positions(prompts, setOf("a", "c")))
        assertEquals(mapOf("b" to 1, "c" to 2), GatewayLocalQueueOrder.positions(prompts.drop(1), setOf("b", "c")))
    }

    @Test fun remoteRankRequiresItsActualScopeAndFreshServerObservation() {
        val observation = GatewayQueueObservation(2, "inference_lane", "bound-backend", "background", "boot:12", 100.0)
        assertEquals("#2 in background model queue", observation.label(101.0, 0))
        assertNull(observation.label(101.0, 19_000))
        assertNull(observation.copy(scope = "global_guess").label(101.0, 0))
        assertNull(observation.copy(lane = null).label(101.0, 0))
        assertNull(observation.copy(position = 0).label(101.0, 0))
        assertNull(observation.copy(clientTransitMillis = 19_000).label(101.0, 0))
        assertNull(observation.copy(observedAt = -Double.MAX_VALUE).label(Double.MAX_VALUE, Long.MAX_VALUE))
        assertNull(GatewayQueueObservation().label(101.0, 0))
        assertNull(observation.label(99.0, 0))
        assertNull(observation.label(101.0, -1))
        val retained = requireNotNull(observation.position(101.0, 1_000, 2_000))
        assertTrue(retained.label(19_999) != null)
        assertNull(retained.label(20_001))
        assertNull(retained.label(1_999))
    }

    @Test fun sendingAndPreparingNeverClaimToBeAQueuedOrRunningJob() {
        assertEquals("Sending…", GatewayQueuedChatState(GatewayQueuedState.SENDING).label)
        assertEquals("Preparing model…", GatewayQueuedChatState(GatewayQueuedState.PREPARING).label)
        assertNull(GatewayQueuedChatState(GatewayQueuedState.QUEUED, queuedCount = 12).position)
    }
}
