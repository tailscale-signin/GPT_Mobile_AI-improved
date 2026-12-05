package dev.chungjungsoo.gptmobile.data.chat

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Lossless archive storage. Short or incompressible text stays in its legacy format. */
object ArchivedTextCodec {
    const val PREFIX = "@gpt-archive:gzip:v1:"
    private const val MAX_CHARACTERS = 32_000_000

    fun encode(value: String): String {
        if (value.length < 512 || value.length > MAX_CHARACTERS) return value
        val bytes = value.toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream()
        object : GZIPOutputStream(output) {
            init {
                def.setLevel(Deflater.BEST_COMPRESSION)
            }
        }.use { it.write(bytes) }
        val compressed = PREFIX + value.length + ":" + Base64.getEncoder().encodeToString(output.toByteArray())
        return if (compressed.toByteArray(Charsets.UTF_8).size < bytes.size) compressed else value
    }

    fun decode(value: String): String {
        if (!value.startsWith(PREFIX)) return value
        return runCatching {
            val payload = value.removePrefix(PREFIX)
            val length = payload.substringBefore(':').toInt()
            require(length in 0..MAX_CHARACTERS)
            val bytes = Base64.getDecoder().decode(payload.substringAfter(':'))
            val output = ByteArrayOutputStream()
            GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size().toLong() + count <= length.toLong() * 4)
                    output.write(buffer, 0, count)
                }
            }
            output.toString(Charsets.UTF_8.name()).also { require(it.length == length) }
        }.getOrDefault(value)
    }

    /** Search backfill reads one bounded block at a time and closes on cancellation. */
    suspend fun readSearchChunks(value: String, maximum: Int = 4096, emit: suspend (String) -> Unit) {
        require(maximum in 256..8192)
        SearchReader(value, maximum - 98).use { input ->
            var tail = ""
            while (true) {
                val text = input.next() ?: break
                val chunk = tail + text
                emit(chunk)
                var start = (chunk.length - 95).coerceAtLeast(0)
                if (start < chunk.length && Character.isLowSurrogate(chunk[start])) start--
                tail = chunk.substring(start)
            }
        }
    }

    /** Canonical body identity uses bounded UTF-8 buffers, including compressed legacy text. */
    fun searchContentDigest(value: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        SearchReader(value, 4096).use { input ->
            while (true) digest.update((input.next() ?: break).toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private class SearchReader(value: String, block: Int) : AutoCloseable {
        private val archived = value.startsWith(PREFIX)
        private val payload = if (archived) value.removePrefix(PREFIX) else ""
        private val expected = if (archived) payload.substringBefore(':').toInt().also { require(it in 0..MAX_CHARACTERS) } else value.length
        private val reader = if (archived) {
            GZIPInputStream(ByteArrayInputStream(Base64.getDecoder().decode(payload.substringAfter(':')))).reader(Charsets.UTF_8)
        } else {
            java.io.StringReader(value)
        }
        private val buffer = CharArray(block)
        private var consumed = 0
        private var pendingHigh: Char? = null

        fun next(): String? {
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) {
                    require(consumed == expected && pendingHigh == null) { "ARCHIVE_SEARCH_LENGTH" }
                    return null
                }
                consumed += count
                require(consumed <= expected) { "ARCHIVE_SEARCH_LENGTH" }
                var text = pendingHigh?.toString().orEmpty() + String(buffer, 0, count)
                pendingHigh = text.lastOrNull()?.takeIf(Character::isHighSurrogate)
                if (pendingHigh != null) text = text.dropLast(1)
                if (text.isNotEmpty()) return text
            }
        }
        override fun close() = reader.close()
    }
}

fun MessageV2.decodedArchiveText(): MessageV2 = if (!content.startsWith(ArchivedTextCodec.PREFIX) && !thoughts.startsWith(ArchivedTextCodec.PREFIX)) {
    this
} else {
    copy(content = ArchivedTextCodec.decode(content), thoughts = ArchivedTextCodec.decode(thoughts))
}
fun ToolEvent.decodedArchiveText(): ToolEvent = if (!arguments.startsWith(ArchivedTextCodec.PREFIX) && result?.startsWith(ArchivedTextCodec.PREFIX) != true && error?.startsWith(ArchivedTextCodec.PREFIX) != true) {
    this
} else {
    copy(arguments = ArchivedTextCodec.decode(arguments), result = result?.let(ArchivedTextCodec::decode), error = error?.let(ArchivedTextCodec::decode))
}
