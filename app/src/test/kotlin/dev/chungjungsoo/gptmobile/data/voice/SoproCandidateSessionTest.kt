package dev.chungjungsoo.gptmobile.data.voice

import java.util.SplittableRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproCandidateSessionTest {
    @Test
    fun noiseIsSeededFiniteAndZeroInPaddedFrames() {
        val plan = SoproHostContract.plan(IntArray(235), IntArray(24))
        val first = SoproLiteRtCandidateSession.noise(plan, SplittableRandom(31)) {}
        val second = SoproLiteRtCandidateSession.noise(plan, SplittableRandom(31)) {}
        assertArrayEquals(first, second, 0f)
        assertTrue(first.all(Float::isFinite))
        assertTrue(first.any { abs(it) > 1f })
        for (band in 0 until 100) {
            val start = band * plan.frameCapacity
            assertTrue(first.copyOfRange(start + plan.validFrames, start + plan.frameCapacity).all { it == 0f })
        }
    }

    @Test
    fun suppressedNativeCleanupFailureIsNotLost() {
        val error = IllegalArgumentException("synthesis")
        error.addSuppressed(IllegalStateException("outer", SoproGraphRetirementFailure(Any(), IllegalStateException("native close"))))
        assertTrue(SoproLiteRtCandidateSession.hasRetirementFailure(error))
        assertFalse(SoproLiteRtCandidateSession.hasRetirementFailure(IllegalArgumentException("ordinary failure")))
    }

    @Test
    fun postprocessTrimsSilenceAndBoundsOutput() {
        val raw = FloatArray(48_000)
        for (i in 12_000 until 24_000) raw[i] = (1.2 * sin(2 * PI * 220 * i / 24_000)).toFloat()
        val pcm = SoproPcmPostprocess.apply(raw, -23.0) {}
        assertTrue(pcm.size < raw.size)
        assertTrue(pcm.size > 12_000)
        assertTrue(pcm.all { it.isFinite() && abs(it) < 1f })
        assertTrue(pcm.any { abs(it) > .9f })
        assertEquals(0f, pcm.last(), 0f)
    }

    @Test
    fun postprocessRejectsInvalidOrConstantGraphAudio() {
        for (invalid in listOf(FloatArray(4_800), FloatArray(4_800) { .3f }, FloatArray(4_800) { Float.NaN }, FloatArray(4_800) { if (it % 2 == 0) 10f else -10f })) {
            assertTrue(runCatching { SoproPcmPostprocess.apply(invalid, -23.0) {} }.isFailure)
        }
    }
}
