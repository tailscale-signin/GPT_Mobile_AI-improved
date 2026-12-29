package dev.chungjungsoo.gptmobile.data.context

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Inspect actual content parts only. Quoted JSON, tools, arbitrary strings and audio are text/bytes as before. */
internal data class ProviderImageParts(
    val userCounts: List<Int>,
    val imageCount: Int,
    val inlineBytes: Long
) {
    /** Match the retained user turns in order. Tool media appended later cannot replace a missing photo. */
    fun requireUserImages(expected: List<Int>) {
        require(userCounts.take(expected.size) == expected) {
            "IMAGE_INPUT_MISMATCH: One or more attached photos are missing from this request. Retry the photos before sending."
        }
    }

    companion object {
        // Match the planner's attachment reserve. Actual serving measurements always take precedence.
        const val ESTIMATED_IMAGE_TOKENS = 2048L
        private val indicators = listOf("\"image_url\"", "\"input_image\"", "\"image\"", "\"inline_data\"", "\"inlineData\"", "\"file_data\"", "\"fileData\"")

        fun estimateFor(payload: String): ProviderImageParts? {
            if (indicators.none { it in payload }) return null
            return try {
                val root = Json.parseToJsonElement(payload) as? JsonObject ?: return null
                inspect(root).takeIf { it.imageCount > 0 }
            } catch (_: IllegalArgumentException) {
                // Invalid payloads receive no discount. The pre-dispatch validator rejects invalid media.
                null
            }
        }

        fun inspect(root: JsonObject): ProviderImageParts {
            var images = 0
            var bytes = 0L
            val counts = mutableListOf<Int>()
            val messages = (root["messages"] ?: root["contents"] ?: root["input"]) as? JsonArray
            for (item in messages.orEmpty()) {
                val message = item as? JsonObject ?: continue
                val role = message.string("role")
                if (role !in setOf("user", "assistant", "model")) continue
                val before = images
                val parts = (message["content"] ?: message["parts"]) as? JsonArray
                for (entry in parts.orEmpty()) {
                    val part = entry as? JsonObject ?: continue
                    val bodySize = imageBodySize(part) ?: continue
                    images++
                    bytes += bodySize
                }
                if (role == "user") counts += images - before
            }
            return ProviderImageParts(counts, images, bytes)
        }

        /** A remote file ID has zero inline bytes but still needs a vision token reserve. */
        private fun imageBodySize(part: JsonObject): Int? {
            when (part.string("type")) {
                "image_url" -> return dataUrlSize((part["image_url"] as? JsonObject)?.string("url").orEmpty())
                "input_image" -> return if (part.string("file_id").isNotBlank()) 0 else dataUrlSize(part.string("image_url"))
                "image" -> {
                    val source = part["source"] as? JsonObject ?: invalidImage()
                    if (source.string("file_id").isNotBlank()) return 0
                    if (!source.string("media_type").startsWith("image/")) invalidImage()
                    return base64Size(source.string("data"))
                }
            }
            val inline = (part["inline_data"] ?: part["inlineData"]) as? JsonObject
            val file = (part["file_data"] ?: part["fileData"]) as? JsonObject
            val media = inline ?: file ?: return null
            if (!media.string("mime_type").ifBlank { media.string("mimeType") }.startsWith("image/")) return null
            if (inline != null) return base64Size(inline.string("data"))
            if (media.string("file_uri").ifBlank { media.string("fileUri") }.isBlank()) invalidImage()
            return 0
        }

        private fun dataUrlSize(url: String): Int {
            if (url.startsWith("https://") && url.length > 8) return 0
            val marker = url.indexOf(";base64,")
            if (!url.startsWith("data:image/") || marker !in 12..80) invalidImage()
            return base64Size(url, marker + 8)
        }

        private fun base64Size(data: String, offset: Int = 0): Int {
            val length = data.length - offset
            if (length <= 0 || length % 4 != 0) invalidImage()
            for (i in offset until data.length) {
                val c = data[i]
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '+' || c == '/') continue
                if (c == '=' && (i == data.lastIndex || i == data.lastIndex - 1 && data.last() == '=')) continue
                invalidImage()
            }
            return length
        }

        private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

        private fun invalidImage(): Nothing = throw IllegalArgumentException("INVALID_IMAGE_INPUT: A photo could not be prepared. Retry or choose another photo.")
    }
}
