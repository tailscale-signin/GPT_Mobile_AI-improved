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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** An immediate process-wide heap observation, not proof that a cache freed physical memory. */
data class HeapEvictionObservation(
    val ownersVisited: Int,
    val estimatedReleasedBytes: Long,
    val javaHeadroomBeforeBytes: Long,
    val javaHeadroomAfterBytes: Long
) {
    init {
        require(ownersVisited > 0 && estimatedReleasedBytes >= 0 && javaHeadroomBeforeBytes >= 0 && javaHeadroomAfterBytes >= 0)
    }

    internal fun json(): JsonObject = buildJsonObject {
        put("owners_visited", ownersVisited)
        put("estimated_released_bytes", estimatedReleasedBytes)
        put("java_headroom_before_bytes", javaHeadroomBeforeBytes)
        put("java_headroom_after_bytes", javaHeadroomAfterBytes)
        put("observed_java_headroom_delta_bytes", javaHeadroomAfterBytes - javaHeadroomBeforeBytes)
        put("attribution", "PROCESS_WIDE_CORRELATED_NOT_EXCLUSIVE")
    }
}

class JavaHeapWorkDeferred(
    message: String = "Java heap capacity is temporarily unavailable; retained work can resume later.",
    val operation: String = "diagnostic_capture",
    val requiredHeadroomBytes: Long = 0,
    val estimatedAllocationBytes: Long = 0,
    val observedHeadroomBytes: Long = 0,
    val reservedBytes: Long = 0,
    val authority: dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority? = null,
    val cacheEviction: HeapEvictionObservation? = null
) : IOException(message) {
    init {
        require(operation.length in 1..96)
        require(requiredHeadroomBytes >= 0 && estimatedAllocationBytes >= 0 && observedHeadroomBytes >= 0 && reservedBytes >= 0)
    }

    fun details(): kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.buildJsonObject {
        put("failure_origin", kotlinx.serialization.json.JsonPrimitive("LOCAL_RESOURCE"))
        put("code", kotlinx.serialization.json.JsonPrimitive("JAVA_HEAP_WORK_DEFERRED"))
        put("task_state", kotlinx.serialization.json.JsonPrimitive("WAITING_FOR_MEMORY"))
        put("recovery_state", kotlinx.serialization.json.JsonPrimitive("WAITING_FOR_MEMORY"))
        put("failed_stage", kotlinx.serialization.json.JsonPrimitive(operation))
        put("required_headroom_bytes", kotlinx.serialization.json.JsonPrimitive(requiredHeadroomBytes))
        put("estimated_allocation_bytes", kotlinx.serialization.json.JsonPrimitive(estimatedAllocationBytes))
        put("observed_headroom_bytes", kotlinx.serialization.json.JsonPrimitive(observedHeadroomBytes))
        put("reserved_bytes", kotlinx.serialization.json.JsonPrimitive(reservedBytes))
        cacheEviction?.let { put("optional_cache_eviction", it.json()) }
        put("request_replay_allowed", kotlinx.serialization.json.JsonPrimitive(false))
        put("next_action", kotlinx.serialization.json.JsonPrimitive("WAIT_FOR_MEMORY"))
    }
}

/** Bounds simultaneous parsing/export allocations independently from native-model RAM. */
object JavaHeapWorkGate {
    private const val MIB = 1024L * 1024
    private val runtime = Runtime.getRuntime()
    private val capacity = if (runtime.maxMemory() <= 384 * MIB) 1 else 2
    private val permits = Semaphore(capacity)
    private val exclusiveAdmission = Mutex()
    private val sequence = AtomicLong()
    private val operations = ConcurrentHashMap<Long, String>()
    private val reservations = HeapReservations()
    private val preparationMemory = IntelligencePreparationMemory()

    @Volatile private var systemObservation: Pair<Long, Long>? = null

    val reservedBytes: Long get() = reservations.reservedBytes

    /** Native admission supplies fresh system headroom; Java parsing shares that ceiling. */
    fun observeSystemHeadroom(availableBytes: Long) {
        systemObservation = availableBytes.coerceAtLeast(0) to System.nanoTime()
    }

    val activeOperations: String get() = operations.values.sorted().joinToString(",")
    internal val hasPreparationCapacity: Boolean get() = permits.availablePermits > 0 && preparationAllowed
    val headroomBytes: Long get() = headroomObservation().coerceAtLeast(0)

    /** Tests replace this. Garbage that earlier classes left in a shared test process counts as used memory. */
    @Volatile internal var headroomObservation: () -> Long = ::observedHeadroom
    internal fun observedHeadroom(): Long = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
    private val availableHeadroomBytes: Long get() {
        val system = systemObservation?.takeIf { System.nanoTime() - it.second in 0..5_000_000_000L }?.first
        return minOf(headroomBytes, system ?: Long.MAX_VALUE)
    }
    internal fun canResume(required: Long, allocation: Long): Boolean {
        val available = availableHeadroomBytes
        return available >= required && allocation <= (available - 16 * MIB - reservedBytes).coerceAtLeast(0)
    }
    internal val preparationAllowed: Boolean get() = preparationMemory.available(
        DiagnosticExportMemory.sample().copy(javaHeadroomBytes = (availableHeadroomBytes - reservedBytes).coerceAtLeast(0))
    )

