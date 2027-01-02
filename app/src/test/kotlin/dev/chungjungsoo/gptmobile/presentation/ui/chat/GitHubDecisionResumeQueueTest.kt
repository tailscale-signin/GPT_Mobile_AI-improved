package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDecisionResumeQueueTest {
    @Test fun answersDuringPauseAreRetainedInOrderAndEachStartsOnce() {
        val queue = GitHubDecisionResumeQueue()
        queue.request("first")
        queue.request("second")
        queue.restore(listOf("first", "second"))
        val valid = setOf("first", "second")
        assertNull(queue.next(valid, busy = true))
        assertEquals("first", queue.next(valid, busy = false))
        queue.restore(listOf("first", "second"))
        assertNull(queue.next(valid, busy = true))
        assertEquals("second", queue.next(valid, busy = false))
        assertNull(queue.next(valid, busy = false))
    }

    @Test fun restartRecoversSavedAnswerButStateUpdatesDoNotRepeatFailedAdmission() {
        val queue = GitHubDecisionResumeQueue()
        queue.restore(listOf("saved"))
        assertEquals("saved", queue.next(setOf("saved"), busy = false))
        queue.restore(listOf("saved"))
        assertNull(queue.next(setOf("saved"), busy = false))
        queue.request("saved")
        assertEquals("saved", queue.next(setOf("saved"), busy = false))
    }

    @Test fun completedOrStoppedChoicesCannotWakeAnotherTask() {
        val queue = GitHubDecisionResumeQueue()
        queue.restore(listOf("completed", "stopped", "active"))
        queue.remove("stopped")
        assertEquals("active", queue.next(setOf("stopped", "active"), busy = false))
        assertNull(queue.next(setOf("stopped", "active"), busy = false))
    }

    @Test fun originalProfileIsLocatedInItsReplyRowAfterProfileReordering() {
        assertEquals(0, gitHubDecisionReplyIndex("original", listOf("original", "new-profile")))
        assertEquals(1, gitHubDecisionReplyIndex("original", listOf("new-profile", "original")))
        assertEquals(-1, gitHubDecisionReplyIndex("missing", listOf("original")))
    }

    @Test fun choiceFromAContinueTurnUsesOnlyItsExactOriginalHandoffOwner() {
        assertTrue(gitHubDecisionMatchesHandoff(10, "run", 10, "run", 10))
        assertTrue(gitHubDecisionMatchesHandoff(20, "continue-run", 10, "continue-run", 20))
        assertFalse(gitHubDecisionMatchesHandoff(20, "other-run", 10, "continue-run", 20))
        assertFalse(gitHubDecisionMatchesHandoff(20, "continue-run", 10, "continue-run", 30))
        assertFalse(gitHubDecisionMatchesHandoff(20, null, 10, "continue-run", 20))
    }

    @Test fun replacementRunAndDifferentRevisionCannotConsumeAnAnswer() {
        val head = "a".repeat(40)
        assertTrue(gitHubDecisionOwnsReply("run", "run", head, head))
        assertFalse(gitHubDecisionOwnsReply("run", "other", head, head))
        assertFalse(gitHubDecisionOwnsReply("run", null, head, head))
        assertFalse(gitHubDecisionOwnsReply("run", "run", head, "b".repeat(40)))
        assertTrue(gitHubDecisionOwnsReply(null, "legacy", null, head))
    }
}
