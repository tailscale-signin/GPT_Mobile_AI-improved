package dev.chungjungsoo.gptmobile.data.workspace

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Same bounded JSON byte stream, normalized at large immutable body boundaries before encryption. */
internal object ProtectedCheckpointBodies {
    const val MAXIMUM_BYTES = 1_500_000
    const val MAXIMUM_CHUNKS = 25
    const val CHUNK_BYTES = 60_000
    private val bodies = setOf("verdict", "test_checklist", "acceptance_ledger", "execution_ledger", "output_checkpoint", "checkpoint")
    fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun reference(chatId: Int, recordId: String, bytes: ByteArray, occurrence: Int): String {
        require(chatId > 0 && occurrence in 0 until MAXIMUM_CHUNKS)
        val owner = if (recordId.startsWith("github-evidence:")) recordId.substringBeforeLast(':') else recordId
        val ownerDigest = hash(owner.encodeToByteArray()).take(16)
        return "workspace-memory-$chatId-b${ownerDigest}_${hash(bytes)}_$occurrence"
    }

    fun split(payload: JsonObject, original: ByteArray): List<ByteArray> {
        require(original.size <= MAXIMUM_BYTES)
        val parts = mutableListOf<ByteArray>()
        val pending = ByteArrayOutputStream()
        fun append(bytes: ByteArray) {
            pending.write(bytes)
        }
        fun flush() {
            val value = pending.toByteArray()
            for (start in value.indices step CHUNK_BYTES) parts += value.copyOfRange(start, minOf(start + CHUNK_BYTES, value.size))
            value.fill(0)
            pending.reset()
        }
        fun visit(node: JsonObject, depth: Int) {
            append("{".encodeToByteArray())
            node.entries.forEachIndexed { index, (key, value) ->
                if (index > 0) append(",".encodeToByteArray())
                append((JsonPrimitive(key).toString() + ":").encodeToByteArray())
                val bytes = value.toString().encodeToByteArray()
                try {
                    if (key in bodies && bytes.size >= CHUNK_BYTES) {
                        flush()
                        if (depth < 3 && value is JsonObject && value.keys.any { it in bodies }) {
                            visit(value, depth + 1)
                            flush()
                        } else {
                            for (start in bytes.indices step CHUNK_BYTES) parts += bytes.copyOfRange(start, minOf(start + CHUNK_BYTES, bytes.size))
                        }
                    } else {
                        append(bytes)
                    }
                } finally {
                    bytes.fill(0)
                }
            }
            append("}".encodeToByteArray())
        }
        visit(payload, 0)
        flush()
        if (parts.size <= MAXIMUM_CHUNKS) return parts
        // Boundary overhead must never widen the existing storage allowance.
        parts.forEach { it.fill(0) }
        return original.indices.step(CHUNK_BYTES).map { start -> original.copyOfRange(start, minOf(start + CHUNK_BYTES, original.size)) }
    }
}

/** Bounded authenticated-object reuse. Revalidation of row ownership and ciphertext revisions is mandatory at the call site. */
internal class ProtectedCheckpointReadCache {
    private val values = linkedMapOf<String, Pair<JsonObject, Int>>()
    private var characters = 0

    @Synchronized fun get(key: String): JsonObject? = values[key]?.first

    @Synchronized fun retain(key: String, value: JsonObject, size: Int) {
        if (size > 1_500_000) return
        values.remove(key)?.let { characters -= it.second }
        // Room for the two current projections of one suite, which alternate in every round.
        while (values.isNotEmpty() && (characters + size > 3_000_000 || values.size >= 8)) {
            val first = values.entries.first()
            characters -= first.value.second
            values.remove(first.key)
        }
        values[key] = value to size
        characters += size
    }

    @Synchronized fun clear() {
        values.clear()
        characters = 0
    }

    /** Retained source bytes are a conservative cache weight, not a measured heap saving. */
    @Synchronized fun releaseOptionalMemory(): Long {
        val released = characters.toLong()
        clear()
        return released
    }
}
