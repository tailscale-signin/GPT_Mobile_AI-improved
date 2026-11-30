package dev.chungjungsoo.gptmobile.data.voice

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Candidate-only reference preprocessing. Input must already be authorized mono
 * 24 kHz PCM. No microphone, file-picker or third-party voice selection is opened here.
 */
internal class SoproReferenceDsp private constructor(private val constants: ByteBuffer) {
    private val fft1024 = SoproReferenceFft(1_024)
    private val fft400 = SoproReferenceFft(400)

    data class Features(val speaker: FloatArray, val semantic: FloatArray, val acoustic: FloatArray, val levelDb: Double)

    private fun floats(offset: Int, count: Int): FloatArray =
        FloatArray(count) { constants.getFloat(offset + it * 4) }.also { require(it.all(Float::isFinite)) }

    private val speakerWindow = floats(0, 400)
    private val speakerBank = floats(1_600, 513 * 80)
    private val semanticWindow = floats(165_760, 400)
    private val semanticBank = floats(167_360, 201 * 80)
    private val acousticWindow = floats(231_680, 1_024)
    private val acousticBank = floats(235_776, 513 * 100)
    private val resampleKernel = floats(445_120, 46)
    private val width = constants.getInt(445_312)
    private val mean = floats(445_376, 100)
    private val std = floats(445_824, 100).also { require(it.all { value -> value > 0f }) }

    @Synchronized
    fun prepare(pcm24: FloatArray, checkActive: () -> Unit): Features {
        val reference = normalize(pcm24, checkActive)
        return prepareNormalized(reference.first, checkActive).copy(levelDb = reference.second)
    }

    /** Exact ten-second host frontend entry point, exposed for independent parity tests. */
    @Synchronized
    fun prepareNormalized(reference24: FloatArray, checkActive: () -> Unit): Features {
        require(reference24.size == 240_000 && reference24.all(Float::isFinite)) { "SOPRO_REFERENCE_NORMALIZED_PCM" }
        val wav16 = resample(reference24, resampleKernel, width, checkActive)
        require(wav16.size == 160_000)
        val speaker = mel(wav16, Kind.SPEAKER, speakerWindow, speakerBank, checkActive)
        val semantic = mel(wav16, Kind.SEMANTIC, semanticWindow, semanticBank, checkActive)
        val acoustic = mel(reference24, Kind.ACOUSTIC, acousticWindow, acousticBank, checkActive)
        require(speaker.size == 80 * 1_001 && semantic.size == 80 * 1_002 && acoustic.size == 100 * 938)
        for (band in 0 until 100) {
            checkActive()
            for (frame in 0 until 938) {
                val index = band * 938 + frame
                acoustic[index] = (acoustic[index] - mean[band]) / std[band]
            }
        }
        require(listOf(speaker, semantic, acoustic).all { it.all(Float::isFinite) })
        return Features(speaker, semantic, acoustic, 0.0)
    }

    internal fun resampleForParity(reference24: FloatArray, checkActive: () -> Unit): FloatArray =
        resample(reference24, resampleKernel, width, checkActive)

    fun vocoderMel(plan: SoproHostContract.AcousticPlan, solved: FloatArray): FloatArray =
        SoproVocoderHost.extractMel(plan, solved, mean, std)

    private enum class Kind { SPEAKER, SEMANTIC, ACOUSTIC }

