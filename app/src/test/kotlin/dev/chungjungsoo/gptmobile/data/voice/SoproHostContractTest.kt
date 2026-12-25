package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproHostContractTest {
    private val reference = IntArray(235) { it }

    @Test
    fun fsqRadicesTiesAndMaximumToken() {
        val logits = FloatArray(235 * 27)
        for (digit in intArrayOf(6, 11, 16, 21, 26)) logits[digit] = 1f
        val tokens = SoproHostContract.decodeReference(logits)
        assertEquals(4_374, tokens[0])
        assertTrue(tokens.drop(1).all { it == 0 })
        logits[27 + 8] = 2f
        assertEquals(7, SoproHostContract.decodeReference(logits)[1])
        logits[0] = Float.NaN
        assertTrue(runCatching { SoproHostContract.decodeReference(logits) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun shortAndLongBucketsUseActualTokenAndFrameLengths() {
        fun plan(count: Int) = SoproHostContract.plan(reference, IntArray(count) { 4_374 })
        assertEquals(SoproHostContract.VocoderPath.OFFLINE, plan(23).vocoderPath)
        assertEquals(SoproHostContract.VocoderPath.STREAMING, plan(24).vocoderPath)
        assertEquals(512, plan(277).tokenCapacity)
        assertEquals(2_048, plan(277).frameCapacity)
        assertEquals(1_024, plan(278).tokenCapacity)
        assertEquals(4_096, plan(704).frameCapacity)
        val shape = plan(11)
        assertEquals(982, shape.validFrames)
        assertEquals(245, shape.frameToken(981))
        assertEquals(0f, shape.tokenMask[246], 0f)
        assertEquals(-10_000f, shape.keyBias[982], 0f)
        assertTrue(runCatching { plan(705) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { SoproHostContract.plan(reference, intArrayOf(4_375)) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun oneHotInputsAreMaskedAndRespectCancellation() {
        val plan = SoproHostContract.plan(reference, intArrayOf(4_374))
        val tokens = plan.tokenOneHot {}
        val frames = plan.frameOneHot {}
        assertEquals(512 * SoproHostContract.ACOUSTIC_TOKEN_ROWS, tokens.size)
        assertEquals(1f, tokens[235 * SoproHostContract.ACOUSTIC_TOKEN_ROWS + 4_374], 0f)
        assertEquals(0f, tokens[236 * SoproHostContract.ACOUSTIC_TOKEN_ROWS], 0f)
        assertEquals(1f, frames[(plan.validFrames - 1) * 512 + 235], 0f)
        assertEquals(0f, frames[plan.validFrames * 512], 0f)
        assertEquals(1f, frames[plan.validFrames * 512 + 235], 0f)
        assertEquals(1f, plan.conditionMask[937], 0f)
        assertEquals(0f, plan.conditionMask[938], 0f)
        assertEquals(4L * (tokens.size + frames.size), plan.oneHotBytes)
        assertTrue(runCatching { plan.frameOneHot { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun twoStepSolverRemasksReferenceAndDoesNotTouchPadding() {
        val plan = SoproHostContract.plan(reference, IntArray(24))
        val noise = FloatArray(100 * plan.frameCapacity) { .5f }
        val mel = FloatArray(100 * 938) { .75f }
        val times = mutableListOf<Float>()
        val result = SoproHostContract.solve(plan, noise, mel, {}) { state, time ->
            times += time
            assertEquals(0f, state[plan.validFrames], 0f)
            assertEquals(0f, state[2 * plan.frameCapacity - 1], 0f)
            if (times.size == 2) assertEquals((1f - (1f - 1e-6f) * time) * .5f + time * .75f, state[0], 1e-6f)
            FloatArray(state.size) { 2f }
        }
        assertEquals(listOf(0f, .29289323f), times)
        assertEquals(.75f, result[0], 0f)
        assertEquals(2.5f, result[938], 1e-6f)
        assertEquals(0f, result[plan.validFrames], 0f)
        assertEquals(.5f, noise[plan.validFrames], 0f)
        val paddedMel = plan.padReferenceMel(mel)
        assertEquals(.75f, paddedMel[plan.frameCapacity], 0f)
        assertEquals(0f, paddedMel[938], 0f)
        val mu = plan.maskCondition(FloatArray(noise.size) { 3f })
        assertEquals(3f, mu[plan.validFrames - 1], 0f)
        assertEquals(0f, mu[plan.validFrames], 0f)
        assertEquals(.5f, noise[938], 0f)
        assertTrue(runCatching { SoproHostContract.solve(plan, noise, mel, {}) { _, _ -> FloatArray(1) } }.exceptionOrNull() is IllegalArgumentException)
    }
}
