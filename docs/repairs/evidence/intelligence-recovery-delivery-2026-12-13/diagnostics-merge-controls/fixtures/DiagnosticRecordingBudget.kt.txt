package dev.chungjungsoo.gptmobile.data.diagnostics

/** Optional log processing cannot consume the last heap reserve or throw its own OOM into app work. */
internal object DiagnosticRecordingBudget {
    private const val MINIMUM_HEADROOM_BYTES = 4L * 1024 * 1024
    private val runtime = Runtime.getRuntime()

    fun headroomBytes(): Long = (runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())).coerceAtLeast(0)

    inline fun attempt(headroomBytes: Long = headroomBytes(), action: () -> Unit): Boolean {
        if (!permits(headroomBytes)) return false
        return try {
            action()
            true
        } catch (_: OutOfMemoryError) {
            // Never fall back to unsanitized messages, retry the allocation, or
            // create another incident from the failed diagnostic operation.
            false
        }
    }

    fun permits(headroomBytes: Long): Boolean = headroomBytes >= MINIMUM_HEADROOM_BYTES
}
