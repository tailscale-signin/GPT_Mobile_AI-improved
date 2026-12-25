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

    @Test fun aLouderSpeakerAfterQuietSpeechKeepsDistinctPeaksAndInvalidSamplesStayLocal() {
        val gain = TranslationSpeechGain()
        repeat(25) { gain.process(FloatArray(320) { .014f }) }
        val phrase = floatArrayOf(.65f, -.82f, .98f, Float.NaN, Float.NEGATIVE_INFINITY)
        val result = gain.process(phrase)
        assertTrue(result[0] < -result[1] && -result[1] < result[2])
        assertTrue(result.all { it.isFinite() && it in -1f..1f })
        assertEquals(0f, result[3], 0f)
        assertEquals(0f, result[4], 0f)
        assertTrue(gain.process(floatArrayOf(.02f)).single().isFinite())
    }
}
