package dev.chungjungsoo.gptmobile.data.voice

/** Static shape arithmetic from the pinned publisher contract, not inferred speech timing. */
internal object SoproHostContract {
    const val REFERENCE_TOKENS = 235
    const val REFERENCE_FRAMES = 938
    const val SEMANTIC_VOCABULARY = 4_375
    const val EMBEDDING_ROWS = 4_377
    const val MAX_GENERATED_TOKENS = 704
    const val MEL_BANDS = 100
    const val VOCODER_CONTEXT = 32
    private val radices = intArrayOf(7, 5, 5, 5, 5)

    /** Decode five finite FSQ logit groups; ties use the first index, like argmax. */
    fun decodeReference(logits: FloatArray): IntArray {
        require(logits.size == REFERENCE_TOKENS * 27 && logits.all(Float::isFinite)) { "SOPRO_REFERENCE_LOGITS" }
        return IntArray(REFERENCE_TOKENS) { row ->
            var offset = row * 27
            var base = 1
            var token = 0
            for (radix in radices) {
                var best = 0
                for (digit in 1 until radix) {
                    if (logits[offset + digit] > logits[offset + best]) best = digit
                }
                token += best * base
                base *= radix
                offset += radix
            }
            token
        }
    }

    internal enum class VocoderPath { OFFLINE, STREAMING }

    internal class AcousticPlan(val tokens: IntArray, val generatedCount: Int) {
        val validFrames = REFERENCE_FRAMES + 4 * generatedCount
        val tokenCapacity = if (tokens.size <= 512 && validFrames <= 2_048) 512 else 1_024
        val frameCapacity = if (tokenCapacity == 512) 2_048 else 4_096
        val vocoderFrames = VOCODER_CONTEXT + 4 * generatedCount
        val vocoderPath = if (vocoderFrames < 128) VocoderPath.OFFLINE else VocoderPath.STREAMING
        val tokenMask = FloatArray(tokenCapacity) { if (it < tokens.size) 1f else 0f }
        val keyBias = FloatArray(frameCapacity) { if (it < validFrames) 0f else -10_000f }

        fun frameToken(frame: Int): Int {
            require(frame in 0 until validFrames)
            return (frame.toLong() * tokens.size / validFrames).toInt().coerceAtMost(tokens.lastIndex)
        }

        /** Allocate large R6 one-hot inputs only after the caller has admitted their memory. */
        fun tokenOneHot(checkActive: () -> Unit): FloatArray {
            checkActive()
            val result = FloatArray(tokenCapacity * EMBEDDING_ROWS)
            for (index in tokens.indices) {
                checkActive()
                result[index * EMBEDDING_ROWS + tokens[index]] = 1f
            }
            return result
        }

        fun frameOneHot(checkActive: () -> Unit): FloatArray {
            checkActive()
            val result = FloatArray(frameCapacity * tokenCapacity)
            for (frame in 0 until validFrames) {
                checkActive()
                result[frame * tokenCapacity + frameToken(frame)] = 1f
            }
            return result
        }

        val oneHotBytes: Long get() = 4L * (tokenCapacity.toLong() * EMBEDDING_ROWS + frameCapacity.toLong() * tokenCapacity)
    }

    fun plan(reference: IntArray, generated: IntArray): AcousticPlan {
        require(reference.size == REFERENCE_TOKENS && generated.size in 1..MAX_GENERATED_TOKENS) { "SOPRO_TOKEN_COUNT" }
        require(reference.all { it in 0 until SEMANTIC_VOCABULARY } && generated.all { it in 0 until SEMANTIC_VOCABULARY }) { "SOPRO_TOKEN_RANGE" }
        return AcousticPlan(reference + generated, generated.size)
    }

    /**
     * Two-step flow integration on band-major tensors. A native velocity graph must be
     * supplied by the session. Reference mel is already normalized; noise is supplied
     * explicitly so independent parity fixtures can compare exact inputs.
     */
    fun solve(
        plan: AcousticPlan,
        noise: FloatArray,
        referenceMel: FloatArray,
        checkActive: () -> Unit,
        velocity: (FloatArray, Float) -> FloatArray
    ): FloatArray {
        val frames = plan.frameCapacity
        require(noise.size == MEL_BANDS * frames && noise.all(Float::isFinite)) { "SOPRO_NOISE" }
        require(referenceMel.size == MEL_BANDS * REFERENCE_FRAMES && referenceMel.all(Float::isFinite)) { "SOPRO_REFERENCE_MEL" }
        val x = noise.copyOf()
        val grid = floatArrayOf(0f, .29289323f, 1f)
        for (step in 0 until 2) {
            checkActive()
            val next = grid[step + 1]
            val v = velocity(x.copyOf(), grid[step])
            checkActive()
            require(v.size == x.size && v.all(Float::isFinite)) { "SOPRO_VELOCITY" }
            val delta = next - grid[step]
            for (band in 0 until MEL_BANDS) {
                checkActive()
                val row = band * frames
                for (frame in 0 until plan.validFrames) {
                    val index = row + frame
                    x[index] = if (frame < REFERENCE_FRAMES) {
                        val target = referenceMel[band * REFERENCE_FRAMES + frame]
                        if (step == 1) target else (1f - (1f - 1e-6f) * next) * noise[index] + next * target
                    } else {
                        x[index] + delta * v[index]
                    }
                    require(x[index].isFinite()) { "SOPRO_SOLVER_NONFINITE" }
                }
            }
        }
        return x
    }
}
