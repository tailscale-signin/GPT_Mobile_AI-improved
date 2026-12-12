package dev.chungjungsoo.gptmobile.data.readiness

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select

/** Independent from repository construction. Leases close exactly once on every terminal path. */
object ReadinessWorkloadSignals {
    private val count = MutableStateFlow(0)
    val active = count.asStateFlow()

    /** Interrupt only replayable background reads. Their durable cursors survive cancellation. */
    internal suspend fun <T : Any> whileForegroundIdle(read: suspend () -> T): T? = coroutineScope {
        if (active.value > 0) return@coroutineScope null
        val foreground = async(start = CoroutineStart.UNDISPATCHED) { active.first { it > 0 } }
        val work = async { if (active.value == 0) read() else null }
        try {
            select {
                foreground.onAwait { null }
                work.onAwait { it }
            }
        } finally {
            work.cancel()
            foreground.cancel()
        }
    }

    @Synchronized
    fun enter(): AutoCloseable {
        count.value++
        val closed = AtomicBoolean()
        return AutoCloseable { if (closed.compareAndSet(false, true)) leave() }
    }

    @Synchronized
    private fun leave() {
        count.value = (count.value - 1).coerceAtLeast(0)
    }
}
