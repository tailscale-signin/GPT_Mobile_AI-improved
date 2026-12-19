package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

/** Immutable bounded revisions allow a successor run to retain spent work without rewriting an older owner's record. */
internal class IntelligenceCheckpointJournal(
    private val read: suspend (String) -> JsonObject?,
    /** True only for a newly stored, fenced record; an identical existing record does not grant another dispatch. */
    private val append: suspend (String, JsonObject) -> Boolean
) {
    private val mutex = Mutex()
    private val revisions = mutableMapOf<String, Int>()
    private val snapshots = mutableMapOf<String, JsonObject?>()

    suspend fun load(key: String): JsonObject? = mutex.withLock {
        var current: JsonObject? = null
        var revision = -1
        for (index in 0 until MAX_REVISIONS) {
            val retained = read("$key:revision:$index") ?: break
            current = retained
            revision = index
        }
        revisions[key] = revision
        snapshots[key] = current
        current
    }

    suspend fun save(key: String, value: JsonObject) = mutex.withLock {
        check(revisions.containsKey(key)) { "The intelligence checkpoint was not loaded before writing." }
        if (snapshots[key] == value) return@withLock
        val next = requireNotNull(revisions[key]) + 1
        check(next < MAX_REVISIONS) { "The accepted intelligence checkpoint allowance is exhausted." }
        val record = "$key:revision:$next"
        check(append(record, value)) { "The intelligence checkpoint revision already has an owner." }
        check(read(record) == value) { "The intelligence checkpoint revision was not retained." }
        revisions[key] = next
        snapshots[key] = value
    }

    companion object {
        // At most four calls: each starts and settles, and up to four final publications
        // retain their applied check counters. Extra capacity does not add model stages.
        private const val MAX_REVISIONS = 16
    }
}
