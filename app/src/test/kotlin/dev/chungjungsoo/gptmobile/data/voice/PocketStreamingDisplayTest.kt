package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionClockQuality
import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import dev.chungjungsoo.gptmobile.caption.CaptionTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Follow the Android producer's order from submitted text to the UI projection. */
class PocketStreamingDisplayTest {
    private val input = VoiceReplyStreamText()
    private val stream = VoiceStreamPause(VoiceStreamFrames.incremental(input.projection), null)
    private val sync = PocketCaptionSync("live")
    private var now = 0L

    private fun submit(segment: Int, text: String) {
        input.append(segment, text, VoiceStreamingPhrase(text, text.indices.map { it..it }))
        assertTrue(sync.source(segment, text))
    }

    private fun produce(frames: Int, vararg hints: VoiceWordCue) {
        val chunk = VoicePcmChunk(FloatArray(frames) { .25f }, wordCues = hints.toList())
        val retained = stream.accept(chunk.forPocketCaptionPlayback())
        sync.append(0, "", 0, retained.cues, retained.samples.size)
        input.firstPhrase(stream.retainedFrames)?.let { sync.phrase(0, it) }
        sync.displayHints(stream, 0, chunk, input::displayHint)
    }

    private fun present(frame: Long, written: Long = stream.retainedFrames, locked: Boolean = true, moving: Boolean = true, delay: Int = 0) = sync.present(
        VoicePlaybackPosition(
            frame,
            "test",
            moving,
            frame,
            if (locked) CaptionClockQuality.TIMESTAMP_LOCKED else CaptionClockQuality.HEAD_APPROXIMATE,
            if (locked) 0 else Long.MAX_VALUE,
            captionPresenting = locked && moving
        ),
        written,
        ++now,
        0,
        CaptionTransport.PLAYING,
        false,
        delay
    )

    @Test fun incrementalHintsAreVisualOnlyAndNeverCountAsAcousticEvidence() {
        submit(0, "São Miguel")
        produce(6_000, VoiceWordCue(0, 4, 0, 3_000), VoiceWordCue(5, 11, 3_000, 6_000, finalEnd = false))
        assertTrue(sync.hasDisplayHint())
        produce(2_000)
        assertEquals(0..2, present(1_000, 2_000).wordRange)
        produce(0, VoiceWordCue(5, 11, 3_000, 8_000))
        val snapshot = present(7_000)
        assertEquals(CaptionPrecision.ESTIMATED_WORD, snapshot.precision)
        val (cue, timing) = snapshot.voiceTiming(24_000, 8_000)!!
        assertEquals(VoiceWordCueProvenance.ESTIMATED, timing.cueProvenance)
        assertTrue(timing.showsSpokenWord())
        assertEquals(14..19, projectCaptionSync("São Miguel", 10, cue.range, timing)!!.spokenRange)
        assertFalse(timing.copy(captionSyncClockQuality = CaptionClockQuality.HEAD_APPROXIMATE).allowsWordHighlight())
        assertFalse(timing.copy(playing = false).allowsWordHighlight())
        assertEquals(0L, sync.diagnostics().acceptedWords)
        assertNull(present(8_000).wordRange)
        stream.finish()
    }

    @Test fun timelyAcousticEvidenceTakesPriorityAndLateWordsDoNotPlayBack() {
        submit(0, "one two")
        produce(12_000, VoiceWordCue(0, 3, 0, 6_000), VoiceWordCue(4, 7, 6_000, 12_000))
        assertEquals(CaptionPrecision.ESTIMATED_WORD, present(1_000).precision)
        val cue = VoicePcmCue(0, 0, "one two", 0..2, 5_000, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3)
        sync.align(0, listOf(cue), false)
        assertEquals(CaptionPrecision.WORD_ALIGNED, present(2_000).precision)
        assertEquals(CaptionPrecision.ESTIMATED_WORD, present(9_000).precision)
        val expired = cue.copy(frame = 5_000, endFrame = 8_000, range = 4..6, startByte = 4, endByte = 7)
        sync.align(0, listOf(expired), false)
        assertEquals(1L, sync.diagnostics().expiredAlignmentWords)
        assertTrue(present(10_000).precision != CaptionPrecision.WORD_ALIGNED)
    }

    @Test fun badBytesAndCrossSegmentHintsCannotSuppressTheNextValidEstimate() {
        submit(0, "São")
        submit(1, "Miguel")
        produce(10_000, VoiceWordCue(0, 2, 0, 500), VoiceWordCue(1, 7, 0, 1_000), VoiceWordCue(0, 4, 0, 40_000))
        assertFalse(sync.hasDisplayHint())
        assertNull(input.firstPhrase(10_000))
        produce(0, VoiceWordCue(5, 11, 4_000, 10_000))
        assertNull(present(7_000, written = 3_000).wordRange)
        val result = present(7_000)
        assertEquals(1, result.segment)
        assertEquals(0..5, result.wordRange)
        assertEquals(CaptionPrecision.ESTIMATED_WORD, result.precision)
        stream.finish()
    }

    @Test fun phraseMatchesOnlySingleSubmissionAndAnAdvancingCoarseHead() {
        submit(0, "Hello world")
        produce(5_000)
        assertEquals(0..10, present(1_000, locked = false).phraseRange)
        assertNull(present(1_000, locked = false, moving = false).phraseRange)
        submit(1, "More words")
        produce(5_000)
        assertNull(present(6_000, locked = false).phraseRange)
        assertNull(present(6_500, locked = false).wordRange)
    }

    @Test fun trimmedPausesAndSourceExpansionsShareOneTimeline() {
        val frames = VoiceStreamFrames("ten", sourceCharacters = List(3) { 4..5 })
        val paused = VoiceStreamPause(frames, VoiceQuietLimiter(1_000, 2))
        val chunk = VoicePcmChunk(floatArrayOf(.2f, 0f, 0f, 0f, 0f, .4f, .3f))
        paused.accept(chunk)
        assertEquals(4..5, frames.fixedPhraseRange())
        val hint = paused.displayHint(VoiceWordCue(0, 3, 5, 7))!!
        assertEquals(4..5, hint.range)
        assertEquals(3L, hint.startFrame)
        assertEquals(5L, hint.endFrame)
        assertNull(paused.displayHint(VoiceWordCue(0, 3, 3, 5)))
        paused.finish()
    }

    @Test fun calibratedDelayUsesTheDisplayClockWithoutSeekingIntoFutureSpeech() {
        submit(0, "one two")
        produce(12_000, VoiceWordCue(0, 3, 0, 6_000), VoiceWordCue(4, 7, 6_000, 12_000))
        val displayed = present(7_000, delay = 100)
        assertEquals(4_600L, displayed.presentedFrame)
        assertEquals(0..2, displayed.wordRange)
        assertTrue(displayed.voiceTiming(24_000, 12_000, 7_000)!!.second.showsSpokenWord())
        assertEquals(4..6, present(9_000, delay = 100).wordRange)
    }
}
