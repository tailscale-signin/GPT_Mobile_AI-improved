package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Content-free reservations survive restarts; changing a plugin cannot reset a turn's budget. */
@Singleton
class RetrievalRunStore internal constructor(private val vault: SecretVault, private val now: () -> Long) {
    @Inject internal constructor(vault: SecretVault) : this(vault, System::currentTimeMillis)

    private val mutex = Mutex()
    private data class Entry(val budget: RetrievalBudget, val persistent: Boolean)
    private val turns = linkedMapOf<String, Entry>()
    private val json = Json { ignoreUnknownKeys = true }
    private val memoryCache = linkedMapOf<String, JsonObject>()
    private val deletedChats = mutableSetOf<Int>()

    private fun cacheReference(chatId: Int, identity: String, key: String) =
        "retrieval-evidence-$chatId-" + researchHash("${identity.length}:$identity${key.length}:$key")

    internal suspend fun loadCached(chatId: Int, identity: String, key: String, persistent: Boolean): JsonObject? = mutex.withLock {
        if (chatId in deletedChats) return@withLock null
        val reference = cacheReference(chatId, identity, key)
        val cached = if (persistent) {
            vault.read(reference)?.let { bytes ->
                try {
                    if (bytes.size <= 96_000) json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject else null
                } finally {
                    bytes.fill(0)
                }
            }
        } else {
            memoryCache[reference]
        }
        if (cached == null) return@withLock null
        val captured = (cached["capturedAt"] as? JsonPrimitive)?.longOrNull
        val result = cached["result"] as? JsonObject
        val age = captured?.let { runCatching { Math.subtractExact(now(), it) }.getOrNull() }
        if ((cached["schemaVersion"] as? JsonPrimitive)?.longOrNull != 1L ||
            (cached["identityHash"] as? JsonPrimitive)?.contentOrNull != researchHash(identity) ||
            (cached["keyHash"] as? JsonPrimitive)?.contentOrNull != researchHash(key) ||
            result == null ||
            (cached["contentHash"] as? JsonPrimitive)?.contentOrNull != researchHash(result.toString()) ||
            age == null ||
            age !in 0..300_000L
        ) {
            if (persistent) vault.delete(reference) else memoryCache.remove(reference)
            return@withLock null
        }
        result
    }

    internal suspend fun saveCached(chatId: Int, identity: String, key: String, result: JsonObject, persistent: Boolean) = mutex.withLock {
        requireCurrentChat(chatId)
        val reference = cacheReference(chatId, identity, key)
        val record = buildJsonObject {
            put("schemaVersion", 1)
            put("capturedAt", now())
            put("identityHash", researchHash(identity))
            put("keyHash", researchHash(key))
            put("contentHash", researchHash(result.toString()))
            put("result", result)
        }
        val bytes = record.toString().toByteArray(Charsets.UTF_8)
        try {
            if (bytes.size > 96_000) return@withLock
            if (persistent) {
                val references = vault.references().filter { it.startsWith("retrieval-evidence-$chatId-") && it != reference }
                if (references.size >= 256) references.take(references.size - 255).forEach { vault.delete(it) }
                vault.put(reference, bytes)
            } else {
                if (memoryCache.size >= 128) memoryCache.remove(memoryCache.keys.first())
                memoryCache[reference] = record
            }
        } finally {
            bytes.fill(0)
        }
    }

    internal suspend fun open(chatId: Int, turnId: String, persistent: Boolean, cloudMicros: Long, pages: Int, queries: Int): RetrievalBudget = mutex.withLock {
        requireCurrentChat(chatId)
        val key = "retrieval-budget-$chatId-" + researchHash(turnId)
        val existing = turns[key]
        if (existing != null) {
            check(existing.persistent == persistent) { "Retrieval persistence authority changed" }
            existing.budget.narrow(cloudMicros, pages, queries)
            return@withLock existing.budget
        }
        val initial = if (persistent) {
            vault.read(key)?.let { bytes ->
                try {
                    require(bytes.size <= 262_144) { "Retrieval reservation record is too large" }
                    json.decodeFromString<RetrievalBudgetSnapshot>(bytes.toString(Charsets.UTF_8))
                } finally {
                    bytes.fill(0)
                }
            }
        } else {
            null
        }
        val budget = RetrievalBudget(cloudLimitMicros = cloudMicros, pageLimit = pages, queryLimit = queries, initial = initial, persist = { snapshot ->
            if (persistent) {
                val bytes = json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
                try {
                    vault.put(key, bytes)
                } finally {
                    bytes.fill(0)
                }
            }
        })
        // An evicted live budget would permit two independent owners. Never evict active accounting.
        check(turns.size < 4096) { "Retrieval accounting capacity reached" }
        turns[key] = Entry(budget, persistent)
        budget
    }

    /** Called after conversation cancellation. Stale scopes cannot recreate deleted accounting. */
    suspend fun deleteChat(chatId: Int) = withContext(NonCancellable) {
        mutex.withLock {
            deletedChats += chatId
            val budgetPrefix = "retrieval-budget-$chatId-"
            val evidencePrefix = "retrieval-evidence-$chatId-"
            val owned = turns.filterKeys { it.startsWith(budgetPrefix) }
            for (entry in owned.values) entry.budget.revoke()
            owned.keys.forEach(turns::remove)
            memoryCache.keys.removeAll { it.startsWith(evidencePrefix) }
            (owned.keys + vault.references().filter { it.startsWith(budgetPrefix) || it.startsWith(evidencePrefix) }).forEach { vault.delete(it) }
        }
    }

    private fun requireCurrentChat(chatId: Int) {
        if (chatId in deletedChats) throw RetrievalBudgetRejected("RETRIEVAL_RUN_REVOKED")
    }
}
