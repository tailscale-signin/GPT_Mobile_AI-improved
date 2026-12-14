package dev.chungjungsoo.gptmobile.data.diagnostics

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

class DiagnosticExportBusy(message: String = "Another diagnostic export is already running. Wait for it to finish before retrying.") : IOException(message)

/** Shared by conversation and settings exports; fail fast instead of queuing stale snapshots. */
object DiagnosticExportGate {
    private val active = AtomicBoolean(false)

    /** Also true while an export waits for the last bounded source batch to unwind. */
    internal val isActive: Boolean get() = active.get()

    internal val preparationAllowed: Boolean get() = !isActive && JavaHeapWorkGate.preparationAllowed

    suspend fun <T> run(block: suspend () -> T): T {
        if (currentCoroutineContext()[Permit] != null) return block()
        // Reserve before suspending: existing source checks yield and no new
        // batch can slip ahead of the capture. Cancellation releases both leases.
        return reserve().use { JavaHeapWorkGate.exclusive("diagnostic_export") { withContext(Permit()) { block() } } }
    }

    private class Permit : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Permit>
    }

    /** Optional source work never queues behind a capture or occupied heap capacity. */
    internal fun tryPreparation(): JavaHeapWorkGate.PreparationLease? = JavaHeapWorkGate.tryPreparation { !isActive }

    internal suspend fun <T> prepareSource(block: suspend () -> T): T? = JavaHeapWorkGate.prepare({ !isActive }, block)

    /** Legacy synchronous exports fail fast; suspend exports use [run] to yield safely. */
    fun acquire(): AutoCloseable {
        val reservation = reserve()
        val heap = JavaHeapWorkGate.tryExclusive("diagnostic_export")
        if (heap == null) {
            reservation.close()
            throw DiagnosticExportBusy("Repository source preparation is finishing. Retry the diagnostic export shortly.")
        }
        return once {
            heap.close()
            reservation.close()
        }
    }

    private fun reserve(): AutoCloseable {
        if (IntelligenceMemoryPressure.diagnosticBand() == DiagnosticCaptureMemoryPolicy.Pressure.EMERGENCY) {
            throw DiagnosticExportBusy("Diagnostic export is paused because memory is low. Retry after the app recovers.")
        }
        if (!active.compareAndSet(false, true)) throw DiagnosticExportBusy()
        return once {
            active.set(false)
            BackgroundPreparationSignal.changed()
        }
    }

    private fun once(release: () -> Unit): AutoCloseable {
        val held = AtomicBoolean(true)
        return AutoCloseable { if (held.compareAndSet(true, false)) release() }
    }
}
