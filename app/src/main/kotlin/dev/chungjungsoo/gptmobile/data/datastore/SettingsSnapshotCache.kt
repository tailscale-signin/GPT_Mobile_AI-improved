package dev.chungjungsoo.gptmobile.data.datastore

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coalesce simultaneous startup readers of one immutable settings document. DataStore
 * supplies the key on every read, including edits and restores outside the repository.
 * A failed decode never publishes a value or substitutes the last successful snapshot.
 */
internal class SettingsSnapshotCache<T : Any>(private val decode: (String) -> T) {
    private val lock = Mutex()
    private var last: Pair<String, T>? = null

    suspend fun read(raw: String): T = lock.withLock {
        last?.takeIf { it.first == raw }?.second ?: decode(raw).also { last = raw to it }
    }
}
