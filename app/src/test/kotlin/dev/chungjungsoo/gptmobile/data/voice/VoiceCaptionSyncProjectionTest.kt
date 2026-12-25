package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCaptionSyncProjectionTest {
    private fun timing(precision: CaptionPrecision) = VoiceCaptionTiming(
        "playback", 1_000, 3_000, 2_000, 24_000, 1, true,
        cueProvenance = VoiceWordCueProvenance.FORCED_ALIGNMENT,
        captionSyncPrecision = precision
    )

    @Test fun projectsExactWordsAndPhraseRangesIntoFullReplyIndependently() {
        val word = projectCaptionSync("um dois", 20, 3..6, timing(CaptionPrecision.WORD_ALIGNED))!!
        assertEquals(23..26, word.spokenRange)
        val phrase = projectCaptionSync("um dois", 20, 0..6, timing(CaptionPrecision.PHRASE_ONLY).copy(captionSyncPhraseRange = 0..6))!!
        assertNull(phrase.spokenRange)
        assertEquals(20..26, phrase.timing.captionSyncPhraseRange)
    }

    @Test fun precisionDowngradeWithdrawsWordAndOldCompletion() {
        for (precision in listOf(CaptionPrecision.TEXT_ONLY, CaptionPrecision.REACQUIRING, CaptionPrecision.PHRASE_ONLY)) {
            val mapped = projectCaptionSync("um dois", 20, IntRange.EMPTY, timing(precision).copy(completedWordRange = 3..6))!!
            assertNull(mapped.spokenRange)
            assertNull(mapped.timing.completedWordRange)
        }
    }

    @Test fun heldAndCompletedWordsAreVisualOnlyWithExactProjection() {
        val held = projectCaptionSync("um dois", 20, IntRange.EMPTY, timing(CaptionPrecision.WORD_ALIGNED).copy(captionSyncHeldWord = true, completedWordRange = 3..6))!!
        assertNull(held.spokenRange)
        assertEquals(23..26, held.timing.completedWordRange)
        val completed = projectCaptionSync("um dois", 20, IntRange.EMPTY, timing(CaptionPrecision.TEXT_ONLY).copy(captionSyncCompleted = true, completedWordRange = 3..6))!!
        assertEquals(23..26, completed.timing.completedWordRange)
    }

    @Test fun rejectsSurrogateSplitsMalformedRangesAndOverflow() {
        val value = timing(CaptionPrecision.WORD_ALIGNED)
        assertNull(projectCaptionSync("a😀z", 0, 1..1, value))
        assertNull(projectCaptionSync("a😀z", 0, 2..2, value))
        assertNull(projectCaptionSync("a😀z", 0, 1..8, value))
        assertNull(projectCaptionSync("a😀z", Int.MAX_VALUE, 1..2, value))
        assertEquals(1..2, projectCaptionSync("a😀z", 0, 1..2, value)!!.spokenRange)
    }

    @Test fun newClockEpochCanWithdrawEarlierApproximateLead() {
        val old = timing(CaptionPrecision.WORD_ALIGNED).copy(presentedFrame = 10_000, rawPresentedFrame = 10_000)
        val corrected = old.copy(presentedFrame = 2_000, rawPresentedFrame = 2_000, observedAtNanos = 2, captionSyncClockEpoch = 1)
        assertTrue(corrected.isCurrentAfter(old))
        assertFalse(corrected.copy(captionSyncClockEpoch = 0).isCurrentAfter(old))
        assertFalse(corrected.copy(playbackId = "stale").isCurrentAfter(old))
    }
}
