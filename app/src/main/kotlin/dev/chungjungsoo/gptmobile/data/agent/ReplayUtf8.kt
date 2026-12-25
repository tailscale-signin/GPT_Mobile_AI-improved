package dev.chungjungsoo.gptmobile.data.agent

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Preserve the existing UTF-8 byte contract without allocating a body-sized byte array. */
internal object ReplayUtf8 {
    private const val CHUNK_CHARACTERS = 8192

    data class Observation(val bytes: Long, val sha256: String)

    fun byteCount(value: String): Long {
        var bytes = 0L
        var index = 0
        while (index < value.length) {
            val character = value[index++]
            bytes += when {
                character.code < 0x80 -> 1
                character.code < 0x800 -> 2
                character.isHighSurrogate() && index < value.length && value[index].isLowSurrogate() -> {
                    index++
                    4
                }
                character.isSurrogate() -> 1 // The JDK UTF-8 encoder replaces malformed UTF-16 with '?'.
                else -> 3
            }
        }
        return bytes
    }

    /** A split surrogate pair encodes as one four-byte code point, not two replacements. */
    fun joinedByteCount(first: String, second: String): Long {
        val correction = if (first.lastOrNull()?.isHighSurrogate() == true && second.firstOrNull()?.isLowSurrogate() == true) 2L else 0L
        return byteCount(first) + byteCount(second) + correction
    }

    /** Preserve encoder replacement semantics and avoid splitting valid surrogate pairs. */
    fun forEachEncodedChunk(value: String, consume: (ByteArray) -> Unit) {
        var start = 0
        while (start < value.length) {
            var end = start + minOf(CHUNK_CHARACTERS, value.length - start)
            if (end < value.length && value[end - 1].isHighSurrogate() && value[end].isLowSurrogate()) end--
            consume(value.substring(start, end).toByteArray(StandardCharsets.UTF_8))
            start = end
        }
    }

    fun observe(value: String): Observation {
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        forEachEncodedChunk(value) { chunk ->
            bytes += chunk.size
            digest.update(chunk)
        }
        val hex = digest.digest().joinToString("") { byte ->
            val number = byte.toInt() and 0xff
            "0123456789abcdef"[number ushr 4].toString() + "0123456789abcdef"[number and 0xf]
        }
        return Observation(bytes, hex)
    }

    fun estimate(value: String): Int = ((byteCount(value) + 2) / 3).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
