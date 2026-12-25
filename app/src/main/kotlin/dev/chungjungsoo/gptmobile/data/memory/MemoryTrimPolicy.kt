package dev.chungjungsoo.gptmobile.data.memory

/** Running-pressure (5..19) and cached/background (40+) signals are distinct from UI hidden (20). */
internal object MemoryTrimPolicy {
    fun releaseImmediately(level: Int): Boolean = level in 5 until 20 || level >= 40

    /**
     * Large phones keep model weights through moderate signals. Android 14 stopped delivering every
     * level except UI hidden (20) and background (40), so waiting for "complete" (80) there means never.
     */
    fun releaseLocalModel(level: Int, sdk: Int, highRam: Boolean): Boolean = when {
        !highRam -> level >= 10
        sdk >= 34 -> level >= 40
        else -> level >= 80
    }

    /** Small metadata caches survive UI hiding and moderate pressure; model weights use the separate policy above. */
    fun readinessEvictionReason(level: Int): String? = when {
        level in 10 until 20 -> "RUNNING_MEMORY_PRESSURE"
        level >= 40 -> "BACKGROUND_MEMORY_TRIM"
        else -> null
    }
    fun releaseReason(memoryPressure: Boolean, trimSignal: Int?, idleMillis: Long): String = when {
        trimSignal == 40 -> "background_trim"
        memoryPressure -> "memory_pressure"
        idleMillis <= 0 -> "explicit_release"
        else -> "idle_timeout"
    }
    const val REACQUIRE_COOLDOWN_MS = 30_000L
}
