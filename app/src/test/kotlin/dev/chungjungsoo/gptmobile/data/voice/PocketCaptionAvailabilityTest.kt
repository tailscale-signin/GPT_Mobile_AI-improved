package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceCaption
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The actual wrapper, frame map, presentation queue and reader share the same live fallback. */
class PocketCaptionAvailabilityTest {
    @Test
    fun installedTimingKeepsEveryStreamedWordVisibleThroughLongRepliesAndReplay() {
        val text = "Café one two three four five six seven eight nine ten eleven"
        val tokens = Regex("\\S+").findAll(text).toList()
        val caption = VoiceCaption(text, "AI reply", true)
        val words = caption.wordRanges()
        val observedInput = mutableListOf<String>()
        val source = object : VoicePhraseEngine {
            override val supportsStreaming = true
            override val supportsIncrementalInput = true
            override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                var startByte = 0
                for ((index, word) in tokens.withIndex()) {
                    val delta = requireNotNull(nextText())
                    observedInput += delta
                    val size = word.value.toByteArray(Charsets.UTF_8).size
                    check(emit(VoicePcmChunk(FloatArray(2_400) { .25f }, wordCues = listOf(VoiceWordCue(startByte, startByte + size, index * 2_400L, (index + 1) * 2_400L)))))
                    startByte += delta.toByteArray(Charsets.UTF_8).size
                }
                assertNull(nextText())
            }
            override fun resetCancellation() = Unit
            override fun cancel() = Unit
            override fun close() = Unit
        }
        PocketCaptionVoicePhraseEngine(source, { error("Live speech reserve must hold cold alignment") }, sourceWordTiming = true, phraseClock = true).use { engine ->
            repeat(3) { pass ->
                engine.resetCancellation()
                engine.setCaptionAlignmentEnabled(pass != 1)
                engine.updateCaptionPlaybackState(VoiceCaptionPlaybackState(0, 900, true))
                val projection = VoiceIncrementalTextMap()
                val timeline = VoiceStreamPause(VoiceStreamFrames.incremental(projection), null)
                val queue = VoicePcmCaptions(preferAcousticCorrections = true)
                var inputIndex = 0
                var displayed = 0
                var samples = 0
                engine.streamInputCaptioned({
                    tokens.getOrNull(inputIndex)?.let { word ->
                        inputIndex++
                        (word.value + if (inputIndex < tokens.size) " " else "").also(projection::append)
                    }
                }, 0, 1f, { error("Cold timing cannot replace the live fallback") }) { chunk ->
                    val mapped = timeline.accept(chunk)
                    queue.appendStream(0, text, 0, mapped.cues, mapped.samples.size)
                    samples += mapped.samples.size
                    val cue = requireNotNull(queue.consumed(samples - 1L))
                    val timing = VoiceCaptionTiming("pass-$pass", cue.frame, cue.endFrame, samples - 1L, 24_000, 0, true, cueProvenance = cue.provenance, acousticWordTimingSelected = true)
                    assertEquals(tokens[displayed].range, caption.playbackWord(cue.range, words, timing))
                    assertEquals(VoiceWordCueProvenance.ESTIMATED, cue.provenance)
                    assertNull(queue.consumed(samples.toLong(), advancing = false))
                    assertEquals(tokens[displayed].range, caption.playbackWord(queue.active()?.range, words, timing.copy(playing = false)))
                    displayed++
                    chunk.onTimelineAccepted?.invoke()
                    true
                }
                timeline.finish()
                assertEquals(tokens.size, displayed)
                assertEquals(tokens.size * 2_400, samples)
                assertEquals(IntRange.EMPTY, queue.consumed(samples.toLong())?.range)
                engine.cancel()
            }
        }
        assertEquals(text.repeat(3), observedInput.joinToString(""))
    }

    @Test
    fun unavailableOrRejectedAlignmentNeverRemovesMultilingualSdkWords() {
        val text = "São Miguel"
        val estimates = listOf(VoiceWordCue(0, 4, 0, 2_400), VoiceWordCue(5, 11, 2_400, 4_800))
        for (status in listOf(PocketCaptionStatus.PACK_UNAVAILABLE, PocketCaptionStatus.NATIVE_ERROR, PocketCaptionStatus.MEMORY_NOT_ADMITTED, PocketCaptionStatus.ACOUSTIC_REJECTION)) {
            val observed = LinkedBlockingQueue<VoiceCaptionUpdate>()
            val source = object : VoicePhraseEngine {
                override val supportsStreaming = true
                override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
                    check(emit(VoicePcmChunk(FloatArray(4_800) { .25f }, wordCues = estimates)))
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
            PocketCaptionVoicePhraseEngine(source, {
                when (status) {
                    PocketCaptionStatus.PACK_UNAVAILABLE -> null
                    PocketCaptionStatus.NATIVE_ERROR -> throw IllegalStateException("Controlled native preparation failure")
                    PocketCaptionStatus.MEMORY_NOT_ADMITTED -> throw PocketCaptionUnavailable(status)
                    else -> object : PocketCaptionAlignmentEngine {
                        override fun align(text: String, samples: FloatArray, checkActive: () -> Unit) = PocketCaptionAlignment(status)
                        override fun close() = Unit
                    }
                }
            }, sourceWordTiming = true, phraseClock = true).use { engine ->
                engine.setCaptionAlignmentEnabled(true)
                val timeline = VoiceStreamPause(VoiceStreamFrames(text), null)
                val queue = VoicePcmCaptions(preferAcousticCorrections = true)
                engine.streamCaptioned(text, 0, 1f, observed::add) { chunk ->
                    val mapped = timeline.accept(chunk)
                    queue.appendStream(0, text, 0, mapped.cues, mapped.samples.size)
                    chunk.onTimelineAccepted?.invoke()
                    true
                }
                timeline.finish()
                assertEquals(status, requireNotNull(observed.poll(3, TimeUnit.SECONDS)).let { engine.captionStatus })
                val caption = VoiceCaption(text, "AI reply", true)
                val words = caption.wordRanges()
                for ((frame, expected) in listOf(1_200L to 0..2, 3_600L to 4..9)) {
                    val cue = requireNotNull(queue.consumed(frame))
                    val timing = VoiceCaptionTiming("fallback", cue.frame, cue.endFrame, frame, 24_000, 0, true, cueProvenance = cue.provenance, acousticWordTimingSelected = true)
                    assertEquals(expected, caption.playbackWord(cue.range, words, timing))
                    assertEquals(VoiceWordCueProvenance.ESTIMATED, cue.provenance)
                }
            }
        }
    }

    @Test
    fun measuredCorrectionReplacesTheVisibleEstimateOnlyWithinPresentedAudio() {
        val text = "one two"
        val queue = VoicePcmCaptions(preferAcousticCorrections = true)
        queue.appendStream(
            0,
            text,
            0,
            listOf(
                VoiceStreamCue(0..2, 0, 1_000, VoiceWordCueProvenance.ESTIMATED, startByte = 0, endByte = 3),
                VoiceStreamCue(4..6, 1_000, 2_000, VoiceWordCueProvenance.ESTIMATED, startByte = 4, endByte = 7)
            ),
            2_000
        )
        val caption = VoiceCaption(text, "AI reply", true)
        val words = caption.wordRanges()
        fun timing(cue: VoicePcmCue, frame: Long) = VoiceCaptionTiming("same-reply", cue.frame, cue.endFrame, frame, 24_000, 0, true, cueProvenance = cue.provenance, reconcilesEstimate = cue.reconcilesEstimate, acousticWordTimingSelected = true)
        val estimated = requireNotNull(queue.consumed(1_100))
        assertEquals(4..6, caption.playbackWord(estimated.range, words, timing(estimated, 1_100)))
        assertTrue(
            queue.replaceStream(
                0,
                0,
                7,
                listOf(
                    VoicePcmCue(500, 0, text, 0..2, 1_400, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 0, 3),
                    VoicePcmCue(1_500, 0, text, 4..6, 1_900, VoiceWordCueProvenance.FORCED_ALIGNMENT, 0, 4, 7)
                )
            )
        )
        val corrected = requireNotNull(queue.consumed(1_101))
        assertEquals(0..2, caption.playbackWord(corrected.range, words, timing(corrected, 1_101)))
        assertTrue(timing(corrected, 1_101).authorizesSourceCorrection())
        assertEquals(IntRange.EMPTY, queue.consumed(1_400)?.range)
        val next = requireNotNull(queue.consumed(1_500))
        assertEquals(4..6, caption.playbackWord(next.range, words, timing(next, 1_500)))
        assertFalse(timing(next, 1_900).showsSpokenWord())
        assertEquals(2_000L, queue.streamStart())
    }
}
