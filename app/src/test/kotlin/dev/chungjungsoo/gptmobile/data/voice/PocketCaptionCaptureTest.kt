package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketCaptionCaptureTest {
    private data class Window(val text: String, val startByte: Int, val startFrame: Long, val samples: FloatArray)

    @Test
    fun onlyCopiedNeighboringAudioGetsContextPermissionAndFinalTailStaysStrict() {
        val contexts = mutableListOf<Pair<Int, Int>>()
        val windows = mutableListOf<Window>()
        PocketCaptionCapture(true, { text, byte, frame, pcm, leading, trailing ->
            windows += Window(text, byte, frame, pcm)
            contexts += leading to trailing
        }, { error(it.name) }, acousticContextFrames = 6_000).use { capture ->
            capture.appendText("One. Two. Three.")
            capture.accept(VoicePcmChunk(FloatArray(30_000), wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
            assertEquals(listOf(0 to 6_000), contexts)
            capture.accept(VoicePcmChunk(FloatArray(24_000), wordCues = listOf(VoiceWordCue(5, 9, 24_000, 48_000))))
            assertEquals(listOf(0 to 6_000, 6_000 to 6_000), contexts)
            capture.accept(VoicePcmChunk(FloatArray(18_000), wordCues = listOf(VoiceWordCue(10, 16, 48_000, 72_000))))
            capture.finish()
            assertEquals(listOf(0 to 6_000, 6_000 to 6_000, 6_000 to 0), contexts)
            assertEquals(listOf("One.", "Two.", "Three."), windows.map { it.text })
            assertEquals(listOf(0L, 18_000L, 42_000L), windows.map { it.startFrame })
        }
    }

    @Test
    fun partitionedLongTailRetainsTheAlreadyCopiedLeadingContext() {
        val contexts = mutableListOf<Pair<Int, Int>>()
        val starts = mutableListOf<Long>()
        PocketCaptionCapture(true, { _, _, frame, _, leading, trailing ->
            starts += frame
            contexts += leading to trailing
        }, { error(it.name) }, acousticContextFrames = 6_000, sealedPhrase = true).use { capture ->
            capture.appendText("Start. one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen")
            capture.accept(VoicePcmChunk(FloatArray(30_000), wordCues = listOf(VoiceWordCue(0, 6, 0, 24_000))))
            capture.accept(VoicePcmChunk(FloatArray(240_000)))
            capture.finish()
            assertTrue(contexts.size > 2)
            assertEquals(18_000L, starts[1])
            assertEquals(6_000, contexts[1].first)
            assertEquals(0, contexts.last().second)
        }
    }

    @Test
    fun completeCueLessPhraseNeverAllowsUnmatchedNeighboringSpeech() {
        PocketCaptionCapture(false, { text, _, _, pcm, leading, trailing ->
            assertEquals("One two.", text)
            assertEquals(24_000, pcm.size)
            assertEquals(0, leading)
            assertEquals(0, trailing)
        }, { error(it.name) }, acousticContextFrames = 6_000).use { capture ->
            capture.appendText("One two.")
            capture.accept(VoicePcmChunk(FloatArray(24_000)))
            capture.finish()
        }
    }

    @Test
    fun sealedSdkPhraseAlignsPrefixDuringSynthesisAndRetainsUnreportedTail() {
        val windows = mutableListOf<Window>()
        PocketCaptionCapture(true, { text, byte, frame, pcm, _, _ -> windows += Window(text, byte, frame, pcm) }, { error(it.name) }, acousticContextFrames = 6_000, sealedPhrase = true).use { capture ->
            capture.appendText("Olá mundo. Até logo.")
            val first = "Olá mundo.".toByteArray().size
            capture.accept(VoicePcmChunk(FloatArray(30_000) { .25f }, wordCues = listOf(VoiceWordCue(5, first, 12_000, 24_000))))
            assertEquals("Olá mundo.", windows.single().text)
            assertEquals(0, windows.single().startByte)
            capture.accept(VoicePcmChunk(FloatArray(24_000) { .5f }))
            capture.finish()
            assertEquals(" Até logo.", windows.last().text)
            assertEquals(first, windows.last().startByte)
            assertEquals(18_000L, windows.last().startFrame)
        }
    }

    @Test
    fun incrementalAlignmentRecoversMissingLeadingMiddleAndFinalWordsWithTheirAudio() {
        val windows = mutableListOf<Window>()
        val pcm = FloatArray(40_000) { it / 40_000f }
        val text = "Olá café. Já voltou. Até logo."
        PocketCaptionCapture(true, { part, byte, frame, audio, _, _ -> windows += Window(part, byte, frame, audio) }, { error(it.name) }, acousticContextFrames = 1_000).use { capture ->
            fun cue(word: String, start: Long, end: Long): VoiceWordCue {
                val offset = text.substringBefore(word).toByteArray().size
                return VoiceWordCue(offset, offset + word.toByteArray().size, start, end)
            }
            capture.appendText(text.substringBefore(" voltou"))
            capture.accept(VoicePcmChunk(pcm.copyOfRange(0, 18_000), wordCues = listOf(cue("café.", 8_000, 16_000))))
            capture.appendText(" voltou. Até logo.")
            capture.accept(VoicePcmChunk(pcm.copyOfRange(18_000, 40_000), wordCues = listOf(cue("voltou.", 24_000, 30_000))))
            capture.finish()
        }
        assertEquals(text, windows.joinToString("") { it.text })
        assertEquals(listOf("Olá café.", " Já voltou.", " Até logo."), windows.map { it.text })
        assertEquals(listOf(0, "Olá café.".toByteArray().size, "Olá café. Já voltou.".toByteArray().size), windows.map { it.startByte })
        assertEquals(listOf(0L, 15_000L, 29_000L), windows.map { it.startFrame })
        for (window in windows) {
            val start = window.startFrame.toInt()
            assertArrayEquals(pcm.copyOfRange(start, start + window.samples.size), window.samples, 0f)
        }
    }

    @Test
    fun incrementalUnicodeWordsUseExactCopiedPcmWithoutSplittingSynthesisInput() {
        val windows = mutableListOf<Window>()
        val capture = PocketCaptionCapture(true, { text, byte, frame, samples, _, _ -> windows += Window(text, byte, frame, samples) }, { error(it.name) })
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
    fun multilingualAnalysisSubmitsAUsefulPrefixWithoutWaitingForEightWords() {
        val windows = mutableListOf<Window>()
        val capture = PocketCaptionCapture(true, { text, byte, frame, samples, _, _ -> windows += Window(text, byte, frame, samples) }, { error(it.name) }, acousticContextFrames = 6_000)
        val text = "Olá mundo aqui vamos continuar"
        capture.appendText(text)
        val pcm = FloatArray(48_000) { it / 48_000f }
        val cues = Regex("\\S+").findAll(text).mapIndexed { index, word ->
            VoiceWordCue(
                text.substring(0, word.range.first).toByteArray().size,
                text.substring(0, word.range.last + 1).toByteArray().size,
                index * 8_000L,
                (index + 1) * 8_000L
            )
        }.toList()
        capture.accept(VoicePcmChunk(pcm.copyOfRange(0, 24_000), wordCues = cues.take(3)))
        assertTrue(windows.isEmpty())
        capture.accept(VoicePcmChunk(pcm.copyOfRange(24_000, 29_999)))
        assertTrue(windows.isEmpty())
        capture.accept(VoicePcmChunk(pcm.copyOfRange(29_999, 30_000)))
        assertEquals(1, windows.size)
        assertEquals("Olá mundo aqui", windows.single().text)
        assertEquals(0L, windows.single().startFrame)
        assertArrayEquals(pcm.copyOfRange(0, 30_000), windows.single().samples, 0f)
        capture.accept(VoicePcmChunk(pcm.copyOfRange(30_000, 48_000), wordCues = cues.drop(3)))
        capture.finish()
        assertEquals(listOf("Olá mundo aqui", "vamos continuar"), windows.map { it.text })
        assertEquals(text.substringBefore("vamos").toByteArray().size, windows.last().startByte)
        assertEquals(18_000L, windows.last().startFrame)
        assertArrayEquals(pcm.copyOfRange(18_000, 48_000), windows.last().samples, 0f)
        capture.close()
    }

    @Test
    fun anEnglishWindowDoesNotUseTheMultilingualEarlyFlushPolicy() {
        val windows = mutableListOf<Window>()
        val capture = PocketCaptionCapture(true, { text, byte, frame, samples, _, _ -> windows += Window(text, byte, frame, samples) }, { error(it.name) })
        capture.appendText("one two three")
        val cues = listOf(
            VoiceWordCue(0, 3, 0, 8_000),
            VoiceWordCue(4, 7, 8_000, 16_000),
            VoiceWordCue(8, 13, 16_000, 24_000)
        )
        capture.accept(VoicePcmChunk(FloatArray(30_000), wordCues = cues))
        assertTrue(windows.isEmpty())
        capture.finish()
        assertEquals("one two three", windows.single().text)
        capture.close()
    }

    @Test
    fun multilingualAnalysisWaitsForActualTrailingAudioInsteadOfCuttingAtAnEstimatedEnd() {
        val windows = mutableListOf<Window>()
        val capture = PocketCaptionCapture(true, { text, byte, frame, samples, _, _ -> windows += Window(text, byte, frame, samples) }, { error(it.name) }, acousticContextFrames = 6_000)
        val text = "Olá mundo. Bonjour."
        capture.appendText(text)
        val first = VoiceWordCue(0, 4, 2_000, 10_000)
        val second = VoiceWordCue(5, 11, 10_000, 18_000)
        val pcm = FloatArray(40_000) { it / 40_000f }
        capture.accept(VoicePcmChunk(pcm.copyOfRange(0, 18_000), wordCues = listOf(first, second)))
        assertTrue(windows.isEmpty())
        capture.accept(VoicePcmChunk(pcm.copyOfRange(18_000, 23_999)))
        assertTrue(windows.isEmpty())
        capture.accept(VoicePcmChunk(pcm.copyOfRange(23_999, 24_000)))
        assertEquals(1, windows.size)
        assertEquals("Olá mundo.", windows[0].text)
        assertEquals(0L, windows[0].startFrame)
        assertArrayEquals(pcm.copyOfRange(0, 24_000), windows[0].samples, 0f)
        val third = VoiceWordCue(12, 20, 25_000, 36_000)
        capture.accept(VoicePcmChunk(pcm.copyOfRange(24_000, 40_000), wordCues = listOf(third)))
        assertEquals(1, windows.size)
        capture.finish()
        assertEquals(2, windows.size)
        assertEquals("Bonjour.", windows[1].text)
        assertEquals(12, windows[1].startByte)
        assertEquals(19_000L, windows[1].startFrame)
        assertArrayEquals(pcm.copyOfRange(19_000, 40_000), windows[1].samples, 0f)
        capture.close()
    }

    @Test
    fun multilingualAnalysisUsesRevisedEstimateBeforeSubmittingItsGuardedWindow() {
        val windows = mutableListOf<Window>()
        val capture = PocketCaptionCapture(true, { text, byte, frame, samples, _, _ -> windows += Window(text, byte, frame, samples) }, { error(it.name) }, acousticContextFrames = 6_000)
        capture.appendText("Bonjour.")
        val estimate = VoiceWordCue(0, 8, 0, 8_000)
        val pcm = FloatArray(23_000) { it / 23_000f }
        capture.accept(VoicePcmChunk(pcm.copyOfRange(0, 8_000), wordCues = listOf(estimate)))
        capture.accept(VoicePcmChunk(pcm.copyOfRange(8_000, 16_000), wordCues = listOf(estimate.copy(endFrame = 17_000, revision = 1))))
        assertTrue(windows.isEmpty())
        capture.accept(VoicePcmChunk(pcm.copyOfRange(16_000, 23_000)))
        assertEquals(1, windows.size)
        assertArrayEquals(pcm, windows.single().samples, 0f)
        capture.close()
    }

    @Test
    fun delayedMetadataOutsideRollingAudioLimitDropsOnlyAnalysis() {
        val windows = mutableListOf<Window>()
        val reasons = mutableListOf<PocketCaptionStatus>()
        val capture = PocketCaptionCapture(true, { text, byte, frame, samples, _, _ -> windows += Window(text, byte, frame, samples) }, reasons::add)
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
        val capture = PocketCaptionCapture(false, { text, byte, frame, samples, _, _ -> windows += Window(text, byte, frame, samples) }, { error(it.name) })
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
        val capture = PocketCaptionCapture(false, { _, _, _, _, _, _ -> error("Oversized analysis must not run") }, reasons::add)
        capture.appendText("word ".repeat(100))
        capture.accept(VoicePcmChunk(floatArrayOf(.1f, -.1f)))
        capture.finish()
        assertEquals(listOf(PocketCaptionStatus.TEXT_LIMIT), reasons)
        capture.close()
    }
}
