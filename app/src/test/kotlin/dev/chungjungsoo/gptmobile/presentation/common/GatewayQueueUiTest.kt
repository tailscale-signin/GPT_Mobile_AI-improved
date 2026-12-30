package dev.chungjungsoo.gptmobile.presentation.common

import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedChatState
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayQueueUiTest {
    @Test fun localGatewayChatStaysReachableFromEnqueueUntilRemoteAttachment() {
        assertFalse(GatewayQueueUi.showRoom(false, 0, false, null))
        assertTrue(GatewayQueueUi.showRoom(false, 1, false, null))
        assertTrue(GatewayQueueUi.showRoom(false, 0, true, null))
        assertTrue(GatewayQueueUi.showRoom(false, 0, false, GatewayQueuedChatState(GatewayQueuedState.BLOCKED)))
        assertTrue(GatewayQueueUi.showRoom(true, 0, false, null))
    }

    @Test fun waitingMessagesExposeQueueDetailsAndDoNotPulseAsGenerating() {
        for (state in listOf(GatewayQueuedState.QUEUED, GatewayQueuedState.WAITING_FOR_GATEWAY, GatewayQueuedState.RECONCILING, GatewayQueuedState.BLOCKED)) {
            val queue = GatewayQueuedChatState(state, message = "Waiting for another chat")
            assertTrue(GatewayQueueUi.showDetails(queue))
            assertEquals(queue.message, GatewayQueueUi.message(queue))
            assertNull(GatewayQueueUi.message(queue.copy(message = queue.label)))
            assertFalse(GatewayQueueUi.isGenerating(true, queue, false))
        }
    }

    @Test fun preparationStaysSilentWhileTheUserCanStopAnUnsubmittedMessage() {
        val queue = GatewayQueuedChatState(GatewayQueuedState.PREPARING, message = "Loading the model")
        assertFalse(GatewayQueueUi.showDetails(queue))
        val saved = queue.copy(runId = "run", canCancelUnsubmitted = true)
        assertTrue(GatewayQueueUi.showDetails(saved))
        assertNull(GatewayQueueUi.message(saved))
        assertFalse(GatewayQueueUi.isGenerating(true, saved, false))
    }

    @Test fun automaticReconnectDoesNotRequireManualCheckOutsideDebugMode() {
        val waiting = GatewayQueuedChatState(GatewayQueuedState.WAITING_FOR_GATEWAY)
        assertFalse(GatewayQueueUi.showManualCheck(waiting, false))
        assertTrue(GatewayQueueUi.showManualCheck(waiting, true))
        assertTrue(GatewayQueueUi.showManualCheck(waiting.copy(state = GatewayQueuedState.RECONCILING), false))
        assertTrue(GatewayQueueUi.showManualCheck(waiting.copy(state = GatewayQueuedState.BLOCKED), false))
        assertFalse(GatewayQueueUi.showManualCheck(waiting.copy(state = GatewayQueuedState.RUNNING), true))
    }

    @Test fun runningAndSendingUseExistingIndicatorsWithoutQueueActions() {
        val running = GatewayQueuedChatState(GatewayQueuedState.RUNNING)
        assertFalse(GatewayQueueUi.showDetails(running))
        assertFalse(GatewayQueueUi.showDetails(running.copy(state = GatewayQueuedState.SENDING)))
        assertTrue(GatewayQueueUi.isGenerating(false, running, false))
        assertTrue(GatewayQueueUi.isGenerating(true, null, false))
        assertTrue(GatewayQueueUi.isGenerating(false, null, true))
    }
}
