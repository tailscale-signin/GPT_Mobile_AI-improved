package dev.chungjungsoo.gptmobile.data.delegation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UltraWorkspaceTest {
    @Test fun unfinishedReadCannotBeReplayedAsEvidence() {
        val read = UltraReadProgress()
        read.markStarted()
        assertTrue(read.started)
        assertNull(read.continuation("task"))
        read.capture("Observed 41 participants.")
        read.capture("Unrelated second result.")
        val resumed = requireNotNull(read.continuation("original task"))
        assertTrue(resumed.contains("original task"))
        assertTrue(resumed.contains("Observed 41 participants."))
        assertFalse(resumed.contains("Unrelated"))
        assertNull(read.continuation("third attempt"))
        assertFalse(read.claimAnswer())
    }

    @Test fun aReservedAnswerCannotBeChargedTwice() {
        val read = UltraReadProgress()
        read.capture("a".repeat(1199) + "🌍")
        assertEquals(1199, read.excerpt.length)
        assertTrue(read.claimAnswer())
        assertNull(read.continuation("task"))
    }

    @Test fun unsupportedConsensusRoutesToVerificationUntilAQuoteIsObserved() {
        val workspace = UltraWorkspace()
        repeat(2) { workspace.record("writer", "", "Finding: size | 41 | unknown", 10, 100) }
        assertTrue(workspace.brief(false).contains("verify size"))
        val passage = "A total of 41 participants responded."
        workspace.record("reader", passage, "Finding: size | 41 | $passage", 10, 100)
        assertFalse(workspace.brief(false).contains("verify size"))
        assertFalse(workspace.brief(false).contains(passage))
        assertTrue(workspace.instruction("critic").contains(passage))
    }
}
