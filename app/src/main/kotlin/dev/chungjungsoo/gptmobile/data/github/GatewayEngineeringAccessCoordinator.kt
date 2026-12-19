package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Serializes one saved task without letting a background read delay its controls. */
internal class GatewayEngineeringAccessCoordinator(private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private class Observation {
        lateinit var job: Job
        var yielded = false
    }

    private class Entry {
        val mutex = Mutex()
        val observations = mutableSetOf<Observation>()
        var users = 0
        var controls = 0
    }

    private val entries = mutableMapOf<String, Entry>()

    /** Explicit operations keep their original identity and are never cancelled by an observer. */
    suspend fun <T> control(requestId: String, action: suspend () -> T): T {
        val (entry, reads) = synchronized(entries) {
            val entry = entries.getOrPut(requestId) { Entry() }
            entry.users++
            entry.controls++
            entry to entry.observations.toList().onEach { it.yielded = true }
        }
        reads.forEach { it.job.cancel() }
        try {
            return entry.mutex.withLock { withContext(dispatcher) { action() } }
        } finally {
            synchronized(entries) {
                entry.controls--
                release(requestId, entry)
            }
        }
    }

    /** Null means a control owns this task or its read queue is full. The caller may return its retained local snapshot. */
    suspend fun <T> observe(requestId: String, action: suspend () -> T): T? = coroutineScope {
        val observation = Observation()
        val entry = synchronized(entries) {
            val current = entries.getOrPut(requestId) { Entry() }
            // Keep at most one running read and one queued page per task.
            // Reserve the slot before allocating a child, including callers racing creation.
            if (current.controls > 0 || current.users >= 2) return@coroutineScope null
            current.users++
            current
        }
        val read = async(dispatcher, start = CoroutineStart.LAZY) {
            entry.mutex.withLock { action() }
        }
        observation.job = read
        synchronized(entries) {
            // A control may have arrived while the child was being created.
            observation.yielded = entry.controls > 0
            if (!observation.yielded) entry.observations += observation
        }
        try {
            if (observation.yielded) read.cancel() else read.start()
            read.await()
        } catch (cancelled: CancellationException) {
            // User/lifecycle cancellation always propagates, including when a
            // control raced it. Cancelling our read child never cancels its owner.
            currentCoroutineContext().ensureActive()
            if (synchronized(entries) { observation.yielded }) null else throw cancelled
        } finally {
            synchronized(entries) {
                entry.observations -= observation
                release(requestId, entry)
            }
        }
    }

    /** Called only while holding the registry monitor; idle tasks retain no in-memory lock. */
    private fun release(requestId: String, entry: Entry) {
        entry.users--
        if (entry.users == 0) entries.remove(requestId)
    }
}
