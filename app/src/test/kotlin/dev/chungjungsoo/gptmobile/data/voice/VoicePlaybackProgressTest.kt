package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackProgressTest {
    private val owner = VoicePlaybackOwner(1, 3, "voice-run", -1, 7)
    private val text = "One two three."

    @Test fun captionCalibrationCannotBecomeEvidenceOfUnpresentedWords() {
        val progress = VoicePlaybackProgress(owner, text, true)
        val ahead = timing().copy(presentedFrame = 900, rawPresentedFrame = 50)
        progress.observed(text, 4..6, ahead)
        val missing = requireNotNull(progress.finish(VoicePlaybackOutcome.INTERRUPTED, "user_stop_speaking"))
        assertNull(missing.presentedPrefixEnd)
        val observed = VoicePlaybackProgress(owner, text, true)
        observed.observed(text, 4..6, ahead.copy(rawPresentedFrame = 150))
        val receipt = requireNotNull(VoicePlaybackReceipt.create(requireNotNull(observed.finish(VoicePlaybackOutcome.INTERRUPTED, "user_stop_speaking"))))
        assertEquals("One ", receipt.presentedPrefix)
        assertEquals(4, receipt.presentedPrefixCharacters)
        assertEquals(150L, receipt.rawPresentedFrame)
        assertTrue(receipt.matchesBody(text))
    }

    @Test fun estimatesLegacyCallbacksAndCosmeticInterpolationLeaveWordCoverageUnknown() {
        for (sample in listOf(null, timing().copy(rawPresentedFrame = null), timing().copy(cueProvenance = VoiceWordCueProvenance.ESTIMATED), timing().copy(cueProvenance = VoiceWordCueProvenance.SYNTHESIS_SEGMENT))) {
            val progress = VoicePlaybackProgress(owner, text, true)
            sample?.frameAt(Long.MAX_VALUE)
            progress.observed(text, 4..6, sample)
            assertNull(requireNotNull(progress.finish(VoicePlaybackOutcome.INTERRUPTED, "user_stop_speaking")).presentedPrefixEnd)
        }
    }

    @Test fun completedWordUsesItsEndButMeasuredCorrectionMayReduceTheRetainedPrefix() {
        val progress = VoicePlaybackProgress(owner, text, true)
        progress.observed(text, 4..6, timing().copy(rawPresentedFrame = 200))
        progress.observed(text, 0..2, timing().copy(wordStartFrame = 150, wordEndFrame = 300, rawPresentedFrame = 220, cueProvenance = VoiceWordCueProvenance.FORCED_ALIGNMENT))
        assertEquals(0, requireNotNull(progress.finish(VoicePlaybackOutcome.INTERRUPTED, "user_barge_in")).presentedPrefixEnd)
    }

    @Test fun rewrittenSourceAndBackendResetDoNotBorrowAnEarlierMappedPrefix() {
        for (reset in listOf(false, true)) {
            val progress = VoicePlaybackProgress(owner, text, false)
            progress.observed(text, 4..6, timing())
            if (reset) progress.resetMapping() else progress.source("Different answer.", false)
            assertNull(requireNotNull(progress.finish(VoicePlaybackOutcome.INTERRUPTED, "response_revised")).presentedPrefixEnd)
        }
    }

    @Test fun aTerminalObservationIsEmittedOnceAndLateUpdatesCannotChangeIt() {
        val progress = VoicePlaybackProgress(owner, text, false)
        progress.observed(text, 4..6, timing())
        progress.source(text + " More.", true)
        val terminal = requireNotNull(progress.finish(VoicePlaybackOutcome.COMPLETED, "completed"))
        progress.observed(text, 8..12, timing().copy(rawPresentedFrame = 200))
        assertNull(progress.finish(VoicePlaybackOutcome.INTERRUPTED, "session_closed"))
        assertEquals(4, terminal.presentedPrefixEnd)
        assertEquals(text + " More.", terminal.sourceText)
    }

    @Test fun aLateObservationFromAnOlderRouteCannotAdvanceThePresentedPrefix() {
        val progress = VoicePlaybackProgress(owner, text, true)
        progress.observed(text, 4..6, timing().copy(routeEpoch = 2))
        progress.observed(text, 8..12, timing().copy(routeEpoch = 1, rawPresentedFrame = 300))
        val terminal = requireNotNull(progress.finish(VoicePlaybackOutcome.INTERRUPTED, "user_stop_speaking"))
        assertEquals(4, terminal.presentedPrefixEnd)
        assertEquals(2L, terminal.routeEpoch)
    }

    private fun timing() = VoiceCaptionTiming("audio", 100, 200, 150, 1000, 1, true, rawPresentedFrame = 150)
}
