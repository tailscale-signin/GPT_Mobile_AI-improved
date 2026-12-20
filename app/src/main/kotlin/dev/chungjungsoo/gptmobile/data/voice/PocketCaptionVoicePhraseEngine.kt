package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Audio owns the stream. Native synthesis and its input boundaries are unchanged by captions;
 * optional acoustic refinement uses a bounded background copy and a metadata-only callback.
 */
internal class PocketCaptionVoicePhraseEngine internal constructor(
    private val delegate: VoicePhraseEngine,
    private val openAligner: (() -> Unit) -> PocketCaptionAlignmentEngine?,
    private val onNativeCleanupFailed: (Any) -> Unit = {},
    private val nanoTime: () -> Long = System::nanoTime,
    private val wordAlignmentSupported: Boolean = true,
    private val captionImplementationId: String? = null,
    private val captionModelSha256: String? = null,
    private val sourceWordTiming: Boolean = delegate.supportsIncrementalInput,
    private val acousticContextFrames: Int = 0,
    private val maxPendingCaptionWindows: Int = 1,
    private val phraseClock: Boolean = false,
    private val openPrefixAlignment: Boolean = false
) : VoicePhraseEngine by delegate {
    constructor(delegate: VoicePhraseEngine, modelStore: PocketCaptionModelStore, onNativeCleanupFailed: (Any) -> Unit = {}) : this(
        delegate,
        { checkActive -> PocketCaptionAligner.open(modelStore, checkActive, onNativeCleanupFailed) },
        onNativeCleanupFailed,
        captionImplementationId = PocketCaptionModelStore.IMPLEMENTATION_ID,
        captionModelSha256 = PocketCaptionModelStore.MODEL_SHA256,
        sourceWordTiming = false
    )

    private val owner = Any()
    private val replay = PocketCaptionReplay()
    private val cancelled = AtomicBoolean()
    private val generation = AtomicLong()

    @Volatile private var closed = false

    @Volatile private var enabled = false

    @Volatile private var cleanupFailure: Throwable? = null

    @Volatile private var attempt: CaptionAttempt? = null

    private val worker = PocketCaptionWorker(openAligner, ::quarantine, nanoTime, maxPendingCaptionWindows)

    override val supportsIncrementalInput: Boolean get() = delegate.supportsIncrementalInput
    override val executionProgress: VoiceSpeechProgress? get() = delegate.executionProgress
    override val captionAlignmentEvidence: VoiceCaptionAlignmentEvidence? get() = attempt?.evidence()
    override val captionWorkState: PocketCaptionWorkSnapshot get() = worker.snapshot()
    internal val captionStatus: PocketCaptionStatus get() = attempt?.status ?: if (enabled) PocketCaptionStatus.BUFFERING else PocketCaptionStatus.DISABLED

    override val executionEvidence: VoiceSpeechExecutionEvidence?
        get() = delegate.executionEvidence?.let { evidence ->
            val current = attempt
            val receipt = "caption_status=${captionStatus.name};caption_words=${current?.alignedWords ?: 0};caption_segments=${current?.timedSegments ?: 0};caption_ms=${current?.alignmentMs ?: 0};caption_capability=${if (openPrefixAlignment) "OPEN_PREFIX" else "COMPLETE_WINDOW"}"
            evidence.copy(discoverySummary = listOfNotNull(evidence.discoverySummary, receipt).joinToString(";"))
        }

    override fun setCaptionAlignmentEnabled(enabled: Boolean) = synchronized(owner) {
        check(!closed && cleanupFailure == null)
        this.enabled = enabled
        if (!enabled) {
            generation.incrementAndGet()
            worker.cancel()
        }
        attempt = null
        // The SDK may publish native timing, but it must never hold PCM for timestamps.
        delegate.setCaptionAlignmentEnabled(false)
    }

    override fun updateCaptionPlaybackState(state: VoiceCaptionPlaybackState) = worker.updatePlayback(state)

    override fun stopCaptionAlignment() {
        // The producer owns owner for its entire stream. Caption-off must never
        // enter that monitor, cancel the speech delegate, or wait for native work.
        enabled = false
        generation.incrementAndGet()
        worker.cancel()
        attempt?.unavailable(PocketCaptionStatus.DISABLED)
    }

    override fun resumeCaptionAlignment() {
        // The producer owns the stream monitor. It sees this request on the next
        // accepted packet and binds a new generation without blocking this caller.
        if (!closed && cleanupFailure == null && !cancelled.get()) enabled = true
    }

    /** No synthesis-owner wait, no implicit model download, and no playback attempt evidence. */
    internal fun prewarmCaptionAlignment(current: () -> Boolean) {
        if (closed || cleanupFailure != null || !wordAlignmentSupported) return
        val ticket = generation.get()
        worker.prewarm { !closed && cleanupFailure == null && ticket == generation.get() && current() }
    }

    internal fun prepareDelegate(prepare: (VoicePhraseEngine) -> Unit) = synchronized(owner) {
        check(!closed && cleanupFailure == null)
        prepare(delegate)
    }

    override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) =
        produce(text, null, speaker, speed, null, emit)

    override fun streamCaptioned(text: String, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) =
        produce(text, null, speaker, speed, onCaptionUpdate, emit)

    override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) =
        produce(null, nextText, speaker, speed, null, emit)

    override fun streamInputCaptioned(nextText: () -> String?, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) =
        produce(null, nextText, speaker, speed, onCaptionUpdate, emit)

    private fun produce(
        text: String?,
        nextText: (() -> String?)?,
        speaker: Int,
        speed: Float,
        onCaptionUpdate: ((VoiceCaptionUpdate) -> Unit)?,
        emit: (VoicePcmChunk) -> Boolean
    ): Unit = synchronized(owner) {
        check(!closed && cleanupFailure == null)
        checkActive()
        fun newAttempt(active: Boolean) = CaptionAttempt(
            if (active) captionAttempts.incrementAndGet() else 0,
            delegate.synthesisLanguageTag,
            active,
            captionImplementationId,
            captionModelSha256,
            if (openPrefixAlignment) PocketCaptionAlignmentCapability.OPEN_PREFIX.name else PocketCaptionAlignmentCapability.COMPLETE_WINDOW.name
        )
        val originalTicket = generation.get()
        var ticket = originalTicket
        var current = newAttempt(enabled)
        attempt = current
        val replayPhrase = if (current.id != 0L && wordAlignmentSupported && onCaptionUpdate != null) {
            replay.begin(text, current.languageTag, speaker, speed)
        } else {
            null
        }

        // Each worker callback closes over its immutable generation and capture.
        // A late completion can never attach to a newly enabled timing attempt.
        fun newCapture(ticket: Long, current: CaptionAttempt): PocketCaptionCapture? {
            if (!wordAlignmentSupported || onCaptionUpdate == null || (!enabled && !sourceWordTiming)) return null
            lateinit var capture: PocketCaptionCapture
            fun submit(window: PocketCaptionWindow, completeSource: Boolean = false) {
                worker.submit(
                    PocketCaptionWorker.Request(
                        window.text,
                        current.languageTag,
                        window.samples,
                        checkActive = { checkAttempt(ticket) },
                        completed = completed@{ result, elapsed ->
                            checkAttempt(ticket)
                            val cues = result.cues.map { cue ->
                                cue.copy(
                                    startByte = cue.startByte + window.startByte,
                                    endByte = cue.endByte + window.startByte,
                                    startFrame = cue.startFrame + window.startFrame,
                                    endFrame = cue.endFrame + window.startFrame
                                )
                            }
                            if (!current.completed(result.copy(cues = cues), elapsed, completeSource)) return@completed
                            if (result.status == PocketCaptionStatus.ALIGNED) capture.aligned(window, cues) else capture.rejected(result.status, window)
                            checkAttempt(ticket)
                            // A missing pack still needs a terminal status callback. Do not turn
                            // empty intermediate prefix polls into updates or replay entries.
                            val measuredPrefix = window.openPrefix && cues.isNotEmpty()
                            if (window.openPrefix && !measuredPrefix && !(window.finalSource && result.status == PocketCaptionStatus.PACK_UNAVAILABLE)) return@completed
                            if (ticket == originalTicket && cues.isNotEmpty()) replayPhrase?.remember(cues, window.startFrame, window.samples)
                            onCaptionUpdate(
                                VoiceCaptionUpdate(
                                    if (measuredPrefix) cues.first().startByte else window.targetStartByte,
                                    if (measuredPrefix) cues.last().endByte else window.targetEndByte,
                                    if (measuredPrefix) cues.first().startFrame else window.startFrame,
                                    if (measuredPrefix) cues.last().endFrame else window.endFrame,
                                    cues,
                                    current.evidence()
                                )
                            )
                        },
                        discarded = {
                            if (ticket == generation.get() && !cancelled.get()) {
                                capture.rejected(PocketCaptionStatus.BACKLOG)
                                current.unavailable(PocketCaptionStatus.BACKLOG)
                            }
                        },
                        leadingContextFrames = window.leadingContextFrames,
                        trailingContextFrames = window.trailingContextFrames,
                        neighborhood = window.neighborhood,
                        retryAfterSpeechYield = capture.sourceFinished,
                        sourceOwner = current,
                        completeSource = completeSource,
                        openPrefix = window.openPrefix,
                        finalSource = window.finalSource,
                        released = { if (openPrefixAlignment) capture.releasedPrefix() }
                    )
                )
            }
            capture = PocketCaptionCapture(
                sourceWordTiming,
                { source, startByte, startFrame, samples, leading, trailing ->
                    submit(PocketCaptionWindow(source, startByte, startFrame, samples, leading, trailing))
                },
                current::unavailable,
                acousticContextFrames,
                sealedPhrase = phraseClock && text != null,
                submitNeighborhood = { submit(it) },
                // Completion authority comes only from the capture's retained-source
                // checks; it is never accepted from a native or presentation update.
                submitCompleteSource = { submit(it, completeSource = true) },
                submitPrefix = if (openPrefixAlignment) ({ submit(it) }) else null,
                sourceSealed = text != null
            )
            return capture
        }
        var analysis = newCapture(ticket, current)
        if (enabled && analysis == null) current.unavailable(PocketCaptionStatus.PHRASE_TIMING)
        val sourceLock = Any()
        val acceptingAudio = AtomicBoolean(true)
        val sourceComplete = AtomicBoolean(text != null)
        val healthy = AtomicBoolean(true)
        fun observe(block: (PocketCaptionCapture) -> Unit) {
            if (!healthy.get()) return
            val capture = analysis ?: return
            try {
                block(capture)
            } catch (_: RuntimeException) {
                current.unavailable(PocketCaptionStatus.INVALID_TIMING)
                healthy.set(false)
            } catch (_: OutOfMemoryError) {
                current.unavailable(PocketCaptionStatus.MEMORY_NOT_ADMITTED)
                healthy.set(false)
            }
        }
        if (text != null) observe { it.appendText(text) }
        var frames = 0L
        var sourceCuesSeen = false
        // Cue-less compiled Pocket still has exact ownership of its complete input phrase.
        // This inexpensive caption metadata is independent of optional acoustic work.
        // SDK word cues must remain intact, including multilingual sealed/replayed text.
        val needsCaptionMetadata = enabled || onCaptionUpdate != null
        val fallback = if (text != null && !sourceWordTiming && needsCaptionMetadata) PocketCaptionPart(text, 0) else null
        fun forward(chunk: VoicePcmChunk): Boolean {
            checkActive()
            require(chunk.sampleRate == VOICE_PCM_SAMPLE_RATE) { "POCKET_CAPTION_SAMPLE_RATE" }
            require(chunk.samples.all(Float::isFinite)) { "STREAM_PCM_INVALID" }
            val start = frames
            val end = start + chunk.samples.size
            sourceCuesSeen = sourceCuesSeen || chunk.wordCues.isNotEmpty()
            val captured = AtomicBoolean()
            val wrapAcknowledgement = analysis != null && enabled
            fun acceptCaptionAudio() {
                if (!captured.compareAndSet(false, true)) return
                if (cancelled.get() || !acceptingAudio.get()) return
                if (wrapAcknowledgement) runCatching { chunk.onTimelineAccepted?.invoke() }
                if (!enabled) return
                val liveTicket = generation.get()
                if (ticket != liveTicket || current.id == 0L) {
                    // Only move the source between PCM packets. An incremental
                    // feeder can append concurrently while native audio is playing.
                    synchronized(sourceLock) {
                        observe { previous ->
                            if (!enabled || !sourceWordTiming || liveTicket != generation.get()) return@observe
                            val next = newAttempt(true)
                            val replacement = newCapture(liveTicket, next) ?: return@observe
                            replacement.resumeFrom(previous, start)
                            analysis = replacement
                            ticket = liveTicket
                            current = next
                            attempt = next
                        }
                    }
                }
                if (!enabled || ticket != generation.get() || current.id == 0L) return
                observe { it.accept(chunk) }
                if (onCaptionUpdate != null && ticket == originalTicket) {
                    replayPhrase?.observe(start, chunk.samples, { enabled && !cancelled.get() && originalTicket == generation.get() }) { cue ->
                        onCaptionUpdate(VoiceCaptionUpdate(cue.startByte, cue.endByte, cue.startFrame, cue.endFrame, listOf(cue), replayed = true))
                    }
                }
            }
            val captioned = if (fallback != null) {
                chunk.copy(wordCues = listOfNotNull(PocketCaptionPolicy.segment(fallback, 0, end, finalEnd = false)))
            } else {
                chunk
            }
            val output = if (wrapAcknowledgement) {
                // The output has mapped this PCM but has not waited for its bounded
                // queue yet. Copy analysis now so backpressure cannot consume its lead.
                captioned.copy(onTimelineAccepted = ::acceptCaptionAudio)
            } else {
                captioned
            }
            if (!emit(output)) {
                cancel()
                throw CancellationException("Pocket caption playback cancelled")
            }
            frames = end
            // Other consumers may not expose early timeline acceptance. Their successful
            // callback is the fallback acknowledgement; a declined chunk is never copied.
            acceptCaptionAudio()
            return true
        }
        try {
            if (nextText == null) {
                delegate.stream(checkNotNull(text), speaker, speed, ::forward)
            } else {
                // Preserve the exact text deltas, including words split across two arrivals.
                // The delegate retains its original continuous input worker and cancellation.
                delegate.streamInput({
                    checkActive()
                    nextText().also { delta ->
                        checkActive()
                        if (delta == null) sourceComplete.set(true)
                        if (delta != null) {
                            // Retain only bounded source text across a disabled
                            // interval. No audio is analyzed or cached while off.
                            synchronized(sourceLock) {
                                if (enabled && originalTicket == generation.get()) replayPhrase?.append(delta)
                                observe { it.appendText(delta) }
                            }
                        }
                    }
                }, speaker, speed, ::forward)
            }
            checkActive()
            // A completed source with no SDK timing can still expose its exact phrase.
            // Do not introduce an overlapping phrase prefix before a delayed SDK word.
            val finalFallback = fallback ?: text?.takeIf { needsCaptionMetadata && !sourceCuesSeen }?.let { PocketCaptionPart(it, 0) }
            if (finalFallback != null) {
                PocketCaptionPolicy.segment(finalFallback, 0, frames)?.let { cue ->
                    current.segment()
                    if (!emit(VoicePcmChunk(FloatArray(0), wordCues = listOf(cue)))) {
                        cancel()
                        throw CancellationException("Pocket caption playback cancelled")
                    }
                }
            }
            if (enabled && ticket == generation.get() && current.id != 0L) observe { it.finish(sourceComplete.get()) }
        } catch (failure: Throwable) {
            cancel()
            throw failure
        } finally {
            acceptingAudio.set(false)
            analysis?.close()
        }
    }

    override fun resetCancellation() = synchronized(owner) {
        check(!closed && cleanupFailure == null)
        generation.incrementAndGet()
        worker.beginPlayback()
        cancelled.set(false)
        delegate.resetCancellation()
    }

    override fun cancel() {
        cancelled.set(true)
        generation.incrementAndGet()
        worker.cancel()
        delegate.cancel()
    }

    override fun close() {
        cancel()
        synchronized(owner) {
            if (closed) return
            // Attempt both retirements; a failed destructor retains the entire owning wrapper.
            replay.close()
            val failures = listOf(worker, delegate).mapNotNull { runCatching { it.close() }.exceptionOrNull() }
            if (failures.isNotEmpty()) quarantine(failures.first())
            cleanupFailure?.let { throw PocketCaptionCleanupFailure(this, it) }
            closed = true
        }
    }

    private fun checkActive() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) throw CancellationException("Pocket caption playback cancelled")
    }

    private fun checkAttempt(ticket: Long) {
        checkActive()
        if (ticket != generation.get()) throw CancellationException("Pocket caption attempt retired")
    }

    private fun quarantine(failure: Throwable) {
        cleanupFailure = failure
        onNativeCleanupFailed(this)
    }

    internal class CaptionAttempt(
        val id: Long,
        val languageTag: String?,
        enabled: Boolean,
        private val captionImplementationId: String?,
        private val captionModelSha256: String?,
        private val capability: String? = null
    ) {
        @Volatile var status = if (enabled) PocketCaptionStatus.BUFFERING else PocketCaptionStatus.DISABLED
            private set

        @Volatile var alignedWords = 0
            private set

        @Volatile var timedSegments = 0
            private set

        @Volatile var alignmentMs = 0L
            private set

        private var completeSourceAccepted = false
        private val acceptedWords = HashSet<Pair<Int, Int>>()

        @Synchronized fun completed(result: PocketCaptionAlignment, elapsedMs: Long, completeSource: Boolean): Boolean {
            alignmentMs += elapsedMs
            if (completeSourceAccepted || status == PocketCaptionStatus.DISABLED) return false
            status = result.status
            val accepted = result.status == PocketCaptionStatus.ALIGNED && result.cues.isNotEmpty()
            if (completeSource && accepted) {
                completeSourceAccepted = true
                acceptedWords.clear()
            }
            result.cues.forEach { acceptedWords += it.startByte to it.endByte }
            alignedWords = acceptedWords.size
            // An optional final rejection is diagnostic evidence, not permission
            // to clear earlier verified partial captions with an empty full range.
            return !completeSource || accepted || (result.status == PocketCaptionStatus.PACK_UNAVAILABLE && alignedWords == 0)
        }

        @Synchronized fun unavailable(reason: PocketCaptionStatus) {
            if (completeSourceAccepted && reason != PocketCaptionStatus.DISABLED) return
            status = reason
        }

        @Synchronized fun segment() {
            timedSegments++
        }

        @Synchronized fun evidence(): VoiceCaptionAlignmentEvidence? =
            if (id > 0 && captionImplementationId != null && captionModelSha256 != null) {
                VoiceCaptionAlignmentEvidence(id, captionImplementationId, captionModelSha256, languageTag, status.name, alignedWords, timedSegments, alignmentMs, capability)
            } else {
                null
            }
    }

    private companion object {
        val captionAttempts = AtomicLong()
    }
}
