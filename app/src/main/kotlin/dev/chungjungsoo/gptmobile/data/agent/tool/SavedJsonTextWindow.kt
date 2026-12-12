package dev.chungjungsoo.gptmobile.data.agent.tool

import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Verify the entire retained source while materializing only the selected UTF-16 window. */
internal object SavedJsonTextWindow {
    data class Window(val start: Int, val text: String, val totalCharacters: Int) {
        fun charAt(position: Int): Char = text[position - start]
        fun substring(from: Int, until: Int): String = text.substring(from - start, until - start)
    }

    /** Full queries and source ranges use the same strict decoder as fragment windows. */
    fun readAll(compressed: ByteArray, characters: Int, hash: String, maximumBytes: Int): String =
        read(compressed, characters, hash, 0, characters, maximumBytes).text

    fun read(compressed: ByteArray, characters: Int, hash: String, start: Int, end: Int, maximumBytes: Int): Window {
        require(characters in 1..maximumBytes && start in 0..characters && end in start..characters)
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        var position = 0
        val retained = StringBuilder(end - start)
        val input = object : FilterInputStream(GZIPInputStream(ByteArrayInputStream(compressed))) {
            override fun read(): Int {
                val value = super.read()
                if (value >= 0) {
                    check(++bytes <= maximumBytes) { "Saved result exceeds its decompression bound" }
                    digest.update(value.toByte())
                }
                return value
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(buffer, offset, length)
                if (count > 0) {
                    bytes += count
                    check(bytes <= maximumBytes) { "Saved result exceeds its decompression bound" }
                    digest.update(buffer, offset, count)
                }
                return count
            }
        }
        // Persisted source uses valid UTF-8. Reject malformed or corrupted data
        // rather than silently substituting characters in an issued source page.
        InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()).use { reader ->
            val buffer = CharArray(8192)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                check(position + count <= characters) { "Saved result integrity changed" }
                val from = maxOf(start, position)
                val until = minOf(end, position + count)
                if (from < until) retained.append(buffer, from - position, until - from)
                position += count
            }
        }
        val observed = digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        check(position == characters && retained.length == end - start && observed == hash) { "Saved result integrity changed" }
        return Window(start, retained.toString(), characters)
    }
}
