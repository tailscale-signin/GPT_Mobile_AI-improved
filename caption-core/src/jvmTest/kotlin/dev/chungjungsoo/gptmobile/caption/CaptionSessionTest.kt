package dev.chungjungsoo.gptmobile.caption

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionSessionTest {
    private val identity = CaptionIdentity("play-1", "pcm-1")

    private fun session(text: String = "one two three", frames: Long = 30_000): CaptionSession = CaptionSession(identity, 1_000).also {
        assertTrue(it.updateSource(identity, 0, text))
        assertTrue(it.finalizedThrough(identity, frames))
    }

    private fun cue(id: String, start: Int, end: Int, onset: Long, finish: Long, provenance: CaptionProvenance = CaptionProvenance.ACOUSTIC_ALIGNMENT): CaptionCue =
        CaptionCue(id, 0, start, end, onset, finish, provenance)

    private fun observe(frame: Long, nanos: Long = frame * 1_000_000 + 1, quality: CaptionClockQuality = CaptionClockQuality.TIMESTAMP_LOCKED, epoch: Long = 0): CaptionClockSnapshot =
        CaptionClockSnapshot(identity, frame, 30_000, nanos, true, quality, clockEpoch = epoch)

    @Test fun thirtySecondsGeneratedInstantlyDoesNotAdvanceThirtySecondsOfWords() {
        val session = session()
        session.offer(identity, listOf(cue("one", 0, 3, 0, 10_000), cue("two", 4, 7, 10_000, 20_000), cue("three", 8, 13, 20_000, 30_000)), 30_000, 30_000)
        assertNull(session.snapshot.wordRange)
        assertEquals(0..2, session.present(observe(1)).wordRange)
        assertEquals(0..2, session.present(observe(9_999)).wordRange)
        assertEquals(4..6, session.present(observe(10_000)).wordRange)
        assertEquals(8..12, session.present(observe(29_999)).wordRange)
    }

    @Test fun twiceAsFastSdkEstimatesNeverBecomeWordHighlights() {
        val session = session()
        val result = session.offer(identity, listOf(cue("one", 0, 3, 0, 100, CaptionProvenance.SDK_ESTIMATE), cue("two", 4, 7, 100, 200, CaptionProvenance.SDK_ESTIMATE)), 30_000, 30_000)
        assertEquals(2, result.rejected)
        assertEquals(CaptionPrecision.TEXT_ONLY, session.present(observe(150)).precision)
        assertNull(session.snapshot.wordRange)
        assertEquals(2L, session.snapshot.diagnostics.rejectedEstimates)
    }

    @Test fun unqualifiedDurationMetadataCannotAcquireAcousticProvenance() {
        val session = session()
        session.offer(identity, listOf(cue("one", 0, 3, 0, 100, CaptionProvenance.MODEL_DURATION)), 100, 100)
        assertNull(session.present(observe(50)).wordRange)
        assertEquals(0L, session.snapshot.diagnostics.acceptedWords)
    }

    @Test fun lateCompletedWordsBecomeReplayMetadataWithoutLiveCatchUp() {
        val session = session()
        session.present(observe(1_500))
        val result = session.offer(identity, listOf(cue("one", 0, 3, 100, 300), cue("two", 4, 7, 400, 900)), 2_000, 2_000)
        assertEquals(2, result.late)
        assertNull(session.present(observe(1_501)).wordRange)
        assertEquals(listOf("one", "two"), session.replayCues().map { it.id })
        assertEquals(0L, session.snapshot.diagnostics.preOnsetWords)
    }

    @Test fun lateActiveWordReacquiresOnceWithoutAnimatingEarlierWords() {
        val session = session()
        session.present(observe(1_200))
        session.offer(identity, listOf(cue("one", 0, 3, 100, 300), cue("two", 4, 7, 400, 900), cue("three", 8, 13, 1_000, 1_600)), 2_000, 2_000)
        val reacquired = session.present(observe(1_250))
        assertEquals(8..12, reacquired.wordRange)
        assertTrue(reacquired.lateReacquisition)
        assertFalse(session.present(observe(1_260)).lateReacquisition)
        assertEquals(0L, session.snapshot.diagnostics.preOnsetWords)
    }

    @Test fun uiStallSelectsCurrentWordDirectlyAndCountsSkippedWordsOnce() {
        val session = session()
        session.offer(identity, listOf(cue("one", 0, 3, 100, 300), cue("two", 4, 7, 400, 900), cue("three", 8, 13, 1_000, 1_600)), 2_000, 2_000)
        session.present(observe(110))
        assertEquals(8..12, session.present(observe(1_250)).wordRange)
        assertEquals(1L, session.snapshot.diagnostics.skippedHistoricalWords)
        session.present(observe(1_300))
        assertEquals(1L, session.snapshot.diagnostics.skippedHistoricalWords)
    }

    @Test fun newTextAndFinalizedPcmCannotRescaleAnExistingCue() {
        val session = session("one")
        session.offer(identity, listOf(cue("one", 0, 3, 100, 300)), 300, 300)
        assertTrue(session.updateSource(identity, 0, "one two three four five"))
        assertTrue(session.finalizedThrough(identity, 100_000))
        val snapshot = session.present(observe(150))
        assertEquals(100L, snapshot.wordStartFrame)
        assertEquals(300L, snapshot.wordEndFrameExclusive)
        assertEquals(0..2, snapshot.wordRange)
    }

    @Test fun appendStableSourceRejectsRewritesAndOldRevisionOverreach() {
        val session = session("one")
        assertFalse(session.updateSource(identity, 0, "two"))
        assertTrue(session.updateSource(identity, 0, "one two", revision = 1))
        val result = session.offer(identity, listOf(cue("two", 4, 7, 400, 900)), 1_000, 1_000)
        assertEquals(1, result.rejected)
        assertEquals(1, session.offer(identity, listOf(cue("two", 4, 7, 400, 900).copy(sourceRevision = 1)), 1_000, 1_000).accepted)
    }

    @Test fun pausedSessionHoldsWordWithoutConsumingElapsedTime() {
        val session = session()
        session.offer(identity, listOf(cue("one", 0, 3, 100, 300), cue("two", 4, 7, 400, 900)), 1_000, 1_000)
        session.present(observe(150))
        val paused = observe(150, 50_000_000_000).copy(playing = false, quality = CaptionClockQuality.STALLED, transport = CaptionTransport.PAUSED, clockEpoch = 1)
        assertEquals(0..2, session.present(paused).wordRange)
        assertTrue(session.snapshot.heldLastWord)
        val resumed = observe(450, 50_100_000_000, epoch = 2)
        assertEquals(4..6, session.present(resumed).wordRange)
    }

    @Test fun missingClockQualityWithdrawsPreciseWordInsteadOfFollowingHead() {
        val session = session()
        session.offer(identity, listOf(cue("one", 0, 3, 100, 300), cue("two", 4, 7, 400, 900)), 1_000, 1_000)
        session.present(observe(150))
        val missing = session.present(observe(850, quality = CaptionClockQuality.HEAD_APPROXIMATE))
        assertEquals(CaptionPrecision.REACQUIRING, missing.precision)
        assertNull(missing.wordRange)
        assertNull(missing.completedWordRange)
        assertEquals(4..6, session.present(observe(500, 900_000_000, epoch = 1)).wordRange)
    }

    @Test fun excessiveClockUncertaintyCannotAdvanceAWord() {
        val session = session()
        session.offer(identity, listOf(cue("one", 0, 3, 100, 300)), 500, 500)
        assertEquals(CaptionPrecision.REACQUIRING, session.present(observe(150).copy(uncertaintyFrames = 80)).precision)
    }

    @Test fun uncertainFutureOnsetIsNotCountedAsPreOnsetCoverage() {
        val session = session()
        session.present(observe(100).copy(uncertaintyFrames = 40))
        session.offer(identity, listOf(cue("one", 0, 3, 120, 300)), 500, 500)
        assertEquals(0L, session.snapshot.diagnostics.preOnsetWords)
        assertEquals(1L, session.snapshot.diagnostics.lateAlignmentWords)
    }

    @Test fun committedWordConflictWithdrawsPrecisionWithoutMovingItsOnset() {
        val session = session()
        val initial = cue("one", 0, 3, 100, 300)
        session.offer(identity, listOf(initial), 500, 500)
        session.present(observe(150))
        val result = session.offer(identity, listOf(initial.copy(startFrame = 200, endFrameExclusive = 400, revision = 1)), 500, 500)
        assertEquals(1, result.conflicts)
        assertNull(session.present(observe(250)).wordRange)
        assertTrue(session.replayCues().isEmpty())
    }

    @Test fun candidateDoesNotDisplayUntilItsStableBoundaryIsObserved() {
        val session = session()
        assertEquals(1, session.offer(identity, listOf(cue("one", 0, 3, 100, 300)), 500, 200).pending)
        assertNull(session.present(observe(120)).wordRange)
        assertEquals(1, session.offer(identity, emptyList(), 500, 300).accepted)
        assertEquals(0..2, session.present(observe(150)).wordRange)
    }

    @Test fun knownPhraseFallbackHasItsOwnPrecision() {
        val session = session()
        session.offer(identity, listOf(cue("phrase", 0, 13, 100, 2_000, CaptionProvenance.PHRASE)), 2_000, 2_000)
        val snapshot = session.present(observe(900))
        assertEquals(CaptionPrecision.PHRASE_ONLY, snapshot.precision)
        assertEquals(0..12, snapshot.phraseRange)
        assertNull(snapshot.wordRange)
    }

    @Test fun unknownPhraseAndFutureSourceCannotMoveStaticTranscriptCursor() {
        val session = session("first source")
        assertTrue(session.updateSource(identity, 1, "future source"))
        val snapshot = session.present(observe(900))
        assertEquals(0, snapshot.segment)
        assertEquals("first source", snapshot.text)
        assertEquals(CaptionPrecision.TEXT_ONLY, snapshot.precision)
    }

    @Test fun exactPhraseMayExtendOnlyItsTail() {
        val session = session()
        val phrase = cue("phrase", 0, 13, 100, 1_000, CaptionProvenance.PHRASE)
        session.offer(identity, listOf(phrase), 2_000, 2_000)
        assertEquals(1, session.offer(identity, listOf(phrase.copy(endFrameExclusive = 2_000, revision = 1)), 2_000, 2_000).accepted)
        assertEquals(CaptionPrecision.PHRASE_ONLY, session.present(observe(1_500)).precision)
        assertEquals(1, session.offer(identity, listOf(phrase.copy(startFrame = 200, endFrameExclusive = 3_000, revision = 2)), 3_000, 3_000).rejected)
    }

    @Test fun lastWordRemainsHighlightedAcrossKnownNaturalGap() {
        val session = session("one two")
        session.offer(identity, listOf(cue("one", 0, 3, 100, 300), cue("two", 4, 7, 900, 1_200)), 2_000, 2_000)
        session.present(observe(150))
        val gap = session.present(observe(700))
        assertEquals(0..2, gap.wordRange)
        assertEquals(0..2, gap.completedWordRange)
        assertTrue(gap.heldLastWord)
        assertEquals(4..6, session.present(observe(900)).wordRange)
    }

    @Test fun missingWordsInBetweenKnownWordsDoNotPretendToBeSilence() {
        val session = session()
        session.offer(identity, listOf(cue("one", 0, 3, 100, 300), cue("three", 8, 13, 900, 1_200)), 2_000, 2_000)
        session.present(observe(150))
        assertNull(session.present(observe(700)).wordRange)
        assertEquals(CaptionPrecision.TEXT_ONLY, session.snapshot.precision)
    }

    @Test fun oneHundredReplaySessionsRejectEveryPreviousPlaybackEvent() {
        var previous = identity
        repeat(100) { index ->
            val next = CaptionIdentity("play-${index + 2}", "same-pcm")
            val session = CaptionSession(next, 1_000)
            assertFalse(session.updateSource(previous, 0, "stale"))
            assertTrue(session.updateSource(next, 0, "one"))
            session.finalizedThrough(next, 1_000)
            session.offer(next, listOf(cue("one", 0, 3, 100, 300)), 1_000, 1_000)
            assertEquals(0..2, session.present(CaptionClockSnapshot(next, 150, 1_000, 150_000_000, true, CaptionClockQuality.TIMESTAMP_LOCKED)).wordRange)
            session.cancel(next)
            assertFalse(session.updateSource(next, 0, "one two"))
            assertEquals(CaptionTransport.CANCELLED, session.present(CaptionClockSnapshot(previous, 500, 1_000, 500_000_000, true, CaptionClockQuality.TIMESTAMP_LOCKED)).transport)
            previous = next
        }
    }

    @Test fun generationEndDoesNotCompletePlayback() {
        val session = session("one", frames = 1_000)
        session.offer(identity, listOf(cue("one", 0, 3, 100, 900)), 1_000, 1_000)
        session.finishInput(identity, 1_000)
        val midway = observe(500).copy(acceptedFrame = 1_000)
        assertEquals(CaptionTransport.PLAYING, session.present(midway).transport)
        assertEquals(CaptionTransport.PLAYING, session.present(midway.copy(presentedFrame = 800, observedAtNanos = 800_000_000, terminal = true)).transport)
        val terminal = session.present(midway.copy(presentedFrame = 1_000, observedAtNanos = 1_000_000_000, terminal = true))
        assertEquals(CaptionTransport.FINISHED, terminal.transport)
        assertNull(terminal.wordRange)
        assertEquals(0..2, terminal.completedWordRange)
    }

    @Test fun partialWritesCannotPresentUnacceptedAudio() {
        val session = session()
        session.offer(identity, listOf(cue("two", 4, 7, 400, 900)), 1_000, 1_000)
        val invalid = observe(500).copy(acceptedFrame = 300)
        assertEquals(CaptionClockQuality.INVALID, session.present(invalid).clockQuality)
        assertNull(session.snapshot.wordRange)
    }

    @Test fun splitSurrogateDisplaySpansAreRejected() {
        val session = session("A😀 word")
        assertEquals(1, session.offer(identity, listOf(cue("invalid", 1, 2, 100, 300)), 1_000, 1_000).rejected)
        assertEquals(1, session.offer(identity, listOf(cue("word", 4, 8, 400, 900)), 1_000, 1_000).accepted)
    }

    @Test fun replayDoesNotCountDuplicateCompletedAlignmentTwice() {
        val session = session()
        session.present(observe(1_000))
        val past = cue("one", 0, 3, 100, 300)
        session.offer(identity, listOf(past), 1_000, 1_000)
        session.offer(identity, listOf(past), 1_000, 1_000)
        assertEquals(1L, session.snapshot.diagnostics.expiredAlignmentWords)
        assertEquals(1, session.replayCues().size)
    }

    @Test fun delayedObservationCannotWithdrawTheCurrentPlaybackHighlight() {
        val session = session()
        session.offer(identity, listOf(cue("one", 0, 3, 100, 900)), 1_000, 1_000)
        val current = session.present(observe(500, epoch = 2))
        val delayed = session.present(observe(250, epoch = 1))
        assertEquals(current.wordRange, delayed.wordRange)
        assertEquals(current.presentedFrame, delayed.presentedFrame)
        assertEquals(current.clockEpoch, delayed.clockEpoch)
        assertEquals(1L, delayed.diagnostics.rejectedTiming)
    }

    @Test fun wordThatExpiresBeforeItsFirstDisplayCannotFlashAsLateReacquisition() {
        val session = session("one")
        session.present(observe(150))
        session.offer(identity, listOf(cue("one", 0, 3, 100, 300)), 1_000, 1_000)
        val afterUiStall = session.present(observe(800))
        assertNull(afterUiStall.wordRange)
        assertFalse(afterUiStall.lateReacquisition)
        assertEquals(1, session.replayCues().size)
    }

    @Test fun finishedPlaybackCanReceiveCacheMetadataButCannotRestartItsHighlight() {
        val session = session("one", frames = 1_000)
        session.finishInput(identity, 1_000)
        val finished = session.present(observe(1_000).copy(acceptedFrame = 1_000, terminal = true))
        assertEquals(CaptionTransport.FINISHED, finished.transport)
        assertEquals(1, session.offer(identity, listOf(cue("one", 0, 3, 100, 300)), 1_000, 1_000).late)
        assertEquals(1, session.replayCues().size)
        val resumed = session.present(observe(150, nanos = 2_000_000_000, epoch = 1).copy(acceptedFrame = 1_000))
        assertEquals(CaptionTransport.FINISHED, resumed.transport)
        assertNull(resumed.wordRange)
    }

    @Test fun cachedCommittedCueConflictCannotRewriteReplayTiming() {
        val session = session()
        session.present(observe(1_000))
        val past = cue("one", 0, 3, 100, 300)
        session.offer(identity, listOf(past), 1_000, 1_000)
        val changed = past.copy(startFrame = 500, endFrameExclusive = 900, revision = 1)
        assertEquals(1, session.offer(identity, listOf(changed), 1_000, 1_000).conflicts)
        assertTrue(session.replayCues().isEmpty())
    }

    @Test fun expandedSpokenWordsHoldTheirSharedVisualTokenAcrossTheKnownGap() {
        val session = session("2026")
        val first = cue("spoken-bytes-0-6", 0, 4, 100, 300)
        val next = cue("spoken-bytes-7-13", 0, 4, 600, 900)
        assertEquals(2, session.offer(identity, listOf(first, next), 1_000, 1_000).accepted)
        assertEquals(first.id, session.present(observe(150)).cueId)
        val gap = session.present(observe(450))
        assertEquals(0..3, gap.wordRange)
        assertTrue(gap.heldLastWord)
        val second = session.present(observe(700))
        assertEquals(next.id, second.cueId)
        assertEquals(0..3, second.wordRange)
        assertFalse(second.heldLastWord)
    }
}
