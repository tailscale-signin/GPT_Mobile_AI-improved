package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlin.coroutines.ContinuationInterceptor
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext

/** A bounded, authority-keyed owner for compatible physical metadata reads.
 * Mutations and explicitly owned evidence reads never share a flight.
 */
internal class GatewayReadSupervisor<T>(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val jitter: () -> Long = { Random.nextLong(0, 1_000) },
    private val isTransient: (Throwable) -> Boolean,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private data class Failure(val count: Int, val until: Long, val cause: Throwable)
    private data class Cached<T>(val value: T, val until: Long)
    private data class Rejection(val error: Throwable, val until: Long)
    private class Flight<T>(val result: Deferred<T>, var users: Int = 0)
    private val lock = Any()
    private val flights = mutableMapOf<String, Flight<T>>()
    private val failures = linkedMapOf<String, Failure>()
    private val cached = linkedMapOf<String, Cached<T>>()
    private val rejected = linkedMapOf<String, Rejection>()
    private val probes = mutableSetOf<String>()
    private var activeReads = 0

    suspend fun read(
        authority: String,
        refresh: Boolean = false,
        owned: Boolean = false,
        cacheMillis: Long = 0,
        rejectionMillis: Long = 0,
        isCurrent: (T) -> Boolean = { true },
        load: suspend () -> T
    ): T {
        // Keep diagnostic context, while giving the physical read its own lifetime.
        val context = currentCoroutineContext().minusKey(Job).minusKey(ContinuationInterceptor)
        val flightKey = if (owned) null else "$authority|$refresh"
        val flight = synchronized(lock) {
            if (!refresh && !owned) {
                cached[authority]?.takeIf { it.until > now() && isCurrent(it.value) }?.let { return it.value }
                rejected[authority]?.takeIf { it.until > now() }?.let { throw it.error }
            }
            // A completed request may still have waiters unwinding. It is
            // no longer an in-flight refresh, and any reuse must go through
            // the cache's expiry and revision checks above.
            val existing = flightKey?.let(flights::get)?.takeUnless { it.result.isCompleted }
            if (existing != null) {
                existing.users++
                existing
            } else {
                val failure = failures[authority]
                if (failure != null && (failure.until > now() || authority in probes)) {
                    throw GatewayReadCircuitOpen((failure.until - now()).coerceAtLeast(0), failure.cause)
                }
                check(activeReads < 128) { "Gateway metadata read capacity is occupied." }
                val probe = failure != null
                if (probe) probes.add(authority)
                activeReads++
                val result = scope.async(context = context, start = CoroutineStart.LAZY) {
                    try {
                        val value = load()
                        synchronized(lock) {
                            failures.remove(authority)
                            rejected.remove(authority)
                            if (cacheMillis > 0) {
                                if (cached.size >= 128 && authority !in cached) cached.remove(cached.keys.first())
                                cached[authority] = Cached(value, now() + cacheMillis)
                            }
                        }
                        value
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (rejectionMillis > 0) {
                            synchronized(lock) {
                                cached.remove(authority)
                                if (rejected.size >= 128 && authority !in rejected) rejected.remove(rejected.keys.first())
                                rejected[authority] = Rejection(error, now() + rejectionMillis)
                            }
                        }
                        if (isTransient(error)) {
                            synchronized(lock) {
                                val count = ((failures[authority]?.count ?: 0) + 1).coerceAtMost(8)
                                val delay = if (count < 3) {
                                    0L
                                } else {
                                    (5_000L shl (count - 3).coerceIn(0, 5)).coerceAtMost(120_000L) + jitter().coerceIn(0, 999)
                                }
                                if (failures.size >= 128 && authority !in failures) failures.remove(failures.keys.first())
                                failures[authority] = Failure(count, now() + delay, error)
                            }
                        }
                        throw error
                    }
                }
                result.invokeOnCompletion {
                    synchronized(lock) {
                        activeReads--
                        if (probe) probes.remove(authority)
                    }
                }
                Flight(result, 1).also { if (flightKey != null) flights[flightKey] = it }
            }
        }
        flight.result.start()
        return try {
            flight.result.await()
        } finally {
            synchronized(lock) {
                flight.users--
                if (flight.users == 0) {
                    if (flightKey != null && flights[flightKey] === flight) flights.remove(flightKey)
                    if (!flight.result.isCompleted) {
                        flight.result.cancel()
                    }
                }
            }
        }
    }
}

internal class GatewayReadCircuitOpen(val remainingMillis: Long, cause: Throwable) : IllegalStateException("Gateway metadata connection is cooling down.", cause)
