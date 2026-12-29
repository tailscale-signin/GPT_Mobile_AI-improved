package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionClockQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackClockTest {
    @Test fun speedChangesReacquireTimestampAndUseSourceFramesForTheNewMultiplier() {
        val clock = VoicePlaybackClock(24_000)
        val normal = clock.position(4_800, 1_200, 1_000_000_000, 1_050_000_000, true)
        assertEquals(2_400L, normal.captionFrames)
        val quick = clock.position(9_600, 3_600, 1_100_000_000, 1_150_000_000, true, speed = 1.5f)
        assertTrue(quick.clockEpoch > normal.clockEpoch)
        assertEquals(5_400L, quick.captionFrames)
        val interpolated = clock.position(12_000, null, null, 1_200_000_000, true, speed = 1.5f)
        assertEquals(7_200L, interpolated.captionFrames)
        val paused = clock.position(13_200, null, null, 4_000_000_000, false, speed = 1.5f)
        assertEquals(interpolated.captionFrames, paused.captionFrames)
        assertFalse(paused.presenting)
        val slow = clock.position(18_000, 7_200, 5_000_000_000, 5_100_000_000, true, speed = .75f)
        assertEquals(9_000L, slow.captionFrames)
        assertEquals(9_000L, slow.frames)
    }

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

    @Test fun expiredTimestampCannotPromoteConsumedAudioToPreciseCaptionTime() {
        val clock = VoicePlaybackClock(1_000)
        clock.position(500, 100, 1_000_000_000, 1_050_000_000, true)
        val lastTrusted = clock.position(15_500, null, null, 16_000_000_000, true)
        val expired = clock.position(15_500, null, null, 16_001_000_000, true)
        assertEquals(15_500L, expired.frames)
        assertEquals(lastTrusted.captionFrames, expired.captionFrames)
        assertEquals(15_100L, expired.captionFrames)
        assertEquals(CaptionClockQuality.HEAD_APPROXIMATE, expired.quality)
        assertEquals(Long.MAX_VALUE, expired.uncertaintyFrames)
        assertFalse(expired.captionPresenting)
    }

    @Test fun approximateHeadReacquiresAtCorrectedCaptionPositionInANewEpoch() {
        val clock = VoicePlaybackClock(1_000)
        val approximate = clock.position(500, null, null, 1_000_000_000, true)
        val acquiring = clock.position(550, 200, 1_050_000_000, 1_100_000_000, true)
        assertEquals(500L, acquiring.frames)
        assertEquals(250L, acquiring.captionFrames)
        assertTrue(acquiring.clockEpoch > approximate.clockEpoch)
        assertEquals(CaptionClockQuality.ACQUIRING, acquiring.quality)
        assertFalse(acquiring.captionPresenting)
        val locked = clock.position(600, 250, 1_100_000_000, 1_150_000_000, true)
        assertEquals(500L, locked.frames)
        assertEquals(300L, locked.captionFrames)
        assertEquals(acquiring.clockEpoch, locked.clockEpoch)
        assertEquals(CaptionClockQuality.TIMESTAMP_LOCKED, locked.quality)
        assertTrue(locked.captionPresenting)
    }

    @Test fun updatedTimestampCanCorrectAFormerlyTrustedLeadWithoutMovingTransportBackwards() {
        val clock = VoicePlaybackClock(1_000)
        val first = clock.position(800, 100, 1_000_000_000, 1_300_000_000, true)
        assertEquals(400L, first.captionFrames)
        val correction = clock.position(900, 150, 1_350_000_000, 1_350_000_000, true)
        assertEquals(400L, correction.frames)
        assertEquals(150L, correction.captionFrames)
        assertEquals(CaptionClockQuality.ACQUIRING, correction.quality)
        assertTrue(correction.clockEpoch > first.clockEpoch)
        val locked = clock.position(950, 200, 1_400_000_000, 1_400_000_000, true)
        assertEquals(200L, locked.captionFrames)
        assertEquals(CaptionClockQuality.TIMESTAMP_LOCKED, locked.quality)
        assertTrue(locked.captionPresenting)
    }

    @Test fun resumeCorrectionUsesANewEpochEvenAfterAPausedSnapshot() {
        val clock = VoicePlaybackClock(1_000)
        clock.position(800, 100, 1_000_000_000, 1_300_000_000, true)
        val paused = clock.position(900, null, null, 1_350_000_000, false)
        val resumed = clock.position(950, 150, 2_000_000_000, 2_000_000_000, true)
        assertEquals(400L, paused.captionFrames)
        assertEquals(150L, resumed.captionFrames)
        assertTrue(resumed.clockEpoch > paused.clockEpoch)
        assertEquals(CaptionClockQuality.ACQUIRING, resumed.quality)
    }

    @Test fun futureTimestampInterpolatesBackwardsFromItsAnchor() {
        val clock = VoicePlaybackClock(1_000)
        val position = clock.position(800, 500, 1_050_000_000, 1_000_000_000, true)
        assertEquals(450L, position.captionFrames)
        assertEquals(450L, position.frames)
        assertEquals(CaptionClockQuality.TIMESTAMP_LOCKED, position.quality)
    }

    @Test fun playbackHeadAndTimestampWrapShareOneExtendedFrameDomain() {
        val clock = VoicePlaybackClock(1_000)
        val wrap = 1L shl 32
        val before = clock.position(wrap - 10, wrap - 100, 1_000_000_000, 1_050_000_000, true)
        assertEquals(wrap - 50, before.captionFrames)
        val after = clock.position(wrap + 150, 20, 1_100_000_000, 1_150_000_000, true)
        assertEquals(wrap + 70, after.captionFrames)
        assertEquals(CaptionClockQuality.TIMESTAMP_LOCKED, after.quality)
        assertEquals(before.clockEpoch, after.clockEpoch)
    }

    @Test fun acceptedWriteWatermarkBoundsBothTimestampAndHeadFallback() {
        val clock = VoicePlaybackClock(1_000)
        val invalidTimestamp = clock.position(800, 700, 1_000_000_000, 1_000_000_000, true, acceptedFrames = 300)
        assertEquals(300L, invalidTimestamp.frames)
        assertEquals(300L, invalidTimestamp.captionFrames)
        assertEquals(CaptionClockQuality.HEAD_APPROXIMATE, invalidTimestamp.quality)
        val validTimestamp = clock.position(900, 250, 1_050_000_000, 1_150_000_000, true, acceptedFrames = 300)
        assertEquals(300L, validTimestamp.captionFrames)
        assertEquals(300L, validTimestamp.frames)
    }

    @Test fun starvedTrackDoesNotClaimPreciseProgressFromAPreservedAnchor() {
        val clock = VoicePlaybackClock(1_000)
        clock.position(200, 100, 1_000_000_000, 1_050_000_000, true)
        clock.position(200, null, null, 1_100_000_000, true)
        val starved = clock.position(200, null, null, 1_250_000_000, true)
        assertEquals(CaptionClockQuality.STALLED, starved.quality)
        assertEquals(200L, starved.captionFrames)
        assertFalse(starved.captionPresenting)
    }

    @Test fun timestampUncertaintyIncreasesWithExtrapolationAge() {
        val clock = VoicePlaybackClock(24_000)
        val initial = clock.position(10_000, 1_000, 1_000_000_000, 1_000_000_000, true)
        val retained = clock.position(300_000, null, null, 11_000_000_000, true)
        assertEquals(240L, initial.uncertaintyFrames)
        assertEquals(480L, retained.uncertaintyFrames)
        assertTrue(retained.uncertaintyFrames > initial.uncertaintyFrames)
    }

    @Test fun clockRegressionInvalidatesPrecisionWithoutOverwritingTheLastObservation() {
        val clock = VoicePlaybackClock(1_000)
        val first = clock.position(500, 100, 1_000_000_000, 1_050_000_000, true)
        val invalid = clock.position(600, 200, 1_000_000_000, 1_040_000_000, true)
        assertEquals(CaptionClockQuality.INVALID, invalid.quality)
        assertEquals(first.captionFrames, invalid.captionFrames)
        assertTrue(invalid.clockEpoch > first.clockEpoch)
        assertFalse(invalid.captionPresenting)
    }
}
