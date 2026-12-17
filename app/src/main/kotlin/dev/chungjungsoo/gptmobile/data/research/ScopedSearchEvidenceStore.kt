package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Bounded encrypted, conversation-scoped source snapshots. Access is checked on every use. */
@Singleton
class ScopedSearchEvidenceStore @Inject constructor(private val vault: SecretVault) {
    @Serializable
    data class Entry(val key: String, val capturedAt: Long, val sources: List<JsonObject>, val dispatches: Int)

    private val lock = Mutex()
    private val revoked = mutableSetOf<Int>()
    private val json = Json { ignoreUnknownKeys = true }
    private fun reference(chatId: Int) = "search_evidence_v1_$chatId"

    private suspend fun entries(chatId: Int): List<Entry> {
        val bytes = vault.read(reference(chatId)) ?: return emptyList()
        return try {
            json.decodeFromString<List<Entry>>(bytes.decodeToString())
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun read(chatId: Int, key: String, ttlMillis: Long, allowed: suspend () -> Boolean): Entry? = safely {
        lock.withLock {
            if (chatId in revoked || !allowed()) return@withLock null
            val now = System.currentTimeMillis()
            val entry = entries(chatId).firstOrNull { it.key == key && now - it.capturedAt in 0 until ttlMillis }
            entry?.takeIf { allowed() && System.currentTimeMillis() - it.capturedAt in 0 until ttlMillis }
        }
    }

    suspend fun save(chatId: Int, entry: Entry, allowed: suspend () -> Boolean) = safely {
        lock.withLock {
            if (chatId in revoked || !allowed()) return@withLock
            val now = System.currentTimeMillis()
            val previous = entries(chatId).filter { it.key != entry.key && now - it.capturedAt in 0..300_000L }
            val candidates = (listOf(entry) + previous).take(12).toMutableList()
            var encoded = json.encodeToString(candidates).encodeToByteArray()
            while (encoded.size > 60_000 && candidates.isNotEmpty()) {
                encoded.fill(0)
                candidates.removeAt(candidates.lastIndex)
                encoded = json.encodeToString(candidates).encodeToByteArray()
            }
            try {
                if (candidates.isNotEmpty() && allowed()) {
                    vault.put(reference(chatId), encoded)
                    if (!allowed()) vault.delete(reference(chatId))
                }
                Unit
            } finally {
                encoded.fill(0)
            }
        }
    }

    suspend fun remove(chatId: Int, key: String) = safely {
        lock.withLock {
            val previous = entries(chatId)
            val next = previous.filterNot { it.key == key }
            if (next.size != previous.size) {
                val bytes = json.encodeToString(next).encodeToByteArray()
                try {
                    if (next.isEmpty()) vault.delete(reference(chatId)) else vault.put(reference(chatId), bytes)
                } finally {
                    bytes.fill(0)
                }
            }
            Unit
        }
    }

    suspend fun forgetChat(chatId: Int) = lock.withLock {
        revoked.add(chatId)
        vault.delete(reference(chatId))
    }

    suspend fun allowChat(chatId: Int) = lock.withLock { revoked.remove(chatId) }

    private suspend fun <T> safely(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A cache failure must never prevent a fresh authorized search.
        null
    }
}
