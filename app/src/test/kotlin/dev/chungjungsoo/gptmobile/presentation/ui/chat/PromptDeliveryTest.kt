package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptDeliveryTest {
    @Test fun deliberateComposerPullsOpenAndCloseAtTheThreshold() {
        assertFalse(settleQueuePull(false, -39f, 40f))
        assertTrue(settleQueuePull(false, -40f, 40f))
        assertTrue(settleQueuePull(true, 39f, 40f))
        assertFalse(settleQueuePull(true, 40f, 40f))
    }

    @Test fun reversalAndWrongDirectionDoNotChangeState() {
        assertFalse(settleQueuePull(false, 50f, 40f))
        assertFalse(settleQueuePull(false, -120f + 100f, 40f))
        assertTrue(settleQueuePull(true, -100f, 40f))
    }

    @Test fun onlyAnEligibleLiveTargetOffersBothChoices() {
        fun choice(runId: String?, reason: PromptDelivery.Restriction?) = PromptDelivery(1, false, runId, reason, "Draft") { true }
        assertTrue(choice("live", null).canFollowUp)
        assertTrue(choice("live", null).canQueue)
        assertFalse(choice(null, null).canFollowUp)
        assertFalse(choice("live", PromptDelivery.Restriction.PRIVATE).canQueue)
        for (reason in PromptDelivery.Restriction.entries) {
            assertFalse(choice("live", reason).canFollowUp)
            if (reason != PromptDelivery.Restriction.PRIVATE) assertTrue(choice("live", reason).canQueue)
        }
    }
}
