package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Payload sizes describe normalized tool content, not HTTP framing or billed tokens. */
@Serializable
data class ToolPayloadMetrics(
    val argumentsCharacters: Int = 0,
    val argumentsBytes: Int = 0,
    val resultBytes: Int? = null,
    val estimatedResultTokens: Int? = null,
    val durationMs: Long? = null,
    val timingSource: String = "client",
    val shared: Boolean = false
) {
    companion object {
        fun measure(arguments: String, content: ToolResultContent, durationMs: Long? = null, shared: Boolean = false): ToolPayloadMetrics {
            val size = when (content) {
                is ToolResultContent.Text -> Size(ReplayUtf8.byteCount(content.text), content.text.length.toLong())
                is ToolResultContent.Json -> jsonSize(content.value)
                is ToolResultContent.ResourceLinks -> linkSize(content)
            }
            return ToolPayloadMetrics(
                argumentsCharacters = arguments.length,
                argumentsBytes = ReplayUtf8.byteCount(arguments).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                resultBytes = size?.bytes?.takeIf { it <= Int.MAX_VALUE }?.toInt(),
                estimatedResultTokens = size?.let { ((it.characters + 3) / 4).toInt() },
                durationMs = durationMs,
                shared = shared
            )
        }

        private data class Size(val bytes: Long, val characters: Long)

        // A depth/size guard is unknown telemetry, not an invented exact byte count.
        private fun jsonSize(value: JsonElement): Size? {
            val bytes = ReplayJsonBytes.countUpTo(value, Int.MAX_VALUE)
            if (bytes > Int.MAX_VALUE) return null
            val characters = ReplayJsonBytes.countCharactersUpTo(value, Int.MAX_VALUE)
            if (characters > Int.MAX_VALUE) return null
            return Size(bytes, characters)
        }

        private fun linkSize(content: ToolResultContent.ResourceLinks): Size? {
            var bytes = 2L
            var characters = 2L
            var first = true
            for (link in content.links) {
                // Preserve the existing metrics representation, including null fields.
                val row = jsonSize(
                    buildJsonObject {
                        put("uri", link.uri)
                        put("name", link.name)
                        put("mimeType", link.mimeType)
                    }
                ) ?: return null
                val comma = if (first) 0 else 1
                first = false
                bytes += row.bytes + comma
                characters += row.characters + comma
                if (bytes > Int.MAX_VALUE || characters > Int.MAX_VALUE) return null
            }
            return Size(bytes, characters)
        }
    }
}
