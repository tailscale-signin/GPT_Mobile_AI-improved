package dev.chungjungsoo.gptmobile.data.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproExportedSignalTest {
    @Test
    fun receiptMeasuresExactlyTheQuantizedWavIncludingNearClippingAndPauses() {
        val raw = FloatArray(480 * 8)
        for (i in 480 until 960) raw[i] = if (i % 2 == 0) .123456f else -.123456f
        for (i in 1_920 until 2_400) raw[i] = if (i % 2 == 0) .9998f else -.9998f
        val (wav, metrics) = SoproAuditionWav.encodeMeasured(raw) {}
        val data = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        val exported = FloatArray(raw.size) { data.getShort(44 + 2 * it).toFloat() / 32_768f }
        assertEquals(SoproSignalMetrics.measure(exported), metrics)
        assertEquals(960, metrics.internalQuietFrames)
        assertEquals(960, metrics.longestInternalQuietFrames)
        assertEquals(480, metrics.nearClippedFrames)
        assertTrue(metrics.peak < 1f)
    }

    @Test
    fun quantizationToFullNegativeScaleFailsEvenBeforeExport() {
        assertTrue(runCatching { SoproAuditionWav.encodeMeasured(floatArrayOf(-.999999f, .25f)) {} }.exceptionOrNull() is IllegalArgumentException)
    }
}
