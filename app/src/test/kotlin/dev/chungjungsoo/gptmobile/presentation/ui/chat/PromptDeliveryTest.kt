package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptDeliveryTest {
    @Test fun historyArrivalCannotOpenQueueUntilAnotherSwipeBeginsAtTheFollowedAnswer() {
        val gesture = QueueRevealGesture(40f)
        gesture.begin(following = false, atBottom = false, hasQueue = true)
        assertFalse(gesture.drag(0f, -300f))
        assertFalse(gesture.drag(0f, -100f))
        gesture.begin(following = true, atBottom = true, hasQueue = true)
        assertFalse(gesture.drag(5f, -18f))
        assertTrue(gesture.drag(2f, -22f))
        assertFalse(gesture.drag(0f, -40f))
    }

    @Test fun noRevealWhenDetachedAboveTheAnswerOrEmpty() {
        val gesture = QueueRevealGesture(40f)
        gesture.begin(following = false, atBottom = true, hasQueue = true)
        assertFalse(gesture.drag(0f, -120f))
        gesture.begin(following = true, atBottom = false, hasQueue = true)
        assertFalse(gesture.drag(0f, -120f))
        gesture.begin(following = true, atBottom = true, hasQueue = false)
        assertFalse(gesture.drag(0f, -120f))
    }

    @Test fun historyAndHorizontalDragsCannotTriggerRevealOnReversal() {
        val gesture = QueueRevealGesture(40f)
        gesture.begin(true, true, true)
        assertFalse(gesture.drag(1f, 50f))
        assertFalse(gesture.drag(0f, -120f))
        gesture.begin(true, true, true)
        assertFalse(gesture.drag(-80f, -20f))
        assertFalse(gesture.drag(0f, -50f))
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
