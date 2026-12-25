package dev.chungjungsoo.gptmobile.data.readiness

import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.BackgroundPreparationSignal
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A failed optional observer must not permanently disable preparation for this process. */
internal fun CoroutineScope.launchReadinessObserver(name: String, onFailure: () -> Unit = {}, observe: suspend () -> Unit) = launch {
    while (isActive) {
        try {
            observe()
            return@launch
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            onFailure()
            val frame = failure.stackTrace.firstOrNull { it.className.startsWith("dev.chungjungsoo.gptmobile") }
            if (failure is JavaHeapWorkDeferred) {
                AppLogRecorder.record("Readiness", "OBSERVER_WAITING_MEMORY · observer=$name · cause=JavaHeapWorkDeferred · recovery=CAPACITY_SIGNAL", "I")
                awaitReadinessMemory(failure)
            } else {
                AppLogRecorder.record("Readiness", "OBSERVER_RESTART · observer=$name · cause=${failure.javaClass.simpleName} · location=${frame?.className}:${frame?.lineNumber} · retryMillis=5000", "W")
                delay(5_000)
            }
        }
    }
}

/** Wake hints never grant capacity. Poll also covers GC or system recovery without a lease release. */
internal suspend fun awaitReadinessMemory(
    failure: JavaHeapWorkDeferred,
    changes: StateFlow<Long> = BackgroundPreparationSignal.changes,
    capacityAvailable: () -> Boolean = { JavaHeapWorkGate.canResume(failure.requiredHeadroomBytes, failure.estimatedAllocationBytes) }
) {
    // Yield even if capacity recovered while the failure was propagating. This
    // prevents an immediately failing observer from becoming a hot retry loop.
    delay(250)
    while (true) {
        val observed = changes.value
        if (capacityAvailable()) return
        withTimeoutOrNull(30_000) { changes.first { it != observed } }
    }
}
