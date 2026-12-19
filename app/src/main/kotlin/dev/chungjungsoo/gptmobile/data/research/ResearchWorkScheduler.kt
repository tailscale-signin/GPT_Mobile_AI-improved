package dev.chungjungsoo.gptmobile.data.research

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Root-wide admission. Waiting coordinators and backoff timers never own a work permit. */
internal class ResearchWorkScheduler(acquisitionSlots: Int, inferenceSlots: Int, private val pressure: () -> Pressure = { Pressure.NORMAL }) {
    enum class Lane { ACQUISITION, INFERENCE }
    enum class Priority { COMPLETION, REQUIRED_REVIEW, EVIDENCE, DISCOVERY }
    enum class Pressure { NORMAL, CONSTRAINED, EMERGENCY, UNAVAILABLE }
    data class Observation(val requestedAcquisition: Int, val requestedInference: Int, val activeAcquisition: Int, val activeInference: Int, val peakAcquisition: Int, val peakInference: Int, val queued: Int, val effectiveAcquisition: Int = requestedAcquisition, val effectiveInference: Int = requestedInference, val pressure: Pressure = Pressure.NORMAL)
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
    private var lastPressure = Pressure.NORMAL
    private var effectiveAcquisition = requestedAcquisition
    private var effectiveInference = requestedInference

    suspend fun acquire(lane: Lane, priority: Priority, host: String = ""): Long {
        currentCoroutineContext().ensureActive()
        val ticket = Ticket(sequence.incrementAndGet(), lane, priority, host.lowercase(java.util.Locale.ROOT), CompletableDeferred())
        return try {
            gate.withLock {
                check(!closed) { "RESEARCH_STOPPED" }
                check(queue.size < 2048) { "RESEARCH_QUEUE_CAPACITY" }
                queue += ticket
                admit()
            }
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
        Observation(requestedAcquisition, requestedInference, active.values.count { it.lane == Lane.ACQUISITION }, active.values.count { it.lane == Lane.INFERENCE }, peakAcquisition, peakInference, queue.size, effectiveAcquisition, effectiveInference, lastPressure)
    }

    private fun admit() {
        if (closed) return
        // Adapt only new physical work. Existing permits keep their owner and the
        // one-slot floor lets queued work recover without a timer or busy polling.
        // Accepted routes, cost reservations and deadlines belong to the root.
        lastPressure = try {
            pressure()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Pressure.UNAVAILABLE
        }
        effectiveAcquisition = when (lastPressure) {
            Pressure.NORMAL -> requestedAcquisition
            Pressure.CONSTRAINED -> maxOf(1, requestedAcquisition / 2)
            Pressure.EMERGENCY, Pressure.UNAVAILABLE -> 1
        }
        effectiveInference = if (lastPressure == Pressure.NORMAL) requestedInference else 1
        for (ticket in queue.sortedWith(compareBy<Ticket> { it.priority.ordinal }.thenBy { it.id })) {
            val limit = if (ticket.lane == Lane.INFERENCE) effectiveInference else effectiveAcquisition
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
