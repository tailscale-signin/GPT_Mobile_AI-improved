package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionClockQuality
import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import dev.chungjungsoo.gptmobile.caption.CaptionTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketCaptionSyncTest {
    @Test fun malformedSdkHintsCannotAbortValidPcmAndOriginalHintHandoffRemainsAvailable() {
        val hints = listOf(
            VoiceWordCue(-1, 3, 0, 800),
            VoiceWordCue(0, 3, 0, 900_000),
            VoiceWordCue(0, 3, 0, 800, revision = 7)
        )
        for (hint in hints) {
            var originalHandoff: VoiceWordCue? = null
            val pcm = FloatArray(1_000) { .1f }
            val original = VoicePcmChunk(pcm, wordCues = listOf(hint), onTimelineAccepted = { originalHandoff = hint })
            val playback = original.forPocketCaptionPlayback()
            assertSame(original.samples, playback.samples)
            assertSame(original.onTimelineAccepted, playback.onTimelineAccepted)
            assertTrue(playback.wordCues.isEmpty())
            val stream = VoiceStreamFrames("one")
            assertTrue(stream.accept(playback).isEmpty())
            stream.finish()
            assertEquals(1_000L, stream.frames)
            original.onTimelineAccepted!!.invoke()
            assertEquals(hint, originalHandoff)
        }
        val invalidPcm = VoicePcmChunk(floatArrayOf(Float.NaN), wordCues = hints).forPocketCaptionPlayback()
        assertThrows(IllegalArgumentException::class.java) { VoiceStreamFrames("one").accept(invalidPcm) }
    }

    @Test fun sdkSpanAcrossIncrementalSegmentsDoesNotEnterStrictPlaybackSourceProjection() {
        val reply = VoiceReplyStreamText()
        reply.append(0, "one", VoiceStreamingPhrase("one", listOf(0..0, 1..1, 2..2)))
        reply.append(1, "two", VoiceStreamingPhrase("two", listOf(0..0, 1..1, 2..2)))
        val original = VoicePcmChunk(FloatArray(1_000) { .1f }, wordCues = listOf(VoiceWordCue(1, 5, 0, 800)))
        val strict = VoiceStreamFrames.incremental(reply.projection)
        assertThrows(IllegalStateException::class.java) { reply.captions(strict.accept(original)) }
        val independent = VoiceStreamFrames.incremental(reply.projection)
        assertTrue(reply.captions(independent.accept(original.forPocketCaptionPlayback())).isEmpty())
        independent.finish()
        assertEquals(1_000L, independent.frames)
    }

    private val text = "one two three"
    private fun position(frame: Long, epoch: Long = 0, quality: CaptionClockQuality = CaptionClockQuality.TIMESTAMP_LOCKED) =
        VoicePlaybackPosition(frame, "audio_timestamp", true, frame, quality, 0, epoch, true)

    private fun cue(start: Long, end: Long, range: IntRange, byte: Int = range.first) =
        VoicePcmCue(start, 0, text, range, end, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, byte, byte + range.count())

    private fun plugin(id: String = "playback"): PocketCaptionSync = PocketCaptionSync(id).also {
        it.append(0, text, 0, emptyList(), 24_000)
    }

    @Test fun compressedSdkEstimatesNeverAuthorizeWordHighlight() {
        val sync = PocketCaptionSync("compressed")
        sync.append(0, text, 0, listOf(VoiceStreamCue(0..2, 1_000, 2_000, VoiceWordCueProvenance.ESTIMATED)), 24_000)
        for (frame in listOf(1_500L, 3_000, 6_000, 18_000)) {
            val snapshot = sync.present(position(frame), 24_000, frame, 0, CaptionTransport.PLAYING, false)
            assertNotEquals(CaptionPrecision.WORD_ALIGNED, snapshot.precision)
            assertNull(snapshot.wordRange)
        }
        assertEquals(1, sync.diagnostics().rejectedEstimates)
    }

    @Test fun realAcousticCuesUsePresentedAudioAndKeepLastWordThroughSilence() {
        val sync = plugin()
        sync.align(0, listOf(cue(2_000, 5_000, 0..2), cue(9_000, 12_000, 4..6)), false)
        assertEquals(0..2, sync.present(position(3_000), 24_000, 1, 0, CaptionTransport.PLAYING, false).wordRange)
        val held = sync.present(position(7_000), 24_000, 2, 0, CaptionTransport.PLAYING, false)
        assertTrue(held.heldLastWord)
        assertEquals(0..2, held.wordRange)
        assertEquals(4..6, sync.present(position(10_000), 24_000, 3, 0, CaptionTransport.PLAYING, false).wordRange)
    }

    @Test fun queuedAudioCannotMoveBeyondSuccessfullyWrittenFrames() {
        val sync = plugin()
        sync.align(0, listOf(cue(8_000, 12_000, 4..6)), false)
        val snapshot = sync.present(position(20_000), 3_000, 1, 0, CaptionTransport.PLAYING, false)
        assertEquals(3_000L, snapshot.presentedFrame)
        assertNull(snapshot.wordRange)
    }

    @Test fun spokenExpansionKeepsSeparateAcousticWordsWhenTheirVisibleSourceRangeIsShared() {
        val sync = plugin()
        sync.align(0, listOf(cue(1_000, 3_000, 0..2, byte = 0), cue(4_000, 7_000, 0..2, byte = 4)), false)
        assertEquals(2L, sync.diagnostics().acceptedWords)
        val first = sync.present(position(2_000), 24_000, 1, 0, CaptionTransport.PLAYING, false)
        val second = sync.present(position(5_000), 24_000, 2, 0, CaptionTransport.PLAYING, false)
        assertEquals(first.wordRange, second.wordRange)
        assertNotEquals(first.cueId, second.cueId)
        assertFalse(second.heldLastWord)
        assertEquals(4_000L, second.wordStartFrame)
    }

    @Test fun lateActiveCueIsAcquiredOnceAndExpiredWordsNeverCatchUp() {
        val sync = plugin()
        sync.present(position(10_000), 24_000, 1, 0, CaptionTransport.PLAYING, false)
        sync.align(0, listOf(cue(1_000, 4_000, 0..2), cue(8_000, 12_000, 4..6)), false)
        val current = sync.present(position(10_500), 24_000, 2, 0, CaptionTransport.PLAYING, false)
        assertEquals(4..6, current.wordRange)
        assertTrue(current.lateReacquisition)
        assertEquals(1, sync.diagnostics().expiredAlignmentWords)
        assertFalse(sync.present(position(11_000), 24_000, 3, 0, CaptionTransport.PLAYING, false).lateReacquisition)
    }

    @Test fun clockRecoveryMayCorrectCaptionWithoutReplayingMissedWords() {
        val sync = plugin()
        sync.align(0, listOf(cue(2_000, 6_000, 0..2), cue(8_000, 12_000, 4..6)), false)
        sync.present(position(10_000), 24_000, 1, 0, CaptionTransport.PLAYING, false)
        val coarse = sync.present(position(10_000, 1, CaptionClockQuality.HEAD_APPROXIMATE), 24_000, 2, 0, CaptionTransport.PLAYING, false)
        assertNotEquals(CaptionPrecision.WORD_ALIGNED, coarse.precision)
        val recovered = sync.present(position(4_000, 2), 24_000, 3, 0, CaptionTransport.PLAYING, false)
        assertEquals(0..2, recovered.wordRange)
        assertEquals(2L, recovered.clockEpoch)
    }

    @Test fun pauseDoesNotAdvanceAndResumeDoesNotCompressWords() {
        val sync = plugin()
        sync.align(0, listOf(cue(2_000, 6_000, 0..2), cue(8_000, 12_000, 4..6)), false)
        sync.present(position(4_000), 24_000, 1, 0, CaptionTransport.PLAYING, false)
        val paused = sync.present(position(4_000).copy(captionPresenting = false), 24_000, 5_000_000_000, 0, CaptionTransport.PAUSED, false)
        assertEquals(0..2, paused.wordRange)
        assertTrue(paused.heldLastWord)
        assertEquals(0..2, sync.present(position(4_100), 24_000, 5_000_000_001, 0, CaptionTransport.PLAYING, false).wordRange)
    }

    @Test fun hundredReplaysHaveFreshPlaybackIdentityAndNoInheritedFrame() {
        repeat(100) { index ->
            val sync = plugin("replay-$index")
            sync.align(0, listOf(cue(2_000, 5_000, 0..2)), true)
            val snapshot = sync.present(position(3_000), 24_000, 1, 0, CaptionTransport.PLAYING, false)
            assertEquals("replay-$index", snapshot.identity.playbackId)
            assertEquals(0..2, snapshot.wordRange)
            sync.cancel()
            assertNull(sync.align(0, listOf(cue(8_000, 12_000, 4..6)), false))
            assertEquals(CaptionTransport.CANCELLED, sync.snapshot().transport)
        }
    }

    @Test fun finalSourceWaitsForExplicitOutputDrainBeforeCompletion() {
        val sync = plugin()
        sync.align(0, listOf(cue(2_000, 5_000, 0..2)), false)
        sync.present(position(3_000), 24_000, 1, 0, CaptionTransport.PLAYING, false)
        sync.finishInput()
        assertNotEquals(CaptionTransport.FINISHED, sync.present(position(4_000), 24_000, 2, 0, CaptionTransport.DRAINING, false).transport)
        val completed = sync.present(position(24_000).copy(captionFrames = 4_000, quality = CaptionClockQuality.HEAD_APPROXIMATE), 24_000, 3, 0, CaptionTransport.DRAINING, true)
        assertEquals(CaptionTransport.FINISHED, completed.transport)
        assertTrue(completed.voiceTiming(24_000, 24_000)!!.second.captionSyncCompleted)
        assertEquals(CaptionPrecision.TEXT_ONLY, completed.precision)
    }

    @Test fun positiveCalibrationChangeCreatesNewPresentationEpochWithoutAcceleration() {
        val sync = plugin()
        val first = sync.present(position(6_000), 24_000, 1, 0, CaptionTransport.PLAYING, false)
        val delayed = sync.present(position(6_200), 24_000, 2, 0, CaptionTransport.PLAYING, false, offsetMs = 100)
        assertEquals(first.clockEpoch + 1, delayed.clockEpoch)
        assertEquals(3_800L, delayed.presentedFrame)
        val ahead = sync.present(position(6_300), 24_000, 3, 0, CaptionTransport.PLAYING, false, offsetMs = -100)
        assertEquals(6_300L, ahead.presentedFrame)
    }

    @Test fun phraseOwnershipIsExplicitAndNeverReportedAsAnAlignedWord() {
        val sync = PocketCaptionSync("phrase")
        sync.append(0, text, 0, listOf(VoiceStreamCue(0..12, 0, 24_000, VoiceWordCueProvenance.SYNTHESIS_SEGMENT)), 24_000)
        val snapshot = sync.present(position(3_000), 24_000, 1, 0, CaptionTransport.PLAYING, false)
        assertEquals(CaptionPrecision.PHRASE_ONLY, snapshot.precision)
        val timing = snapshot.voiceTiming(24_000, 24_000)!!.second
        assertEquals(0..12, timing.captionSyncPhraseRange)
        assertFalse(timing.allowsWordHighlight())
    }

    @Test fun calibratedFinalTailKeepsLastWordsAtNormalRateAfterTrustedFinalAudio() {
        val sync = plugin()
        sync.align(0, listOf(cue(21_000, 23_000, 8..12)), false)
        sync.finishInput()
        val start = sync.present(position(24_000), 24_000, 1_000_000_000, 0, CaptionTransport.DRAINING, false, offsetMs = 200)
        assertEquals(19_200L, start.presentedFrame)
        val stalled = position(24_000, quality = CaptionClockQuality.STALLED).copy(captionPresenting = false)
        val tail = sync.present(stalled, 24_000, 1_100_000_000, 0, CaptionTransport.DRAINING, false, offsetMs = 200)
        assertEquals(21_600L, tail.presentedFrame)
        assertEquals(8..12, tail.wordRange)
        assertFalse(tail.heldLastWord)
        val done = sync.present(stalled, 24_000, 1_200_000_000, 0, CaptionTransport.DRAINING, true, offsetMs = 200)
        assertEquals(CaptionTransport.FINISHED, done.transport)
        assertEquals(8..12, done.completedWordRange)
    }

    @Test fun approximateFinalHeadCannotCreateCalibratedWordEvidence() {
        val sync = plugin()
        sync.align(0, listOf(cue(21_000, 23_000, 8..12)), false)
        sync.finishInput()
        val approximate = position(24_000, quality = CaptionClockQuality.HEAD_APPROXIMATE)
        sync.present(approximate, 24_000, 1_000_000_000, 0, CaptionTransport.DRAINING, false, offsetMs = 200)
        val later = sync.present(approximate, 24_000, 1_100_000_000, 0, CaptionTransport.DRAINING, false, offsetMs = 200)
        assertNull(later.wordRange)
        assertEquals(19_200L, later.presentedFrame)
    }
}
