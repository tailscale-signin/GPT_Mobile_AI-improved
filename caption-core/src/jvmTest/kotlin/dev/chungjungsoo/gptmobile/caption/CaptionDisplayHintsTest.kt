package dev.chungjungsoo.gptmobile.caption

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionDisplayHintsTest {
    private val id = CaptionIdentity("live", "audio")
    private val other = CaptionIdentity("replay", "audio")
    private val session = CaptionSession(id, 1_000, allowDisplayHints = true).also {
        it.updateSource(id, 0, "one two three")
        it.finalizedThrough(id, 3_000)
    }

    private val one = CaptionCue("one", 0, 0, 3, 100, 300, CaptionProvenance.SDK_ESTIMATE)
    private val two = CaptionCue("two", 0, 4, 7, 350, 650, CaptionProvenance.SDK_ESTIMATE)
    private val three = CaptionCue("three", 0, 8, 13, 700, 1_000, CaptionProvenance.SDK_ESTIMATE)

    private fun clock(frame: Long, epoch: Long = 0) =
        CaptionClockSnapshot(id, frame, 3_000, frame * 1_000_000 + epoch * 5_000_000_000, true, CaptionClockQuality.TIMESTAMP_LOCKED, clockEpoch = epoch)

    private fun head(frame: Long) =
        clock(0).copy(observedAtNanos = frame * 1_000_000, playing = false, quality = CaptionClockQuality.HEAD_APPROXIMATE, uncertaintyFrames = Long.MAX_VALUE)

    @Test fun hintsAreOptInAndNeverCountAsAcousticEvidenceOrReplay() {
        val strict = CaptionSession(id, 1_000)
        strict.updateSource(id, 0, "one")
        strict.finalizedThrough(id, 3_000)
        assertEquals(0, strict.offerDisplayHints(id, listOf(one)))
        assertNull(strict.present(clock(150)).wordRange)
        assertEquals(1, session.offer(id, listOf(one), 3_000, 3_000).rejected)
        assertEquals(3, session.offerDisplayHints(id, listOf(one, two, three)))
        assertNull(session.snapshot.wordRange)
        assertNull(session.present(clock(99)).wordRange)
        val first = session.present(clock(150))
        assertEquals(CaptionPrecision.ESTIMATED_WORD, first.precision)
        assertEquals(one.range, first.wordRange)
        assertEquals(100L, first.wordStartFrame)
        assertEquals(300L, first.wordEndFrameExclusive)
        assertNull(session.present(clock(300)).wordRange)
        assertEquals(three.range, session.present(clock(800)).wordRange)
        assertNull(session.present(clock(1_500)).wordRange)
        assertEquals(CaptionDiagnostics(rejectedEstimates = 1), session.snapshot.diagnostics)
        assertTrue(session.replayCues().isEmpty())
    }

    @Test fun shortenedTailReleasesTheNextWordWithoutRewritingHeardAudio() {
        assertEquals(1, session.offerDisplayHints(id, listOf(one)))
        assertEquals(one.range, session.present(clock(180)).wordRange)
        val correction = one.copy(revision = 1, endFrameExclusive = 240)
        assertEquals(0, session.offerDisplayHints(id, listOf(correction.copy(endFrameExclusive = 170))))
        assertEquals(2, session.offerDisplayHints(id, listOf(correction, two.copy(startFrame = 240))))
        assertEquals(one.range, session.present(clock(239)).wordRange)
        assertEquals(two.range, session.present(clock(240)).wordRange)
        assertTrue(session.replayCues().isEmpty())
    }

    @Test fun onlyMatchingOpenTailMayGrow() {
        assertEquals(0, session.offerDisplayHints(id, listOf(one.copy(revision = 7))))
        assertEquals(1, session.offerDisplayHints(id, listOf(one), openTail = true))
        val revised = one.copy(revision = 1, endFrameExclusive = 340)
        for (bad in listOf(revised.copy(revision = 7), revised.copy(startFrame = 90), revised.copy(startChar = 1), revised.copy(endFrameExclusive = 250), revised.copy(endFrameExclusive = 3_100))) {
            assertEquals(0, session.offerDisplayHints(id, listOf(bad), openTail = true))
        }
        assertEquals(1, session.offerDisplayHints(id, listOf(revised)))
        assertEquals(0, session.offerDisplayHints(id, listOf(revised.copy(revision = 2, endFrameExclusive = 500))))
        assertEquals(one.range, session.present(clock(315)).wordRange)
        assertEquals(1, session.offerDisplayHints(id, listOf(two)))
        assertEquals(two.range, session.present(clock(390)).wordRange)
    }

    @Test fun malformedHintsCannotInvalidateVerifiedWordOrClaimUnwrittenTime() {
        val exact = one.copy(provenance = CaptionProvenance.ACOUSTIC_ALIGNMENT)
        session.offer(id, listOf(exact), 3_000, 3_000)
        assertEquals(0, session.offerDisplayHints(other, listOf(one)))
        val bad = listOf(exact, one.copy(endCharExclusive = 7), one.copy(startFrame = -1), one.copy(endFrameExclusive = 3_001), one.copy(segment = 5))
        assertEquals(0, session.offerDisplayHints(id, bad))
        assertEquals(1, session.offerDisplayHints(id, listOf(two)))
        assertEquals(0, session.offerDisplayHints(id, listOf(three.copy(startFrame = 500), one)))
        assertEquals(CaptionPrecision.WORD_ALIGNED, session.present(clock(150)).precision)
        assertEquals(listOf(exact), session.replayCues())
        assertNull(session.present(clock(500).copy(acceptedFrame = 200)).wordRange)
        assertEquals(CaptionClockQuality.INVALID, session.snapshot.clockQuality)
    }

    @Test fun acousticWordTakesPrecedenceAndLateEstimateDoesNotRecreateItsTail() {
        session.offerDisplayHints(id, listOf(one, two))
        assertEquals(CaptionPrecision.ESTIMATED_WORD, session.present(clock(125)).precision)
        val exact = one.copy(id = "alignment", provenance = CaptionProvenance.ACOUSTIC_ALIGNMENT, endFrameExclusive = 250)
        session.offer(id, listOf(exact), 3_000, 3_000)
        assertEquals(CaptionPrecision.WORD_ALIGNED, session.present(clock(200)).precision)
        assertNull(session.present(clock(275)).wordRange)
        assertEquals(two.range, session.present(clock(380)).wordRange)
        assertEquals(1L, session.snapshot.diagnostics.acceptedWords)
        assertEquals(listOf(exact), session.replayCues())
    }

    @Test fun approximateHeadUsesOnlyRealPhraseOrGroupedHintsAndRequiresProgressEvidence() {
        session.offerDisplayHints(id, listOf(one, two, three))
        assertEquals(CaptionPrecision.REACQUIRING, session.present(head(220)).precision)
        assertNull(session.present(head(225), 3_100).phraseRange)
        val coarse = session.present(head(450), 450)
        assertEquals(CaptionPrecision.PHRASE_ONLY, coarse.precision)
        assertEquals(0..6, coarse.phraseRange)
        assertNull(coarse.wordRange)
        assertEquals(0L, coarse.presentedFrame)
        assertNull(session.present(head(480), 160).phraseRange)
        assertNull(session.present(head(500).copy(transport = CaptionTransport.BUFFERING), 500).phraseRange)
        val phrase = one.copy(endCharExclusive = 13, endFrameExclusive = 2_000, provenance = CaptionProvenance.PHRASE)
        session.offer(id, listOf(phrase), 3_000, 3_000)
        assertEquals(0..12, session.present(head(520), 520).phraseRange)
        assertEquals(one.range, session.present(clock(200, epoch = 1)).wordRange)
    }

    @Test fun approximatePhrasesCombineOnlyAdjacentAcousticWordsAndNeverBridgeLongSilence() {
        val cues = listOf(one, two, three.copy(startFrame = 950)).map { it.copy(provenance = CaptionProvenance.ACOUSTIC_ALIGNMENT) }
        session.offer(id, cues, 3_000, 3_000)
        assertEquals(0..2, session.present(head(325), 325).phraseRange)
        assertEquals(0..6, session.present(head(400), 400).phraseRange)
        assertNull(session.present(head(800), 800).phraseRange)
        assertEquals(8..12, session.present(head(970), 970).phraseRange)
        assertNull(session.snapshot.wordRange)
    }

    @Test fun sameEpochCannotReverseFromFastEstimateToAnEarlierWord() {
        session.offerDisplayHints(id, listOf(one, two, three))
        assertEquals(two.range, session.present(clock(400)).wordRange)
        val actual = one.copy(endFrameExclusive = 550, provenance = CaptionProvenance.ACOUSTIC_ALIGNMENT)
        session.offer(id, listOf(actual), 3_000, 3_000)
        assertNull(session.present(clock(425)).wordRange)
        assertEquals(one.range, session.present(clock(300, epoch = 1)).wordRange)
    }

    @Test fun cancelledPausedAndFinishedEstimatesCannotBecomeCompletedAcousticWords() {
        session.offerDisplayHints(id, listOf(one, two))
        session.present(clock(150))
        val paused = session.present(clock(160).copy(playing = false, quality = CaptionClockQuality.STALLED, transport = CaptionTransport.PAUSED))
        assertNull(paused.wordRange)
        assertFalse(paused.heldLastWord)
        assertEquals(two.range, session.present(clock(500)).wordRange)
        session.finishInput(id, 3_000)
        val finished = session.present(clock(3_000).copy(terminal = true))
        assertEquals(CaptionTransport.FINISHED, finished.transport)
        assertNull(finished.completedWordRange)
        assertEquals(0, session.offerDisplayHints(id, listOf(three)))
        session.cancel(id)
        assertEquals(0, session.offerDisplayHints(id, listOf(three)))
        assertEquals(CaptionTransport.CANCELLED, session.present(clock(850, epoch = 1)).transport)
    }

    @Test fun sourceBoundaryValidationIncludesSurrogatePairsAndAccentMarks() {
        session.updateSource(id, 1, "😀 São Miguel")
        val face = one.copy(segment = 1, startChar = 0, endCharExclusive = 2)
        assertEquals(0, session.offerDisplayHints(id, listOf(face.copy(endCharExclusive = 1))))
        assertEquals(1, session.offerDisplayHints(id, listOf(two.copy(segment = 1, startChar = 3, endCharExclusive = 6))))
        val view = session.present(clock(400))
        assertEquals("São", view.text.slice(requireNotNull(view.wordRange)))
    }
}
