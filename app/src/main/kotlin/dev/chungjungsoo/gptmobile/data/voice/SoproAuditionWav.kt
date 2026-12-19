package dev.chungjungsoo.gptmobile.data.voice

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Narrow reference format: local, mono, signed PCM16, 24 kHz, 10–20 seconds. */
internal object SoproAuditionWav {
    private const val MAX_BYTES = 1_048_576

    fun readReference(input: InputStream, checkActive: () -> Unit): FloatArray {
        val buffer = ByteArray(16_384)
        val out = ByteArrayOutputStream()
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            require(count > 0 && count <= MAX_BYTES - out.size()) { "SOPRO_REFERENCE_WAV_SIZE" }
            out.write(buffer, 0, count)
        }
        return decodeReference(out.toByteArray())
    }

    fun decodeReference(raw: ByteArray): FloatArray {
        require(raw.size in 44..MAX_BYTES) { "SOPRO_REFERENCE_WAV_SIZE" }
        val data = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(at: Int) = String(raw, at, 4, Charsets.US_ASCII)
        require(tag(0) == "RIFF" && tag(8) == "WAVE" && data.getInt(4) == raw.size - 8) { "SOPRO_REFERENCE_WAV_FORMAT" }
        var cursor = 12
        var formatFound = false
        var offset = -1
        var size = 0
        while (cursor <= raw.size - 8) {
            val name = tag(cursor)
            val length = data.getInt(cursor + 4)
            val start = cursor + 8
            require(length >= 0 && length <= raw.size - start) { "SOPRO_REFERENCE_WAV_CHUNK" }
            when (name) {
                "fmt " -> {
                    require(!formatFound && length >= 16) { "SOPRO_REFERENCE_WAV_FORMAT" }
                    require(
                        data.getShort(start).toInt() == 1 &&
                            data.getShort(start + 2).toInt() == 1 &&
                            data.getInt(start + 4) == 24_000 &&
                            data.getInt(start + 8) == 48_000 &&
                            data.getShort(start + 12).toInt() == 2 &&
                            data.getShort(start + 14).toInt() == 16
                    ) { "SOPRO_REFERENCE_WAV_PCM16_MONO_24KHZ" }
                    formatFound = true
                }
                "data" -> {
                    require(offset < 0) { "SOPRO_REFERENCE_WAV_CHUNK" }
                    offset = start
                    size = length
                }
            }
            cursor = start + length + (length and 1)
            require(cursor <= raw.size) { "SOPRO_REFERENCE_WAV_CHUNK" }
        }
        require(cursor == raw.size && formatFound && offset >= 0 && size % 2 == 0 && size / 2 in 240_000..480_000) { "SOPRO_REFERENCE_WAV_DURATION" }
        return FloatArray(size / 2) { data.getShort(offset + 2 * it).toFloat() / 32_768f }.also {
            require(it.maxOrNull()!! - it.minOrNull()!! > 2e-5f) { "SOPRO_REFERENCE_CONSTANT" }
        }
    }

    /** Measure the exact exported signal, not the pre-quantization float buffer. */
    fun encodeMeasured(samples: FloatArray, checkActive: () -> Unit): Pair<ByteArray, SoproSignalMetrics> {
        checkActive()
        val wav = encode(samples)
        val data = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        val exported = FloatArray(samples.size) { i ->
            if (i % 4_096 == 0) checkActive()
            data.getShort(44 + 2 * i).toFloat() / 32_768f
        }
        return wav to SoproSignalMetrics.measure(exported, checkActive)
    }

    fun encode(samples: FloatArray): ByteArray {
        require(samples.isNotEmpty() && samples.size.toLong() <= VoiceStreamFrames.MAX_STREAM_FRAMES && samples.all { it.isFinite() && it in -1f..1f })
        val size = samples.size * 2
        val out = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(value: String) {
            out.put(value.toByteArray(Charsets.US_ASCII))
        }
        tag("RIFF")
        out.putInt(36 + size)
        tag("WAVE")
        tag("fmt ")
        out.putInt(16)
        out.putShort(1)
        out.putShort(1)
        out.putInt(24_000)
        out.putInt(48_000)
        out.putShort(2)
        out.putShort(16)
        tag("data")
        out.putInt(size)
        samples.forEach { out.putShort((it * 32_768f).roundToInt().coerceIn(-32_768, 32_767).toShort()) }
        return out.array()
    }
}
