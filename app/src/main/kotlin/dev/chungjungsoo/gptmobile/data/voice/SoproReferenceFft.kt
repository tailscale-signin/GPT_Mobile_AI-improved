package dev.chungjungsoo.gptmobile.data.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Mixed-radix DIT FFT for the publisher's 1024- and 400-point spectral inputs.
 * One reusable plan is confined to a single synthesis owner. Intermediate
 * accumulation is FP32; source fixture parity is a separate qualification.
 */
internal class SoproReferenceFft(private val size: Int) {
    private val plan = Stage(size)
    private val real = FloatArray(size)
    private val imaginary = FloatArray(size)

    fun power(input: FloatArray, magnitudeOnly: Boolean): FloatArray {
        require(input.size == size && input.all(Float::isFinite))
        plan.forward(input, 0, 1, real, imaginary, 0)
        return FloatArray(size / 2 + 1) { k ->
            val power = real[k] * real[k] + imaginary[k] * imaginary[k]
            if (magnitudeOnly) kotlin.math.sqrt(power) else power
        }
    }

    private class Stage(private val size: Int) {
        private val radix = when {
            size == 1 -> 1
            size % 2 == 0 -> 2
            size % 5 == 0 -> 5
            else -> error("SOPRO_FFT_SIZE")
        }
        private val childSize = size / radix
        private val child = if (size > 1) Stage(childSize) else null
        private val cosine = FloatArray(size) { cos(2 * PI * it / size).toFloat() }
        private val sine = FloatArray(size) { -sin(2 * PI * it / size).toFloat() }
        private val tmpReal = FloatArray(size)
        private val tmpImag = FloatArray(size)

        fun forward(input: FloatArray, start: Int, stride: Int, outReal: FloatArray, outImag: FloatArray, offset: Int) {
            if (size == 1) {
                outReal[offset] = input[start]
                outImag[offset] = 0f
                return
            }
            val smaller = requireNotNull(child)
            for (part in 0 until radix) {
                smaller.forward(input, start + part * stride, stride * radix, outReal, outImag, offset + part * childSize)
            }
            for (k in 0 until size) {
                var re = 0f
                var im = 0f
                for (part in 0 until radix) {
                    val i = offset + part * childSize + k % childSize
                    val twiddle = part * k % size
                    re += outReal[i] * cosine[twiddle] - outImag[i] * sine[twiddle]
                    im += outReal[i] * sine[twiddle] + outImag[i] * cosine[twiddle]
                }
                tmpReal[k] = re
                tmpImag[k] = im
            }
            tmpReal.copyInto(outReal, offset)
            tmpImag.copyInto(outImag, offset)
        }
    }
}
