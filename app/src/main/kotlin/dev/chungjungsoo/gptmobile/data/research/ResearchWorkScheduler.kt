package dev.chungjungsoo.gptmobile.data.research

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Root-wide admission. Waiting coordinators and backoff timers never own a work permit. */
internal class ResearchWorkScheduler(acquisitionSlots: Int, inferenceSlots: Int) {
    enum class Lane { ACQUISITION, INFERENCE }
    enum class Priority { COMPLETION, REQUIRED_REVIEW, EVIDENCE, DISCOVERY }
    data class Observation(val requestedAcquisition: Int, val requestedInference: Int, val activeAcquisition: Int, val activeInference: Int, val peakAcquisition: Int, val peakInference: Int, val queued: Int)
    private data class Ticket(val id: Long, val lane: Lane, val priority: Priority, val host: String, val signal: CompletableDeferred<Long>)
    private val requestedAcquisition = acquisitionSlots.also { require(it in 1..8) }
    private val requestedInference = inferenceSlots.also { require(it in 1..2) }
    private val gate = Mutex()
    private val sequence = AtomicLong()
    private val queue = mutableListOf<Ticket>()
    private val active = linkedMapOf<Long, Ticket>()
    private var peakAcquisition = 0
    private var peakInference = 0
    private var closed = false

    suspend fun acquire(lane: Lane, priority: Priority, host: String = ""): Long {
        currentCoroutineContext().ensureActive()
        val ticket = Ticket(sequence.incrementAndGet(), lane, priority, host.lowercase(java.util.Locale.ROOT), CompletableDeferred())
        gate.withLock {
            check(!closed) { "RESEARCH_STOPPED" }
            check(queue.size < 2048) { "RESEARCH_QUEUE_CAPACITY" }
            queue += ticket
            admit()
        }
        return try {
            ticket.signal.await().also { currentCoroutineContext().ensureActive() }
        } catch (failure: Throwable) {
            withContext(NonCancellable) { release(ticket.id) }
            throw failure
        }
    }

    suspend fun release(id: Long) = gate.withLock {
        queue.removeAll { it.id == id }
        active.remove(id)
        admit()
    }

    suspend fun <T> withPermit(lane: Lane, priority: Priority, host: String = "", work: suspend () -> T): T {
        val id = acquire(lane, priority, host)
        return try {
            work()
        } finally {
            withContext(NonCancellable) { release(id) }
        }
    }

    suspend fun close() = gate.withLock {
        closed = true
        queue.forEach { it.signal.completeExceptionally(IllegalStateException("RESEARCH_STOPPED")) }
        queue.clear()
    }

    suspend fun observation() = gate.withLock {
        Observation(requestedAcquisition, requestedInference, active.values.count { it.lane == Lane.ACQUISITION }, active.values.count { it.lane == Lane.INFERENCE }, peakAcquisition, peakInference, queue.size)
    }

    private fun admit() {
        if (closed) return
        for (ticket in queue.sortedWith(compareBy<Ticket> { it.priority.ordinal }.thenBy { it.id })) {
            val limit = if (ticket.lane == Lane.INFERENCE) requestedInference else requestedAcquisition
            if (active.values.count { it.lane == ticket.lane } >= limit) continue
            // One slow host cannot consume all eight network slots. Empty host means a
            // composite adapter whose physical operations retain their own host gate.
            if (ticket.lane == Lane.ACQUISITION && ticket.host.isNotBlank() && active.values.count { it.lane == ticket.lane && it.host == ticket.host } >= minOf(2, limit)) continue
            queue.remove(ticket)
            active[ticket.id] = ticket
            peakAcquisition = maxOf(peakAcquisition, active.values.count { it.lane == Lane.ACQUISITION })
            peakInference = maxOf(peakInference, active.values.count { it.lane == Lane.INFERENCE })
            ticket.signal.complete(ticket.id)
        }
    }
}
