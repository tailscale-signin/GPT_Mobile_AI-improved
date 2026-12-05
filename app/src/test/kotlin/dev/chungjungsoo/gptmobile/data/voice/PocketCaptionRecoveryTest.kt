package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketCaptionRecoveryTest {
    @Test fun rollingUtf8WindowsRetainKnownNeighborsAndTheirExactCopiedAudio() {
        val text = (0 until 21).joinToString(" ") { "café$it." }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val cues = Regex("\\S+").findAll(text).mapIndexed { index, token ->
            VoiceWordCue(
                text.substring(0, token.range.first).toByteArray().size,
                text.substring(0, token.range.last + 1).toByteArray().size,
                index * 24_000L,
                (index + 1) * 24_000L
            )
        }.toList()
        val pcm = FloatArray(20 * 24_000 + 6_480) { (it % 997) / 997f }
        val windows = mutableListOf<PocketCaptionWindow>()
        lateinit var capture: PocketCaptionCapture
        capture = newCapture(windows) { window ->
            if (windows.size == 6) {
                capture.rejected(PocketCaptionStatus.BACKLOG)
            } else {
                capture.aligned(
                    window,
                    listOf(
                        VoiceWordCue(
                            window.targetStartByte,
                            window.targetEndByte,
                            (window.estimatedTargetEndFrame - 24_000 + 480).coerceAtLeast(window.startFrame),
                            window.estimatedTargetEndFrame + 480,
                            VoiceWordCueProvenance.FORCED_ALIGNMENT
                        )
                    )
                )
            }
        }
        capture.use {
            it.appendText(text)
            var through = 0
            for (index in 0 until 20) {
                val end = 30_480 + index * 24_000
                it.accept(VoicePcmChunk(pcm.copyOfRange(through, end), wordCues = listOf(cues[index])))
                through = end
            }
        }
        assertEquals(20, windows.size)
        for ((index, window) in windows.withIndex()) {
            assertTrue(window.text.length <= PocketCaptionPolicy.MAX_PHRASE_CHARACTERS)
            assertTrue(Regex("\\S+").findAll(window.text).count() <= PocketCaptionPolicy.MAX_PHRASE_WORDS)
            assertTrue(window.samples.size <= PocketCaptionPolicy.MAX_PHRASE_FRAMES)
            assertEquals("café$index.", bytes.copyOfRange(window.targetStartByte, window.targetEndByte).decodeToString())
            assertEquals(window.text, bytes.copyOfRange(window.startByte, window.startByte + window.text.toByteArray().size).decodeToString())
            assertArrayEquals(pcm.copyOfRange(window.startFrame.toInt(), window.endFrame.toInt()), window.samples, 0f)
            if (index > 0) assertTrue(window.startByte < window.targetStartByte)
        }
    }

    @Test fun acceptedAudioBoundaryKeepsTheNextDriftingWordInsideItsSearchWindow() {
        val windows = mutableListOf<PocketCaptionWindow>()
        newCapture(windows).use { capture ->
            capture.appendText("One. Two. Three.")
            capture.accept(VoicePcmChunk(FloatArray(30_000), wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
            val first = windows.single()
            // The actual first ending is late by 208 ms. The next word drifts
            // further; an unchanged 250 ms SDK cut would truncate it at 54,000.
            capture.aligned(first, listOf(measured(0, 4, 480, 29_000)))
            capture.accept(VoicePcmChunk(FloatArray(28_999), wordCues = listOf(VoiceWordCue(5, 9, 24_000, 48_000))))
            assertEquals(1, windows.size)
            capture.accept(VoicePcmChunk(floatArrayOf(.2f)))
            val next = windows.last()
            assertEquals(23_000L, next.startFrame)
            assertEquals(59_000L, next.endFrame)
            assertTrue("The actual 58,000-frame word ending must be present for acoustic alignment", 58_000L < next.endFrame)
            assertEquals(48_000L, next.estimatedTargetEndFrame)
        }
    }

    @Test fun aRejectedWindowExpandsOnlyTheCopiedSearchAndCannotInventAnAcceptedAnchor() {
        val windows = mutableListOf<PocketCaptionWindow>()
        newCapture(windows).use { capture ->
            capture.appendText("One. Two. Three.")
            capture.accept(VoicePcmChunk(FloatArray(30_000), wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
            capture.rejected(PocketCaptionStatus.ACOUSTIC_REJECTION)
            capture.accept(VoicePcmChunk(FloatArray(29_999), wordCues = listOf(VoiceWordCue(5, 9, 24_000, 48_000))))
            assertEquals(1, windows.size)
            capture.accept(VoicePcmChunk(floatArrayOf(.2f)))
            val recovered = windows.last()
            assertEquals(12_000L, recovered.startFrame)
            assertEquals(60_000L, recovered.endFrame)
            assertEquals(12_000, recovered.leadingContextFrames)
            assertEquals(12_000, recovered.trailingContextFrames)
            assertEquals(5, recovered.targetStartByte)
            assertEquals(9, recovered.targetEndByte)
        }
    }

    @Test fun aLateOlderAcousticResultAndAnEstimatedCueCannotReplaceANewerAnchor() {
        val windows = mutableListOf<PocketCaptionWindow>()
        newCapture(windows).use { capture ->
            capture.appendText("One. Two. Three. Four.")
            capture.accept(VoicePcmChunk(FloatArray(30_000), wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
            val first = windows.single()
            capture.accept(VoicePcmChunk(FloatArray(24_000), wordCues = listOf(VoiceWordCue(5, 9, 24_000, 48_000))))
            val second = windows.last()
            capture.aligned(second, listOf(measured(5, 9, 24_480, 48_480)))
            capture.aligned(first, listOf(measured(0, 4, 240, 29_000)))
            capture.aligned(second, listOf(VoiceWordCue(5, 9, 24_000, 53_000, VoiceWordCueProvenance.ESTIMATED)))
            capture.accept(VoicePcmChunk(FloatArray(24_480), wordCues = listOf(VoiceWordCue(10, 16, 48_000, 72_000))))
            assertEquals(3, windows.size)
            assertEquals(42_480L, windows.last().startFrame)
            assertEquals(78_480L, windows.last().endFrame)
        }
    }

    @Test fun theFinalUnreportedTailUsesItsAcceptedEarlierAudioBoundary() {
        for (sealed in listOf(false, true)) {
            val windows = mutableListOf<PocketCaptionWindow>()
            PocketCaptionCapture(true, { _, _, _, _, _, _ -> }, {}, 6_000, sealedPhrase = sealed, submitNeighborhood = windows::add).use { capture ->
                capture.appendText("One. Two.")
                capture.accept(VoicePcmChunk(FloatArray(30_000), wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
                capture.aligned(windows.single(), listOf(measured(0, 4, 480, 16_000)))
                capture.accept(VoicePcmChunk(FloatArray(10_000)))
                capture.finish()
                val tail = windows.last()
                assertEquals(10_000L, tail.startFrame)
                assertEquals(40_000L, tail.endFrame)
                assertEquals(" Two.", "One. Two.".toByteArray().copyOfRange(tail.targetStartByte, tail.targetEndByte).decodeToString())
                assertTrue("The actual 17,000-frame tail onset cannot be clipped at the old 18,000-frame cut", tail.startFrame < 17_000L)
            }
        }
    }

    @Test fun anAnchorOutsideRetainedAudioCannotKeepShiftingFreshSearches() {
        val windows = mutableListOf<PocketCaptionWindow>()
        newCapture(windows).use { capture ->
            capture.appendText("One. Two. Three.")
            capture.accept(VoicePcmChunk(FloatArray(30_000), wordCues = listOf(VoiceWordCue(0, 4, 0, 24_000))))
            capture.aligned(windows.single(), listOf(measured(0, 4, 480, 29_000)))
            repeat(9) { capture.accept(VoicePcmChunk(FloatArray(24_000))) }
            capture.accept(VoicePcmChunk(FloatArray(0), wordCues = listOf(VoiceWordCue(5, 9, 216_000, 234_000))))
            val fresh = windows.last()
            assertEquals(204_000L, fresh.startFrame)
            assertEquals(246_000L, fresh.endFrame)
            assertEquals(12_000, fresh.leadingContextFrames)
        }
    }

    @Test fun missingSdkWordsRemainMandatoryInsideUtf8NeighborSource() {
        val windows = mutableListOf<PocketCaptionWindow>()
        newCapture(windows).use { capture ->
            capture.appendText("Olá café. Já voltou. Até logo.")
            capture.accept(VoicePcmChunk(FloatArray(30_000), wordCues = listOf(VoiceWordCue(5, 11, 12_000, 24_000))))
            val first = windows.single()
            val target = requireNotNull(first.neighborhood)
            assertEquals("Olá café.", first.text.toByteArray().copyOfRange(target.targetStartByte, target.targetEndByte).decodeToString())
            assertTrue(first.text.endsWith("Já"))
            assertFalse(first.text.contains("logo"))
        }
    }

    @Test fun byteBudgetCannotTurnAFragmentOfALongAdjacentWordIntoKnownSource() {
        val windows = mutableListOf<PocketCaptionWindow>()
        val huge = "á".repeat(400)
        val text = "$huge One. Two."
        val firstStart = "$huge ".toByteArray().size
        val secondStart = "$huge One. ".toByteArray().size
        newCapture(windows).use { capture ->
            capture.appendText(text)
            // The oversized initial target is rejected; its following source byte
            // position still must not cause the bounded read to admit its suffix.
            capture.accept(VoicePcmChunk(FloatArray(30_000), wordCues = listOf(VoiceWordCue(0, huge.toByteArray().size, 0, 24_000))))
            capture.accept(VoicePcmChunk(FloatArray(24_000), wordCues = listOf(VoiceWordCue(firstStart, firstStart + 4, 24_000, 48_000))))
            capture.finish()
        }
        val target = windows.first { it.targetStartByte == firstStart }
        assertEquals("One. Two.", target.text)
        assertEquals(firstStart, target.startByte)
        assertTrue(target.startByte < secondStart)
    }

    private fun newCapture(windows: MutableList<PocketCaptionWindow>, submitted: (PocketCaptionWindow) -> Unit = {}): PocketCaptionCapture =
        PocketCaptionCapture(
            true,
            { _, _, _, _, _, _ -> error("The known-source contract must be retained") },
            {},
            acousticContextFrames = 6_000,
            submitNeighborhood = { window ->
                windows += window
                submitted(window)
            }
        )

    private fun measured(startByte: Int, endByte: Int, start: Long, end: Long) =
        VoiceWordCue(startByte, endByte, start, end, VoiceWordCueProvenance.FORCED_ALIGNMENT)
}
