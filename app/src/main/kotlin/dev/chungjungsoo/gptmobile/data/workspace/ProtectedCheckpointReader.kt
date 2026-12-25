package dev.chungjungsoo.gptmobile.data.workspace

import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    // Fixed stripes bound coordinator memory even when callers inspect many rows.
    // Only duplicate hydration is shared; every waiter still checks its own live
    // authorization and the ciphertext generation before receiving plaintext.
    private val hydration = Array(8) { Mutex() }

    suspend fun read(chatId: Int, recordId: String, metadata: JsonObject, cacheHit: () -> Unit = {}, authorized: suspend () -> Boolean): JsonObject? {
        val stripe = (recordId.hashCode() and Int.MAX_VALUE) % hydration.size
        return hydration[stripe].withLock { readCurrent(chatId, recordId, metadata, cacheHit, authorized) }
    }

    /**
     * Keep the value that this process just committed, so the next save does not decrypt its own
     * record again. A later read still checks live authorization and the ciphertext generation.
     */
    suspend fun retainWritten(chatId: Int, recordId: String, metadata: JsonObject, value: JsonObject, size: Int) {
        val names = names(chatId, metadata) ?: return
        val revision = ciphertextRevision(names) ?: return
        cache.retain(key(chatId, recordId, metadata, revision), value, size)
    }

    private fun names(chatId: Int, metadata: JsonObject): List<String>? {
        val normalized = metadata["protectedBodyChunks"]
        if (normalized != null && (metadata["bodyFormat"] != JsonPrimitive("CONTENT_ADDRESSED_SCOPED_V1") || "protectedChunks" in metadata)) return null
        val references = (normalized ?: metadata["protectedChunks"]) as? JsonArray ?: return null
        if (references.size !in 1..ProtectedCheckpointBodies.MAXIMUM_CHUNKS) return null
        val names = references.map { (it as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null }
        return names.takeUnless { names.distinct().size != names.size || names.any { !it.matches(Regex("workspace-memory-$chatId-[A-Za-z0-9_-]{1,90}")) } }
    }

    private suspend fun ciphertextRevision(names: List<String>): String? {
        val identities = names.map { name -> revision(name)?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null }
        return ProtectedCheckpointBodies.hash(identities.joinToString("\n").encodeToByteArray())
    }

    private fun key(chatId: Int, recordId: String, metadata: JsonObject, revision: String): String =
        ProtectedCheckpointBodies.hash("$chatId\u0000$recordId\u0000$metadata\u0000$revision".encodeToByteArray())

    private suspend fun readCurrent(chatId: Int, recordId: String, metadata: JsonObject, cacheHit: () -> Unit, authorized: suspend () -> Boolean): JsonObject? {
        if (chatId <= 0 || !authorized()) {
            cache.clear()
            return null
        }
        val names = names(chatId, metadata) ?: return null
        val expected = (metadata["digest"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null
        suspend fun currentRevision(): String? = ciphertextRevision(names)
        val initial = currentRevision()
        val key = initial?.let { key(chatId, recordId, metadata, it) }
        if (key != null) {
            cache.get(key)?.let { cached ->
                if (currentRevision() != initial || !authorized()) {
                    cache.clear()
                    return null
                }
                try {
                    cacheHit()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Optional timing metadata cannot turn a valid read into a failure.
                }
                return cached
            }
        }
        val output = ProtectedCheckpointBuffer(ProtectedCheckpointBodies.MAXIMUM_BYTES)
        return try {
            for (reference in names) {
                if (!authorized()) {
                    cache.clear()
                    return null
                }
                val bytes = read(reference) ?: return null
                try {
                    if (bytes.size > 64 * 1024 || !output.append(bytes)) return null
                } finally {
                    bytes.fill(0)
                }
            }
            if (output.digest() != expected) return null
            val decoded = runCatching { Json.parseToJsonElement(output.decode()) as? JsonObject }.getOrNull() ?: return null
            val size = output.size
            output.clear()
            if (initial != null && currentRevision() != initial || !authorized()) {
                cache.clear()
                return null
            }
            if (key != null) cache.retain(key, decoded, size)
            decoded
        } finally {
            // Includes cancellation, missing chunks, digest mismatch and authorization rejection.
            output.clear()
        }
    }
}

/** Bounded mutable plaintext assembly without an unwiped stream buffer or full duplicate byte copy. */
internal class ProtectedCheckpointBuffer(private val limit: Int) {
    private var bytes = ByteArray(0)
    var size = 0
        private set

    fun append(chunk: ByteArray): Boolean {
        if (chunk.size > limit - size) return false
        val required = size + chunk.size
        if (required > bytes.size) {
            val previous = bytes
            bytes = previous.copyOf(maxOf(required, minOf(limit, maxOf(4096, previous.size * 2))))
            previous.fill(0)
        }
        chunk.copyInto(bytes, size)
        size = required
        return true
    }

    fun digest(): String = MessageDigest.getInstance("SHA-256").apply {
        update(bytes, 0, size)
    }.digest().joinToString("") { "%02x".format(it) }

    fun decode(): String = bytes.decodeToString(endIndex = size, throwOnInvalidSequence = true)

    fun clear() {
        bytes.fill(0)
        bytes = ByteArray(0)
        size = 0
    }
}
