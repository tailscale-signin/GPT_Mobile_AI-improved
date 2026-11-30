package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproReferenceDspTest {
    @Test
    fun mixedRadixFftSeparatesExactToneAndDc() {
        for (size in listOf(400, 1_024)) {
            val fft = SoproReferenceFft(size)
            val samples = FloatArray(size) { (.2 * sin(2 * PI * 7 * it / size)).toFloat() }
            val power = fft.power(samples, false)
            assertEquals((size * .1).let { it * it }, power[7].toDouble(), .02)
            assertTrue(power.indices.filter { it != 7 }.all { power[it] < .001f })
            val dc = fft.power(FloatArray(size) { .5f }, true)
            assertEquals(size * .5f, dc[0], .001f)
            assertTrue(dc.drop(1).all { it < .001f })
        }
    }

    @Test
    fun referenceNormalizationIsBoundedAndRejectsInvalidAudio() {
        val samples = FloatArray(264_000) { (.02 * sin(2 * PI * 220 * it / 24_000)).toFloat() }
        val (fixed, level) = SoproReferenceDsp.normalize(samples) {}
        assertEquals(240_000, fixed.size)
        assertTrue(level.isFinite() && fixed.maxOrNull()!! > .02f && fixed.all { it.isFinite() && it in -1f..1f })
        for (invalid in listOf(FloatArray(240_000), FloatArray(240_000) { .2f }, FloatArray(120_000), samples.copyOf().apply { this[0] = Float.NaN })) {
            assertTrue(runCatching { SoproReferenceDsp.normalize(invalid) {} }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(runCatching { SoproReferenceDsp.normalize(samples) { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun twoPhaseResamplerRetainsKernelOrientationAndChecksCancellation() {
        val kernel = FloatArray(46).apply {
            this[0] = 1f
            this[24] = 1f
        }
        val input = floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f)
        val result = SoproReferenceDsp.resample(input, kernel, 0) {}
        assertTrue(result.contentEquals(floatArrayOf(1f, 2f, 4f, 5f)))
        assertTrue(runCatching { SoproReferenceDsp.resample(input, kernel, 0) { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    }
    @Test
    fun doubleAndFloatMixedRadixPathsAgreeOnExactToneWithinFloatRounding() {
        for (size in listOf(400, 1_024)) {
            val input = FloatArray(size) { (.125 * sin(2 * PI * 13 * it / size)).toFloat() }
            val doubleMagnitudeSquared = SoproReferenceFft(size).power(input, false)
            val floatMagnitude = SoproReferenceFft(size).power(input, true)
            assertEquals((size * .0625).let { it * it }, doubleMagnitudeSquared[13].toDouble(), .03)
            assertEquals(size * .0625, floatMagnitude[13].toDouble(), .02)
            assertTrue(doubleMagnitudeSquared.all(Float::isFinite))
            assertTrue(floatMagnitude.all(Float::isFinite))
        }
    }

}
