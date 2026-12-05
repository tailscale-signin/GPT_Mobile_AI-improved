package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproSignalMetricsTest {
    @Test
    fun distinguishesInternalQuietFromLeadingAndTrailingSilence() {
        val pcm = FloatArray(480 * 10)
        for (i in 480 * 2 until 480 * 4) pcm[i] = if (i % 2 == 0) .2f else -.2f
        for (i in 480 * 6 until 480 * 8) pcm[i] = if (i % 2 == 0) .3f else -.3f
        val result = SoproSignalMetrics.measure(pcm)
        assertEquals(4_800, result.frames)
        assertEquals(200L, result.durationMs)
        assertEquals(960, result.internalQuietFrames)
        assertEquals(960, result.longestInternalQuietFrames)
        assertEquals(.3f, result.peak, 0f)
        assertEquals(.6f, result.maxSampleJump, 0f)
        assertEquals(0.0, result.dc, 1e-9)
        assertEquals(.161245, result.rms, 1e-6)
        assertEquals(2.0, result.realTimeFactor(400), 1e-9)
    }

    @Test
    fun rejectsConstantInvalidAndUnboundedSignals() {
        for (pcm in listOf(FloatArray(0), FloatArray(480), FloatArray(480) { .2f }, floatArrayOf(Float.NaN), floatArrayOf(-1f, 1f), FloatArray(720_001))) {
            assertTrue(runCatching { SoproSignalMetrics.measure(pcm) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun countsNearClippingAndHonorsCancellation() {
        val pcm = FloatArray(960) { if (it % 2 == 0) .9995f else -.2f }
        val metrics = SoproSignalMetrics.measure(pcm)
        assertEquals(480, metrics.nearClippedFrames)
        assertTrue(metrics.acRms > .5)
        assertTrue(runCatching { SoproSignalMetrics.measure(pcm) { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    }
}
