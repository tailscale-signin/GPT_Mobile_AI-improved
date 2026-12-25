package dev.chungjungsoo.gptmobile.data.network.gateway

/**
 * Bounded transport resources, independently of job authority or mutation ownership.
 * A retired client accepts no new request. Its already started requests keep their
 * original resource until the response, failure or cancellation has been consumed.
 * Call these methods on IO when the resource's close/eviction can block.
 */
internal class GatewayConnectionOwner<K : Any, C : Any>(
    private val capacity: Int,
    private val networkEpoch: () -> Long,
    private val create: (K) -> C,
    private val evictIdle: (C) -> Unit,
    private val close: (C) -> Unit
) {
    init {
        require(capacity in 1..64)
    }

    private class Entry<K, C>(val key: K, val client: C, var lastUsed: Long) {
        var users = 0
        var retired = false
    }

    private val lock = Any()
    private val entries = mutableListOf<Entry<K, C>>()
    private var observedEpoch: Long? = null
    private var sequence = 0L

    class Lease<C> internal constructor(
        private val client: C,
        private val beginRequest: () -> Unit,
        private val requireStarted: () -> Unit,
        private val releaseRequest: () -> Unit,
        private val evictSelectedIdle: () -> Unit
    ) {
        /** The caller must enter its response-owning try/finally before accessing the client. */
        val resource: C get() = client.also { requireStarted() }
        fun begin() = beginRequest()
        fun release() = releaseRequest()
        fun evictIdle() = evictSelectedIdle()
    }

    fun acquire(key: K): Lease<C> = synchronized(lock) {
        observeNetwork()
        closeRetired()
        val existing = entries.singleOrNull { !it.retired && it.key == key }
        val entry = existing ?: run {
            if (entries.size >= capacity) {
                entries.filter { it.users == 0 && !it.retired }.minByOrNull { it.lastUsed }?.retired = true
                closeRetired()
            }
            check(entries.size < capacity) { "Gateway connection capacity is occupied by active or retiring requests. Retry after their original outcomes are observed." }
            Entry(key, create(key), ++sequence).also(entries::add)
        }
        entry.users++
        entry.lastUsed = ++sequence
        var started = false
        var released = false
        Lease(
            entry.client,
            beginRequest = {
                synchronized(lock) {
                    observeNetwork()
                    check(!released && !started && !entry.retired) { "The prepared Gateway connection was retired before dispatch. No request was sent." }
                    started = true
                }
            },
            requireStarted = {
                synchronized(lock) {
                    check(started && !released) { "Gateway connection access requires the original active request owner." }
                }
            },
            releaseRequest = {
                synchronized(lock) {
                    if (!released) {
                        released = true
                        entry.users--
                        entry.lastUsed = ++sequence
                        closeRetired()
                    }
                }
            },
            evictSelectedIdle = {
                synchronized(lock) {
                    // A completed attempt may evict its own idle socket before
                    // the one safe GET retry. Never resolve a different identity.
                    if (entry in entries) evictIdle(entry.client)
                }
            }
        )
    }

    fun retire(key: K) = synchronized(lock) {
        entries.filter { it.key == key }.forEach { it.retired = true }
        closeRetired()
    }

    fun retireAll() = synchronized(lock) {
        entries.forEach { it.retired = true }
        closeRetired()
    }

    private fun observeNetwork() {
        val epoch = networkEpoch()
        if (observedEpoch != null && observedEpoch != epoch) entries.forEach { it.retired = true }
        observedEpoch = epoch
    }

    private fun closeRetired() {
        entries.filter { it.retired && it.users == 0 }.forEach { entry ->
            // Cleanup cannot replace the original request outcome. A failed close
            // keeps its capacity reservation and is retried at the next boundary.
            if (runCatching { close(entry.client) }.isSuccess) entries.remove(entry)
        }
    }
}
