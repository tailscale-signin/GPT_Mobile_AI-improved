package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionTiming
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceWordCueProvenance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCaptionTest {
    @Test fun highlightHoldsAcrossSilentGapsAndChangesOnlyAtTheNextObservedWord() {
        val caption = VoiceCaption("Say go now.", "AI reply", true)
        val words = caption.wordRanges()
        val timing = VoiceCaptionTiming("playback", 100, 200, 100, 24_000, 1, true)
        var hold = VoiceCaptionHighlightHold()
        hold = hold.observe(caption, words, null, timing.copy(presentedFrame = 99), true)
        assertNull(hold.range)
        hold = hold.observe(caption, words, 0..2, timing, true)
        assertEquals(0..2, hold.range)
        for (frame in listOf(200L, 300L, 499L)) {
            hold = hold.observe(caption, words, null, timing.copy(presentedFrame = frame), true)
            assertEquals(0..2, hold.range)
        }
        val next = timing.copy(wordStartFrame = 500, wordEndFrame = 700, presentedFrame = 500)
        hold = hold.observe(caption, words, 4..5, next, true)
        assertEquals(4..5, hold.range)
        hold = hold.observe(caption, words, null, next.copy(playing = false), true)
        assertEquals(4..5, hold.range)
        assertNull(hold.observe(caption, words, null, null, false).range)
    }

    @Test fun aCoalescedShortWordCanHoldWithoutAnActiveAcousticRange() {
        val caption = VoiceCaption("Say go.", "AI reply", true)
        val words = caption.wordRanges()
        val end = VoiceCaptionTiming("playback", 200, 200, 250, 24_000, 1, true, completedWordRange = 4..5)
        assertNull(caption.playbackWord(null, words, end))
        val hold = VoiceCaptionHighlightHold().observe(caption, words, null, end, true)
        assertEquals(4..5, hold.range)
        assertNull(hold.observe(caption, words, null, end.copy(playbackId = "new", completedWordRange = null), true).range)
        assertNull(hold.observe(caption, words, null, end.copy(completedWordRange = null, retractsWord = true), true).range)
        val revised = caption.copy(text = "Try again.")
        assertNull(hold.observe(revised, revised.wordRanges(), null, end.copy(completedWordRange = null), true).range)
    }

    @Test fun pocketFallbackAdvancesAndRetractsWithoutErasingTheLastMeasuredWord() {
        val caption = VoiceCaption("Say go now.", "AI reply", true)
        val words = caption.wordRanges()
        val measured = VoiceCaptionTiming(
            "pocket",
            100,
            200,
            150,
            24_000,
            1,
            true,
            cueProvenance = VoiceWordCueProvenance.FORCED_ALIGNMENT,
            rawPresentedFrame = 150,
            requireVerifiedWordTiming = true
        )
        var hold = VoiceCaptionHighlightHold().observe(caption, words, 0..2, measured, true)
        val estimate = measured.copy(
            wordStartFrame = 300,
            wordEndFrame = 500,
            presentedFrame = 350,
            rawPresentedFrame = 299,
            cueProvenance = VoiceWordCueProvenance.ESTIMATED,
            estimatedFallback = true
        )
        assertEquals(0..2, hold.observe(caption, words, 4..5, estimate, true).range)
        hold = hold.observe(caption, words, 4..5, estimate.copy(rawPresentedFrame = 350), true)
        assertEquals(4..5, hold.range)
        assertEquals(0..2, hold.verifiedRange)
        val retraction = estimate.copy(
            wordStartFrame = 350,
            wordEndFrame = 350,
            rawPresentedFrame = 350,
            retractsWord = true
        )
        hold = hold.observe(caption, words, null, retraction, true)
        assertEquals(0..2, hold.range)
        assertEquals(0..2, hold.observe(caption, words, null, retraction, true).range)
        assertNull(hold.observe(caption, words, null, retraction.copy(playbackId = "replay"), true).range)
    }

    @Test fun pocketNeverHighlightsUnverifiedEstimatesOrLosesTheLastMeasuredWord() {
        val caption = VoiceCaption("Say go now.", "AI reply", true)
        val words = caption.wordRanges()
        val estimate = VoiceCaptionTiming(
            "pocket",
            100,
            200,
            150,
            24_000,
            1,
            true,
            cueProvenance = VoiceWordCueProvenance.ESTIMATED,
            requireVerifiedWordTiming = true
        )
        for (packInstalled in listOf(false, true)) {
            val hint = estimate.copy(acousticWordTimingSelected = packInstalled)
            var hold = VoiceCaptionHighlightHold()
            hold = hold.observe(caption, words, 4..5, hint, true)
            assertNull(hold.range)
            hold = hold.observe(caption, words, null, hint.copy(completedWordRange = 4..5), true)
            assertNull(hold.range)
            val measured = hint.copy(cueProvenance = VoiceWordCueProvenance.FORCED_ALIGNMENT)
            hold = hold.observe(caption, words, 0..2, measured, true)
            assertEquals(0..2, hold.range)
            hold = hold.observe(caption, words, 7..9, hint, true)
            assertEquals(0..2, hold.range)
            hold = hold.observe(caption, words, null, hint.copy(retractsWord = true), true)
            assertEquals(0..2, hold.range)
            hold = hold.observe(caption, words, null, hint.copy(completedWordRange = 7..9), true)
            assertEquals(0..2, hold.range)
            hold = hold.observe(caption, words, null, measured.copy(completedWordRange = 4..5), true)
            assertEquals(4..5, hold.range)
            assertNull(hold.observe(caption, words, 7..9, hint.copy(playbackId = "replay"), true).range)
        }
        // Native and non-Pocket estimated caption paths retain their existing behavior.
        assertEquals(4..5, caption.playbackWord(4..5, words, estimate.copy(requireVerifiedWordTiming = false)))
        assertEquals(4..5, caption.playbackWord(4..5, words, estimate.copy(cueProvenance = VoiceWordCueProvenance.NATIVE_DURATION)))
    }

    @Test fun untimedWordCallbacksKeepTheirLastVisualWordWhileSpeaking() {
        val caption = VoiceCaption("One two.", "AI reply", true)
        val words = caption.wordRanges()
        val hold = VoiceCaptionHighlightHold().observe(caption, words, 0..2, null, true)
        assertEquals(0..2, hold.observe(caption, words, null, null, true).range)
        assertEquals(4..6, hold.observe(caption, words, 4..6, null, true).range)
        assertNull(hold.observe(caption, words, null, null, false).range)
    }

    @Test fun longRepliesDisplayTheBoundedSpeechAndKeepTheFullSourceAvailable() {
        val reply = "A complete phrase with punctuation. ".repeat(500) + "The important ending: 你好 👋"
        for (phase in listOf(VoicePhase.THINKING, VoicePhase.PREPARING, VoicePhase.SPEAKING, VoicePhase.PAUSED)) {
            val state = VoiceState(phase = phase, transcript = "My question", reply = reply)
            val caption = requireNotNull(VoiceCaption.from(state))
            assertEquals(VoiceSpeechText.project(reply), caption.text)
            assertTrue(caption.text.length < reply.length)
            assertTrue(state.reply.endsWith("The important ending: 你好 👋"))
            assertEquals("AI reply", caption.speaker)
            assertEquals(phase == VoicePhase.SPEAKING, caption.live)
        }
    }

    @Test fun availableReplyTextIsVisibleBeforeAudioStartsWithoutInventingASpokenRange() {
        val state = VoiceState(phase = VoicePhase.THINKING, reply = "The first sentence. ", awaitingReply = true)
        val caption = requireNotNull(VoiceCaption.from(state))
        assertEquals("The first sentence.", caption.text.trim())
        assertFalse(caption.live)
        assertNull(caption.highlightRange(state.spokenRange))
    }

    @Test fun preaudioPreviewBeginsAtTheFirstWordAndPauseKeepsItsLastSpokenPosition() {
        val reply = "First line.\nSecond line.\nLast line."
        val preview = requireNotNull(VoiceCaption.from(VoiceState(phase = VoicePhase.PREPARING, reply = reply)))
        assertEquals(0, preview.focusOffset(null, -1, speaking = false))
        assertEquals(0, preview.focusOffset(null, -1, speaking = true))
        assertEquals(12, preview.focusOffset(12..17, -1, speaking = true))
        assertEquals(12, preview.focusOffset(null, 12, speaking = false))
        val reading = VoiceCaptionReader().scroll(1.5f, 10)
        assertEquals(1.5f, reading.position(0, 10))
        assertEquals(1.5f, reading.position(5, 10))
        val listening = requireNotNull(VoiceCaption.from(VoiceState(phase = VoicePhase.LISTENING, transcript = reply)))
        assertEquals(reply.length, listening.focusOffset(null, -1, speaking = false))
    }

    @Test fun captionsMatchTheAnswerProjectionAndOnlyIncludeDetailsWhenSelected() {
        val source = "<think>Private planning</think>Read [the guide](https://example.test/private). <details>Additional facts.</details>"
        val answer = VoiceCaption.from(VoiceState(phase = VoicePhase.PAUSED, reply = source))
        assertEquals("Read the guide.", answer?.text?.trim())
        val details = VoiceCaption.from(VoiceState(phase = VoicePhase.PAUSED, reply = source, readingDetails = true))
        assertTrue(requireNotNull(details).text.contains("Additional facts."))
        assertFalse(details.text.contains("Private planning"))
        assertFalse(details.text.contains("https://"))
    }

    @Test fun aNewCaptureShowsTheCurrentWordsInsteadOfThePreviousAnswer() {
        val state = VoiceState(phase = VoicePhase.LISTENING, transcript = "My next question", reply = "The previous answer")
        val caption = requireNotNull(VoiceCaption.from(state))
        assertEquals("My next question", caption.text)
        assertEquals("You", caption.speaker)
        assertTrue(caption.live)
    }

    @Test fun anInterruptedDraftStaysAvailableForReview() {
        val state = VoiceState(phase = VoicePhase.ERROR, transcript = "Keep these words", reply = "An old reply", hasDraft = true)
        val caption = requireNotNull(VoiceCaption.from(state))
        assertEquals("Keep these words", caption.text)
        assertFalse(caption.live)
    }

    @Test fun emptyRecognitionDoesNotResurfaceTheLastReply() {
        assertNull(VoiceCaption.from(VoiceState(phase = VoicePhase.LISTENING, reply = "An old answer")))
    }

    @Test fun playbackWordUsesTheWholePresentedIntervalAndClearsAtItsEnd() {
        val caption = VoiceCaption("Say go go.", "AI reply", true)
        val words = caption.wordRanges()
        val cue = VoiceCaptionTiming("replay", 100, 200, 100, 24_000, 1, true, bufferedEndFrame = 2_000)
        for (frame in listOf(99L, 100L, 101L, 199L, 200L, 201L)) {
            val expected = (4..5).takeIf { frame in 100L..199L }
            assertEquals(expected, caption.playbackWord(4..5, words, cue.copy(presentedFrame = frame)))
        }
        assertEquals(4..5, caption.playbackWord(4..5, words, cue.copy(playing = false)))
        assertEquals(7..8, caption.playbackWord(7..8, words, cue.copy(wordStartFrame = 200, wordEndFrame = 220, presentedFrame = 200)))
        assertNull(caption.playbackWord(0..8, words, cue.copy(cueProvenance = VoiceWordCueProvenance.SYNTHESIS_SEGMENT)))
        val estimated = cue.copy(cueProvenance = VoiceWordCueProvenance.ESTIMATED, acousticWordTimingSelected = true)
        assertEquals(7..8, caption.playbackWord(7..8, words, estimated))
        assertEquals(4..5, caption.playbackWord(4..5, words, estimated.copy(cueProvenance = VoiceWordCueProvenance.FORCED_ALIGNMENT)))
        assertEquals(7..8, caption.playbackWord(7..8, words, estimated.copy(acousticWordTimingSelected = false)))
        assertEquals(4..5, caption.playbackWord(4..5, words, null))
    }

    @Test fun highlightingRequiresAnObservedRangeInsideTheReply() {
        val caption = VoiceCaption("An actual reply", "AI reply", true)
        assertEquals(3..8, caption.highlightRange(3..8))
        assertNull(caption.highlightRange(null))
        assertNull(caption.highlightRange(-1..3))
        assertNull(caption.highlightRange(3..100))
        assertNull(caption.highlightRange(4..3))
        assertNull(caption.copy(speaker = "You").highlightRange(3..8))
    }

    @Test fun phraseCallbacksStillIlluminateOnlyOneWord() {
        val caption = VoiceCaption("First, second and third.", "AI reply", true)
        assertEquals(0..4, caption.highlightRange(0..12))
        assertEquals(7..12, caption.highlightRange(7..22))
        assertEquals(18..22, caption.highlightRange(18..22))
        assertNull(caption.highlightRange(5..5))
    }

    @Test fun lateRangesInLongRepliesKeepSupplementaryLetters() {
        val prefix = "testing ".repeat(1000)
        val word = String(Character.toChars(0x10400))
        val caption = VoiceCaption(prefix + word + "!", "AI reply", true)
        val words = caption.wordRanges()
        assertEquals(prefix.length until prefix.length + word.length, caption.highlightRange(prefix.length until prefix.length + word.length, words))
        assertNull(caption.highlightRange(caption.text.lastIndex..caption.text.lastIndex, words))
    }

    @Test fun timedRangesNeverSplitASurrogatePair() {
        val caption = VoiceCaption("Say 👋 hello", "AI reply", true)
        assertEquals(4..5, caption.highlightRange(4..5))
        assertNull(caption.highlightRange(4..4))
        assertNull(caption.highlightRange(5..5))
    }

    @Test fun manualReadingHoldsThroughNewTextAndPlaybackUntilReturningToTheEnd() {
        val following = VoiceCaptionReader()
        assertEquals(7f, following.position(7, 40))
        val reading = following.scroll(4.5f, 40)
        assertFalse(reading.following)
        assertEquals(4.5f, reading.position(13, 50))
        assertEquals(2f, reading.position(1, 2))
        val resumed = reading.scroll(50f, 50)
        assertTrue(resumed.following)
        assertEquals(13f, resumed.position(13, 50))
    }
}
