package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Debug observations are local and transient, and require an explicit debug-mode choice. */
object LocalDiagnosticsPolicy {
    private val debugEnabled = MutableStateFlow(false)
    val state = debugEnabled.asStateFlow()
    val enabled: Boolean get() = debugEnabled.value

    private val mutations = Mutex()
    private val applied = MutableStateFlow<Boolean?>(null)
    internal val choices = applied.asStateFlow()

    /** Passive settings readers have no authority to reinstate an older value. */
    internal suspend fun initialize(load: suspend () -> Boolean) {
        val restored = try {
            load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Leave capture disabled. An unreadable preference is not a user request
            // to erase retained evidence or to enable reporting.
            return
        }
        synchronized(this) {
            if (applied.value == null) setEnabled(restored)
        }
    }

    /** Publish committed edits in the same order as DataStore, even if their UI host closes. */
    internal suspend fun update(enabled: Boolean, save: suspend () -> Unit) = mutations.withLock {
        withContext(NonCancellable) {
            save()
            setEnabled(enabled)
        }
    }

    @Synchronized
    fun setEnabled(enabled: Boolean) {
        debugEnabled.value = enabled
        // Fence in-flight captures before a later enable can be observed. The
        // application preference collector may conflate a rapid off/on pair.
        if (!enabled) {
            DebugSession.clear()
            ReportDiagnosticSnapshots.clear()
            dev.chungjungsoo.gptmobile.data.voice.VoiceDiagnosticTrace.clearAll()
            dev.chungjungsoo.gptmobile.presentation.ui.chat.clearChatRenderingCaches()
        }
        applied.value = enabled
    }
}
