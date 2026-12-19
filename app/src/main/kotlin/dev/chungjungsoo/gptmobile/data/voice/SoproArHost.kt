package dev.chungjungsoo.gptmobile.data.voice

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** Frozen Sopro FP32 table layout; verify actual bytes before exposing any embedding. */
internal class SoproEmbeddingTables private constructor(private val bytes: ByteBuffer) {
    fun text(ids: IntArray) = rows(ids, 8_192, 0)
    fun semantic(ids: IntArray) = rows(ids, 4_377, 16_777_216)

    private fun rows(ids: IntArray, count: Int, offset: Int): FloatArray {
        require(ids.size <= 256 && ids.all { it in 0 until count }) { "SOPRO_EMBEDDING_ID" }
        return FloatArray(ids.size * 512) { i ->
            bytes.getFloat(offset + (ids[i / 512] * 512 + i % 512) * 4)
        }.also { require(it.all(Float::isFinite)) { "SOPRO_EMBEDDING_NONFINITE" } }
    }

    companion object {
        private const val BYTES = 25_741_312
        private const val HASH = "9c6c89d2af9efffbf3c0a486acbd1f708c610b5cd0d67ab338abce0841f3b88a"

        fun open(file: File, checkActive: () -> Unit): SoproEmbeddingTables {
            checkActive()
            require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() == BYTES.toLong()) { "SOPRO_EMBEDDING_FILE" }
            val data = ByteArray(BYTES)
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                var offset = 0
                while (offset < data.size) {
                    checkActive()
                    val n = input.read(data, offset, minOf(64 * 1_024, data.size - offset))
                    require(n > 0) { "SOPRO_EMBEDDING_TRUNCATED" }
                    digest.update(data, offset, n)
                    offset += n
                }
                require(input.read() == -1) { "SOPRO_EMBEDDING_LENGTH" }
            }
            require(digest.digest().joinToString("") { "%02x".format(it) } == HASH) { "SOPRO_EMBEDDING_HASH" }
            checkActive()
            return SoproEmbeddingTables(ByteBuffer.wrap(data).asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN))
        }
    }
}

/** Contract-compatible host arithmetic, independently testable without invoking a native model. */
internal object SoproArHost {
    const val WIDTH = 512
    const val PREFILL = 256
    const val CAPACITY = 1_024
    const val HEADS = 96
    const val HEAD_WIDTH = 64
    const val BOS = 4_375
    const val EOS = 4_376
    const val MAX_STEPS = 704
    const val CACHE_BYTES = 2L * HEADS * CAPACITY * HEAD_WIDTH * 4

    data class Prefix(val embeddings: FloatArray, val length: Int) {
        fun selector() = FloatArray(PREFILL) { if (it == length - 1) 1f else 0f }
        fun bias() = FloatArray(PREFILL * PREFILL) { index ->
            val key = index % PREFILL
            if (key < length && key <= index / PREFILL) 0f else -10_000f
        }
    }

    fun prefix(style: FloatArray, text: FloatArray, prompt: FloatArray, bos: FloatArray): Prefix {
        require(style.size == 8 * WIDTH && text.size in WIDTH..127 * WIDTH && text.size % WIDTH == 0)
        require(prompt.size == 120 * WIDTH && bos.size == WIDTH)
        require(listOf(style, text, prompt, bos).all { it.all(Float::isFinite) })
        val length = 129 + text.size / WIDTH
        val result = FloatArray(PREFILL * WIDTH)
        style.copyInto(result)
        text.copyInto(result, style.size)
        prompt.copyInto(result, style.size + text.size)
        bos.copyInto(result, (length - 1) * WIDTH)
        return Prefix(result, length)
    }

    fun rotary(position: Int): Pair<FloatArray, FloatArray> {
        require(position in 0 until CAPACITY)
        val angles = FloatArray(HEAD_WIDTH) { d -> position * (1f / 10_000.0.pow((d % 32) / 32.0).toFloat()) }
        return FloatArray(HEAD_WIDTH) { cos(angles[it]) } to FloatArray(HEAD_WIDTH) { sin(angles[it]) }
    }

