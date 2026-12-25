package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkProgressNoticesTest {
    @Test fun boundsAndDeduplicatesEphemeralStatusWithoutPersistingAnAnswer() {
        var time = 0L
        val emitted = mutableListOf<String>()
        val notices = BenchmarkProgressNotices({ time }, emitted::add)
        notices.accept("  Planning\n the\trequest \u0000\u202e")
        notices.accept("Planning the request")
        time = 499
        notices.accept("Checking the answer")
        assertEquals(listOf("Planning the request"), emitted)
        time = 500
        notices.accept("Checking the answer")
        time = 1000
        notices.accept("x".repeat(20_000))
        assertEquals(3, emitted.size)
        assertEquals("Checking the answer", emitted[1])
        assertEquals(160, emitted[2].length)
    }

    @Test fun boundsAnUntrustedNoticeFloodAndRejectsInvalidClockObservations() {
        var time = -1L
        val emitted = mutableListOf<String>()
        val notices = BenchmarkProgressNotices({ time }, emitted::add)
        notices.accept("Unknown")
        notices.accept(" \n ")
        assertTrue(emitted.isEmpty())
        time = 1000
        notices.accept("Preparing")
        time = 500
        notices.accept("Backwards clock")
        repeat(1000) { index ->
            time = 2000 + index * 500L
            notices.accept("Observation $index")
        }
        assertEquals(64, emitted.size)
        assertEquals("Preparing", emitted.first())
        assertTrue("Backwards clock" !in emitted)
    }
}
