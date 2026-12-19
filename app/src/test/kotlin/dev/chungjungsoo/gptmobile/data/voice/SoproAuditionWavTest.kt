package dev.chungjungsoo.gptmobile.data.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproAuditionWavTest {
    @Test
    fun exactPcm16ReferenceRoundTrip() {
        val input = FloatArray(240_000) { if (it % 2 == 0) .25f else -.25f }
        val wav = SoproAuditionWav.encode(input)
        val decoded = SoproAuditionWav.readReference(wav.inputStream()) {}
        assertEquals(input.size, decoded.size)
        assertTrue(decoded.contentEquals(input))
    }

    @Test
    fun rejectNonMonoWrongRateTruncatedAndConstantReference() {
        val good = SoproAuditionWav.encode(FloatArray(240_000) { if (it % 2 == 0) .25f else -.25f })
        val stereo = good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(22, 2) }
        val wrongRate = good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(24, 16_000) }
        val constant = SoproAuditionWav.encode(FloatArray(240_000))
        val short = SoproAuditionWav.encode(FloatArray(12_000) { if (it % 2 == 0) .25f else -.25f })
        for (invalid in listOf(stereo, wrongRate, good.copyOf(good.size - 1), constant, short)) {
            assertTrue(runCatching { SoproAuditionWav.decodeReference(invalid) }.isFailure)
        }
        assertTrue(runCatching { SoproAuditionWav.readReference(good.inputStream()) { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    }
}
