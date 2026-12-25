package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Bounded encrypted, conversation-scoped source snapshots. Access is checked on every use. */
@Singleton
class ScopedSearchEvidenceStore @Inject constructor(private val vault: SecretVault) {
    data class Entry(val key: String, val capturedAt: Long, val sources: List<JsonObject>, val dispatches: Int)

    private val lock = Mutex()
    private val revoked = mutableSetOf<Int>()
    internal val shared = UniversalEvidenceMemory(vault, lock, revoked)
    private val generations = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    internal fun generation(chatId: Int) = generations[chatId] ?: 0L
    private val json = Json { ignoreUnknownKeys = true }
    private fun reference(chatId: Int) = "search_evidence_v1_$chatId"

    // Preserve the v1 wire format. Validate each snapshot separately so that
    // one malformed or non-cacheable entry cannot disable the entire vault.
    private fun Entry.eligible() = key.isNotBlank() &&
        capturedAt > 0 &&
        dispatches >= 0 &&
        sources.size in 1..100 &&
        dev.chungjungsoo.gptmobile.data.agent.tool.AuthoritativeSearchEvidence.cacheable(sources)

    private fun encode(entries: List<Entry>): ByteArray = JsonArray(
        entries.map { entry ->
            buildJsonObject {
                put("key", entry.key)
                put("capturedAt", entry.capturedAt)
                put("sources", JsonArray(entry.sources))
                put("dispatches", entry.dispatches)
            }
        }
    ).toString().encodeToByteArray()

    private suspend fun entries(chatId: Int): List<Entry> {
        val bytes = vault.read(reference(chatId)) ?: return emptyList()
        return try {
            if (bytes.size > 60_000) return emptyList()
            val rows = json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonArray ?: return emptyList()
            rows.take(12).mapNotNull { item ->
                val row = item as? JsonObject ?: return@mapNotNull null
                val key = (row["key"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
                val timestamp = (row["capturedAt"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                val count = (row["dispatches"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                val sources = row["sources"] as? JsonArray ?: return@mapNotNull null
                if (sources.any { it !is JsonObject }) return@mapNotNull null
                Entry(key, timestamp, sources.filterIsInstance<JsonObject>(), count).takeIf { it.eligible() }
            }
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
            if (!entry.eligible() || now - entry.capturedAt !in 0..300_000L) {
                removeLocked(chatId, entry.key)
                return@withLock
            }
            val previous = entries(chatId).filter { it.key != entry.key && now - it.capturedAt in 0..300_000L }
            val candidates = (listOf(entry) + previous).take(12).toMutableList()
            var encoded = encode(candidates)
            while (encoded.size > 60_000 && candidates.isNotEmpty()) {
                encoded.fill(0)
                candidates.removeAt(candidates.lastIndex)
                encoded = encode(candidates)
            }
            try {
                if (candidates.isEmpty()) {
                    removeLocked(chatId, entry.key)
                } else if (allowed()) {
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
        lock.withLock { removeLocked(chatId, key) }
    }

    private suspend fun removeLocked(chatId: Int, key: String) {
        val previous = entries(chatId)
        val next = previous.filterNot { it.key == key }
        if (next.size != previous.size) {
            val bytes = encode(next)
            try {
                if (next.isEmpty()) vault.delete(reference(chatId)) else vault.put(reference(chatId), bytes)
            } finally {
                bytes.fill(0)
            }
        }
    }

    suspend fun forgetChat(chatId: Int) = lock.withLock {
        revoked.add(chatId)
        generations[chatId] = generation(chatId) + 1L
        vault.delete(reference(chatId))
        shared.forgetLocked(chatId)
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
