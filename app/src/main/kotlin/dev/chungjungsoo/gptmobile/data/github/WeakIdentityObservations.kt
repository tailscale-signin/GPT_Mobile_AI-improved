package dev.chungjungsoo.gptmobile.data.github

import java.lang.ref.WeakReference

/** Bounded identity metadata only; the caller owns the response body and synchronization. */
internal class WeakIdentityObservations<K : Any, V : Any>(private val maximumEntries: Int) {
    private data class Entry<K : Any, V : Any>(val key: WeakReference<K>, val value: V)
    private val entries = ArrayDeque<Entry<K, V>>()

    init {
        require(maximumEntries > 0)
    }

    operator fun get(key: K): V? {
        entries.removeAll { it.key.get() == null }
        return entries.firstOrNull { it.key.get() === key }?.value
    }

    operator fun set(key: K, value: V) {
        remove(key)
        entries.add(Entry(WeakReference(key), value))
        while (entries.size > maximumEntries) entries.removeFirst()
    }

    fun remove(key: K) {
        entries.removeAll { entry -> entry.key.get().let { it == null || it === key } }
    }

    fun clear() = entries.clear()
}
