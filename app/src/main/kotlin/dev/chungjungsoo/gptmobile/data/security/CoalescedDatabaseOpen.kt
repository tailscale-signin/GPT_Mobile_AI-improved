package dev.chungjungsoo.gptmobile.data.security

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal data class DatabaseOpenObservation(
    val writable: Boolean,
    val queueNanos: Long,
    val openNanos: Long,
    val physicalOpen: Boolean,
    val successful: Boolean
)

/** One cold opener serves waiters; warm getters do not hold a wrapper monitor during native IO. */
internal class CoalescedDatabaseOpen<T : Any>(
    private val usable: (T, Boolean) -> Boolean,
    private val observed: (DatabaseOpenObservation) -> Unit = {},
    private val nanoTime: () -> Long = System::nanoTime
) {
    private val gate = ReentrantLock()

    @Volatile private var opened: T? = null

    fun get(writable: Boolean, open: () -> T): T {
        opened?.takeIf { usable(it, writable) }?.let { return it }
        val requested = nanoTime()
        gate.lock()
        val entered = nanoTime()
        var physicalOpen = false
        var successful = false
        try {
            val current = opened?.takeIf { usable(it, writable) }
            val result = current ?: run {
                physicalOpen = true
                open().also { opened = it }
            }
            successful = true
            return result
        } finally {
            val finished = nanoTime()
            gate.unlock()
            // Timing is an observation and cannot change a database's open/failed outcome.
            runCatching { observed(DatabaseOpenObservation(writable, entered - requested, if (physicalOpen) finished - entered else 0, physicalOpen, successful)) }
        }
    }

    fun configure(block: () -> Unit) = gate.withLock(block)

    fun close(block: () -> Unit) = gate.withLock {
        opened = null
        block()
    }
}
