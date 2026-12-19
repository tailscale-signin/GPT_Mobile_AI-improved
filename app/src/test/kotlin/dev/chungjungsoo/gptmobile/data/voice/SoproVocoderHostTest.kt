package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproVocoderHostTest {
    @Test
    fun inverseDcSpectrumAndCenterCropMatchOverlapEnvelope() {
        val frames = 6
        val features = FloatArray(frames * 1_026) { index -> if (index % 1_026 < 513) -100f else 0f }
        for (frame in 0 until frames) features[frame * 1_026] = 0f
        val pcm = SoproVocoderHost.reconstruct(features, frames) {}
        assertEquals(5 * 256, pcm.size)
        // Independent scalar overlap-add for the DC spectrum (one / FFT).
        for (i in pcm.indices) {
            var numerator = 0.0
            var denominator = 0.0
            for (frame in 0 until frames) {
                val j = i + 512 - frame * 256
                if (j in 0 until 1_024) {
                    val w = .5 - .5 * kotlin.math.cos(2 * kotlin.math.PI * j / 1_024)
                    numerator += w / 1_024
                    denominator += w * w
                }
            }
            assertEquals(numerator / denominator, pcm[i].toDouble(), 1e-7)
        }
    }

    @Test
    fun partialTailReplaysRealFramesAndRetainsOnlyRemainder() {
        val frames = 133
        val mel = FloatArray(100 * frames) { (it % frames).toFloat() }
        val calls = mutableListOf<Pair<SoproVocoderHost.Mode, Float>>()
        val result = SoproVocoderHost.streamFeatures(mel, frames, {}) { mode, inputs ->
            calls += mode to inputs.first().first()
            val count = when (mode) {
                SoproVocoderHost.Mode.START -> 37
                SoproVocoderHost.Mode.STEP -> 64
                SoproVocoderHost.Mode.FLUSH -> 27
            }
            val features = FloatArray(count * 1_026) { calls.size.toFloat() }
            if (mode == SoproVocoderHost.Mode.FLUSH) listOf(features) else listOf(features, FloatArray(600), FloatArray(24_576), FloatArray(12_288))
        }
        assertEquals(listOf(0f, 64f, 5f, 69f), calls.take(4).map { it.second })
        assertEquals(frames * 1_026, result.size)
        assertEquals(1f, result[36 * 1_026], 0f)
        assertEquals(2f, result[100 * 1_026], 0f)
        assertEquals(4f, result[105 * 1_026], 0f)
        assertEquals(5f, result[106 * 1_026], 0f)
        assertTrue(runCatching { SoproVocoderHost.streamFeatures(mel, frames, { throw CancellationException() }) { _, _ -> error("native") } }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun melContextAndOfflineMaskDoNotExposeOtherReferenceFrames() {
        val plan = SoproHostContract.plan(IntArray(235), intArrayOf(1, 2))
        val solved = FloatArray(100 * plan.frameCapacity) { (it % plan.frameCapacity).toFloat() }
        val mel = SoproVocoderHost.extractMel(plan, solved, FloatArray(100) { 1f }, FloatArray(100) { 2f })
        assertEquals(4_000, mel.size)
        assertEquals(1_813f, mel.first(), 0f)
        assertEquals(1_891f, mel[39], 0f)
        val offline = SoproVocoderHost.offlineInput(mel, 40)
        assertEquals(40f, offline.mask.sum(), 0f)
        assertEquals(mel[40], offline.mel[1_024], 0f)
        assertEquals(0f, offline.mel[40], 0f)
        assertTrue(runCatching { SoproVocoderHost.reconstruct(FloatArray(2 * 1_026) { Float.NaN }, 2) {} }.exceptionOrNull() is IllegalArgumentException)
    }
}
