package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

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
        val completeSource: Boolean = false,
        val openPrefix: Boolean = false,
        val finalSource: Boolean = false,
        private val released: () -> Unit = {}
    ) {
        val privacy = ConversationPrivacyContext.capture()
        var retriedAfterSpeechYield = false
        var softDeadlineNanos: Long? = null
        var expired = false
        private val erased = AtomicBoolean()
        private val delivered = AtomicBoolean()

        fun complete(result: PocketCaptionAlignment, elapsedMs: Long) {
            if (delivered.compareAndSet(false, true)) runCatching { completed(result, elapsedMs) }
        }

        fun discard() {
            if (delivered.compareAndSet(false, true)) runCatching(discarded)
        }

        fun release() {
            if (!erased.compareAndSet(false, true)) return
            samples.fill(0f)
            runCatching(released)
        }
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
    private var lastWarmObservation: Long? = null
    private var playbackSequence = 0L
    private var phase = PocketCaptionWorkPhase.IDLE
    private var nativeInFlight = false

    fun snapshot(): PocketCaptionWorkSnapshot = synchronized(state) {
        PocketCaptionWorkSnapshot(phase, pending.size, nativeInFlight, interrupted || yielded, aligner?.supportsNativeCancellation, aligner != null && cleanupFailure == null && !stopping)
    }

    init {
        require(maxPendingWindows in 1..3)
    }

    /** The existing AudioTrack poll preempts inference before optional work drains speech's reserve. */
    fun updatePlayback(state: VoiceCaptionPlaybackState) {
        synchronized(this.state) {
            playback = state
            val expired = running?.let { isExpired(it) } == true
            if (activeAlignment != null && (interrupted || yielded || expired || state.synthesisPending && state.bufferedMs <= speechReserve(state))) {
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
        val dropped = mutableListOf<Request>()
        var rejected = false
        synchronized(state) {
            if (stopping || cleanupFailure != null) {
                rejected = true
            } else {
                // A soft queue-lead deadline limits wasted CPU only. Source windows
                // use local post-tempo frames; global presentation/trim coordinates
                // are validated by the caption session, never inferred here.
                if (request.openPrefix) {
                    playback?.let { current ->
                        val now = nanoTime()
                        val ageMs = current.observedAtNanos?.let { (now - it).coerceAtLeast(0) / 1_000_000 } ?: 0
                        val leadMs = (current.bufferedMs - ageMs).coerceAtLeast(250)
                        request.softDeadlineNanos = now + leadMs.coerceAtMost(60_000) * 1_000_000
                    }
                    while (pending.isNotEmpty()) dropped += pending.removeFirst()
                } else if (pending.size == maxPendingWindows) {
                    dropped += pending.removeFirst()
                }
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
        }
        if (rejected) {
            request.release()
            request.discard()
        }
        dropped.forEach {
            it.release()
            // A newer prefix owns the same retained source/audio and supersedes
            // this waiting copy. This is coalescing, not an acoustic rejection.
            if (!(request.openPrefix && it.openPrefix && request.sourceOwner != null && request.sourceOwner === it.sourceOwner)) it.discard()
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

    /** Carry only recent successful inference costs for this same resident model. */
    fun beginPlayback() {
        cancel()
        synchronized(state) {
            playbackSequence++
            playback = null
            val fresh = lastWarmObservation?.let { nanoTime() - it in 0L..WARM_OBSERVATION_NANOS } == true
            if (!fresh || aligner == null || activeAlignment != null || nativeInFlight || stopping || cleanupFailure != null) {
                lastWarmObservation = null
                recentWorkMs = INITIAL_WORK_MS
            } else {
                // A long or thermally throttled previous reply must not starve a new
                // stream. The live audio reserve still gates every launch and poll.
                recentWorkMs = minOf(recentWorkMs, INITIAL_WORK_MS)
            }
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
        dropped.forEach { it.release() }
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
        val dropped = synchronized(state) {
            val remaining = pending.toList()
            pending.clear()
            running = null
            if (cleanupFailure == null) phase = PocketCaptionWorkPhase.RETIRED
            state.notifyAll()
            remaining
        }
        dropped.forEach { it.release() }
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
                    if (request.openPrefix) {
                        if (current.supportsOpenPrefix) {
                            current.alignPrefix(request.text, request.samples, request.languageTag, request.leadingContextFrames, request.finalSource, guard)
                        } else {
                            PocketCaptionAlignment(PocketCaptionStatus.PHRASE_TIMING)
                        }
                    } else if (request.neighborhood != null) {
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
            val inferenceMs = if (working) {
                // Publish the observed cost before a callback can start another reply.
                working = false
                recordWork(started, sequence, successful = result.status == PocketCaptionStatus.ALIGNED)
            } else {
                0L
            }
            request.complete(result, openingMs + inferenceMs)
            if (request.completeSource && request.sourceOwner != null && result.status == PocketCaptionStatus.ALIGNED && result.cues.isNotEmpty()) {
                val superseded = synchronized(state) {
                    val covered = pending.filter { it.sourceOwner === request.sourceOwner }
                    pending.removeAll { it.sourceOwner === request.sourceOwner }
                    covered
                }
                // These windows are now covered, not a backlog failure. Erase their
                // owned PCM without downgrading the accepted final caption status.
                superseded.forEach { it.release() }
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
                        !request.expired &&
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
                        request.discard()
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
            if (!retainedForRetry) request.release()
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
            if (isExpired(request)) {
                yielded = true
                throw CancellationException("Pocket caption soft queue-lead deadline expired")
            }
            if (stopping || interrupted || yielded) throw CancellationException("Pocket caption work yielded")
        }
    }

    private fun isExpired(request: Request): Boolean {
        if (request.softDeadlineNanos?.let { nanoTime() >= it } == true) request.expired = true
        return request.expired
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
                // Process the running window in speech order whenever the measured
                // speech reserve permits it, including the single-slot English worker.
                // A newer waiting window alone cannot justify losing earlier words.
                if (hasSpeechReserve(opening)) return
                if (pending.size >= maxPendingWindows) {
                    yielded = true
                    throw CancellationException("Newer Pocket caption window is ready")
                }
                // No artificial audio delay: only this optional worker waits.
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

    private fun recordWork(started: Long, sequence: Long, successful: Boolean = false): Long {
        val now = nanoTime()
        val elapsed = (now - started).coerceAtLeast(0) / 1_000_000
        synchronized(state) {
            // Retain slow observations, including cancelled inference; repeatedly starting
            // work that cannot fit would itself steal CPU from the following speech packet.
            if (sequence == playbackSequence) {
                recentWorkMs = maxOf(recentWorkMs * 3 / 4, elapsed).coerceIn(100, 8_000)
                lastWarmObservation = now.takeIf { successful && aligner != null && !interrupted && !yielded }
            }
        }
        return elapsed
    }

    private companion object {
        const val INITIAL_WORK_MS = 750L
        const val COLD_OPEN_RESERVE_MS = 1_000L
        const val WARM_OBSERVATION_NANOS = 30_000_000_000L
    }

    private fun speechReserve(state: VoiceCaptionPlaybackState): Long = maxOf(250, state.speechReserveMs) + 100

    private fun retireAligner(): Boolean {
        val current = synchronized(state) {
            aligner?.also { phase = PocketCaptionWorkPhase.RETIRING }
        } ?: return true
        return try {
            current.close()
            synchronized(state) {
                aligner = null
                lastWarmObservation = null
                recentWorkMs = INITIAL_WORK_MS
            }
            true
        } catch (failure: Throwable) {
            failCleanup(failure)
            false
        }
    }

    private fun completeFailure(request: Request, status: PocketCaptionStatus, started: Long) {
        runCatching {
            request.checkActive()
            request.complete(PocketCaptionAlignment(status), (nanoTime() - started).coerceAtLeast(0) / 1_000_000)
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
