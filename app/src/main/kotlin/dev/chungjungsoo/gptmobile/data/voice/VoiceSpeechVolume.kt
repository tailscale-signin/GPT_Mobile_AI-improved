package dev.chungjungsoo.gptmobile.data.voice

import kotlin.math.abs

/** Per-app speech amplitude; Android's media/communication volume remains independent. */
internal object VoiceSpeechVolume {
    const val DEFAULT = 1f
    const val MAX = 2f

    fun normalize(value: Float): Float = value.takeIf(Float::isFinite)?.coerceIn(0f, MAX) ?: DEFAULT

    /** Android TTS owns its playback and only accepts attenuation, captured when speech is queued. */
    fun platform(value: Float): Float = normalize(value).coerceAtMost(1f)
}

/**
 * Playback-worker-owned gain. A 10 ms ramp avoids abrupt live volume steps without
 * inserting, deleting or delaying frames. Boost uses a symmetric, monotonic soft
 * limit: quiet samples gain up to 2x while full-scale samples remain at full scale.
 * Unity is bit-exact for valid PCM; no normalization or look-ahead changes the rhythm.
 */
internal class VoiceSpeechGain(initialVolume: Float, sampleRate: Int) {
    private val rampFrames = (sampleRate / 100).coerceAtLeast(1)
    private var current = VoiceSpeechVolume.normalize(initialVolume)
    private var target = current
    private var remaining = 0

    fun apply(samples: FloatArray, offset: Int, size: Int, volume: Float, output: FloatArray) {
        require(offset >= 0 && size >= 0 && size <= samples.size - offset && size <= output.size)
        val requested = VoiceSpeechVolume.normalize(volume)
        if (requested != target) {
            target = requested
            remaining = rampFrames
        }
        for (index in 0 until size) {
            if (remaining > 0) {
                current += (target - current) / remaining
                remaining--
                if (remaining == 0) current = target
            }
            val sample = samples[offset + index].takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f
            output[index] = if (current <= 1f) sample * current else sample * current / (1f + (current - 1f) * abs(sample))
        }
    }
}
