package dev.chungjungsoo.gptmobile.data.network

import java.io.ByteArrayOutputStream
import java.io.InputStream

internal object BoundedResponseText {
    fun read(input: InputStream, maxBytes: Int): String {
        require(maxBytes > 0)
        val output = ByteArrayOutputStream(minOf(maxBytes, 8192))
        val buffer = ByteArray(8192)
        while (true) {
            // Read at most one byte beyond the limit to detect overflow.
            val requested = minOf(buffer.size.toLong(), maxBytes.toLong() - output.size() + 1).toInt()
            var count = input.read(buffer, 0, requested)
            if (count < 0) break
            if (count == 0) {
                // Some stream adapters return zero despite a nonempty request.
                // A single-byte read makes progress without spinning.
                val byte = input.read()
                if (byte < 0) break
                buffer[0] = byte.toByte()
                count = 1
            }
            require(output.size().toLong() + count <= maxBytes) { "Response exceeded the configured download limit." }
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }
}
