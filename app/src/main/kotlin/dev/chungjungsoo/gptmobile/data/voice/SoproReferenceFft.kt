package dev.chungjungsoo.gptmobile.data.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private fun soproFftRadix(size: Int): Int = when {
    size == 1 -> 1
    size % 2 == 0 -> 2
    size % 5 == 0 -> 5
    else -> error("SOPRO_FFT_SIZE")
}
import kotlin.math.sqrt

/**
 * Mixed-radix DIT FFT matching the publisher's two host precision paths:
 * speaker/semantic use the NumPy default double-precision transform then
 * cast magnitudes to FP32; acoustic uses the explicit FP32 power-of-two path.
 */
internal class SoproReferenceFft(private val size: Int) {
    private val floatPlan = FloatStage(size)
    private val floatReal = FloatArray(size)
    private val floatImaginary = FloatArray(size)
    private val doublePlan = DoubleStage(size)
    private val doubleReal = DoubleArray(size)
    private val doubleImaginary = DoubleArray(size)

    /** Speaker/semantic: magnitude^2 after a double FFT; acoustic: FP32 magnitude. */
    fun power(input: FloatArray, magnitudeOnly: Boolean): FloatArray {
        require(input.size == size && input.all(Float::isFinite))
        return if (magnitudeOnly) {
            floatPlan.forward(input, 0, 1, floatReal, floatImaginary, 0)
            FloatArray(size / 2 + 1) { k ->
                sqrt(floatReal[k] * floatReal[k] + floatImaginary[k] * floatImaginary[k])
            }
        } else {
            doublePlan.forward(input, 0, 1, doubleReal, doubleImaginary, 0)
            FloatArray(size / 2 + 1) { k ->
                val magnitude = sqrt(doubleReal[k] * doubleReal[k] + doubleImaginary[k] * doubleImaginary[k]).toFloat()
                magnitude * magnitude
            }
        }
    }

    private class FloatStage(private val size: Int) {
        private val radix = soproFftRadix(size)
        private val childSize = size / radix
        private val child = if (size > 1) FloatStage(childSize) else null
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

    private class DoubleStage(private val size: Int) {
        private val radix = radix(size)
        private val childSize = size / radix
        private val child = if (size > 1) DoubleStage(childSize) else null
        private val cosine = DoubleArray(size) { cos(2 * PI * it / size) }
        private val sine = DoubleArray(size) { -sin(2 * PI * it / size) }
        private val tmpReal = DoubleArray(size)
        private val tmpImag = DoubleArray(size)

        fun forward(input: FloatArray, start: Int, stride: Int, outReal: DoubleArray, outImag: DoubleArray, offset: Int) {
            if (size == 1) {
                outReal[offset] = input[start].toDouble()
                outImag[offset] = 0.0
                return
            }
            val smaller = requireNotNull(child)
            for (part in 0 until radix) {
                smaller.forward(input, start + part * stride, stride * radix, outReal, outImag, offset + part * childSize)
            }
            for (k in 0 until size) {
                var re = 0.0
                var im = 0.0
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

    companion object {
        private fun radix(size: Int): Int = when {
            size == 1 -> 1
            size % 2 == 0 -> 2
            size % 5 == 0 -> 5
            else -> error("SOPRO_FFT_SIZE")
        }
    }
}
