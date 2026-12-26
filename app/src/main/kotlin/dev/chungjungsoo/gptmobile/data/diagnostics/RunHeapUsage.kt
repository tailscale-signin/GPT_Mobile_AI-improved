package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.Serializable

/**
 * Process-wide heap observations while the run was active. Concurrent work can contribute
 * to any observation. Native heap is allocated bytes, not process RSS. High values are
 * maxima of observed samples only. A missing native measurement stays unknown.
 */
@Serializable
data class RunHeapUsage(
    val samples: Long,
    val javaStartBytes: Long,
    val javaSampledHighBytes: Long,
    val javaEndBytes: Long,
    val nativeStartBytes: Long?,
    val nativeSampledHighBytes: Long?,
    val nativeEndBytes: Long?
)

/** Called under the run journal lock only after consent and privacy checks. No sampling
 * thread or extra journal records. Runs without a retained input boundary get no baseline. */
internal class RunHeapTracker(
    private val sample: () -> RunHeapPoint = {
        val runtime = Runtime.getRuntime()
        val java = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0)
        val native = runCatching { android.os.Debug.getNativeHeapAllocatedSize() }.getOrNull()?.takeIf { it >= 0 }
        RunHeapPoint(java, native)
    }
) {
    private class Active(val first: RunHeapPoint, var lastNanos: Long) {
        var javaHigh = first.javaBytes
        var nativeHigh = first.nativeBytes
        var count = 1L
    }

    private val active = LinkedHashMap<String, Active>()

    fun clear() = active.clear()
    fun remove(runId: String) {
        active.remove(runId)
    }

    fun observe(runId: String, kind: RunDiagnosticKind, nowNanos: Long): RunHeapUsage? {
        if (kind == RunDiagnosticKind.INPUT_PERSISTED) {
            if (runId in active) return null
            val point = point() ?: return null
            if (active.size >= 64) active.remove(active.keys.first())
            active[runId] = Active(point, nowNanos)
            return null
        }
        val terminal = kind == RunDiagnosticKind.RUN_TERMINAL
        val current = (if (terminal) active.remove(runId) else active[runId]) ?: return null
        if (!terminal && nowNanos - current.lastNanos < 1_000_000_000L) return null
        current.lastNanos = nowNanos
        val point = point() ?: return null
        current.javaHigh = maxOf(current.javaHigh, point.javaBytes)
        point.nativeBytes?.let { current.nativeHigh = maxOf(current.nativeHigh ?: it, it) }
        current.count++
        if (!terminal) return null
        return RunHeapUsage(
            current.count,
            current.first.javaBytes,
            current.javaHigh,
            point.javaBytes,
            current.first.nativeBytes,
            current.nativeHigh,
            point.nativeBytes
        )
    }

    private fun point(): RunHeapPoint? = try {
        sample()
    } catch (_: Exception) {
        null
    }
}

internal data class RunHeapPoint(val javaBytes: Long, val nativeBytes: Long?)
