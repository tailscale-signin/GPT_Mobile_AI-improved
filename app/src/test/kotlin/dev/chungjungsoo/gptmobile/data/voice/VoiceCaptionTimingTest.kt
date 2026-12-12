package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCaptionTimingTest {
    @Test fun aMissedTimestampProbeCannotSkipAPlayingWordOrHighlightTheNextWordEarly() {
        val clock = VoicePlaybackClock(1_000)
        val captions = VoicePcmCaptions()
        val text = "one two"
        captions.appendStream(
            0,
            text,
            0,
            listOf(
                VoiceStreamCue(0..2, 100, 300, VoiceWordCueProvenance.FORCED_ALIGNMENT, startByte = 0, endByte = 3),
                VoiceStreamCue(4..6, 400, 600, VoiceWordCueProvenance.FORCED_ALIGNMENT, startByte = 4, endByte = 7)
            ),
            1_000
        )
        val first = clock.position(500, 100, 1_000_000_000, 1_050_000_000, true)
        captions.consumed(first.frames)
        assertEquals(0..2, captions.pocketPresentation(first.frames, alignmentExpected = true)?.cue?.range)
        val unavailable = clock.position(600, null, null, 1_100_000_000, true)
        captions.consumed(unavailable.frames)
        assertEquals(0..2, captions.pocketPresentation(unavailable.frames, alignmentExpected = true)?.cue?.range)
        val gap = clock.position(700, null, null, 1_250_000_000, true)
        captions.consumed(gap.frames)
        val completed = requireNotNull(captions.pocketPresentation(gap.frames, alignmentExpected = true)).cue
        assertTrue(completed.range.isEmpty())
        assertEquals(0..2, completed.completedWordRange)
        val second = clock.position(750, 400, 1_300_000_000, 1_350_000_000, true)
        captions.consumed(second.frames)
        assertEquals(4..6, captions.pocketPresentation(second.frames, alignmentExpected = true)?.cue?.range)
    }

    @Test fun pocketNegativeCalibrationCannotConsumeUnplayedCuesOrStarveItsFallback() {
        val captions = VoicePcmCaptions()
        val text = "one two"
        captions.appendStream(
            0,
            text,
            0,
            listOf(
                VoiceStreamCue(0..2, 100, 300, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3),
                VoiceStreamCue(4..6, 400, 600, VoiceWordCueProvenance.ESTIMATED, startByte = 4, endByte = 7)
            ),
            1_000
        )
        val ahead = VoicePlaybackClock.captionFrames(150, 1_000, -300, acceptedFrames = 1_000)
        assertEquals(450L, ahead)
        val safe = VoicePlaybackClock.captionFrames(150, 1_000, -300, acceptedFrames = 1_000, limitToPresented = true)
        assertEquals(150L, safe)
        captions.consumed(safe)
        assertEquals(0..2, captions.pocketPresentation(150, alignmentExpected = false)?.cue?.range)
        val next = VoicePlaybackClock.captionFrames(450, 1_000, -300, acceptedFrames = 1_000, limitToPresented = true)
        captions.consumed(next)
        assertEquals(4..6, captions.pocketPresentation(450, alignmentExpected = false)?.cue?.range)
        assertEquals(400L, VoicePlaybackClock.captionFrames(450, 1_000, 50, acceptedFrames = 1_000, limitToPresented = true))
        assertEquals(450L, VoicePlaybackClock.captionFrames(450, 1_000, 50, 50, 1_000, limitToPresented = true))
    }

    @Test fun stationaryFinalPollAndRouteChangeStillRefreshTheCaptionWithoutAudioWait() {
        assertFalse(VoicePlaybackClock.captionRefreshRequired(false, false, false, 100, 100))
        assertTrue(VoicePlaybackClock.captionRefreshRequired(false, false, false, 100, 100, terminal = true))
        assertTrue(VoicePlaybackClock.captionRefreshRequired(false, false, false, 100, 100, routeChanged = true))
        assertFalse(VoicePlaybackClock.captionRefreshRequired(false, true, true, 149, 100))
        assertTrue(VoicePlaybackClock.captionRefreshRequired(false, true, true, 150, 100))
    }

    @Test fun aNewerCallbackCannotHideARewoundRawDeviceObservation() {
        val timing = VoiceCaptionTiming("one", 100, 400, 200, 1_000, 100, true, routeEpoch = 2, rawPresentedFrame = 200)
        assertFalse(timing.copy(observedAtNanos = 110, presentedFrame = 220, rawPresentedFrame = 199).isCurrentAfter(timing))
        assertFalse(timing.copy(observedAtNanos = 110, presentedFrame = 220, routeEpoch = 1).isCurrentAfter(timing))
        assertTrue(timing.copy(observedAtNanos = 110, presentedFrame = 220, routeEpoch = 3, rawPresentedFrame = 220).isCurrentAfter(timing))
    }

    @Test fun interpolationStopsAtCurrentWordAndExpiresWithStalePlaybackObservations() {
        val timing = VoiceCaptionTiming("one", 100, 400, 150, 1_000, 1_000_000_000, true, bufferedEndFrame = 600)
        assertEquals(200L, timing.frameAt(1_050_000_000))
        assertEquals(250L, timing.frameAt(1_200_000_000))
        assertEquals(250L, timing.frameAt(2_000_000_000))
        assertEquals(400L, timing.copy(presentedFrame = 380).frameAt(2_000_000_000))
        assertEquals(180L, timing.copy(bufferedEndFrame = 180).frameAt(2_000_000_000))
        assertEquals(150, timing.copy(playing = false).frameAt(2_000_000_000))
        assertEquals(150, timing.frameAt(900_000_000))
    }

    @Test fun aPlayingButStarvedTrackCannotAdvanceCaptionsFromNewlyQueuedAudio() {
        val clock = VoicePlaybackClock(1_000)
        val first = clock.position(100, null, null, 1_000_000_000, true)
        assertTrue(first.presenting)
        assertTrue(VoicePlaybackClock.captionsMayConsume(first, 0, false))
        val held = clock.position(100, null, null, 1_050_000_000, true)
        assertTrue(held.presenting)
        assertFalse(VoicePlaybackClock.captionsMayConsume(held, 100, false))
        val stalled = clock.position(100, null, null, 1_101_000_000, true)
        assertFalse(stalled.presenting)
        assertFalse(VoicePlaybackClock.captionsMayConsume(stalled, 100, false))
        assertTrue(VoicePlaybackClock.captionsMayConsume(stalled, 100, true))
        val resumed = clock.position(101, null, null, 1_102_000_000, true)
        assertTrue(resumed.presenting)
        assertTrue(VoicePlaybackClock.captionsMayConsume(resumed, 100, false))
    }

    @Test fun cueRetainsExactWordDurationAndCannotRewindAcrossRouteCorrection() {
        val captions = VoicePcmCaptions()
        captions.append(0, "One two", listOf(0..2, 4..6), intArrayOf(100, 200, 220, 400), 500)
        val word = requireNotNull(captions.consumed(150))
        assertEquals(100, word.frame)
        assertEquals(200, word.endFrame)
        assertEquals(word, captions.active())
        assertNull(captions.consumed(120))
        assertEquals(word, captions.active())
        assertEquals(4..6, captions.consumed(240)?.range)
        assertNull(captions.consumed(150))
        assertEquals(4..6, captions.active()?.range)
        assertEquals(IntRange.EMPTY, captions.consumed(500)?.range)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidRemappedWordDurationCannotBeQueued() {
        VoicePcmCaptions().append(0, "bad", listOf(0..2), intArrayOf(2, 12), 10)
    }

    @Test fun newlyProducedWordCannotAdvanceDuringRefillEvenAtThePreviousCueBoundary() {
        val captions = VoicePcmCaptions()
        captions.append(0, "one", listOf(0..2), intArrayOf(0, 1_000), 1_000)
        captions.consumed(1_000)
        captions.append(1, "two", listOf(0..2), intArrayOf(0, 200), 300)
        assertNull(captions.consumed(1_150, advancing = false))
        assertEquals(IntRange.EMPTY, captions.active()?.range)
        assertEquals(1_000L, VoicePlaybackClock.captionFrames(1_000, 1_000, -150, acceptedFrames = 1_000))
        val resumed = captions.consumed(VoicePlaybackClock.captionFrames(1_001, 1_000, -150, acceptedFrames = 1_300), advancing = true)
        assertEquals(1, resumed?.segment)
        assertEquals(0..2, resumed?.range)
    }

    @Test fun presentedTailCanCompleteBeforeEnqueueAccountingCatchesUp() {
        val captions = VoicePcmCaptions()
        captions.append(0, "one", listOf(0..2), intArrayOf(0, 1_000), 1_000)
        assertEquals(0..2, captions.consumed(900)?.range)
        val caughtUp = VoicePlaybackClock.captionFrames(1_000, 1_000, 0, acceptedFrames = 900)
        assertEquals(1_000L, caughtUp)
        assertEquals(IntRange.EMPTY, captions.consumed(caughtUp)?.range)
        assertEquals(1_000L, VoicePlaybackClock.captionFrames(1_000, 1_000, -150, acceptedFrames = 900))
        assertEquals(950L, VoicePlaybackClock.captionFrames(1_000, 1_000, 50, acceptedFrames = 900))
    }

    @Test fun stationaryMetadataReconciliationNeverStartsAnUnpresentedWord() {
        val captions = VoicePcmCaptions()
        captions.append(0, "one", listOf(0..2), intArrayOf(0, 1_000), 1_000)
        captions.consumed(1_000)
        captions.append(1, "two", listOf(0..2), intArrayOf(0, 200), 300)
        assertNull(captions.reconcilePresented(1_000, 1_000))
        assertEquals(IntRange.EMPTY, captions.active()?.range)
        assertNull(captions.reconcilePresented(1_001, 1_000))
        assertNull(captions.reconcilePresented(1_001, 1_002))
        assertEquals(1, captions.consumed(1_001)?.segment)
    }

    @Test fun aResumedTrackWaitsForItsFirstNewPresentedFrameBeforeAdvancingAnAheadCaption() {
        val clock = VoicePlaybackClock(1_000)
        val captions = VoicePcmCaptions()
        captions.append(0, "one", listOf(0..2), intArrayOf(0, 1_000), 1_000)
        captions.consumed(clock.position(1_000, null, null, 0, true).frames)
        captions.append(1, "two", listOf(0..2), intArrayOf(0, 200), 300)
        // The focus loss and gain can both occur between clock polls.
        val primed = clock.position(1_000, null, null, 2_000_000, true, interrupted = true)
        assertFalse(primed.presenting)
        assertFalse(clock.hasPresentedSinceInterruption())
        val ahead = VoicePlaybackClock.captionFrames(primed.frames, 1_000, -150, acceptedFrames = 1_300)
        assertNull(captions.consumed(ahead, advancing = primed.presenting))
        assertFalse(clock.position(1_000, null, null, 5_000_000, true).presenting)
        val resumed = clock.position(1_001, null, null, 6_000_000, true)
        assertTrue(resumed.presenting)
        assertTrue(clock.hasPresentedSinceInterruption())
        assertEquals(1, captions.consumed(VoicePlaybackClock.captionFrames(resumed.frames, 1_000, -150), resumed.presenting)?.segment)
        clock.routeChanged()
        assertFalse(clock.position(1_001, null, null, 7_000_000, true).presenting)
        assertFalse(clock.hasPresentedSinceInterruption())
        assertTrue(clock.position(1_002, null, null, 8_000_000, true).presenting)
        assertTrue(clock.hasPresentedSinceInterruption())
    }

    @Test fun aSealedShortTailCanRestartAfterUnderrunAndCompleteOnPresentationTime() {
        val drain = VoicePlaybackDrain()
        val written = 1_040L
        var consumed = 1_000L
        var threshold = 100
        var releases = 0
        fun poll(presented: Long, nowMs: Long): Boolean {
            if (written - consumed >= threshold) consumed = written
            return drain.complete(written, consumed, presented, nowMs, 50) {
                threshold = 1
                releases++
            }
        }
        assertFalse(poll(1_000, 0))
        assertEquals(1_000L, consumed)
        assertFalse(poll(1_035, 5))
        assertEquals(written, consumed)
        assertNull(drain.startedAt)
        assertFalse(poll(written, 10))
        assertFalse(poll(written, 59))
        assertTrue(poll(written, 60))
        assertEquals(1, releases)
    }

    @Test fun aheadOffsetDoesNotConsumeAWordBeforeFirstPresentedFrame() {
        val captions = VoicePcmCaptions()
        captions.append(0, "one", listOf(0..2), intArrayOf(100, 300), 500)
        assertNull(captions.consumed(150, advancing = false))
        assertNull(captions.active())
        assertEquals(0..2, captions.consumed(151, advancing = true)?.range)
    }
}
