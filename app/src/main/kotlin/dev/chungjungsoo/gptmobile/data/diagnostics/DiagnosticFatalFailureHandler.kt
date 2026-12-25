package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.concurrent.atomic.AtomicBoolean

/** Installed while memory is healthy. Fatal handling uses only these preinitialized references. */
internal class DiagnosticFatalFailureHandler(
    private val previous: Thread.UncaughtExceptionHandler,
    private val report: (Thread, Throwable) -> Unit,
    private val emergency: () -> Unit
) : Thread.UncaughtExceptionHandler {
    private val handling = AtomicBoolean(false)

    @Volatile var fatalObserved: Boolean = false
        private set

    override fun uncaughtException(thread: Thread, failure: Throwable) {
        val acquired = handling.compareAndSet(false, true)
        try {
            if (acquired) {
                if (isFatal(failure)) {
                    fatalObserved = true
                    // No regex, JSON, hashes, stack copying or exception message access here.
                    emergency()
                } else {
                    try {
                        report(thread, failure)
                    } catch (reportFailure: Throwable) {
                        if (isFatal(reportFailure)) {
                            fatalObserved = true
                            emergency()
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // A failing diagnostic callback must not replace the original termination cause.
        } finally {
            try {
                previous.uncaughtException(thread, failure)
            } finally {
                if (acquired) handling.set(false)
            }
        }
    }

    companion object {
        internal fun isFatal(failure: Throwable): Boolean {
            var current: Throwable? = failure
            repeat(8) {
                val observed = current ?: return false
                if (observed is VirtualMachineError || observed is ThreadDeath) return true
                current = observed.cause
                if (current === observed) return false
            }
            return false
        }
    }
}
