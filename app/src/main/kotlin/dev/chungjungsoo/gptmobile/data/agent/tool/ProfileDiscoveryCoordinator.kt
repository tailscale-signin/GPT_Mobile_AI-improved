package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A failure belongs to one profile/source/authority, never to every configured tool. */
internal data class ProfileDiscoveryFailurePolicy(val code: String, val retryable: Boolean, val retryAtMs: Long? = null)

internal class ProfileDiscoveryBlocked(
    val policy: ProfileDiscoveryFailurePolicy,
    val retryAtMs: Long?,
    cause: Exception
) : IllegalStateException(
    if (policy.retryable) {
        "${policy.code}: This source is waiting for discovery recovery. Retry after the retained delay."
    } else {
        "${policy.code}: Automatic discovery is paused for this saved source. Repair its configuration or explicitly reconnect this source."
    },
    cause
)

/** Coalesce successful and failed refreshes; explicit repair only bypasses its own source's gate. */
internal class ProfileDiscoveryCoordinator<K : Any>(
    private val classify: (Exception) -> ProfileDiscoveryFailurePolicy,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private class Slot<K> {
        val mutex = Mutex()
        var serial = 0L
        var completed: K? = null
    }
    private class Lifetime(var callers: Int = 0)
    private data class Failure(val policy: ProfileDiscoveryFailurePolicy, val at: Long, val attempts: Int, val retryAt: Long?, val cause: Exception)
    private val slots = Array(32) { Slot<K>() }
    private val stateLock = Any()
    private val active = mutableMapOf<K, Lifetime>()
    private val failures = mutableMapOf<K, Failure>()

    suspend fun <T> refresh(key: K, force: Boolean, discover: suspend (coalesced: Boolean) -> T): T {
        val slot = slots[(key.hashCode() and Int.MAX_VALUE) % slots.size]
        val (lifetime, ticket) = synchronized(stateLock) {
            active.getOrPut(key) { Lifetime() }.also { it.callers++ } to slot.serial
        }
        try {
            return slot.mutex.withLock {
                val (coalesced, previous) = synchronized(stateLock) {
                    if (active[key] !== lifetime) throw CancellationException("Profile discovery was invalidated")
                    (ticket != slot.serial && slot.completed == key) to failures[key]
                }
                val now = clock()
                if (previous != null &&
                    (!force || coalesced) &&
                    (!previous.policy.retryable || now < previous.at || now < requireNotNull(previous.retryAt))
                ) {
                    throw ProfileDiscoveryBlocked(previous.policy, previous.retryAt, previous.cause)
                }
                try {
                    discover(coalesced).also {
                        synchronized(stateLock) {
                            if (active[key] !== lifetime) throw CancellationException("Profile discovery was invalidated")
                            failures.remove(key)
                            slot.completed = key
                            slot.serial++
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val policy = classify(failure)
                    val failedAt = clock()
                    val attempts = ((previous?.attempts ?: 0) + 1).coerceAtMost(7)
                    val delay = (5_000L shl (attempts - 1)).coerceAtMost(300_000L)
                    val retryAt = if (policy.retryable) maxOf(failedAt + delay, policy.retryAtMs ?: 0L) else null
                    synchronized(stateLock) {
                        if (active[key] === lifetime) {
                            // Bounded metadata, with no arguments, result bodies, or cross-profile sharing.
                            if (failures.size >= 256 && !failures.containsKey(key)) failures.entries.minByOrNull { it.value.at }?.let { failures.remove(it.key) }
                            failures[key] = Failure(policy, failedAt, attempts, retryAt, failure)
                            slot.completed = key
                            slot.serial++
                        }
                    }
                    throw failure
                }
            }
        } finally {
            synchronized(stateLock) {
                lifetime.callers--
                if (lifetime.callers == 0 && active[key] === lifetime) active.remove(key)
            }
        }
    }

    fun forget(matches: (K) -> Boolean) = synchronized(stateLock) {
        failures.keys.removeAll(matches)
        active.keys.removeAll(matches)
        slots.forEach { slot ->
            if (slot.completed?.let(matches) == true) {
                slot.completed = null
                slot.serial++
            }
        }
    }
}
