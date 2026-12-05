package dev.chungjungsoo.gptmobile.data.diagnostics

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class JavaHeapWorkDeferred(message: String = "Java heap capacity is temporarily unavailable; retained work can resume later.") : IOException(message)

/** Bounds simultaneous parsing/export allocations independently from native-model RAM. */
object JavaHeapWorkGate {
    private const val MIB = 1024L * 1024
    private val runtime = Runtime.getRuntime()
    private val capacity = if (runtime.maxMemory() <= 384 * MIB) 1 else 2
    private val permits = Semaphore(capacity)
    private val sequence = AtomicLong()
    private val operations = ConcurrentHashMap<Long, String>()
    private val preparationMemory = IntelligencePreparationMemory()

    val activeOperations: String get() = operations.values.sorted().joinToString(",")
    val headroomBytes: Long get() = (runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())).coerceAtLeast(0)
    internal val preparationAllowed: Boolean get() = preparationMemory.available(DiagnosticExportMemory.sample())

    /** Background source work shares the same capacity as parsing and diagnostic exports. */
    internal fun tryPreparation(available: () -> Boolean): PreparationLease? {
        if (!available() || !preparationAllowed || !permits.tryAcquire()) return null
        if (!available() || !preparationAllowed) {
            permits.release()
            return null
        }
        return PreparationLease(lease("repository_preparation", 1))
    }

    internal class PreparationLease(private val capacity: AutoCloseable) : AutoCloseable {
        suspend fun <T> run(block: suspend () -> T): T = withContext(Permit()) { block() }
        override fun close() = capacity.close()
    }

    /** Nested admitted graph readers reuse their caller's source lease on small heaps. */
    internal suspend fun <T> prepare(available: () -> Boolean, block: suspend () -> T): T? {
        if (!available() || !preparationAllowed) return null
        if (currentCoroutineContext()[Permit] != null) return block()
        return tryPreparation(available)?.use { it.run(block) }
    }

    /** Capture has its own per-record memory guard and needs all allocation permits, not a second heap rejection. */
    internal suspend fun <T> exclusive(operation: String, block: suspend () -> T): T {
        check(currentCoroutineContext()[Permit] == null) { "Heap work cannot upgrade its own permit to an exclusive capture." }
        var acquired = 0
        try {
            repeat(capacity) {
                permits.acquire()
                acquired++
            }
            val lease = lease(operation, acquired)
            acquired = 0
            return lease.use { withContext(Permit()) { block() } }
        } finally {
            repeat(acquired) { permits.release() }
        }
    }

    /** Synchronous callers must never block a UI thread waiting for another allocator. */
    internal fun tryExclusive(operation: String): AutoCloseable? {
        var acquired = 0
        repeat(capacity) {
            if (!permits.tryAcquire()) {
                repeat(acquired) { permits.release() }
                return null
            }
            acquired++
        }
        return lease(operation, acquired)
    }

    private fun lease(operation: String, count: Int): AutoCloseable {
        val id = sequence.incrementAndGet()
        operations[id] = operation.take(96)
        val held = AtomicBoolean(true)
        return AutoCloseable {
            if (held.compareAndSet(true, false)) {
                operations.remove(id)
                repeat(count) { permits.release() }
            }
        }
    }

    suspend fun <T> run(operation: String, minimumHeadroomBytes: Long? = null, block: suspend () -> T): T {
        // A reader can invoke an extractor without acquiring the same permit twice.
        if (currentCoroutineContext()[Permit] != null) return block()
        return permits.withPermit {
            currentCoroutineContext().ensureActive()
            val required = minimumHeadroomBytes?.coerceAtLeast(MIB) ?: maxOf(16 * MIB, runtime.maxMemory() / 8)
            // A short suspended grace period lets an in-flight young/compacting GC
            // release memory before an otherwise safe, replayable read is rejected.
            if (!awaitJavaHeapHeadroom(required, headroom = { headroomBytes })) throw JavaHeapWorkDeferred()
            val id = sequence.incrementAndGet()
            operations[id] = operation.take(96)
            try {
                withContext(Permit()) { block() }
            } finally {
                operations.remove(id)
            }
        }
    }

    private class Permit : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Permit>
    }
}

internal suspend fun awaitJavaHeapHeadroom(
    requiredBytes: Long,
    waitMillis: Long = 200,
    pollMillis: Long = 25,
    headroom: () -> Long
): Boolean {
    require(requiredBytes >= 0 && waitMillis >= 0 && pollMillis > 0)
    val polls = (waitMillis / pollMillis).coerceAtMost(100).toInt()
    repeat(polls) {
        if (headroom() >= requiredBytes) return true
        currentCoroutineContext().ensureActive()
        delay(pollMillis)
    }
    return headroom() >= requiredBytes
}
