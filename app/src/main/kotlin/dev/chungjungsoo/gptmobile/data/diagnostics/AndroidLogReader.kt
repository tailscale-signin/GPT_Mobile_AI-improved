package dev.chungjungsoo.gptmobile.data.diagnostics

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class AndroidLogState { OFF, STARTING, ACTIVE, PAUSED_PRIVATE, UNAVAILABLE, ENDED }

// Compute the inclusive lower bound when logcat actually starts. Never replay a
// tail of historical lines, including the millisecond containing a privacy exit.
internal fun androidLogCommand(pid: Int, now: LocalDateTime = LocalDateTime.now()): List<String> {
    val from = now.plusNanos(1_000_000L).format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS", Locale.ROOT))
    return listOf("logcat", "--pid=$pid", "-v", "brief", "-T", from)
}

/** One reader per recorder epoch. Process startup and blocked reads can both outlive cancellation. */
internal class AndroidLogReader(
    private val scope: CoroutineScope,
    private val open: () -> Process,
    private val permitted: (Long) -> Boolean,
    private val onLine: (Long, String) -> Unit
) {
    private class Session(val epoch: Long) {
        var process: Process? = null
        var job: Job? = null
    }

    private var current: Session? = null
    private val mutableState = MutableStateFlow(AndroidLogState.OFF)
    val state = mutableState.asStateFlow()

    @Synchronized
    fun update(epoch: Long?, paused: Boolean): Boolean {
        if (!paused && epoch != null && current?.epoch == epoch) return false
        val previous = current
        current = null
        previous?.job?.cancel()
        // Closing process streams may block. Never perform it on a privacy toggle's UI thread.
        previous?.process?.let { process -> scope.launch { stop(process) } }
        if (paused || epoch == null || !permitted(epoch)) {
            mutableState.value = if (paused) AndroidLogState.PAUSED_PRIVATE else AndroidLogState.OFF
            return false
        }
        val session = Session(epoch)
        current = session
        mutableState.value = AndroidLogState.STARTING
        session.job = scope.launch { read(session) }
        return true
    }

    @Synchronized
    private fun owns(session: Session): Boolean = current === session && permitted(session.epoch)

    private fun read(session: Session) {
        var process: Process? = null
        var result = AndroidLogState.UNAVAILABLE
        try {
            if (!owns(session)) return
            val opened = open()
            process = opened
            synchronized(this) {
                if (!owns(session)) return
                session.process = opened
                mutableState.value = AndroidLogState.ACTIVE
            }
            opened.inputStream.bufferedReader().use { stream ->
                while (owns(session)) {
                    val line = stream.readLine() ?: break
                    if (owns(session)) onLine(session.epoch, line)
                }
            }
            result = AndroidLogState.ENDED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // No device-supplied text, path, or exception details belong in the status.
        } finally {
            process?.let(::stop)
            synchronized(this) {
                if (owns(session)) {
                    current = null
                    mutableState.value = result
                }
            }
        }
    }

    private fun stop(process: Process) {
        try {
            process.destroy()
        } catch (_: Exception) {
            // A concurrent stop or process exit has already invalidated this reader.
        }
    }
}
