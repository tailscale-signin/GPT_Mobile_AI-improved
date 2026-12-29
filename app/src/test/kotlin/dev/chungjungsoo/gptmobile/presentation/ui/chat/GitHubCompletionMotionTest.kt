package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCompletionMotionTest {
    private val tracker = ChatCompletionTracker()
    private val pending = ChatCompletionSignal("run", live = true, ready = false)
    private val finished = ChatCompletionSignal("run", live = false, ready = true)

    @Test fun onlyASeenLiveSuccessfulAnswerTriggersReveal() {
        assertFalse(tracker.consume(finished))
        assertFalse(tracker.consume(pending))
        assertFalse(tracker.consume(pending.copy(ready = true)))
        assertFalse(tracker.consume(finished.copy(ready = false)))
        assertTrue(tracker.consume(finished))
        assertFalse(tracker.consume(finished))
        assertFalse(tracker.consume(pending))
        assertFalse(tracker.consume(finished))
    }

    @Test fun loadingBeforeRunIdentityStillAllowsOneFastReply() {
        assertFalse(tracker.consume(pending.copy(runId = null)))
        assertFalse(tracker.consume(finished.copy(runId = null, ready = false)))
        assertTrue(tracker.consume(finished))
        assertFalse(tracker.consume(finished))
    }

    @Test fun delayedTextAndOtherProfilesCannotCelebrateTheWrongRun() {
        assertFalse(tracker.consume(pending))
        assertFalse(tracker.consume(finished.copy(ready = false)))
        assertFalse(tracker.consume(finished.copy(runId = "other")))
        assertTrue(tracker.consume(finished))
        assertFalse(tracker.consume(finished.copy(runId = "other")))
    }

    @Test fun regenerationOfTheSamePromptGetsItsOwnReveal() {
        assertFalse(tracker.consume(pending))
        assertTrue(tracker.consume(finished))
        assertFalse(tracker.consume(pending.copy(runId = "retry")))
        assertFalse(tracker.consume(finished))
        assertTrue(tracker.consume(finished.copy(runId = "retry")))
    }
}