    /** Background source work shares the same capacity as parsing and diagnostic exports. */
    internal fun tryPreparation(available: () -> Boolean): PreparationLease? {
        if (!available() || !preparationAllowed || !permits.tryAcquire()) return null
        var reserved = 0L
        var transferred = false
        try {
            if (!available() || !preparationAllowed) return null
            val allocation = maxOf(16 * MIB, runtime.maxMemory() / 8)
            if (!reservations.tryAcquire(allocation, availableHeadroomBytes, 16 * MIB)) return null
            reserved = allocation
            if (!available() || !preparationAllowed) return null
            val preparation = PreparationLease(lease("repository_preparation", 1, allocation))
            transferred = true
            return preparation
        } finally {
            // A readiness callback may throw or cancel at either recheck. Until
            // ownership transfers to the lease, this call owns every acquired resource.
            if (!transferred) {
                reservations.release(reserved)
                permits.release()
            }
        }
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
            // Competing captures must not each hold one slot while waiting for the other.
            // Serialize only multi-slot acquisition; cancellation still returns partial permits.
            exclusiveAdmission.withLock {
                repeat(capacity) {
                    permits.acquire()
                    acquired++
                }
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

    private fun lease(operation: String, count: Int, allocation: Long = 0): AutoCloseable {
        val id = sequence.incrementAndGet()
        operations[id] = operation.take(96)
        val held = AtomicBoolean(true)
        return AutoCloseable {
            if (held.compareAndSet(true, false)) {
                operations.remove(id)
                reservations.release(allocation)
                repeat(count) { permits.release() }
                BackgroundPreparationSignal.changed()
            }
        }
    }

    /**
     * Work of unknown size waits for a flat share of the heap. Work with an estimate needs only that size
     * and the safety reserve. On a 256 MiB heap the flat share once refused a 2 MiB read with 30 MiB free.
     */
    private fun defaultRequirement(estimatedAllocationBytes: Long?): Long {
        val share = maxOf(16 * MIB, runtime.maxMemory() / 8)
        val allocation = estimatedAllocationBytes?.coerceIn(MIB, share) ?: return share
        return minOf(share, 16 * MIB + allocation)
    }

    suspend fun <T> run(operation: String, minimumHeadroomBytes: Long? = null, estimatedAllocationBytes: Long? = null, block: suspend () -> T): T {
        suspend fun reserved(): T {
            currentCoroutineContext().ensureActive()
            val required = minimumHeadroomBytes?.coerceAtLeast(MIB) ?: defaultRequirement(estimatedAllocationBytes)
            val allocation = estimatedAllocationBytes?.coerceAtLeast(MIB) ?: required
            var admitted = false
            var eviction: HeapEvictionObservation? = null
            for (attempt in 0..8) {
                currentCoroutineContext().ensureActive()
                val available = availableHeadroomBytes
                admitted = available >= required && reservations.tryAcquire(allocation, available, 16 * MIB)
                if (admitted) break
                if (attempt == 0) {
                    val before = headroomBytes
                    val released = IntelligenceMemoryPressure.releaseOptional("heap_admission")
                    if (released.owners > 0) {
                        eviction = HeapEvictionObservation(released.owners, released.estimatedBytes, before, headroomBytes)
                    }
                }
                if (attempt < 8) delay(25)
            }
            if (!admitted) {
                throw JavaHeapWorkDeferred(
                    operation = operation.take(96).ifBlank { "heap_admission" },
                    requiredHeadroomBytes = required,
                    estimatedAllocationBytes = allocation,
                    observedHeadroomBytes = availableHeadroomBytes,
                    reservedBytes = reservedBytes,
                    authority = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.authority,
                    cacheEviction = eviction
                )
            }
            val id = sequence.incrementAndGet()
            operations[id] = operation.take(96)
            return try {
                withContext(Permit()) { block() }
            } finally {
                operations.remove(id)
                reservations.release(allocation)
            }
        }
        // Nested parsing retains its parent's allocation and reserves only its
        // own additional working set without acquiring a second execution slot.
        return try {
            if (currentCoroutineContext()[Permit] != null) reserved() else permits.withPermit { reserved() }
        } finally {
            BackgroundPreparationSignal.changed()
        }
    }

    private class Permit : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Permit>
    }
}

internal class HeapReservations {
    var reservedBytes: Long = 0
        @Synchronized get
        private set

    @Synchronized fun tryAcquire(bytes: Long, availableBytes: Long, reserveBytes: Long): Boolean {
        require(bytes >= 0 && reserveBytes >= 0)
        val usable = (availableBytes - reserveBytes).coerceAtLeast(0)
        if (bytes > usable || reservedBytes > usable - bytes) return false
        reservedBytes += bytes
        return true
    }

    @Synchronized fun release(bytes: Long) {
        require(bytes in 0..reservedBytes)
        reservedBytes -= bytes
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