    fun stepBias(position: Int): FloatArray {
        require(position in 0 until CAPACITY)
        return FloatArray(CAPACITY) { if (it <= position) 0f else -10_000f }
    }

    /** One new cache per utterance. A caller must admit CACHE_BYTES plus native buffers first. */
    class Cache {
        val keys = FloatArray(HEADS * CAPACITY * HEAD_WIDTH)
        val values = FloatArray(keys.size)
        var position = 0
            private set

        fun initialize(k: FloatArray, v: FloatArray, length: Int, checkActive: () -> Unit) {
            require(position == 0 && length in 1..PREFILL)
            require(k.size == HEADS * PREFILL * HEAD_WIDTH && v.size == k.size)
            require(k.all(Float::isFinite) && v.all(Float::isFinite)) { "SOPRO_PREFILL_CACHE_INVALID" }
            for (head in 0 until HEADS) {
                checkActive()
                val src = head * PREFILL * HEAD_WIDTH
                val dest = head * CAPACITY * HEAD_WIDTH
                k.copyInto(keys, dest, src, src + length * HEAD_WIDTH)
                v.copyInto(values, dest, src, src + length * HEAD_WIDTH)
            }
            position = length
        }

        fun append(k: FloatArray, v: FloatArray, checkActive: () -> Unit) {
            require(position in 1 until CAPACITY && k.size == HEADS * HEAD_WIDTH && v.size == k.size)
            require(k.all(Float::isFinite) && v.all(Float::isFinite)) { "SOPRO_STEP_CACHE_INVALID" }
            for (head in 0 until HEADS) {
                checkActive()
                val start = head * HEAD_WIDTH
                val dest = (head * CAPACITY + position) * HEAD_WIDTH
                k.copyInto(keys, dest, start, start + HEAD_WIDTH)
                v.copyInto(values, dest, start, start + HEAD_WIDTH)
            }
            position++
        }
    }

    /** Candidate top-k/top-p sampler. Distribution parity still requires publisher fixtures. */
    fun sample(logits: FloatArray, allowEos: Boolean, uniform: Double, temperature: Float = .8f): Int {
        require(logits.size == EOS + 1 && logits.all(Float::isFinite)) { "SOPRO_LOGITS_INVALID" }
        require(uniform >= 0.0 && uniform < 1.0 && temperature.isFinite() && temperature >= 0f)
        val eligible = (0..EOS).filter { it != BOS && (allowEos || it != EOS) }
        val ranked = eligible.sortedWith(compareByDescending<Int> { logits[it] }.thenBy { it })
        if (temperature == 0f) return ranked.first()
        val cutoff = logits[ranked[24]]
        val retained = ranked.takeWhile { logits[it] >= cutoff }
        val maxLogit = logits[ranked.first()].toDouble()
        val weights = retained.map { exp((logits[it].toDouble() - maxLogit) / temperature) }
        val mass = weights.sum()
        var count = 0
        var cumulative = 0.0
        while (count < weights.size && cumulative < .9 * mass) {
            cumulative += weights[count++]
        }
        // Inverse CDF traverses vocabulary order, not ranking order.
        val byId = retained.take(count).zip(weights.take(count)).sortedBy { it.first }
        val target = uniform * cumulative
        var cdf = 0.0
        for ((id, weight) in byId) {
            cdf += weight
            if (target < cdf) return id
        }
        return byId.last().first
    }

    data class Generation(val tokens: IntArray, val endedByEos: Boolean)

    fun generate(
        initial: FloatArray,
        maxSteps: Int = MAX_STEPS,
        checkActive: () -> Unit,
        uniform: () -> Double,
        advance: (Int) -> FloatArray
    ): Generation {
        require(maxSteps in 1..MAX_STEPS)
        var logits = initial
        val tokens = ArrayList<Int>()
        for (step in 0 until maxSteps) {
            checkActive()
            val token = sample(logits, step >= 9, uniform())
            if (token == EOS) return Generation(tokens.toIntArray(), true)
            tokens.add(token)
            if (step + 1 < maxSteps) {
                logits = advance(token)
                checkActive()
            }
        }
        return Generation(tokens.toIntArray(), false)
    }
}
