package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.util.concurrent.CancellationException

/** Optional acoustic work owns copied audio; neither submission nor synthesis waits for it. */
internal class PocketCaptionWorker(
    private val openAligner: (() -> Unit) -> PocketCaptionAlignmentEngine?,
    private val onCleanupFailed: (Throwable) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime
) : AutoCloseable {
    internal class Request(
        val text: String,
        val languageTag: String?,
        val samples: FloatArray,
        val checkActive: () -> Unit,
        val completed: (PocketCaptionAlignment, Long) -> Unit,
        val discarded: () -> Unit
    ) {
        val privacy = ConversationPrivacyContext.capture()
    }

    private val state = Object()
    private var thread: Thread? = null
    private var pending: Request? = null
    private var running: Request? = null
    private var stopping = false
    private var aligner: PocketCaptionAlignmentEngine? = null
    private var activeAlignment: PocketCaptionAlignmentEngine? = null
    private var cleanupFailure: Throwable? = null

    /** At most one running and one pending window. Old pending metadata yields to current speech. */
    fun submit(request: Request) {
        val dropped: Request?
        synchronized(state) {
            if (stopping || cleanupFailure != null) {
                request.samples.fill(0f)
                request.discarded()
                return
            }
            dropped = pending
            pending = request
            if (thread == null) {
                thread = Thread(::run, "PocketCaptionAlignment").apply {
                    isDaemon = true
                    priority = Thread.MIN_PRIORITY
                    start()
                }
            }
            state.notifyAll()
        }
        dropped?.let {
            it.samples.fill(0f)
            it.discarded()
        }
    }

    /** Invalidate work without joining native inference or acquiring the speech engine gate. */
    fun cancel() {
        val dropped: Request?
        synchronized(state) {
            dropped = pending
            pending = null
            // The native owner cannot complete, retire or start another invocation between
            // this ownership check and cancel. cancel() itself never waits for inference.
            activeAlignment?.cancel()
        }
        dropped?.samples?.fill(0f)
    }

    private fun run() {
        try {
            while (true) {
                val request = synchronized(state) {
                    while (pending == null && !stopping) state.wait()
                    if (stopping) {
                        null
                    } else {
                        checkNotNull(pending).also {
                            pending = null
                            running = it
                        }
                    }
                } ?: break
                if (!ConversationPrivacyContext.withCaptured(request.privacy) { process(request) }) break
            }
        } finally {
            finishWorker()
        }
    }

    // Keep retirement in its own exception boundary. An inline monitor/nonlocal return in
    // a try/finally can duplicate this block; cleanup failure must always reach the owner.
    private fun finishWorker() {
        if (synchronized(state) { cleanupFailure == null }) retireAligner()
        synchronized(state) {
            pending?.samples?.fill(0f)
            pending = null
            running = null
            state.notifyAll()
        }
    }

    private fun process(request: Request): Boolean {
        val started = nanoTime()
        try {
            request.checkActive()
            val current = synchronized(state) { aligner } ?: openAligner(request.checkActive)?.also { opened ->
                synchronized(state) { aligner = opened }
            }
            request.checkActive()
            val result = if (current == null) {
                PocketCaptionAlignment(PocketCaptionStatus.PACK_UNAVAILABLE)
            } else {
                synchronized(state) {
                    request.checkActive()
                    activeAlignment = current
                }
                try {
                    current.align(request.text, request.samples, request.languageTag, request.checkActive)
                } finally {
                    synchronized(state) { activeAlignment = null }
                }
            }
            request.checkActive()
            if (result.status in setOf(PocketCaptionStatus.MEMORY_NOT_ADMITTED, PocketCaptionStatus.NATIVE_ERROR) && !retireAligner()) return false
            request.completed(result, (nanoTime() - started).coerceAtLeast(0) / 1_000_000)
        } catch (_: CancellationException) {
            // Cancelled attempts cannot publish into the current or a later reply.
        } catch (failure: PocketCaptionCleanupFailure) {
            failCleanup(failure)
            return false
        } catch (failure: PocketCaptionUnavailable) {
            completeFailure(request, failure.status, started)
        } catch (_: LinkageError) {
            if (!retireAligner()) return false
            completeFailure(request, PocketCaptionStatus.NATIVE_ERROR, started)
        } catch (_: Exception) {
            if (!retireAligner()) return false
            completeFailure(request, PocketCaptionStatus.NATIVE_ERROR, started)
        } finally {
            request.samples.fill(0f)
            synchronized(state) { running = null }
        }
        return true
    }

    private fun retireAligner(): Boolean {
        val current = synchronized(state) { aligner } ?: return true
        return try {
            current.close()
            synchronized(state) { aligner = null }
            true
        } catch (failure: Throwable) {
            failCleanup(failure)
            false
        }
    }

    private fun completeFailure(request: Request, status: PocketCaptionStatus, started: Long) {
        runCatching {
            request.checkActive()
            request.completed(PocketCaptionAlignment(status), (nanoTime() - started).coerceAtLeast(0) / 1_000_000)
        }
    }

    private fun failCleanup(failure: Throwable) {
        synchronized(state) {
            cleanupFailure = failure
            stopping = true
        }
        onCleanupFailed(failure)
    }

    override fun close() {
        cancel()
        val worker = synchronized(state) {
            stopping = true
            state.notifyAll()
            thread
        }
        // No synthesis callback waits here. Model retirement must retain its lease until
        // the acoustic worker has returned; interruption cannot authorize early destruction.
        var interrupted = false
        while (worker?.isAlive == true) {
            try {
                worker.join()
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
        synchronized(state) { cleanupFailure }?.let { throw PocketCaptionCleanupFailure(this, it) }
    }
}
