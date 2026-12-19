package dev.chungjungsoo.gptmobile.data.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/**
 * Host reconstruction of Sopro's frame-major log-magnitude/phase output.
 * The candidate buffers one phrase, so the same overlap-add can be used for
 * either vocoder path. FFT normalization and center crop are explicit.
 */
internal object SoproVocoderHost {
    const val FFT = 1_024
    const val HOP = 256
    const val BINS = FFT / 2 + 1
    const val FEATURES = BINS * 2
    const val CONTEXT_SAMPLES = 32 * HOP
    private val hann = FloatArray(FFT) { (.5 - .5 * cos(2 * PI * it / FFT)).toFloat() }

    fun reconstruct(features: FloatArray, frames: Int, checkActive: () -> Unit): FloatArray {
        require(frames in 2..2_848 && features.size == frames * FEATURES) { "SOPRO_VOCODER_FEATURE_SHAPE" }
        val size = (frames - 1) * HOP + FFT
        val ola = FloatArray(size)
        val envelope = FloatArray(size)
        val real = FloatArray(FFT)
        val imag = FloatArray(FFT)
        for (frame in 0 until frames) {
            checkActive()
            val base = frame * FEATURES
            for (k in 0 until BINS) {
                val logMag = features[base + k]
                val phase = features[base + BINS + k]
                require(logMag.isFinite() && phase.isFinite()) { "SOPRO_VOCODER_FEATURE_INVALID" }
                val magnitude = exp(minOf(logMag, ln(100f)))
                real[k] = magnitude * cos(phase)
                imag[k] = if (k == 0 || k == FFT / 2) 0f else magnitude * sin(phase)
                if (k in 1 until FFT / 2) {
                    real[FFT - k] = real[k]
                    imag[FFT - k] = -imag[k]
                }
            }
            inverse(real, imag)
            val offset = frame * HOP
            for (i in 0 until FFT) {
                val weight = hann[i]
                ola[offset + i] += real[i] * weight
                envelope[offset + i] += weight * weight
            }
        }
        return FloatArray((frames - 1) * HOP) { i ->
            val index = i + FFT / 2
            (ola[index] / maxOf(envelope[index], 1e-8f)).also { require(it.isFinite()) { "SOPRO_ISTFT_NONFINITE" } }
        }
    }

    /** Unnormalized forward inputs, normalized inverse output; reusable arrays owned by caller. */
    private fun inverse(real: FloatArray, imag: FloatArray) {
        var j = 0
        for (i in 1 until FFT) {
            var bit = FFT / 2
            while (j and bit != 0) {
                j = j xor bit
                bit /= 2
            }
            j = j xor bit
            if (i < j) {
                val r = real[i]
                val m = imag[i]
                real[i] = real[j]
                imag[i] = imag[j]
                real[j] = r
                imag[j] = m
            }
        }
        var length = 2
        while (length <= FFT) {
            val half = length / 2
            for (k in 0 until half) {
                val angle = 2 * PI * k / length
                val c = cos(angle).toFloat()
                val s = sin(angle).toFloat()
                var i = k
                while (i < FFT) {
                    val paired = i + half
                    val r = real[paired] * c - imag[paired] * s
                    val m = real[paired] * s + imag[paired] * c
                    real[paired] = real[i] - r
                    imag[paired] = imag[i] - m
                    real[i] += r
                    imag[i] += m
                    i += length
                }
            }
            length *= 2
        }
        for (i in 0 until FFT) real[i] /= FFT.toFloat()
    }

    /** Context samples are discarded only after overlap-add and center cropping. */
    fun generatedAudio(features: FloatArray, frames: Int, checkActive: () -> Unit): FloatArray {
        val pcm = reconstruct(features, frames, checkActive)
        require(pcm.size > CONTEXT_SAMPLES) { "SOPRO_VOCODER_NO_GENERATED_AUDIO" }
        checkActive()
        return pcm.copyOfRange(CONTEXT_SAMPLES, pcm.size)
    }

    /** Band-major denormalized mel containing the last reference frames plus generated frames. */
    fun extractMel(plan: SoproHostContract.AcousticPlan, solved: FloatArray, mean: FloatArray, std: FloatArray): FloatArray {
        require(solved.size == 100 * plan.frameCapacity && solved.all(Float::isFinite))
        require(mean.size == 100 && std.size == 100 && mean.all(Float::isFinite) && std.all { it.isFinite() && it > 0f })
        val start = SoproHostContract.REFERENCE_FRAMES - SoproHostContract.VOCODER_CONTEXT
        return FloatArray(100 * plan.vocoderFrames) { i ->
            val band = i / plan.vocoderFrames
            val frame = start + i % plan.vocoderFrames
            (solved[band * plan.frameCapacity + frame] * std[band] + mean[band]).also { require(it.isFinite()) }
        }
    }

    data class OfflineInput(val mel: FloatArray, val mask: FloatArray)

    fun offlineInput(mel: FloatArray, frames: Int): OfflineInput {
        require(frames in 2..1_024 && mel.size == 100 * frames && mel.all(Float::isFinite))
        val padded = FloatArray(100 * 1_024)
        for (band in 0 until 100) mel.copyInto(padded, band * 1_024, band * frames, (band + 1) * frames)
        return OfflineInput(padded, FloatArray(1_024) { if (it < frames) 1f else 0f })
    }

    internal enum class Mode { START, STEP, FLUSH }

    /** Start/step return features plus 3 neural states; flush returns just features. */
    fun streamFeatures(
        mel: FloatArray,
        frames: Int,
        checkActive: () -> Unit,
        invoke: (Mode, List<FloatArray>) -> List<FloatArray>
    ): FloatArray {
        require(frames in 128..2_848 && mel.size == 100 * frames && mel.all(Float::isFinite))
        val features = FloatArray(frames * FEATURES)
        var written = 0
        fun chunk(start: Int): FloatArray {
            require(start >= 0 && start + 64 <= frames)
            return FloatArray(100 * 64).also { out ->
                for (band in 0 until 100) mel.copyInto(out, band * 64, band * frames + start, band * frames + start + 64)
            }
        }
        fun call(mode: Mode, inputs: List<FloatArray>): List<FloatArray> {
            checkActive()
            val out = invoke(mode, inputs)
            checkActive()
            val count = when (mode) {
                Mode.START -> 37
                Mode.STEP -> 64
                Mode.FLUSH -> 27
            }
            val sizes = if (mode == Mode.FLUSH) listOf(count * FEATURES) else listOf(count * FEATURES, 600, 24_576, 12_288)
            require(out.size == sizes.size && out.zip(sizes).all { (array, size) -> array.size == size && array.all(Float::isFinite) }) { "SOPRO_VOCODER_STATE" }
            return out
        }
        fun append(values: FloatArray, count: Int) {
            require(count > 0 && values.size >= count * FEATURES && written + count <= frames)
            values.copyInto(features, written * FEATURES, values.size - count * FEATURES)
            written += count
        }
        var out = call(Mode.START, listOf(chunk(0)))
        append(out[0], 37)
        for (block in 1 until frames / 64) {
            out = call(Mode.STEP, listOf(chunk(block * 64)) + out.drop(1))
            append(out[0], 64)
        }
        val remainder = frames % 64
        if (remainder > 0) {
            val replay = call(Mode.START, listOf(chunk(frames - 128)))
            out = call(Mode.STEP, listOf(chunk(frames - 64)) + replay.drop(1))
            append(out[0], remainder)
        }
        append(call(Mode.FLUSH, out.drop(1)).single(), 27)
        check(written == frames)
        return features
    }
}
