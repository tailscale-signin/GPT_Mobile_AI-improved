package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackClockTest {
    @Test fun aMissedTimestampProbeKeepsMeasuredPresentationInsteadOfJumpingToConsumedAudio() {
        val clock = VoicePlaybackClock(1_000)
        assertEquals(150L, clock.position(500, 100, 1_000_000_000, 1_050_000_000, true).frames)
        val missing = clock.position(600, null, null, 1_100_000_000, true)
        assertEquals(200L, missing.frames)
        assertEquals("audio_timestamp", missing.basis)
        assertTrue(missing.presenting)
        assertEquals(250L, clock.position(700, 200, 1_100_000_000, 1_150_000_000, true).frames)
    }

    @Test fun invalidPlatformSamplesCannotDiscardAStillCurrentMeasuredAnchor() {
        val clock = VoicePlaybackClock(1_000)
        clock.position(500, 100, 1_000_000_000, 1_050_000_000, true)
        assertEquals(200L, clock.position(600, -1, 1_100_000_000, 1_100_000_000, true).frames)
        assertEquals(250L, clock.position(650, 500, 2_000_000_000, 1_150_000_000, true).frames)
        assertEquals(300L, clock.position(700, null, 1_200_000_000, 1_200_000_000, true).frames)
        assertEquals(350L, clock.position(750, 500, null, 1_250_000_000, true).frames)
    }

    @Test fun olderOrRegressiveTimestampSamplesCannotReplaceTheCurrentAnchor() {
        val clock = VoicePlaybackClock(1_000)
        clock.position(600, 200, 2_000_000_000, 2_050_000_000, true)
        assertEquals(300L, clock.position(650, 300, 1_900_000_000, 2_100_000_000, true).frames)
        assertEquals(350L, clock.position(700, 100, 2_100_000_000, 2_150_000_000, true).frames)
        assertEquals(400L, clock.position(750, 300, 2_000_000_000, 2_200_000_000, true).frames)
    }

    @Test fun repeatedTimestampSamplesRemainUsableBetweenPlatformProbes() {
        val clock = VoicePlaybackClock(24_000)
        assertEquals(1_800L, clock.position(2_400, 1_200, 1_000_000_000, 1_025_000_000, true).frames)
        assertEquals(3_600L, clock.position(4_800, 1_200, 1_000_000_000, 1_100_000_000, true).frames)
        assertEquals(240_000L, clock.position(250_000, 1_200, 1_000_000_000, 10_950_000_000, true).frames)
    }

    @Test fun retainedTimestampExpiresAtTheSameBoundAsAnExplicitSample() {
        val clock = VoicePlaybackClock(1_000)
        clock.position(500, 100, 1_000_000_000, 1_050_000_000, true)
        assertEquals(15_100L, clock.position(15_500, null, null, 16_000_000_000, true).frames)
        val expired = clock.position(15_500, null, null, 16_001_000_000, true)
        assertEquals(15_500L, expired.frames)
        assertEquals("playback_head", expired.basis)
    }

    @Test fun pauseDropsTheOldAnchorBeforeTheSamePlaybackResumes() {
        val clock = VoicePlaybackClock(1_000)
        clock.position(500, 100, 1_000_000_000, 1_050_000_000, true)
        val paused = clock.position(600, 200, 1_100_000_000, 1_100_000_000, false)
        assertEquals(150L, paused.frames)
        assertFalse(paused.presenting)
        val resumed = clock.position(650, null, null, 2_100_000_000, true)
        assertEquals(650L, resumed.frames)
        assertEquals("playback_head", resumed.basis)
    }

    @Test fun anInterruptionBetweenPollsDropsTheOldAnchor() {
        val clock = VoicePlaybackClock(1_000)
        clock.position(500, 100, 1_000_000_000, 1_050_000_000, true)
        val resumed = clock.position(550, null, null, 1_100_000_000, true, interrupted = true)
        assertEquals(550L, resumed.frames)
        assertEquals("playback_head", resumed.basis)
    }

    @Test fun aRouteChangeDropsTheAnchorAndRetainsThePresentedWatermark() {
        val clock = VoicePlaybackClock(1_000)
        clock.position(500, 100, 1_000_000_000, 1_050_000_000, true)
        clock.routeChanged()
        val changed = clock.position(100, null, null, 1_100_000_000, true)
        assertEquals(150L, changed.frames)
        assertEquals("playback_head", changed.basis)
        assertFalse(changed.presenting)
        assertEquals(1L, clock.routeEpoch)
        val measured = clock.position(800, 600, 1_200_000_000, 1_250_000_000, true)
        assertEquals(650L, measured.frames)
        assertEquals("audio_timestamp", measured.basis)
    }

    @Test fun aRetainedAnchorCannotAdvanceBeyondTheHeadOrKeepAStarvedTrackAnimating() {
        val clock = VoicePlaybackClock(1_000)
        clock.position(200, 100, 1_000_000_000, 1_050_000_000, true)
        assertEquals(200L, clock.position(200, null, null, 1_100_000_000, true).frames)
        val starved = clock.position(200, null, null, 1_201_000_000, true)
        assertEquals(200L, starved.frames)
        assertFalse(starved.presenting)
        assertFalse(VoicePlaybackClock.captionsMayConsume(starved, 200, false))
    }

    @Test fun aRouteWithoutTimestampsStillUsesThePlaybackHead() {
        val clock = VoicePlaybackClock(1_000)
        val first = clock.position(100, null, null, 1_000_000_000, true)
        assertEquals(100L, first.frames)
        assertEquals("playback_head", first.basis)
        assertTrue(first.presenting)
        assertEquals(120L, clock.position(120, null, null, 1_020_000_000, true).frames)
    }
}
