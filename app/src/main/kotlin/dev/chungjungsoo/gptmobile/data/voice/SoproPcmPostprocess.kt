package dev.chungjungsoo.gptmobile.data.voice

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/** Bounded phrase conditioning; do not use limiting to disguise an invalid graph waveform. */
internal object SoproPcmPostprocess {
    const val RATE = 24_000
    const val MAX_SAMPLES = 704 * 1_024
    private const val WINDOW = 240
    private const val LEAD = 1_920
    private const val TRAIL = 7_200
    private const val FADE = 1_920

    fun apply(raw: FloatArray, referenceDb: Double, checkActive: () -> Unit): FloatArray {
        require(raw.size in WINDOW..MAX_SAMPLES && referenceDb.isFinite() && referenceDb in -120.0..0.0) { "SOPRO_POSTPROCESS_INPUT" }
        var sum = 0.0
        var squares = 0.0
        for (i in raw.indices) {
            if (i % 4_096 == 0) checkActive()
            val value = raw[i]
            require(value.isFinite() && abs(value) <= 8f) { "SOPRO_RAW_PCM_INVALID" }
            sum += value
            squares += value.toDouble() * value
        }
        require(sqrt((squares / raw.size - (sum / raw.size).pow(2)).coerceAtLeast(0.0)) >= 1e-5) { "SOPRO_RAW_PCM_SILENT" }
        // Bound amplification during experimental playback even with an unusually quiet reference.
        val gain = 10.0.pow(((-23.0 - referenceDb) / 20.0).coerceIn(-4.0, 1.0))
        val pcm = FloatArray(raw.size) { i ->
            if (i % 4_096 == 0) checkActive()
            (raw[i] * gain).toFloat()
        }
        val rms = FloatArray((pcm.size + WINDOW - 1) / WINDOW) { frame ->
            checkActive()
            val first = frame * WINDOW
            val last = minOf(first + WINDOW, pcm.size)
            var power = 0.0
            for (i in first until last) power += pcm[i].toDouble() * pcm[i]
            sqrt(power / (last - first)).toFloat()
        }
        val floor = 10.0.pow(-45.0 / 20.0).toFloat()
        val threshold = if (rms.size >= 30) {
            val q = rms.sortedArray()
            val position = (q.size - 1) * .1
            val index = position.toInt()
            val noise = q[index] + (q[minOf(index + 1, q.lastIndex)] - q[index]) * (position - index).toFloat()
            // A continuous voiced fixture must not be erased by the noise estimate.
            maxOf(floor, minOf(noise * 10.0.pow(15.0 / 20.0).toFloat(), q.last() * .5f))
        } else {
            floor
        }
        val firstActive = rms.indices.firstOrNull { start ->
            val end = minOf(start + 6, rms.size)
            end - start >= 5 && (start until end).count { rms[it] >= threshold } >= 5
        } ?: rms.indexOfFirst { it >= threshold }
        val lastActive = rms.indexOfLast { it >= threshold }
        require(firstActive >= 0 && lastActive >= firstActive) { "SOPRO_POSTPROCESS_NO_SPEECH" }
        val start = maxOf(0, firstActive * WINDOW - LEAD)
        val end = minOf(pcm.size, (lastActive + 1) * WINDOW + TRAIL)
        val result = FloatArray(end - start) { i ->
            if (i % 4_096 == 0) checkActive()
            val value = pcm[start + i]
            val magnitude = abs(value)
            val limited = if (magnitude <= .9f) magnitude else .9f + .1f * tanh((magnitude - .9f) / .1f)
            val signed = if (value < 0f) -limited else limited
            signed.coerceIn(-.9999f, .9999f)
        }
        if (result.size > 2 * FADE) {
            for (i in 0 until FADE) result[result.lastIndex - i] *= i.toFloat() / (FADE - 1)
        }
        checkActive()
        return result
    }
}
