package dev.chungjungsoo.gptmobile.data.voice

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Kotlin mirror of the publisher's Sopro 2.2.0 host_postprocess.py.
 * Keep 10 ms frame arithmetic, strict comparisons, quantile interpolation,
 * trim order, output gain and 80 ms fade identical to the published contract.
 */
internal object SoproPcmPostprocess {
    const val RATE = 24_000
    const val MAX_SAMPLES = 704 * 1_024
    private const val WINDOW = RATE / 100
    private const val LEAD = RATE * 8 / 100
    private const val PRE_ONSET_MIN = RATE * 2 / 100
    private const val TRAIL = RATE * 30 / 100
    private const val FADE = RATE * 8 / 100
    private const val MIN_ONSET_WINDOW_COUNT = 6
    private const val MIN_ONSET_HITS = 5
    private const val ONSET_THRESHOLD_DB = -45.0
    private const val ONSET_OVER_FLOOR_DB = 15.0
    private const val SOFT_LIMIT_KNEE = .9f

    fun apply(raw: FloatArray, referenceDb: Double, checkActive: () -> Unit): FloatArray {
        require(raw.size in WINDOW..MAX_SAMPLES && referenceDb.isFinite() && referenceDb in -120.0..0.0) {
            "SOPRO_POSTPROCESS_INPUT"
        }
        var sum = 0.0
        var squares = 0.0
        for (i in raw.indices) {
            if (i % 4_096 == 0) checkActive()
            val value = raw[i]
            require(value.isFinite() && abs(value) <= 8f) { "SOPRO_RAW_PCM_INVALID" }
            sum += value
            squares += value.toDouble() * value
        }
        require(sqrt((squares / raw.size - (sum / raw.size).pow(2)).coerceAtLeast(0.0)) >= 1e-5) {
            "SOPRO_RAW_PCM_SILENT"
        }

        // The publisher uses output_gain(prompt_level_db=-19.8) with the
        // measured reference level; do not clamp it to an invented gain range.
        val gain = 10.0.pow((-23.0 - referenceDb) / 20.0)
        require(gain.isFinite() && gain > 0.0) { "SOPRO_OUTPUT_GAIN_INVALID" }
        val gainFloat = gain.toFloat()
        val gained = FloatArray(raw.size) { i ->
            if (i % 4_096 == 0) checkActive()
            (raw[i] * gainFloat).also { require(it.isFinite()) { "SOPRO_GAINED_PCM_INVALID" } }
        }

        val onset = speechOnset(gained, checkActive)
        val leadCut = onset?.let {
            minOf(maxOf(it - LEAD, 0), maxOf(0, it - PRE_ONSET_MIN))
        } ?: 0
        val leading = gained.copyOfRange(leadCut, gained.size)
        checkActive()
        val trailing = trimTrail(leading, checkActive)
        val limited = softLimit(trailing, checkActive)
        val result = fadeOut(limited)
        require(result.isNotEmpty() && result.all(Float::isFinite)) { "SOPRO_POSTPROCESS_OUTPUT" }
        checkActive()
        return result
    }

    /** NumPy mirror: floor(size / 240) complete windows; discard the trailing partial window. */
    private fun shortRms(samples: FloatArray, checkActive: () -> Unit): FloatArray {
        val frames = samples.size / WINDOW
        return FloatArray(frames) { frame ->
            checkActive()
            val start = frame * WINDOW
            var power = 0f
            for (i in start until start + WINDOW) {
                val sample = samples[i]
                power += sample * sample
            }
            sqrt(power / WINDOW)
        }
    }

    private fun onsetThreshold(rms: FloatArray): Double {
        val floor = 10.0.pow(ONSET_THRESHOLD_DB / 20.0)
        if (rms.size < 30) return floor
        val sorted = rms.sortedArray()
        val position = (sorted.size - 1) * .1
        val lower = position.toInt()
        val fraction = position - lower
        val quantile = sorted[lower].toDouble() +
            (sorted[minOf(lower + 1, sorted.lastIndex)].toDouble() - sorted[lower].toDouble()) * fraction
        val overFloor = 10.0.pow(ONSET_OVER_FLOOR_DB / 20.0)
        return maxOf(floor, quantile * overFloor)
    }

    private fun speechOnset(samples: FloatArray, checkActive: () -> Unit): Int? {
        if (samples.size < WINDOW * MIN_ONSET_WINDOW_COUNT) return null
        val rms = shortRms(samples, checkActive)
        if (rms.size < MIN_ONSET_WINDOW_COUNT) return null
        val threshold = onsetThreshold(rms)
        for (start in 0..rms.size - MIN_ONSET_WINDOW_COUNT) {
            checkActive()
            var hits = 0
            for (index in start until start + MIN_ONSET_WINDOW_COUNT) {
                if (rms[index].toDouble() > threshold) hits++
            }
            if (hits >= MIN_ONSET_HITS) return start * WINDOW
        }
        return null
    }

    private fun trimTrail(samples: FloatArray, checkActive: () -> Unit): FloatArray {
        val rms = shortRms(samples, checkActive)
        val threshold = onsetThreshold(rms)
        var lastAbove = -1
        for (index in rms.indices) {
            checkActive()
            if (rms[index].toDouble() > threshold) lastAbove = index
        }
        if (lastAbove < 0) return samples
        val end = minOf(samples.size, (lastAbove + 1) * WINDOW + TRAIL)
        return samples.copyOfRange(0, end)
    }

    private fun softLimit(samples: FloatArray, checkActive: () -> Unit): FloatArray =
        FloatArray(samples.size) { index ->
            if (index % 4_096 == 0) checkActive()
            val value = samples[index]
            val magnitude = abs(value)
            if (magnitude <= SOFT_LIMIT_KNEE) {
                value
            } else {
                val over = SOFT_LIMIT_KNEE +
                    (1f - SOFT_LIMIT_KNEE) *
                    tanh((magnitude - SOFT_LIMIT_KNEE) / (1f - SOFT_LIMIT_KNEE))
                if (value < 0f) -over else over
            }
        }

    private fun fadeOut(samples: FloatArray): FloatArray {
        if (samples.size <= 2 * FADE) return samples
        return samples.copyOf().also { output ->
            for (index in 0 until FADE) {
                output[output.lastIndex - index] *= index.toFloat() / (FADE - 1)
            }
        }
    }
}
