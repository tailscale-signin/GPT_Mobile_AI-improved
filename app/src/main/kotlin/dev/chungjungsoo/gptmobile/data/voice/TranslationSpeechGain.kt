package dev.chungjungsoo.gptmobile.data.voice

import kotlin.math.sqrt

/** Bounded, per-capture gain for local translation. Platform noise suppression remains active. */
internal class TranslationSpeechGain {
    private var noiseRms = .004f
    private var gain = 1f

    fun process(samples: FloatArray): FloatArray {
        if (samples.isEmpty()) return samples
        val rms = sqrt(samples.sumOf { (it * it).toDouble() } / samples.size).toFloat()
        if (!rms.isFinite()) return samples
        // Follow falling noise quickly and rising noise slowly to avoid treating
        // the beginning of a quiet utterance as the new noise floor.
        noiseRms += (rms - noiseRms) * if (rms < noiseRms) .15f else .002f
        val speechLikely = rms > maxOf(.0015f, noiseRms * 1.8f)
        val target = if (speechLikely) (.07f / rms.coerceAtLeast(.001f)).coerceIn(1f, 3f) else 1f
        gain += (target - gain) * if (target < gain) .4f else .12f
        return FloatArray(samples.size) { index -> (samples[index] * gain).coerceIn(-1f, 1f) }
    }
}
