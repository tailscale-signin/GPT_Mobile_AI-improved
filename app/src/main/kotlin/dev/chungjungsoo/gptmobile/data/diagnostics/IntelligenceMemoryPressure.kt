package dev.chungjungsoo.gptmobile.data.diagnostics

import java.lang.ref.WeakReference

/** Disposable derived state only. A pressure callback must never cancel an owner or delete evidence. */
fun interface IntelligenceMemoryOwner {
    /** Return a conservative released weight, not an allocator or RSS measurement. */
    fun releaseOptionalMemory(): Long
}

/** Local admission, diagnostic recovery and platform callbacks share the same cache owners. */
internal object IntelligenceMemoryPressure {
    private val owners = mutableListOf<WeakReference<IntelligenceMemoryOwner>>()
    private var lastReleaseNanos = Long.MIN_VALUE

    data class Released(val owners: Int, val estimatedBytes: Long)

    @Synchronized fun register(owner: IntelligenceMemoryOwner) {
        owners.removeAll { it.get() == null }
        if (owners.none { it.get() === owner }) owners.add(WeakReference(owner))
    }

    fun releaseOptional(reason: String, force: Boolean = false): Released {
        require(reason.length in 1..96)
        val live = synchronized(this) {
            val now = System.nanoTime()
            if (!force && lastReleaseNanos != Long.MIN_VALUE && now - lastReleaseNanos in 0..250_000_000L) return Released(0, 0)
            lastReleaseNanos = now
            owners.removeAll { it.get() == null }
            owners.mapNotNull { it.get() }
        }
        var released = 0L
        live.forEach { owner ->
            val weight = try {
                owner.releaseOptionalMemory().coerceAtLeast(0)
            } catch (_: Exception) {
                0L
            }
            released += minOf(weight, Long.MAX_VALUE - released)
        }
        return Released(live.size, released)
    }
}
