package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCaptionDeliveryMailboxTest {
    @Test fun aBusyMainThreadReceivesOnlyTheMostRecentAudioObservation() {
        val mailbox = VoiceCaptionDeliveryMailbox<Long>()
        assertTrue(mailbox.offer(120L))
        for (frame in 240L..2_400L step 120L) {
            assertFalse(mailbox.offer(frame))
        }
        assertEquals(2_400L, mailbox.take())
        assertNull(mailbox.take())
        assertTrue(mailbox.offer(2_520L))
        assertEquals(2_520L, mailbox.take())
    }

    @Test fun repeatedPlaybackHasAnIndependentDeliverySlotAndStartsAtItsOwnClock() {
        val retired = VoiceCaptionDeliveryMailbox<Long>()
        assertTrue(retired.offer(240_000L))
        repeat(20) {
            val playback = VoiceCaptionDeliveryMailbox<Long>()
            assertTrue(playback.offer(0L))
            assertFalse(playback.offer(120L))
            assertEquals(120L, playback.take())
            assertTrue(playback.offer(240L))
            assertEquals(240L, playback.take())
            assertNull(playback.take())
        }
        assertEquals(240_000L, retired.take())
    }

    @Test fun delayedDeliveryPreservesTheLatestPauseOrWordClear() {
        data class Observation(val frame: Long, val playing: Boolean, val range: IntRange)

        val mailbox = VoiceCaptionDeliveryMailbox<Observation>()
        assertTrue(mailbox.offer(Observation(100, true, 0..2)))
        assertFalse(mailbox.offer(Observation(300, true, 4..6)))
        val paused = Observation(350, false, 4..6)
        assertFalse(mailbox.offer(paused))
        assertEquals(paused, mailbox.take())
        val cleared = Observation(400, false, IntRange.EMPTY)
        assertTrue(mailbox.offer(cleared))
        assertEquals(cleared, mailbox.take())
        assertNull(mailbox.take())
    }
}