    private fun mel(wav: FloatArray, kind: Kind, window: FloatArray, bank: FloatArray, checkActive: () -> Unit): FloatArray {
        val semantic = kind == Kind.SEMANTIC
        val acoustic = kind == Kind.ACOUSTIC
        val size = if (semantic) 400 else 1_024
        val hop = if (acoustic) 256 else 160
        val bands = if (acoustic) 100 else 80
        val bins = size / 2 + 1
        val padded = wav.size + if (semantic) size else 0
        val frames = minOf(padded / hop + 1, if (semantic) (wav.size + hop - 1) / hop + 2 else Int.MAX_VALUE)
        val fft = if (semantic) fft400 else fft1024
        val block = FloatArray(size)
        val output = FloatArray(bands * frames)
        val centered = FloatArray(size).also { window.copyInto(it, (size - window.size) / 2) }
        require(bank.size == bands * bins)
        for (frame in 0 until frames) {
            checkActive()
            for (i in block.indices) {
                var j = frame * hop + i - size / 2
                while (j < 0 || j >= padded) j = if (j < 0) -j else 2 * padded - 2 - j
                block[i] = (if (j < wav.size) wav[j] else 0f) * centered[i]
            }
            val spectrum = fft.power(block, acoustic)
            for (band in 0 until bands) {
                var value = 0f
                for (bin in 0 until bins) value += spectrum[bin] * bank[bin * bands + band]
                output[band * frames + frame] = when (kind) {
                    Kind.SEMANTIC -> log10(maxOf(value, 1e-10f))
                    Kind.SPEAKER -> ln(maxOf(value, 1e-5f))
                    Kind.ACOUSTIC -> ln(maxOf(value, 1e-7f))
                }
            }
        }
        when (kind) {
            Kind.SPEAKER -> for (frame in 0 until frames) {
                checkActive()
                var average = 0f
                for (band in 0 until bands) average += output[band * frames + frame]
                average /= bands
                var variance = 0f
                for (band in 0 until bands) {
                    val i = band * frames + frame
                    output[i] -= average
                    variance += output[i] * output[i]
                }
                val scale = sqrt(variance / bands + 1e-5f)
                for (band in 0 until bands) output[band * frames + frame] /= scale
            }
            Kind.SEMANTIC -> {
                val floor = requireNotNull(output.maxOrNull()) - 8f
                for (i in output.indices) output[i] = (maxOf(output[i], floor) + 4f) / 4f
            }
            Kind.ACOUSTIC -> Unit
        }
        return output
    }

    companion object {
        private const val SIZE = 446_224
        private const val HASH = "d52b5b6dacba6ba21a6e0d44578575211f13d0711bbebeb5c06e0c6656ede574"

        fun open(file: File): SoproReferenceDsp {
            require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() == SIZE.toLong())
            val data = file.readBytes()
            require(data.size == SIZE && MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) } == HASH) { "SOPRO_DSP_HASH" }
            return SoproReferenceDsp(ByteBuffer.wrap(data).asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN))
        }

        /** Use only complete ten-second references in the initial candidate; no unqualified padding. */
        fun normalize(input: FloatArray, checkActive: () -> Unit): Pair<FloatArray, Double> {
            require(input.size in 240_000..480_000 && input.all { it.isFinite() && abs(it) <= 1f }) { "SOPRO_REFERENCE_PCM" }
            require(requireNotNull(input.maxOrNull()) - requireNotNull(input.minOrNull()) > 2e-5f) { "SOPRO_REFERENCE_CONSTANT" }
            val levels = FloatArray((input.size - 600) / 240 + 1) { frame ->
                checkActive()
                var total = 0f
                for (i in 0 until 600) {
                    val sample = input[frame * 240 + i]
                    total += sample * sample
                }
                maxOf(sqrt(total / 600), 1e-6f)
            }
            val sorted = levels.sortedArray()
            val q = (sorted.size - 1) * .2f
            val base = q.toInt()
            val threshold = 1.5f * (sorted[base] + (sorted[minOf(base + 1, sorted.lastIndex)] - sorted[base]) * (q - base))
            val active = sorted.filter { it > threshold }
            val median = if (active.isEmpty()) sorted[(sorted.size - 1) / 2] else active[(active.size - 1) / 2]
            val levelDb = 20.0 * log10(median.toDouble())
            val peak = input.maxOf { abs(it) }
            val gainDb = minOf((-19.8 - levelDb).coerceIn(0.0, 30.0), maxOf(0.0, 20.0 * log10(.95 / peak)))
            val gain = 10.0.pow(gainDb / 20.0).toFloat()
            return FloatArray(240_000) { input[it] * gain } to (levelDb + gainDb)
        }

        fun resample(input: FloatArray, kernel: FloatArray, width: Int, checkActive: () -> Unit): FloatArray {
            require(input.size in 1..480_000 && input.all(Float::isFinite))
            require(kernel.size == 46 && kernel.all(Float::isFinite) && width in 0..23)
            return FloatArray((2 * input.size + 2) / 3) { j ->
                if (j % 256 == 0) checkActive()
                val start = (j / 2) * 3 - width
                var sum = 0f
                for (k in 0 until 23) {
                    val index = start + k
                    if (index in input.indices) sum += input[index] * kernel[(j % 2) * 23 + k]
                }
                sum
            }
        }
    }
}
