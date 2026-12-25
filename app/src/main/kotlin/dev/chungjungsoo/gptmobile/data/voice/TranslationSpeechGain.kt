package dev.chungjungsoo.gptmobile.data.voice

import kotlin.math.sqrt

/** Bounded, per-capture gain for local translation. Platform noise suppression remains active. */
internal class TranslationSpeechGain {
    private var noiseRms = .004f
    private var gain = 1f

    fun process(samples: FloatArray): FloatArray {
        if (samples.isEmpty()) return samples
        var energy = 0.0
        var peak = 0f
        for (sample in samples) {
            if (!sample.isFinite()) continue
            val bounded = sample.coerceIn(-1f, 1f)
            peak = maxOf(peak, kotlin.math.abs(bounded))
            energy += bounded.toDouble() * bounded
        }
        val rms = sqrt(energy / samples.size).toFloat()
        // Follow falling noise quickly and rising noise slowly to avoid treating
        // the beginning of a quiet utterance as the new noise floor.
        noiseRms += (rms - noiseRms) * if (rms < noiseRms) .15f else .002f
        val speechLikely = rms > maxOf(.0015f, noiseRms * 1.8f)
        val target = if (speechLikely) (.07f / rms.coerceAtLeast(.001f)).coerceIn(1f, 3f) else 1f
        gain += (target - gain) * if (target < gain) .4f else .12f
        // A consonant or a louder second speaker can arrive immediately after
        // soft speech. Limit the complete buffer before it clips at the decoder.
        if (peak > 0f) gain = minOf(gain, 1f / peak)
        return FloatArray(samples.size) { index ->
            val sample = samples[index]
            if (sample.isFinite()) (sample * gain).coerceIn(-1f, 1f) else 0f
        }
    }
}
