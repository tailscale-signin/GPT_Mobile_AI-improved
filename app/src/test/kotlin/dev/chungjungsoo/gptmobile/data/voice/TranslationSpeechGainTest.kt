package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationSpeechGainTest {
    @Test fun silenceStaysSilentAndQuietSpeechIsAmplifiedWithinBounds() {
        val gain = TranslationSpeechGain()
        val silence = FloatArray(640)
        repeat(20) { assertArrayEquals(silence, gain.process(silence), 0f) }
        val quiet = FloatArray(640) { .012f }
        var output = quiet
        repeat(20) { output = gain.process(quiet) }
        assertTrue(output.first() > quiet.first())
        assertTrue(output.first() <= quiet.first() * 3f)
        assertEquals(.012f, quiet.first(), 0f)
    }

    @Test fun loudInputRemainsInRange() {
        val gain = TranslationSpeechGain()
        val output = gain.process(floatArrayOf(-1f, 1f))
        assertTrue(output.all { it in -1f..1f })
    }
}
