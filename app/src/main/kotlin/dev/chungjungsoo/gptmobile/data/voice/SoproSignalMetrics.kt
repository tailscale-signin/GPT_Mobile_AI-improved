package dev.chungjungsoo.gptmobile.data.voice

import kotlin.math.abs
import kotlin.math.sqrt

/** Numeric observations only: no inference about intelligibility, accent or naturalness. */
internal data class SoproSignalMetrics(
    val frames: Int,
    val rms: Double,
    val acRms: Double,
    val dc: Double,
    val peak: Float,
    val nearClippedFrames: Int,
    val maxSampleJump: Float,
    val internalQuietFrames: Int,
    val longestInternalQuietFrames: Int
) {
    val durationMs: Long get() = frames.toLong() * 1_000 / 24_000
    fun realTimeFactor(elapsedMs: Long): Double {
        require(elapsedMs >= 0)
        return elapsedMs * 24.0 / frames
    }

    companion object {
        private const val WINDOW = 480
        private const val QUIET_RMS = .00316227766

        fun measure(pcm: FloatArray, checkActive: () -> Unit = {}): SoproSignalMetrics {
            require(pcm.size in 1..720_000) { "SOPRO_MEASUREMENT_SIZE" }
            var sum = 0.0
            var squares = 0.0
            var peak = 0f
            var clipped = 0
            var jump = 0f
            for (i in pcm.indices) {
                if (i % 4_096 == 0) checkActive()
                val value = pcm[i]
                require(value.isFinite() && abs(value) < 1f) { "SOPRO_MEASUREMENT_PCM" }
                sum += value
                squares += value.toDouble() * value
                peak = maxOf(peak, abs(value))
                if (abs(value) >= .999f) clipped++
                if (i > 0) jump = maxOf(jump, abs(value - pcm[i - 1]))
            }
            val dc = sum / pcm.size
            val ac = sqrt((squares / pcm.size - dc * dc).coerceAtLeast(0.0))
            require(ac >= 1e-5) { "SOPRO_MEASUREMENT_NO_VARIATION" }
            // Count quiet intervals only when bounded by non-quiet audio on both sides.
            // Leading and trailing silence cannot be mistaken for an internal stutter.
            var observedVoice = false
            var pendingQuiet = 0
            var totalQuiet = 0
            var longest = 0
            for (start in pcm.indices step WINDOW) {
                checkActive()
                val end = minOf(start + WINDOW, pcm.size)
                var power = 0.0
                for (i in start until end) power += pcm[i].toDouble() * pcm[i]
                if (sqrt(power / (end - start)) < QUIET_RMS) {
                    if (observedVoice) pendingQuiet += end - start
                } else {
                    if (observedVoice) {
                        totalQuiet += pendingQuiet
                        longest = maxOf(longest, pendingQuiet)
                    }
                    observedVoice = true
                    pendingQuiet = 0
                }
            }
            checkActive()
            return SoproSignalMetrics(pcm.size, sqrt(squares / pcm.size), ac, dc, peak, clipped, jump, totalQuiet, longest)
        }
    }
}
