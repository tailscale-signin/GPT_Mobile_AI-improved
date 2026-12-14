package dev.chungjungsoo.gptmobile.data.workspace

import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Exact source reader for legacy and normalized manifests. A cache hit still requires live authorization and ciphertext identity. */
internal class ProtectedCheckpointReader(
    private val cache: ProtectedCheckpointReadCache,
    private val read: suspend (String) -> ByteArray?,
    private val revision: suspend (String) -> String?
) {
    suspend fun read(chatId: Int, recordId: String, metadata: JsonObject, authorized: suspend () -> Boolean): JsonObject? {
        if (chatId <= 0 || !authorized()) {
            cache.clear()
            return null
        }
        val normalized = metadata["protectedBodyChunks"]
        if (normalized != null && (metadata["bodyFormat"] != JsonPrimitive("CONTENT_ADDRESSED_SCOPED_V1") || "protectedChunks" in metadata)) return null
        val references = (normalized ?: metadata["protectedChunks"]) as? JsonArray ?: return null
        if (references.size !in 1..ProtectedCheckpointBodies.MAXIMUM_CHUNKS) return null
        val names = references.map { (it as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null }
        if (names.distinct().size != names.size || names.any { !it.matches(Regex("workspace-memory-$chatId-[A-Za-z0-9_-]{1,90}")) }) return null
        val expected = (metadata["digest"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null
        suspend fun currentRevision(): String? {
            val identities = names.map { name -> revision(name)?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null }
            return ProtectedCheckpointBodies.hash(identities.joinToString("\n").encodeToByteArray())
        }
        val initial = currentRevision()
        val key = initial?.let { ProtectedCheckpointBodies.hash("$chatId\u0000$recordId\u0000$metadata\u0000$it".encodeToByteArray()) }
        if (key != null) {
            cache.get(key)?.let { cached ->
                if (currentRevision() != initial || !authorized()) {
                    cache.clear()
                    return null
                }
                return cached
            }
        }
        val output = ByteArrayOutputStream()
        for (reference in names) {
            if (!authorized()) {
                cache.clear()
                return null
            }
            val bytes = read(reference) ?: return null
            try {
                if (bytes.size > 64 * 1024 || output.size() + bytes.size > ProtectedCheckpointBodies.MAXIMUM_BYTES) return null
                output.write(bytes)
            } finally {
                bytes.fill(0)
            }
        }
        val bytes = output.toByteArray()
        return try {
            if (ProtectedCheckpointBodies.hash(bytes) != expected) return null
            val decoded = runCatching { Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonObject }.getOrNull() ?: return null
            if (initial != null && currentRevision() != initial || !authorized()) {
                cache.clear()
                return null
            }
            if (key != null) cache.retain(key, decoded, bytes.size)
            decoded
        } finally {
            bytes.fill(0)
        }
    }
}
