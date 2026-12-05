package dev.chungjungsoo.gptmobile.data.voice

import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSpeechVolumeTest {
    @Test fun neutralSpeechKeepsEveryFrameAndDoesNotRewriteSynthesisSamples() {
        val source = floatArrayOf(-1f, -.8f, -.01f, 0f, .01f, .8f, 1f)
        val original = source.copyOf()
        val output = FloatArray(source.size)
        VoiceSpeechGain(1f, 24_000).apply(source, 0, source.size, 1f, output)
        assertArrayEquals(original, source, 0f)
        assertArrayEquals(original, output, 0f)
    }

    @Test fun boostRaisesQuietSpeechWithASymmetricMonotonicBoundWithoutClippingPeaks() {
        val source = FloatArray(2_001) { (it - 1_000) / 1_000f }
        val output = FloatArray(source.size)
        VoiceSpeechGain(2f, 24_000).apply(source, 0, source.size, 2f, output)
        assertTrue(output.all { it.isFinite() && abs(it) <= 1f })
        assertTrue(output.asList().zipWithNext().all { (before, after) -> before < after })
        for (index in 0 until 1_000) assertEquals(-output[index], output[output.lastIndex - index], 0f)
        assertTrue(output[1_100] > source[1_100] * 1.8f)
        assertEquals(-1f, output.first(), 0f)
        assertEquals(1f, output.last(), 0f)
    }

    @Test fun liveGainRampIsIndependentOfPacketBoundariesAndReachesMuteWithoutDroppingAudio() {
        val source = FloatArray(480) { .1f }
        val whole = FloatArray(source.size)
        VoiceSpeechGain(0f, 24_000).apply(source, 0, source.size, 2f, whole)
        val gain = VoiceSpeechGain(0f, 24_000)
        val partitioned = listOf(73, 101, 306).flatMap { size ->
            FloatArray(size).also { gain.apply(source, 0, size, 2f, it) }.toList()
        }.toFloatArray()
        assertArrayEquals(whole, partitioned, 0f)
        assertTrue(whole[0] in 0f..0.001f)
        assertEquals(whole[239], whole.last(), 0f)
        assertTrue(whole[239] > .18f)
        val muted = FloatArray(480)
        gain.apply(source, 0, source.size, 0f, muted)
        assertTrue(muted.take(239).all { it > 0f })
        assertTrue(muted.drop(239).all { it == 0f })
    }

    @Test fun attenuationAndInvalidSettingsNeverCreateNonFiniteOrOutOfRangeOutput() {
        val source = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -2f, -.4f, .4f, 2f)
        val output = FloatArray(source.size)
        VoiceSpeechGain(.5f, 24_000).apply(source, 0, source.size, .5f, output)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, -.5f, -.2f, .2f, .5f), output, 0f)
        assertEquals(1f, VoiceSpeechVolume.normalize(Float.NaN), 0f)
        assertEquals(1f, VoiceSpeechVolume.normalize(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, VoiceSpeechVolume.normalize(-1f), 0f)
        assertEquals(2f, VoiceSpeechVolume.normalize(99f), 0f)
        assertEquals(1f, VoiceSpeechVolume.platform(2f), 0f)
        assertEquals(.5f, VoiceSpeechVolume.platform(.5f), 0f)
    }
}
