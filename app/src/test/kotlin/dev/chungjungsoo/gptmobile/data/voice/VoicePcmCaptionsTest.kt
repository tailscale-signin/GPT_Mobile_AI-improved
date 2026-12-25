package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePcmCaptionsTest {
    @Test fun pocketPhraseFallbackCanMovePastHeldEstimateWithoutRewindingAfterCompletion() {
        val captions = VoicePcmCaptions()
        val estimate = VoiceStreamCue(0..2, 100, 200, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3)
        captions.appendStream(0, "one", 0, listOf(estimate), 300)
        val phrase = VoiceStreamCue(0..8, 10, 190, VoiceWordCueProvenance.SYNTHESIS_SEGMENT, startByte = 0, endByte = 9)
        captions.appendStream(1, "two three", 300, listOf(phrase), 200)
        captions.consumed(220)
        val first = requireNotNull(captions.pocketPresentation(220, alignmentExpected = false))
        assertTrue(first.estimatedFallback)
        assertEquals(0..2, first.cue.completedWordRange)
        captions.consumed(320)
        val second = requireNotNull(captions.pocketPresentation(320, alignmentExpected = false))
        assertFalse(second.estimatedFallback)
        assertEquals(1, second.cue.segment)
        assertEquals(VoiceWordCueProvenance.SYNTHESIS_SEGMENT, second.cue.provenance)
        captions.consumed(490)
        assertEquals(second, captions.pocketPresentation(490, alignmentExpected = false))
        assertNull(captions.consumed(500, advancing = false))
        assertEquals(second, captions.pocketPresentation(500, alignmentExpected = false))
        captions.appendStream(2, "four", 500, listOf(estimate.copy(range = 0..3, endByte = 4)), 300)
        captions.consumed(650)
        val third = requireNotNull(captions.pocketPresentation(650, alignmentExpected = false))
        assertTrue(third.estimatedFallback)
        assertEquals(2, third.cue.segment)
        assertEquals(800L, captions.streamStart())
    }

    @Test fun pocketCompletedSdkFallbackRetractsWhenTheSameWordIsRevisedIntoFutureAudio() {
        val captions = VoicePcmCaptions()
        val estimate = VoiceStreamCue(0..2, 100, 200, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3)
        captions.appendStream(0, "one", 0, listOf(estimate), 1_000)
        captions.consumed(220)
        assertEquals(0..2, captions.pocketPresentation(220, alignmentExpected = false)?.cue?.completedWordRange)
        captions.appendStream(0, "one", 0, listOf(estimate.copy(startFrame = 400, endFrame = 600, revision = 1)), 0)
        assertNull(captions.consumed(220, advancing = false))
        captions.consumed(221)
        val withdrawn = requireNotNull(captions.pocketPresentation(221, alignmentExpected = false))
        assertTrue(withdrawn.estimatedFallback)
        assertTrue(withdrawn.cue.retractsWord)
        assertNull(withdrawn.cue.completedWordRange)
        captions.consumed(399)
        assertEquals(withdrawn, captions.pocketPresentation(399, alignmentExpected = false))
        captions.consumed(400)
        val corrected = requireNotNull(captions.pocketPresentation(400, alignmentExpected = false))
        assertEquals(0..2, corrected.cue.range)
        assertFalse(corrected.cue.retractsWord)
        captions.consumed(600)
        assertEquals(0..2, captions.pocketPresentation(600, alignmentExpected = false)?.cue?.completedWordRange)
        assertEquals(1_000L, captions.streamStart())
    }

    @Test fun pocketWithoutAlignmentUsesOnlyPresentedEstimateFrames() {
        val captions = VoicePcmCaptions()
        val text = "one two"
        val estimated = VoiceWordCueProvenance.ESTIMATED
        captions.appendStream(
            0,
            text,
            0,
            listOf(
                VoiceStreamCue(0..2, 100, 1_000, estimated, startByte = 0, endByte = 3),
                VoiceStreamCue(4..6, 1_200, 2_000, estimated, startByte = 4, endByte = 7)
            ),
            2_200
        )
        captions.consumed(150)
        assertNull(captions.pocketPresentation(99, alignmentExpected = false))
        val first = requireNotNull(captions.pocketPresentation(150, alignmentExpected = false))
        assertTrue(first.estimatedFallback)
        assertEquals(0..2, first.cue.range)
        assertNull(captions.consumed(1_500, advancing = false))
        assertEquals(first, captions.pocketPresentation(1_500, alignmentExpected = false))
        captions.consumed(1_500)
        assertEquals(4..6, captions.pocketPresentation(1_500, alignmentExpected = false)?.cue?.range)
        captions.consumed(2_000)
        assertEquals(4..6, captions.pocketPresentation(2_000, alignmentExpected = false)?.cue?.completedWordRange)
        assertEquals(2_200L, captions.streamStart())
        assertNull(VoicePcmCaptions().pocketPresentation(2_000, alignmentExpected = false))
    }

    @Test fun pocketAlignmentStarvationReleasesFallbackAfterAudioGraceAndReturnsToMeasuredWords() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        val text = "one two three"
        val estimated = VoiceWordCueProvenance.ESTIMATED
        val measured = VoiceWordCueProvenance.FORCED_ALIGNMENT
        captions.appendStream(
            0,
            text,
            0,
            listOf(
                VoiceStreamCue(0..2, 100, 1_000, estimated, startByte = 0, endByte = 3),
                VoiceStreamCue(4..6, 1_200, 12_000, estimated, startByte = 4, endByte = 7),
                VoiceStreamCue(8..12, 12_500, 22_000, estimated, startByte = 8, endByte = 13)
            ),
            24_000
        )
        requireNotNull(captions.replaceStreamObserved(0, 0, 3, listOf(VoicePcmCue(100, 0, text, 0..2, 1_000, measured, 0, 0, 3))))
        captions.consumed(1_500)
        val verified = requireNotNull(captions.pocketPresentation(1_500, alignmentExpected = true))
        assertFalse(verified.estimatedFallback)
        assertEquals(0..2, verified.cue.completedWordRange)
        captions.consumed(6_999)
        assertEquals(verified, captions.pocketPresentation(6_999, alignmentExpected = true))
        captions.consumed(7_000)
        val fallback = requireNotNull(captions.pocketPresentation(7_000, alignmentExpected = true))
        assertTrue(fallback.estimatedFallback)
        assertEquals(4..6, fallback.cue.range)
        requireNotNull(captions.replaceStreamObserved(0, 4, 7, listOf(VoicePcmCue(14_000, 0, text, 4..6, 16_000, measured, 0, 4, 7))))
        captions.consumed(7_100)
        val withdrawn = requireNotNull(captions.pocketPresentation(7_100, alignmentExpected = true))
        assertTrue(withdrawn.estimatedFallback)
        assertTrue(withdrawn.cue.retractsWord)
        captions.consumed(14_000)
        val corrected = requireNotNull(captions.pocketPresentation(14_000, alignmentExpected = true))
        assertFalse(corrected.estimatedFallback)
        assertEquals(4..6, corrected.cue.range)
        assertEquals(measured, corrected.cue.provenance)
        assertEquals(24_000L, captions.streamStart())
    }

    @Test fun pocketColdAlignmentCannotKeepShortCompletedReplyWaiting() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        captions.appendStream(
            0,
            "yes",
            0,
            listOf(VoiceStreamCue(0..2, 100, 2_000, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3)),
            2_400
        )
        captions.consumed(2_000)
        assertNull(captions.pocketPresentation(2_000, alignmentExpected = true))
        val end = requireNotNull(captions.pocketPresentation(2_000, alignmentExpected = true, terminal = true))
        assertTrue(end.estimatedFallback)
        assertEquals(0..2, end.cue.completedWordRange)
    }

    @Test fun pocketVerifiedPresentationSurvivesClockAndMailboxCoalescingAcrossSegments() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        val text = "one two three"
        val estimated = VoiceWordCueProvenance.ESTIMATED
        val measured = VoiceWordCueProvenance.FORCED_ALIGNMENT
        captions.appendStream(
            0,
            text,
            0,
            listOf(
                VoiceStreamCue(0..2, 10, 20, estimated, startByte = 0, endByte = 3),
                VoiceStreamCue(4..6, 30, 40, estimated, startByte = 4, endByte = 7),
                VoiceStreamCue(8..12, 50, 100, estimated, startByte = 8, endByte = 13)
            ),
            120
        )
        requireNotNull(
            captions.replaceStreamObserved(
                0,
                0,
                7,
                listOf(
                    VoicePcmCue(10, 0, text, 0..2, 20, measured, 0, 0, 3),
                    VoicePcmCue(30, 0, text, 4..6, 40, measured, 0, 4, 7)
                )
            )
        )
        val mailbox = VoiceCaptionDeliveryMailbox<VoicePcmCue>()
        assertEquals(0..2, captions.consumed(15)?.range)
        assertTrue(mailbox.offer(requireNotNull(captions.presentationCue(true))))
        // One poll crosses the entire measured second word and starts an estimate.
        assertEquals(8..12, captions.consumed(55)?.range)
        assertEquals(8..12, captions.presentationCue(false)?.range)
        val held = requireNotNull(captions.presentationCue(true))
        assertTrue(held.range.isEmpty())
        assertEquals(4..6, held.completedWordRange)
        assertEquals(measured, held.provenance)
        assertEquals(40L, held.frame)
        assertEquals(40L, held.endFrame)
        assertFalse(mailbox.offer(held))
        assertEquals(held, mailbox.take())
        assertEquals(8..12, captions.consumed(100)?.completedWordRange)
        assertEquals(held, captions.presentationCue(true))

        // The next segment has its own source offsets; an estimate cannot replace
        // the last verified word even after a pause or a new segment begins.
        captions.appendStream(
            1,
            "four",
            120,
            listOf(VoiceStreamCue(0..3, 10, 60, estimated, startByte = 0, endByte = 4)),
            100
        )
        assertEquals(1, captions.consumed(135)?.segment)
        assertEquals(held, captions.presentationCue(true))
        assertNull(captions.consumed(135, advancing = false))
        assertEquals(held, captions.presentationCue(true))
        val next = VoicePcmCue(145, 1, "four", 0..3, 175, measured, 120, 0, 4)
        requireNotNull(captions.replaceStreamObserved(120, 0, 4, listOf(next)))
        captions.consumed(140)
        assertEquals(held, captions.presentationCue(true))
        assertEquals(0..3, captions.consumed(145)?.range)
        assertEquals(1, captions.presentationCue(true)?.segment)
        assertEquals(0..3, captions.consumed(175)?.completedWordRange)
        assertEquals(220L, captions.streamStart())
        assertNull(VoicePcmCaptions(preferAcousticCorrections = true).presentationCue(true))
    }

    @Test fun pocketVerifiedPresentationCanRetractARevisedMeasuredOnset() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        val text = "one"
        captions.appendStream(0, text, 0, emptyList(), 100)
        val original = VoicePcmCue(10, 0, text, 0..2, 40, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3)
        requireNotNull(captions.replaceStreamObserved(0, 0, 3, listOf(original)))
        assertEquals(0..2, captions.consumed(20)?.range)
        assertEquals(original, captions.presentationCue(true))
        requireNotNull(captions.replaceStreamObserved(0, 0, 3, listOf(original.copy(frame = 50, endFrame = 80))))
        captions.consumed(21)
        val withdrawn = requireNotNull(captions.presentationCue(true))
        assertTrue(withdrawn.range.isEmpty())
        assertTrue(withdrawn.retractsWord)
        assertNull(withdrawn.completedWordRange)
        assertEquals(0..2, captions.consumed(50)?.range)
        assertEquals(0..2, captions.consumed(80)?.completedWordRange)
        assertEquals(0..2, captions.presentationCue(true)?.completedWordRange)
    }

    @Test fun completedWordMetadataSurvivesAClockPollThatCrossesItsWholeInterval() {
        val captions = VoicePcmCaptions()
        captions.append(0, "one two", listOf(0..2, 4..6), intArrayOf(10, 20, 50, 70), 100)
        val gap = requireNotNull(captions.consumed(30))
        assertTrue(gap.range.isEmpty())
        assertEquals(0..2, gap.completedWordRange)
        assertEquals(0..2, captions.active()?.completedWordRange)
        assertEquals(4..6, captions.consumed(50)?.range)
        val end = requireNotNull(captions.consumed(70))
        assertTrue(end.range.isEmpty())
        assertEquals(4..6, end.completedWordRange)
    }

    @Test fun prematureAcousticEstimateWithdrawalIsNotACompletedWord() {
        val text = "one"
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        captions.appendStream(0, text, 0, listOf(VoiceStreamCue(0..2, 10, 40, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3)), 100)
        assertEquals(0..2, captions.consumed(20)?.range)
        val correction = VoicePcmCue(50, 0, text, 0..2, 80, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3)
        requireNotNull(captions.replaceStreamObserved(0, 0, 3, listOf(correction)))
        val withdrawn = requireNotNull(captions.consumed(21))
        assertTrue(withdrawn.range.isEmpty())
        assertTrue(withdrawn.retractsWord)
        assertNull(withdrawn.completedWordRange)
        assertEquals(0..2, captions.consumed(50)?.range)
        assertEquals(0..2, captions.consumed(80)?.completedWordRange)
    }

    @Test fun pocketRetractsAnAlreadyCompletedEstimateUntilItsRealOnsetOnEveryPlayback() {
        // Each replay/consecutive utterance has its own PCM presentation clock.
        repeat(3) { playback ->
            val captions = VoicePcmCaptions(preferAcousticCorrections = true)
            val text = "Olá"
            captions.appendStream(
                0,
                text,
                0,
                listOf(VoiceStreamCue(0..2, 10, 40, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 4)),
                100
            )
            assertEquals(0..2, captions.consumed(20)?.range)
            assertEquals(0..2, captions.consumed(40)?.completedWordRange)
            assertEquals(100L, captions.streamStart())
            val measured = VoicePcmCue(60, 0, text, 0..2, 90, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 4)
            requireNotNull(captions.replaceStreamObserved(0, 0, 4, listOf(measured), replayed = playback == 1))
            // A pause retains the current visual state and never consumes future audio.
            assertNull(captions.consumed(40, advancing = false))
            val withdrawn = requireNotNull(captions.reconcilePresented(40, 40))
            assertTrue(withdrawn.range.isEmpty())
            assertTrue(withdrawn.retractsWord)
            assertNull(withdrawn.completedWordRange)
            assertNull(captions.consumed(59))
            val actual = requireNotNull(captions.consumed(60))
            assertEquals(0..2, actual.range)
            assertEquals(VoiceWordCueProvenance.FORCED_ALIGNMENT, actual.provenance)
            assertTrue(actual.reconcilesEstimate)
            assertEquals(0..2, captions.consumed(90)?.completedWordRange)
            // No caption change can alter the produced PCM length.
            assertEquals(100L, captions.streamStart())
        }
    }

    @Test fun pocketEstimateCannotOvertakeAnEarlierQueuedAcousticWordOrCommitItsEnd() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        val text = "one two three four"
        val provenance = VoiceWordCueProvenance.ESTIMATED
        captions.appendStream(
            0,
            text,
            0,
            listOf(
                VoiceStreamCue(0..2, 0, 100, provenance, startByte = 0, endByte = 3),
                VoiceStreamCue(4..6, 100, 200, provenance, startByte = 4, endByte = 7),
                VoiceStreamCue(8..12, 220, 450, provenance, startByte = 8, endByte = 13),
                VoiceStreamCue(14..17, 650, 800, provenance, startByte = 14, endByte = 18)
            ),
            1_000
        )
        val measured = VoiceWordCueProvenance.FORCED_ALIGNMENT
        requireNotNull(
            captions.replaceStreamObserved(
                0,
                0,
                7,
                listOf(
                    VoicePcmCue(0, 0, text, 0..2, 150, measured, 0, 0, 3),
                    VoicePcmCue(300, 0, text, 4..6, 400, measured, 0, 4, 7)
                )
            )
        )
        assertEquals(0..2, captions.consumed(50)?.range)
        assertEquals(0..2, captions.consumed(150)?.completedWordRange)
        // The third word's estimate is earlier than the known second word.
        assertNull(captions.consumed(220))
        assertEquals(0..2, captions.active()?.completedWordRange)
        assertEquals(4..6, captions.consumed(300)?.range)
        assertEquals(4..6, captions.consumed(400)?.completedWordRange)
        // A discarded estimate's end cannot replace the measured hold.
        assertNull(captions.consumed(450))
        assertEquals(4..6, captions.active()?.completedWordRange)
        assertEquals(14..17, captions.consumed(650)?.range)
        assertEquals(1_000L, captions.streamStart())
    }

    @Test fun currentAcousticMeasurementWinsRegardlessOfReplayCallbackOrder() {
        for (cachedFirst in listOf(true, false)) {
            val captions = VoicePcmCaptions(preferAcousticCorrections = true)
            val text = "one"
            captions.appendStream(0, text, 0, emptyList(), 1_000)
            val measured = VoicePcmCue(400, 0, text, 0..2, 800, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3)
            val cached = measured.copy(frame = 100, endFrame = 200)
            if (cachedFirst) {
                requireNotNull(captions.replaceStreamObserved(0, 0, 3, listOf(cached), replayed = true))
            }
            requireNotNull(captions.replaceStreamObserved(0, 0, 3, listOf(measured)))
            assertNull(captions.replaceStreamObserved(0, 0, 3, listOf(cached), replayed = true))
            assertNull(captions.consumed(300))
            assertEquals(0..2, captions.consumed(400)?.range)
            assertNull(captions.consumed(799))
            assertEquals(0..2, captions.active()?.range)
            assertEquals(IntRange.EMPTY, captions.consumed(800)?.range)
        }
    }

    @Test fun independentStreamsMayStillUseVerifiedReplayWithoutReplacingEarlierMeasurements() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        val text = "one"
        captions.appendStream(0, text, 0, emptyList(), 1_000)
        val first = VoicePcmCue(400, 0, text, 0..2, 800, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3)
        requireNotNull(captions.replaceStreamObserved(0, 0, 3, listOf(first)))
        captions.appendStream(1, text, 1_000, emptyList(), 1_000)
        val second = first.copy(frame = 1_400, endFrame = 1_800, segment = 1, streamStart = 1_000)
        requireNotNull(captions.replaceStreamObserved(1_000, 0, 3, listOf(second), replayed = true))
        assertEquals(0, captions.consumed(400)?.segment)
        assertEquals(1, captions.consumed(1_400)?.segment)
    }

    @Test fun correctionDiagnosticsDistinguishExpiredQueuedAndPreviouslyEstimatedWords() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true, observeCorrections = true)
        val text = "one two three"
        captions.appendStream(
            0,
            text,
            0,
            listOf(
                VoiceStreamCue(0..2, 0, 100, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3),
                VoiceStreamCue(4..6, 100, 200, VoiceWordCueProvenance.ESTIMATED, startByte = 4, endByte = 7),
                VoiceStreamCue(8..12, 200, 300, VoiceWordCueProvenance.ESTIMATED, startByte = 8, endByte = 13)
            ),
            1_000
        )
        captions.consumed(250)
        val observation = requireNotNull(
            captions.replaceStreamObserved(
                0,
                0,
                13,
                listOf(
                    VoicePcmCue(50, 0, text, 0..2, 200, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3),
                    VoicePcmCue(200, 0, text, 4..6, 600, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 4, 7),
                    VoicePcmCue(600, 0, text, 8..12, 900, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 8, 13)
                )
            )
        )
        assertEquals(250L, observation.captionFrame)
        assertEquals(3, observation.measuredWords)
        assertEquals(2, observation.queuedWords)
        assertEquals(1, observation.expiredWords)
        assertEquals(0, observation.sourceBlockedWords)
        assertEquals(1, observation.recoveredWords)
        assertEquals(3, observation.comparedEstimates)
        assertEquals(50L, observation.minimumOnsetShiftFrames)
        assertEquals(400L, observation.maximumOnsetShiftFrames)
        assertEquals(4..6, captions.consumed(251)?.range)
    }

    @Test fun diagnosticsNeverTreatUnmatchedOrRejectedCuesAsMeasuredEstimateDifferences() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true, observeCorrections = true)
        captions.appendStream(0, "", 0, emptyList(), 1_000)
        val measured = VoicePcmCue(100, 0, "Olá", 0..2, 600, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 4)
        assertNull(captions.replaceStreamObserved(0, 0, 4, listOf(measured.copy(endFrame = 1_001))))
        val observation = requireNotNull(captions.replaceStreamObserved(0, 0, 4, listOf(measured)))
        assertEquals(1, observation.queuedWords)
        assertEquals(0, observation.comparedEstimates)
        assertNull(observation.minimumOnsetShiftFrames)
        assertNull(observation.maximumOnsetShiftFrames)
    }

    @Test fun multilingualAcousticEvidenceCanRecoverWordsSkippedByFastSdkEstimates() {
        val text = "one two three"
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        val estimates = listOf(
            VoiceStreamCue(0..2, 0, 100, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3),
            VoiceStreamCue(4..6, 100, 200, VoiceWordCueProvenance.ESTIMATED, startByte = 4, endByte = 7),
            VoiceStreamCue(8..12, 200, 300, VoiceWordCueProvenance.ESTIMATED, startByte = 8, endByte = 13)
        )
        captions.appendStream(0, text, 0, estimates, 1_000)
        assertEquals(8..12, captions.consumed(250)?.range)
        val measured = listOf(
            VoicePcmCue(200, 0, text, 0..2, 400, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3),
            VoicePcmCue(400, 0, text, 4..6, 600, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 4, 7),
            VoicePcmCue(600, 0, text, 8..12, 900, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 8, 13)
        )
        assertTrue(captions.replaceStream(0, 0, 13, measured))
        val recovered = requireNotNull(captions.consumed(251))
        assertEquals(0..2, recovered.range)
        assertEquals(200L, recovered.frame)
        assertTrue(recovered.reconcilesEstimate)
        assertEquals(4..6, captions.consumed(410)?.range)
        assertEquals(8..12, captions.consumed(610)?.range)
        // Once actual acoustic progress is committed, a second result cannot rewind it.
        assertTrue(
            captions.replaceStream(
                0,
                0,
                13,
                measured.mapIndexed { index, cue ->
                    when (index) {
                        0 -> cue.copy(endFrame = 650)
                        1 -> cue.copy(frame = 650, endFrame = 750)
                        else -> cue.copy(frame = 750)
                    }
                }
            )
        )
        captions.consumed(611)
        assertTrue(captions.active()?.range != 0..2)
    }

    @Test fun multilingualAcousticOnsetReplacesTheOriginalEstimatedOnset() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        captions.appendStream(0, "Olá", 0, listOf(VoiceStreamCue(0..2, 0, 400, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 4)), 1_000)
        captions.consumed(250)
        val aligned = VoicePcmCue(200, 0, "Olá", 0..2, 800, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 4)
        assertTrue(captions.replaceStream(0, 0, 4, listOf(aligned)))
        assertEquals(200L, captions.consumed(251)?.frame)
    }

    @Test fun revisedSdkOnsetWithdrawsPrematureHighlightAndWaitsForTheCorrectedWord() {
        val captions = VoicePcmCaptions()
        val text = "one two"
        val first = VoiceStreamCue(0..2, 0, 100, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3)
        val second = VoiceStreamCue(4..6, 250, 350, VoiceWordCueProvenance.ESTIMATED, startByte = 4, endByte = 7)
        captions.appendStream(0, text, 0, listOf(first, second), 400)
        assertEquals(0..2, captions.consumed(40)?.range)
        captions.appendStream(0, text, 0, listOf(first.copy(startFrame = 120, endFrame = 200, revision = 1)), 0)
        // The correction is not allowed to advance a paused display.
        assertNull(captions.consumed(40, advancing = false))
        assertEquals(0..2, captions.active()?.range)
        // A second SDK correction before the clear event remains a valid queued revision.
        captions.appendStream(0, text, 0, listOf(first.copy(startFrame = 140, endFrame = 210, revision = 2)), 0)
        assertEquals(IntRange.EMPTY, captions.consumed(41)?.range)
        assertNull(captions.consumed(139))
        assertEquals(0..2, captions.consumed(140)?.range)
        assertEquals(140L, captions.active()?.frame)
        assertEquals(2, captions.active()?.revision)
        assertEquals(IntRange.EMPTY, captions.consumed(210)?.range)
        assertEquals(4..6, captions.consumed(250)?.range)
        assertEquals(IntRange.EMPTY, captions.consumed(350)?.range)
    }

    @Test fun deferredTailReleasesTheCorrectedBoundaryForTheNextSdkWord() {
        val captions = VoicePcmCaptions()
        val text = "one two"
        val first = VoiceStreamCue(0..2, 0, 100, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3)
        captions.appendStream(0, text, 0, listOf(first), 400)
        assertEquals(0..2, captions.consumed(40)?.range)
        captions.appendStream(0, text, 0, listOf(first.copy(startFrame = 120, endFrame = 200, revision = 1)), 0)
        val second = VoiceStreamCue(4..6, 200, 350, VoiceWordCueProvenance.ESTIMATED, startByte = 4, endByte = 7)
        captions.appendStream(0, text, 0, listOf(second), 0)
        assertEquals(IntRange.EMPTY, captions.consumed(119)?.range)
        assertEquals(0..2, captions.consumed(120)?.range)
        assertEquals(4..6, captions.consumed(200)?.range)
        assertEquals(IntRange.EMPTY, captions.consumed(350)?.range)
    }

    @Test fun acousticCorrectionCanRestoreOnlyTheLatestPrematurelyEndedEstimate() {
        val text = "one two three"
        val estimated = listOf(
            VoiceStreamCue(0..2, 0, 100, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3),
            VoiceStreamCue(4..6, 100, 200, VoiceWordCueProvenance.ESTIMATED, startByte = 4, endByte = 7),
            VoiceStreamCue(8..12, 500, 700, VoiceWordCueProvenance.ESTIMATED, startByte = 8, endByte = 13)
        )
        val corrected = listOf(
            VoicePcmCue(0, 0, text, 0..2, 260, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3),
            VoicePcmCue(260, 0, text, 4..6, 480, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 4, 7)
        )
        for (watermark in listOf(250L, 300L)) {
            val captions = VoicePcmCaptions()
            captions.appendStream(0, text, 0, estimated, 700)
            captions.consumed(watermark)
            assertEquals(IntRange.EMPTY, captions.active()?.range)
            assertTrue(captions.replaceStream(0, 0, 7, corrected))
            if (watermark < 260) {
                captions.consumed(259)
                assertEquals(IntRange.EMPTY, captions.active()?.range)
            }
            captions.consumed(maxOf(watermark + 1, 260))
            assertEquals(4..6, captions.active()?.range)
            assertEquals(260L, captions.active()?.frame)
            captions.consumed(480)
            assertEquals(IntRange.EMPTY, captions.active()?.range)
            captions.consumed(500)
            assertEquals(8..12, captions.active()?.range)
        }
        val advanced = VoicePcmCaptions()
        advanced.appendStream(0, text, 0, estimated, 700)
        advanced.consumed(510)
        val late = corrected.mapIndexed { index, cue -> if (index == 1) cue.copy(endFrame = 600) else cue }
        assertTrue(advanced.replaceStream(0, 0, 7, late))
        advanced.consumed(520)
        assertEquals(8..12, advanced.active()?.range)
    }

    @Test fun aDelayedClockPollCrossesAll47FixtureWordsAndRendersOnlyTheCurrentWord() {
        val source = VoiceSpeechBenchmarkFixture.LONG.text
        val manifest = VoiceSpeechCaptionManifest.from(listOf(source))
        val captions = VoicePcmCaptions()
        val cues = Regex("""\S+""").findAll(source).mapIndexed { index, match ->
            VoiceStreamCue(match.range, index * 100L, (index + 1) * 100L, VoiceWordCueProvenance.ESTIMATED).lexicalRange(source)
        }.toList()
        assertEquals(47, cues.size)
        captions.appendStream(0, source, 0, cues, 4700)
        val crossed = mutableListOf<VoiceSpeechCaptionSpan>()
        assertNull(captions.consumed(2100, advancing = false, onWordCrossed = { error("paused clock") }))
        val latest = captions.consumed(4650, onWordCrossed = { crossed += VoiceSpeechCaptionSpan(it.segment, it.range.first, it.range.last) })
        assertEquals(manifest.spans, crossed.toSet())
        assertEquals(cues.last().range, latest?.range)
        assertNull(captions.consumed(4650, onWordCrossed = { error("duplicate crossing") }))
        for ((text, expected) in listOf("10.25," to "10.25", "C++!" to "C++", ".NET" to ".NET", "…" to "…")) {
            val cue = VoiceStreamCue(text.indices, 0, 1, VoiceWordCueProvenance.ESTIMATED).lexicalRange(text)
            assertEquals(expected, text.slice(cue.range))
        }
    }

    @Test fun modelBoundariesIncludePaddingAndSpacesButHighlightOnlyTheWords() {
        // PAD, word, space, word, punctuation, PAD. Each value is in model duration units.
        val frames = kokoroWordFrames(longArrayOf(2, 4, 1, 3, 1, 2), intArrayOf(1, 2, 3, 4), 2, 7800)
        assertArrayEquals(intArrayOf(1200, 3600, 4200, 6000), frames)
        val clock = VoicePcmCaptions()
        clock.append(0, "Go go.", listOf(0..1, 3..4), frames, 7800)
        assertNull(clock.consumed(1199))
        assertEquals(0..1, clock.consumed(1200)?.range)
        assertNull(clock.consumed(3400))
        assertEquals(IntRange.EMPTY, clock.consumed(3600)?.range)
        assertEquals(3..4, clock.consumed(4200)?.range)
        assertEquals(IntRange.EMPTY, clock.consumed(6000)?.range)
        assertNull(clock.consumed(7800))
    }

    @Test fun expansionsKeepOneHighlightAcrossSpokenWordsAndLimitersRemapEveryBoundary() {
        val limiter = VoiceQuietLimiter(1000, 2)
        val clock = VoicePcmCaptions()
        val frames = intArrayOf(2, 4, 7, 9, 10, 11)
        val samples = limiter.filter(floatArrayOf(0f, 0f, 1f, 1f, 0f, 0f, 0f, 1f, 1f, 0f, 1f, 0f, 0f), frames)
        assertArrayEquals(intArrayOf(2, 4, 6, 8, 9, 10), frames)
        clock.append(0, "We're here", listOf(0..4, 0..4, 6..9), frames, samples.size)
        assertEquals(0..4, clock.consumed(2)?.range)
        assertNull(clock.consumed(6))
        assertEquals(IntRange.EMPTY, clock.consumed(8)?.range)
        assertEquals(6..9, clock.consumed(9)?.range)
        assertEquals(IntRange.EMPTY, clock.consumed(10)?.range)

        val next = intArrayOf(3, 4)
        val nextSamples = limiter.filter(floatArrayOf(0f, 0f, 0f, 1f), next)
        assertArrayEquals(intArrayOf(0, 1), next)
        clock.append(1, "Ok", listOf(0..1), next, nextSamples.size)
        assertEquals(1, clock.consumed(samples.size.toLong())?.segment)
        assertEquals(IntRange.EMPTY, clock.consumed(samples.size + 1L)?.range)
    }

    @Test fun oneInferencePhraseKeepsTheOriginalOffsetsThroughNormalizationAndExpansion() {
        val text = "API v2.5, café cafe\u0301 hol\u00ADiday #12!"
        val timed = KokoroSpeechText.timed(text) { true }.phrases!!.single()
        assertEquals("a p i version two point five, cafe cafe holiday number twelve!", timed.speech)
        assertEquals(
            List(3) { "API" } + List(4) { "v2.5" } + listOf("café", "cafe\u0301", "hol\u00ADiday", "#", "12"),
            timed.wordRanges.map { text.substring(it) }
        )
    }

    @Test fun expansionCanCrossPhraseLimitWithoutLosingItsOriginalRange() {
        val text = "go ".repeat(15) + "API done."
        val phrases = KokoroSpeechText.timed(text) { true }.phrases!!
        assertEquals(listOf("go ".repeat(15).trimEnd(), "a p i done."), phrases.map { it.speech })
        assertEquals(listOf("API", "API", "API", "done"), phrases.flatMap { it.wordRanges }.takeLast(4).map { text.substring(it) })
    }

    @Test(expected = IllegalArgumentException::class)
    fun malformedTimingCannotReleaseMisalignedAudio() {
        kokoroWordFrames(longArrayOf(1, 2, 1), intArrayOf(1, 2), 1, 2401)
    }

    @Test fun observedPrefixesReplaceQueuedAndActiveWordEndsWithoutMovingTheStart() {
        val captions = VoicePcmCaptions()
        val prefix = VoiceStreamCue(0..2, 0, 10, VoiceWordCueProvenance.ESTIMATED, finalEnd = false)
        captions.appendStream(1, "one two", 0, listOf(prefix), 10)
        for (end in 11L..100L) {
            captions.appendStream(1, "one two", 0, listOf(prefix.copy(endFrame = end)), 1)
        }
        val first = requireNotNull(captions.consumed(1))
        assertEquals(0L, first.frame)
        assertEquals(100L, first.endFrame)
        assertEquals(0..2, first.range)
        assertNull(captions.consumed(1))
        for (end in 101L..200L) {
            captions.appendStream(1, "one two", 0, listOf(prefix.copy(endFrame = end)), 1)
        }
        assertNull(captions.consumed(1, advancing = false))
        val extended = requireNotNull(captions.consumed(1))
        assertEquals(first.frame, extended.frame)
        assertEquals(first.range, extended.range)
        assertEquals(first.provenance, extended.provenance)
        assertEquals(200L, extended.endFrame)
        assertNull(captions.consumed(1))
        // No end marker exists until finalization, so an empty refill keeps the word.
        assertNull(captions.consumed(200))
        assertEquals(0..2, captions.active()?.range)
        captions.appendStream(1, "one two", 0, listOf(prefix.copy(endFrame = 200, finalEnd = true)), 0)
        assertEquals(IntRange.EMPTY, captions.consumed(200)?.range)
        assertNull(captions.consumed(200))
        assertEquals(200L, captions.streamStart())
    }

    @Test fun suppressedOpenEstimateCanFinishWithoutCrashingOrErasingAcousticWord() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        val text = "one two three"
        val first = VoiceStreamCue(0..2, 0, 100, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3)
        val second = VoiceStreamCue(4..6, 100, 150, VoiceWordCueProvenance.ESTIMATED, startByte = 4, endByte = 7, finalEnd = false)
        captions.appendStream(0, text, 0, listOf(first, second), 300)
        val measured = VoicePcmCue(0, 0, text, 0..2, 250, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3)
        assertTrue(captions.replaceStream(0, 0, 3, listOf(measured)))
        assertEquals(0..2, captions.consumed(120)?.range)
        captions.appendStream(0, text, 0, listOf(second.copy(endFrame = 180)), 0)
        captions.appendStream(0, text, 0, listOf(second.copy(endFrame = 200, finalEnd = true)), 0)
        assertNull(captions.consumed(200))
        assertEquals(0..2, captions.active()?.range)
        val third = VoiceStreamCue(8..12, 260, 290, VoiceWordCueProvenance.ESTIMATED, startByte = 8, endByte = 13)
        captions.appendStream(0, text, 0, listOf(third), 0)
        assertEquals(IntRange.EMPTY, captions.consumed(250)?.range)
        assertEquals(8..12, captions.consumed(260)?.range)
        assertEquals(IntRange.EMPTY, captions.consumed(290)?.range)
        assertEquals(300L, captions.streamStart())
    }

    @Test fun activeOpenPrefixCanFinalizeWithFutureAcousticCuesQueued() {
        val captions = VoicePcmCaptions(preferAcousticCorrections = true)
        val text = "one two"
        val first = VoiceStreamCue(0..2, 0, 100, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3, finalEnd = false)
        captions.appendStream(0, text, 0, listOf(first), 300)
        assertEquals(0..2, captions.consumed(50)?.range)
        val measured = VoicePcmCue(220, 0, text, 4..6, 280, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 4, 7)
        assertTrue(captions.replaceStream(0, 4, 7, listOf(measured)))
        captions.appendStream(0, text, 0, listOf(first.copy(endFrame = 200, finalEnd = true)), 0)
        assertEquals(200L, captions.consumed(100)?.endFrame)
        assertEquals(IntRange.EMPTY, captions.consumed(200)?.range)
        assertEquals(4..6, captions.consumed(220)?.range)
        assertEquals(IntRange.EMPTY, captions.consumed(280)?.range)
        assertEquals(300L, captions.streamStart())
    }

    @Test fun unchangedEndCanFinalizeAndStartTheNextPrefixInTheSameCallback() {
        val captions = VoicePcmCaptions()
        val first = VoiceStreamCue(0..2, 0, 10, VoiceWordCueProvenance.NATIVE_DURATION, finalEnd = false)
        captions.appendStream(1, "one two", 0, listOf(first), 10)
        assertEquals(0..2, captions.consumed(5)?.range)
        val second = VoiceStreamCue(4..6, 10, 15, VoiceWordCueProvenance.NATIVE_DURATION, finalEnd = false)
        captions.appendStream(1, "one two", 0, listOf(first.copy(finalEnd = true), second), 5)
        assertEquals(4..6, captions.consumed(10)?.range)
        assertEquals(15L, captions.active()?.endFrame)
        captions.appendStream(1, "one two", 0, listOf(second.copy(finalEnd = true)), 0)
        assertEquals(IntRange.EMPTY, captions.consumed(15)?.range)
    }

    @Test fun revisionsCannotChangeWordIdentityMoveBackwardsOrExceedObservedAudio() {
        val original = VoiceStreamCue(0..2, 0, 10, VoiceWordCueProvenance.ESTIMATED, finalEnd = false)
        val invalid = listOf(
            original.copy(startFrame = 1),
            original.copy(range = 4..6),
            original.copy(provenance = VoiceWordCueProvenance.NATIVE_DURATION),
            original.copy(endFrame = 9),
            original.copy(endFrame = 11)
        )
        for (revision in invalid) {
            val captions = VoicePcmCaptions()
            captions.appendStream(1, "one two", 0, listOf(original), 10)
            assertThrows(IllegalArgumentException::class.java) { captions.appendStream(1, "one two", 0, listOf(revision), 0) }
        }
        for ((segment, text, start) in listOf(Triple(2, "one two", 0L), Triple(1, "one ten", 0L), Triple(1, "one two", 1L))) {
            val captions = VoicePcmCaptions()
            captions.appendStream(1, "one two", 0, listOf(original), 10)
            assertThrows(IllegalArgumentException::class.java) { captions.appendStream(segment, text, start, listOf(original), 1) }
        }
    }

    @Test fun anOpenWordMustFinishBeforeAnotherWordAndCannotReopenAfterFinalization() {
        val original = VoiceStreamCue(0..2, 0, 10, VoiceWordCueProvenance.ESTIMATED, finalEnd = false)
        val next = VoiceStreamCue(4..6, 10, 15, VoiceWordCueProvenance.ESTIMATED, finalEnd = false)
        val captions = VoicePcmCaptions()
        captions.appendStream(1, "one two", 0, listOf(original), 10)
        assertThrows(IllegalArgumentException::class.java) { captions.appendStream(1, "one two", 0, listOf(next), 5) }
        captions.appendStream(1, "one two", 0, listOf(original.copy(finalEnd = true)), 0)
        assertThrows(IllegalArgumentException::class.java) { captions.appendStream(1, "one two", 0, listOf(original), 0) }
        assertThrows(IllegalArgumentException::class.java) { captions.appendStream(1, "one two", 0, listOf(original.copy(finalEnd = true)), 0) }
        assertThrows(IllegalArgumentException::class.java) { captions.appendStream(1, "one two", 0, listOf(next.copy(startFrame = 9)), 5) }
        captions.appendStream(1, "one two", 0, listOf(next), 5)
        assertEquals(4..6, captions.consumed(10)?.range)
    }

    @Test fun emptySourceRangesDoNotOwnAnOpenCaption() {
        val captions = VoicePcmCaptions()
        captions.appendStream(1, "one", 0, listOf(VoiceStreamCue(IntRange.EMPTY, 0, 5, VoiceWordCueProvenance.ESTIMATED, finalEnd = false)), 5)
        captions.appendStream(1, "one", 0, listOf(VoiceStreamCue(0..2, 5, 10, VoiceWordCueProvenance.ESTIMATED)), 5)
        assertEquals(0..2, captions.consumed(5)?.range)
        assertEquals(IntRange.EMPTY, captions.consumed(10)?.range)
    }

    @Test fun refillClearsOnlyTheCompletedCurrentWordWithoutStartingTheNextWord() {
        val captions = VoicePcmCaptions()
        val first = VoiceStreamCue(0..2, 0, 10, VoiceWordCueProvenance.ESTIMATED, finalEnd = false)
        val next = VoiceStreamCue(4..6, 10, 20, VoiceWordCueProvenance.ESTIMATED, finalEnd = false)
        captions.appendStream(1, "one two", 0, listOf(first), 10)
        assertEquals(0..2, captions.consumed(10)?.range)
        captions.appendStream(1, "one two", 0, listOf(first.copy(finalEnd = true), next), 10)
        // An explicit pause still retains its word, even after its final metadata arrives.
        assertNull(captions.consumed(10, advancing = false))
        assertEquals(0..2, captions.active()?.range)
        assertEquals(IntRange.EMPTY, captions.consumed(10, advancing = false, completedThrough = 10)?.range)
        assertNull(captions.consumed(20, advancing = false, completedThrough = 20))
        assertEquals(IntRange.EMPTY, captions.active()?.range)
        assertEquals(4..6, captions.consumed(11)?.range)
        captions.appendStream(1, "one two", 0, listOf(next.copy(finalEnd = true)), 0)
        // Refill cannot move lastConsumed beyond the last advancing observation.
        assertNull(captions.consumed(20, advancing = false, completedThrough = 20))
        assertEquals(IntRange.EMPTY, captions.consumed(20)?.range)
        assertNull(captions.consumed(20))
    }

    @Test fun refillCompletionCannotClearAheadOfMeasuredPresentation() {
        val captions = VoicePcmCaptions()
        val prefix = VoiceStreamCue(0..2, 0, 20, VoiceWordCueProvenance.NATIVE_DURATION, finalEnd = false)
        captions.appendStream(1, "one", 0, listOf(prefix), 20)
        // A calibrated caption clock may be ahead of the actual presentation clock.
        assertEquals(0..2, captions.consumed(20)?.range)
        captions.appendStream(1, "one", 0, listOf(prefix.copy(finalEnd = true)), 0)
        assertNull(captions.consumed(20, advancing = false, completedThrough = 10))
        assertNull(captions.consumed(20, advancing = false, completedThrough = 19))
        assertEquals(0..2, captions.active()?.range)
        val cleared = requireNotNull(captions.consumed(20, advancing = false, completedThrough = 20))
        assertEquals(IntRange.EMPTY, cleared.range)
        assertEquals(20L, cleared.frame)
        assertNull(captions.consumed(20, advancing = false, completedThrough = 20))
        assertNull(captions.consumed(20))
    }

    @Test fun refillNeverPublishesAnUnpresentedFirstCue() {
        val captions = VoicePcmCaptions()
        captions.appendStream(1, "one", 0, listOf(VoiceStreamCue(0..2, 0, 10, VoiceWordCueProvenance.ESTIMATED)), 10)
        assertNull(captions.consumed(10, advancing = false, completedThrough = 10))
        assertNull(captions.active())
        assertEquals(0..2, captions.consumed(1)?.range)
        assertEquals(IntRange.EMPTY, captions.consumed(10)?.range)
    }
}
