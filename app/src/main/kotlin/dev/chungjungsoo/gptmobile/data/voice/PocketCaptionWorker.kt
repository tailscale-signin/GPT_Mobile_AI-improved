package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.util.concurrent.CancellationException

/** Optional acoustic work owns copied audio; neither submission nor synthesis waits for it. */
internal class PocketCaptionWorker(
    private val openAligner: (() -> Unit) -> PocketCaptionAlignmentEngine?,
    private val onCleanupFailed: (Throwable) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
    private val maxPendingWindows: Int = 1
) : AutoCloseable {
    internal class Request(
        val text: String,
        val languageTag: String?,
        val samples: FloatArray,
        val checkActive: () -> Unit,
        val completed: (PocketCaptionAlignment, Long) -> Unit,
        val discarded: () -> Unit,
        val warmOnly: Boolean = false,
        val leadingContextFrames: Int = 0,
        val trailingContextFrames: Int = 0,
        val neighborhood: PocketCaptionNeighborhood? = null,
        val retryAfterSpeechYield: Boolean = false,
        val sourceOwner: Any? = null,
        val completeSource: Boolean = false
    ) {
        val privacy = ConversationPrivacyContext.capture()
        var retriedAfterSpeechYield = false
    }

    private val state = Object()
    private var thread: Thread? = null
    private val pending = ArrayDeque<Request>()
    private var running: Request? = null
    private var stopping = false
    private var aligner: PocketCaptionAlignmentEngine? = null
    private var activeAlignment: PocketCaptionAlignmentEngine? = null
    private var cleanupFailure: Throwable? = null
    private var playback: VoiceCaptionPlaybackState? = null
    private var interrupted = false
    private var yielded = false
    private var recentWorkMs = INITIAL_WORK_MS
    private var playbackSequence = 0L
    private var phase = PocketCaptionWorkPhase.IDLE
    private var nativeInFlight = false

    fun snapshot(): PocketCaptionWorkSnapshot = synchronized(state) {
        PocketCaptionWorkSnapshot(phase, pending.size, nativeInFlight, interrupted || yielded, aligner?.supportsNativeCancellation)
    }

    init {
        require(maxPendingWindows in 1..3)
    }

    /** The existing AudioTrack poll preempts inference before optional work drains speech's reserve. */
    fun updatePlayback(state: VoiceCaptionPlaybackState) {
        synchronized(this.state) {
            playback = state
            if (activeAlignment != null && (interrupted || yielded || state.synthesisPending && state.bufferedMs <= speechReserve(state))) {
                if (!interrupted) yielded = true
                phase = PocketCaptionWorkPhase.CANCELLATION_PENDING
                // Cancellation can race the JNI call publishing its ActiveRun. Repeat
                // on later playback polls until that invocation actually returns.
                activeAlignment?.cancel()
            }
            this.state.notifyAll()
        }
    }

    /** Bounded PCM copies in source order. Under overload, discard the oldest waiting window. */
    fun submit(request: Request) {
        val dropped: Request?
        synchronized(state) {
            if (stopping || cleanupFailure != null) {
                request.samples.fill(0f)
                request.discarded()
                return
            }
            dropped = if (pending.size == maxPendingWindows) pending.removeFirst() else null
            pending.addLast(request)
            if (running == null) phase = PocketCaptionWorkPhase.QUEUED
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

    /** Idle preparation uses the same single owner, with no user audio or alignment receipt. */
    fun prewarm(current: () -> Boolean) {
        synchronized(state) {
            if (stopping || cleanupFailure != null || aligner != null || running != null || pending.isNotEmpty() || playback?.replyPending == true || !current()) return
            submit(
                Request(
                    "",
                    null,
                    FloatArray(0),
                    checkActive = { if (!current()) throw CancellationException("Caption prewarm retired") },
                    completed = { _, _ -> },
                    discarded = {},
                    warmOnly = true
                )
            )
        }
    }

    /** Invalidate old inference and its cost estimate before a replay publishes its own reserve. */
    fun beginPlayback() {
        cancel()
        synchronized(state) {
            playbackSequence++
            playback = null
            recentWorkMs = INITIAL_WORK_MS
        }
    }

    /** Invalidate work without joining native inference or acquiring the speech engine gate. */
    fun cancel() {
        val dropped: List<Request>
        synchronized(state) {
            dropped = pending.toList()
            pending.clear()
            interrupted = true
            if (phase !in setOf(PocketCaptionWorkPhase.RETIRING, PocketCaptionWorkPhase.RETIRED, PocketCaptionWorkPhase.QUARANTINED)) {
                phase = if (running != null || nativeInFlight) {
                    PocketCaptionWorkPhase.CANCELLATION_PENDING
                } else if (aligner != null) {
                    PocketCaptionWorkPhase.READY
                } else {
                    PocketCaptionWorkPhase.IDLE
                }
            }
            // The native owner cannot complete, retire or start another invocation between
            // this ownership check and cancel. cancel() itself never waits for inference.
            activeAlignment?.cancel()
            state.notifyAll()
        }
        dropped.forEach { it.samples.fill(0f) }
    }

    private fun run() {
        try {
            while (true) {
                val request = synchronized(state) {
                    while (pending.isEmpty() && !stopping) state.wait()
                    if (stopping) {
                        null
                    } else {
                        // Capture alone owns complete-source authority. Prefer its
                        // final request over its queued partials, keeping the partials
                        // for rejection/yield. Submission order stays intact so a new
                        // phrase still evicts the oldest copy, not the prioritized final.
                        val sourceOwner = pending.first().sourceOwner
                        val complete = if (sourceOwner != null) pending.indexOfFirst { it.completeSource && it.sourceOwner === sourceOwner } else -1
                        (if (complete >= 0) pending.removeAt(complete) else pending.removeFirst()).also {
                            running = it
                            interrupted = false
                            yielded = false
                            phase = PocketCaptionWorkPhase.QUEUED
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
            pending.forEach { it.samples.fill(0f) }
            pending.clear()
            running = null
            if (cleanupFailure == null) phase = PocketCaptionWorkPhase.RETIRED
            state.notifyAll()
        }
    }

    private fun process(request: Request): Boolean {
        var started = nanoTime()
        val sequence = synchronized(state) { playbackSequence }
        var working = false
        var openingMs = 0L
        var opened = false
        var retainedForRetry = false
        val guard = nativeGuard(request)
        try {
            // Cold ORT construction cannot be interrupted. Admit it on the caption thread
            // once enough audio is queued, then recheck the live reserve before inference.
            if (request.warmOnly) {
                checkRequest(request)
            } else {
                awaitSpeechReserve(request, opening = synchronized(state) { aligner == null })
            }
            started = nanoTime()
            val current = synchronized(state) { aligner } ?: openAligner(guard)?.also { engine ->
                synchronized(state) { aligner = engine }
                opened = true
            }
            checkRequest(request)
            synchronized(state) { phase = if (current != null) PocketCaptionWorkPhase.READY else PocketCaptionWorkPhase.IDLE }
            if (request.warmOnly) return true
            openingMs = (nanoTime() - started).coerceAtLeast(0) / 1_000_000
            val result = if (current == null) {
                PocketCaptionAlignment(PocketCaptionStatus.PACK_UNAVAILABLE)
            } else {
                // Cold load cost does not describe warm inference. Keep it out of the
                // recurring budget so a slow one-time load cannot starve later cues.
                while (true) {
                    awaitSpeechReserve(request)
                    val admitted = synchronized(state) {
                        checkRequest(request)
                        if (hasSpeechReserve()) {
                            activeAlignment = current
                            true
                        } else {
                            false
                        }
                    }
                    if (admitted) break
                }
                started = nanoTime()
                working = true
                try {
                    if (request.neighborhood != null) {
                        current.alignNeighborhood(request.text, request.samples, request.languageTag, request.neighborhood, guard)
                    } else {
                        current.alignWindow(request.text, request.samples, request.languageTag, request.leadingContextFrames, request.trailingContextFrames, guard)
                    }
                } finally {
                    synchronized(state) { activeAlignment = null }
                }
            }
            checkRequest(request)
            if (result.status in setOf(PocketCaptionStatus.MEMORY_NOT_ADMITTED, PocketCaptionStatus.NATIVE_ERROR) && !retireAligner()) return false
            request.completed(result, openingMs + if (working) (nanoTime() - started).coerceAtLeast(0) / 1_000_000 else 0)
            if (request.completeSource && request.sourceOwner != null && result.status == PocketCaptionStatus.ALIGNED && result.cues.isNotEmpty()) {
                val superseded = synchronized(state) {
                    val covered = pending.filter { it.sourceOwner === request.sourceOwner }
                    pending.removeAll { it.sourceOwner === request.sourceOwner }
                    covered
                }
                // These windows are now covered, not a backlog failure. Erase their
                // owned PCM without downgrading the accepted final caption status.
                superseded.forEach { it.samples.fill(0f) }
            }
        } catch (_: CancellationException) {
            val currentYield = synchronized(state) {
                yielded && !interrupted && !stopping && runCatching { request.checkActive() }.isSuccess
            }
            // A superseded constructor may return a handle only after cancellation. Retire
            // that owner on this worker; it cannot become the next reply's warm session.
            // A speech-reserve/backlog yield within the same live reply is different:
            // retain its successfully opened owner so the next window can use warm
            // inference after reserve recovers instead of repeating the cold allocation.
            if (opened && !currentYield && !retireAligner()) return false
            // Cancelled attempts cannot publish into the current or a later reply.
            if (currentYield) {
                // The terminal window has no later PCM callback to resubmit it. A
                // transient reserve dip must not permanently lose its only chance
                // to finish. Retry once, behind the same live speech-reserve gate,
                // only when no fresher window exists. Keep its copied PCM and privacy
                // ownership until this retry finishes or is explicitly cancelled.
                retainedForRetry = synchronized(state) {
                    if (request.retryAfterSpeechYield &&
                        !request.retriedAfterSpeechYield &&
                        pending.isEmpty() &&
                        !interrupted &&
                        !stopping &&
                        runCatching { request.checkActive() }.isSuccess
                    ) {
                        request.retriedAfterSpeechYield = true
                        pending.addLast(request)
                        state.notifyAll()
                        true
                    } else {
                        false
                    }
                }
                if (!retainedForRetry) {
                    runCatching {
                        request.checkActive()
                        request.discarded()
                    }
                }
            }
        } catch (failure: PocketCaptionCleanupFailure) {
            failCleanup(failure)
            return false
        } catch (failure: PocketCaptionUnavailable) {
            completeFailure(request, failure.status, started)
        } catch (_: OutOfMemoryError) {
            // Optional cold allocation must not permanently kill the caption worker.
            if (!retireAligner()) return false
            completeFailure(request, PocketCaptionStatus.MEMORY_NOT_ADMITTED, started)
        } catch (_: LinkageError) {
            if (!retireAligner()) return false
            completeFailure(request, PocketCaptionStatus.NATIVE_ERROR, started)
        } catch (_: Exception) {
            if (!retireAligner()) return false
            completeFailure(request, PocketCaptionStatus.NATIVE_ERROR, started)
        } finally {
            if (working) recordWork(started, sequence)
            if (!retainedForRetry) request.samples.fill(0f)
            synchronized(state) {
                running = null
                if (cleanupFailure == null) {
                    phase = when {
                        stopping -> PocketCaptionWorkPhase.RETIRING
                        pending.isNotEmpty() -> PocketCaptionWorkPhase.QUEUED
                        aligner != null -> PocketCaptionWorkPhase.READY
                        else -> PocketCaptionWorkPhase.IDLE
                    }
                }
            }
        }
        return true
    }

    private fun checkRequest(request: Request) {
        request.checkActive()
        synchronized(state) {
            if (stopping || interrupted || yielded) throw CancellationException("Pocket caption work yielded")
        }
    }

    private fun nativeGuard(request: Request) = PocketCaptionWorkGuard(
        check = { checkRequest(request) },
        entered = { entering ->
            synchronized(state) {
                checkRequest(request)
                val admitted = if (request.warmOnly) playback?.replyPending != true else hasSpeechReserve(opening = entering == PocketCaptionWorkPhase.CONSTRUCTING)
                if (!admitted) {
                    yielded = true
                    throw CancellationException("Speech reserve changed while caption native work was queued")
                }
                phase = entering
                nativeInFlight = true
            }
        },
        left = {
            synchronized(state) {
                nativeInFlight = false
                phase = if (interrupted || yielded) PocketCaptionWorkPhase.CANCELLATION_PENDING else PocketCaptionWorkPhase.READY
            }
        }
    )

    private fun awaitSpeechReserve(request: Request, opening: Boolean = false) {
        while (true) {
            checkRequest(request)
            synchronized(state) {
                // Multilingual windows must be processed in speech order whenever the
                // reserve permits it. A newer window alone is not a reason to abandon
                // the earlier words. Under sustained pressure, advance to fresher work.
                if (maxPendingWindows > 1 && hasSpeechReserve(opening)) return
                if (pending.size >= maxPendingWindows) {
                    yielded = true
                    throw CancellationException("Newer Pocket caption window is ready")
                }
                // No artificial audio delay: only this optional worker waits.
                if (hasSpeechReserve(opening)) return
                state.wait(25)
            }
        }
    }

    private fun hasSpeechReserve(opening: Boolean = false): Boolean {
        val current = playback ?: return true
        // Idle gaps may admit interruptible warm inference, but not an uninterruptible
        // cold model load without enough reserve while the reply can still produce PCM.
        if (!current.synthesisPending && !(opening && current.replyPending)) return true
        val budgetMs = if (opening) maxOf(COLD_OPEN_RESERVE_MS, recentWorkMs) else recentWorkMs
        return current.bufferedMs >= speechReserve(current) + budgetMs * 5 / 4
    }

    private fun recordWork(started: Long, sequence: Long) {
        val elapsed = (nanoTime() - started).coerceAtLeast(0) / 1_000_000
        synchronized(state) {
            // Retain slow observations, including cancelled inference; repeatedly starting
            // work that cannot fit would itself steal CPU from the following speech packet.
            if (sequence == playbackSequence) recentWorkMs = maxOf(recentWorkMs * 3 / 4, elapsed).coerceIn(100, 8_000)
        }
    }

    private companion object {
        const val INITIAL_WORK_MS = 750L
        const val COLD_OPEN_RESERVE_MS = 1_000L
    }

    private fun speechReserve(state: VoiceCaptionPlaybackState): Long = maxOf(250, state.speechReserveMs) + 100

    private fun retireAligner(): Boolean {
        val current = synchronized(state) {
            aligner?.also { phase = PocketCaptionWorkPhase.RETIRING }
        } ?: return true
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
            phase = PocketCaptionWorkPhase.QUARANTINED
        }
        onCleanupFailed(failure)
    }

    override fun close() {
        cancel()
        val worker = synchronized(state) {
            stopping = true
            if (thread == null && cleanupFailure == null) phase = PocketCaptionWorkPhase.RETIRED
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
