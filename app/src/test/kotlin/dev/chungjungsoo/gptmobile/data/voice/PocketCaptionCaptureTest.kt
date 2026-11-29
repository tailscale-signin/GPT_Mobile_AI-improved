package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketCaptionCaptureTest {
    private data class Window(val text: String, val startByte: Int, val startFrame: Long, val samples: FloatArray)

    @Test
    fun incrementalUnicodeWordsUseExactCopiedPcmWithoutSplittingSynthesisInput() {
        val windows = mutableListOf<Window>()
        val capture = PocketCaptionCapture(true, { text, byte, frame, samples -> windows += Window(text, byte, frame, samples) }, { error(it.name) })
        capture.appendText("Ca")
        capture.appendText("fé one two three four five six seven eight nine")
        val source = "Café one two three four five six seven eight nine"
        val words = Regex("\\S+").findAll(source).toList()
        val pcm = FloatArray(1_000) { it / 1_000f }
        val cues = words.mapIndexed { index, word ->
            VoiceWordCue(
                source.substring(0, word.range.first).toByteArray().size,
                source.substring(0, word.range.last + 1).toByteArray().size,
                index * 100L,
                (index + 1) * 100L
            )
        }
        capture.accept(VoicePcmChunk(pcm.copyOfRange(0, 800), wordCues = cues.take(8)))
        assertEquals(1, windows.size)
        assertEquals("Café one two three four five six seven", windows[0].text)
        assertArrayEquals(pcm.copyOfRange(0, 800), windows[0].samples, 0f)
        capture.accept(VoicePcmChunk(pcm.copyOfRange(800, 1_000), wordCues = cues.drop(8)))
        capture.finish()
        assertEquals(2, windows.size)
        assertEquals("eight nine", windows[1].text)
        assertEquals(source.substringBefore("eight").toByteArray().size, windows[1].startByte)
        assertEquals(800L, windows[1].startFrame)
        assertArrayEquals(pcm.copyOfRange(800, 1_000), windows[1].samples, 0f)
        capture.close()
        assertArrayEquals(pcm.copyOfRange(0, 800), windows[0].samples, 0f)
    }

    @Test
    fun delayedMetadataOutsideRollingAudioLimitDropsOnlyAnalysis() {
        val windows = mutableListOf<Window>()
        val reasons = mutableListOf<PocketCaptionStatus>()
        val capture = PocketCaptionCapture(true, { text, byte, frame, samples -> windows += Window(text, byte, frame, samples) }, reasons::add)
        capture.appendText("hello.")
        val block = FloatArray(24_000) { .25f }
        repeat(9) { capture.accept(VoicePcmChunk(block)) }
        capture.accept(VoicePcmChunk(FloatArray(0), wordCues = listOf(VoiceWordCue(0, 6, 0, 24_000))))
        capture.finish()
        assertTrue(windows.isEmpty())
        assertTrue(PocketCaptionStatus.AUDIO_LIMIT in reasons)
        assertEquals(.25f, block.first())
        capture.close()
    }

    @Test
    fun cueLessStreamCopiesWholeAudioOnceAndNeverChangesTheProducerArray() {
        val windows = mutableListOf<Window>()
        val capture = PocketCaptionCapture(false, { text, byte, frame, samples -> windows += Window(text, byte, frame, samples) }, { error(it.name) })
        capture.appendText("Bonjour à tous")
        val pcm = FloatArray(4_000) { if (it % 2 == 0) .25f else -.25f }
        capture.accept(VoicePcmChunk(pcm))
        assertTrue(windows.isEmpty())
        capture.finish()
        capture.close()
        assertEquals(1, windows.size)
        assertEquals("Bonjour à tous", windows.single().text)
        assertArrayEquals(pcm, windows.single().samples, 0f)
        assertEquals(.25f, pcm.first())
    }

    @Test
    fun oversizedTextDoesNotTriggerSynthesisSubdivisionOrUnboundedAnalysis() {
        val reasons = mutableListOf<PocketCaptionStatus>()
        val capture = PocketCaptionCapture(false, { _, _, _, _ -> error("Oversized analysis must not run") }, reasons::add)
        capture.appendText("word ".repeat(100))
        capture.accept(VoicePcmChunk(floatArrayOf(.1f, -.1f)))
        capture.finish()
        assertEquals(listOf(PocketCaptionStatus.TEXT_LIMIT), reasons)
        capture.close()
    }
}
