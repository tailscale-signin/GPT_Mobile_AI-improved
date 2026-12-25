package dev.chungjungsoo.gptmobile.data.workspace

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Shared content-addressed encrypted body lifetime; the caller still owns atomic Room publication. */
internal class ProtectedCheckpointBodyStore(
    private val leases: Leases,
    private val read: suspend (String) -> ByteArray?,
    private val write: suspend (String, ByteArray) -> Unit,
    private val delete: suspend (String) -> Unit,
    private val referenced: suspend (Int, String) -> Boolean
) {
    class Leases {
        val mutex = Mutex()
        val references = mutableMapOf<String, Int>()
    }

    /** Reserve before vault IO; no lock covers another writer's encryption or publication. */
    suspend fun acquire(chatId: Int, recordId: String, bytes: ByteArray, occurrence: Int): String {
        val reference = ProtectedCheckpointBodies.reference(chatId, recordId, bytes, occurrence)
        leases.mutex.withLock { leases.references[reference] = leases.references.getOrDefault(reference, 0) + 1 }
        try {
            val retained = read(reference)
            if (retained == null) {
                write(reference, bytes)
            } else {
                try {
                    check(retained.contentEquals(bytes)) { "Protected checkpoint body identity mismatch" }
                } finally {
                    retained.fill(0)
                }
            }
            return reference
        } catch (failure: Exception) {
            withContext(NonCancellable) { release(chatId, reference) }
            throw failure
        }
    }

    suspend fun release(chatId: Int, reference: String) {
        leases.mutex.withLock {
            val count = leases.references.getOrDefault(reference, 0) - 1
            if (count > 0) leases.references[reference] = count else leases.references.remove(reference)
        }
        prune(chatId, reference)
    }

    suspend fun prune(chatId: Int, reference: String) = leases.mutex.withLock {
        if (!reference.matches(Regex("workspace-memory-$chatId-[A-Za-z0-9_-]{1,90}")) || leases.references.getOrDefault(reference, 0) > 0) return@withLock
        // An unavailable reference index cannot prove an encrypted body is orphaned.
        val used = runCatching { referenced(chatId, reference) }.getOrDefault(true)
        if (!used) runCatching { delete(reference) }
    }
}
