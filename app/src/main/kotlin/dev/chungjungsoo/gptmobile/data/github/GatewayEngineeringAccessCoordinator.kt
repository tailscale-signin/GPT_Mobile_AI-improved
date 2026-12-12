package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes one saved task without letting a background read delay its controls. */
internal class GatewayEngineeringAccessCoordinator {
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
            return entry.mutex.withLock { action() }
        } finally {
            synchronized(entries) {
                entry.controls--
                release(requestId, entry)
            }
        }
    }

    /** Null means a control owns this task. The caller may return its retained local snapshot. */
    suspend fun <T> observe(requestId: String, action: suspend () -> T): T? = coroutineScope {
        val observation = Observation()
        val entry = synchronized(entries) {
            val current = entries.getOrPut(requestId) { Entry() }
            if (current.controls > 0) return@coroutineScope null
            current.users++
            current
        }
        val read = async(start = CoroutineStart.LAZY) {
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
