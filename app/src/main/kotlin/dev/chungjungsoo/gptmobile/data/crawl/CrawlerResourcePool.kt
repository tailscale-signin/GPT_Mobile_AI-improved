package dev.chungjungsoo.gptmobile.data.crawl

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Process-wide admission. Active requests also honor the narrowest accepted shared limit. */
internal object CrawlerResourcePool {
    private val acquisition = ResourceCeiling(8)
    private val inference = ResourceCeiling(2)
    private val domains = Array(64) { Semaphore(2) }
    val acquisitionActive: Int get() = acquisition.active.get()
    val inferenceActive: Int get() = inference.active.get()

    suspend fun <T> acquire(host: String, limit: Int = 8, block: suspend () -> T): T =
        domains[(host.hashCode() and Int.MAX_VALUE) % domains.size].withPermit { acquisition.run(limit, block) }

    suspend fun <T> infer(limit: Int = 2, block: suspend () -> T): T = inference.run(limit, block)

    private class ResourceCeiling(private val maximum: Int) {
        val active = AtomicInteger()
        private val gate = Mutex()
        private val changes = MutableStateFlow(0L)
        private val limits = mutableListOf<Int>()
        suspend fun <T> run(limit: Int, block: suspend () -> T): T {
            val requested = limit.coerceIn(1, maximum)
            while (true) {
                val generation = changes.value
                val acquired = gate.withLock {
                    if (limits.size < minOf(requested, limits.minOrNull() ?: maximum)) {
                        limits.add(requested)
                        active.incrementAndGet()
                        true
                    } else {
                        false
                    }
                }
                if (acquired) break
                changes.first { it != generation }
            }
            try {
                return block()
            } finally {
                withContext(NonCancellable) {
                    gate.withLock {
                        limits.remove(requested)
                        active.decrementAndGet()
                        changes.value += 1
                    }
                }
            }
        }
    }
}
