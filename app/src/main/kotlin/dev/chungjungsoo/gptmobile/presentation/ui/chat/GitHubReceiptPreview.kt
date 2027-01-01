package dev.chungjungsoo.gptmobile.presentation.ui.chat

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToStream

/** Bound the serialized preview before creating a String; the saved receipt is unchanged. */
internal object GitHubReceiptPreview {
    const val MAX_BYTES = 16_000
    private val json = Json { prettyPrint = true }
    private class PreviewLimit : RuntimeException(null, null, false, false)

    @OptIn(ExperimentalSerializationApi::class)
    fun render(payload: JsonObject): String {
        val output = ByteArrayOutputStream(MAX_BYTES)
        val bounded = object : OutputStream() {
            override fun write(value: Int) {
                if (output.size() == MAX_BYTES) throw PreviewLimit()
                output.write(value)
            }

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                val available = MAX_BYTES - output.size()
                output.write(bytes, offset, minOf(length, available))
                if (length > available) throw PreviewLimit()
            }
        }
        val truncated = try {
            json.encodeToStream(JsonObject.serializer(), payload, bounded)
            false
        } catch (_: PreviewLimit) {
            true
        }
        // A byte limit can end inside one scalar. Drop only that incomplete UTF-8 suffix.
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.IGNORE)
            .decode(ByteBuffer.wrap(output.toByteArray())).toString()
        return if (truncated) "$text\n[Preview limited to 16 KB; the full saved receipt is unchanged.]" else text
    }
}
