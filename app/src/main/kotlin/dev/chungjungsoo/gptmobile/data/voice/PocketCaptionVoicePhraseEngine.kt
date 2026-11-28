package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Pocket captions use the PCM owned by each short source phrase. An installed audio aligner
 * may replace that phrase cue with source-matching word cues. Otherwise the phrase
 * follows actual playback without inventing individual word durations. Only alignment buffers
 * audio; captions off preserve the delegate's incremental-input path.
 */
internal class PocketCaptionVoicePhraseEngine internal constructor(
    private val delegate: VoicePhraseEngine,
    private val openAligner: (() -> Unit) -> PocketCaptionAlignmentEngine?,
    private val onNativeCleanupFailed: (Any) -> Unit = {},
    private val nanoTime: () -> Long = System::nanoTime,
    private val wordAlignmentSupported: Boolean = true,
    private val captionImplementationId: String? = null,
    private val captionModelSha256: String? = null
) : VoicePhraseEngine by delegate {
    constructor(delegate: VoicePhraseEngine, modelStore: PocketCaptionModelStore, onNativeCleanupFailed: (Any) -> Unit = {}) : this(
        delegate,
        { checkActive -> PocketCaptionAligner.open(modelStore, checkActive, onNativeCleanupFailed) },
        onNativeCleanupFailed,
        captionImplementationId = PocketCaptionModelStore.IMPLEMENTATION_ID,
        captionModelSha256 = PocketCaptionModelStore.MODEL_SHA256
    )

    private val owner = Any()
    private val cancelled = AtomicBoolean()
    private val attempts = AtomicLong()
    private val inputWaitLock = Any()
    private var waitingInput: Thread? = null
    private val alignmentLock = Any()
    private var activeAlignment: PocketCaptionAlignmentEngine? = null

    @Volatile private var enabled = false
    private var closed = false
    private var aligner: PocketCaptionAlignmentEngine? = null
    private var cleanupFailure: Throwable? = null
    private var captionAttemptId = 0L
    private var captionLanguageTag: String? = null

    @Volatile private var captionEvidence: VoiceCaptionAlignmentEvidence? = null
    override val captionAlignmentEvidence: VoiceCaptionAlignmentEvidence? get() = captionEvidence

    @Volatile private var status = PocketCaptionStatus.DISABLED

    @Volatile private var alignedWords = 0

    @Volatile private var timedSegments = 0

    @Volatile private var alignmentMs = 0L

    private data class Progress(val attempt: Long, val started: Long, val phaseStarted: Long, val sequence: Long, val stage: VoiceSpeechStage, val active: Boolean)

    @Volatile private var progress: Progress? = null

    internal val captionStatus get() = status

    // A delegated streamInput would bypass source phrase ownership and the acoustic aligner.
    override val supportsIncrementalInput: Boolean get() = !enabled && delegate.supportsIncrementalInput

    override val executionProgress: VoiceSpeechProgress?
        get() = progress?.let { current ->
            val now = nanoTime()
            VoiceSpeechProgress(current.stage, current.attempt, current.sequence, (now - current.phaseStarted).coerceAtLeast(0) / 1_000_000, (now - current.started).coerceAtLeast(0) / 1_000_000, cancelled.get(), current.active)
        } ?: delegate.executionProgress

    override val executionEvidence: VoiceSpeechExecutionEvidence?
        get() = delegate.executionEvidence?.let { evidence ->
            val receipt = "caption_status=${status.name};caption_words=$alignedWords;caption_segments=$timedSegments;caption_ms=$alignmentMs"
            // The underlying compiled receipt and these scalar fields fit the existing
            // 512-character allowlist. No recognized words, input text or PCM are logged.
            evidence.copy(discoverySummary = listOfNotNull(evidence.discoverySummary, receipt).joinToString(";"))
        }

    override fun setCaptionAlignmentEnabled(enabled: Boolean) = synchronized(owner) {
        check(!closed)
        this.enabled = enabled
        status = if (enabled) PocketCaptionStatus.BUFFERING else PocketCaptionStatus.DISABLED
        captionEvidence = null
        // The wrapper owns cue production. Do not also buffer the SDK's provisional estimates.
        delegate.setCaptionAlignmentEnabled(false)
    }

    internal fun prepareDelegate(prepare: (VoicePhraseEngine) -> Unit) = synchronized(owner) {
        check(!closed && cleanupFailure == null)
        prepare(delegate)
    }

    override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) = synchronized(owner) {
        check(!closed && cleanupFailure == null)
        checkActive()
        if (!enabled) {
            delegate.streamInput(nextText, speaker, speed) { forward(it, emit) }
            checkActive()
            return@synchronized
        }
        // The normal playback owner sees supportsIncrementalInput=false. Still handle a caller
        // that chose this entry point before captions were enabled, without leaking SDK cues or
        // cutting a word that arrives in two text deltas.
        val pending = StringBuilder()
        var inputBytes = 0
        var sourceBytes = 0
        var outputFrames = 0L
        fun flush(text: String) {
            val startFrame = outputFrames
            stream(text, speaker, speed) { chunk ->
                val shifted = chunk.copy(
                    wordCues = chunk.wordCues.map { cue ->
                        cue.copy(startByte = cue.startByte + sourceBytes, endByte = cue.endByte + sourceBytes, startFrame = cue.startFrame + startFrame, endFrame = cue.endFrame + startFrame)
                    }
                )
                forward(shifted, emit)
                outputFrames += chunk.samples.size
                true
            }
            sourceBytes += text.toByteArray(Charsets.UTF_8).size
        }
        while (true) {
            checkActive()
            val inputOwner = Thread.currentThread()
            synchronized(inputWaitLock) {
                checkActive()
                check(waitingInput == null)
                waitingInput = inputOwner
            }
            val next = try {
                checkActive()
                nextText()
            } catch (failure: InterruptedException) {
                inputOwner.interrupt()
                throw CancellationException("Pocket caption input cancelled").also { it.initCause(failure) }
            } finally {
                synchronized(inputWaitLock) {
                    waitingInput = null
                }
            } ?: break
            checkActive()
            val bytes = next.toByteArray(Charsets.UTF_8).size
            require(bytes <= VoiceIncrementalStreamLimits.MAX_INPUT_BYTES - inputBytes) { "STREAM_INPUT_LIMIT" }
            inputBytes += bytes
            pending.append(next)
            while (pending.length > PocketCaptionPolicy.MAX_INPUT_CHARACTERS) {
                val cut = (PocketCaptionPolicy.MAX_INPUT_CHARACTERS - 1 downTo 0).firstOrNull { pending[it].isWhitespace() }?.plus(1)
                require(cut != null) { "POCKET_CAPTION_TEXT_LIMIT" }
                flush(pending.substring(0, cut))
                pending.delete(0, cut)
            }
            val complete = PocketCaptionPolicy.parts(pending.toString())?.dropLast(1).orEmpty()
            if (complete.isNotEmpty()) {
                val count = complete.sumOf { it.text.length }
                flush(pending.substring(0, count))
                pending.delete(0, count)
            }
        }
        if (pending.isNotEmpty()) flush(pending.toString())
        checkActive()
    }

    override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) = synchronized(owner) {
        check(!closed && cleanupFailure == null)
        checkActive()
        val began = nanoTime()
        progress = Progress(attempts.incrementAndGet(), began, began, 1, VoiceSpeechStage.SYNTHESIS, true)
        try {
            alignedWords = 0
            timedSegments = 0
            alignmentMs = 0
            captionAttemptId = if (enabled) captionAttempts.incrementAndGet() else 0L
            captionLanguageTag = delegate.synthesisLanguageTag
            status = if (enabled) PocketCaptionStatus.BUFFERING else PocketCaptionStatus.DISABLED
            if (!enabled) {
                delegate.stream(text, speaker, speed) { forward(it, emit) }
                checkActive()
                return@synchronized
            }
            val boundedParts = PocketCaptionPolicy.parts(text)
            val parts = boundedParts ?: listOf(PocketCaptionPart(text, 0))
            phase(VoiceSpeechStage.PREPARING)
            val ready = try {
                when {
                    boundedParts == null -> {
                        status = PocketCaptionStatus.TEXT_LIMIT
                        null
                    }
                    !wordAlignmentSupported -> {
                        status = PocketCaptionStatus.PHRASE_TIMING
                        null
                    }
                    else -> aligner ?: openAligner(::checkActive).also { aligner = it }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: PocketCaptionCleanupFailure) {
                quarantine(failure)
            } catch (failure: PocketCaptionUnavailable) {
                status = failure.status
                null
            } catch (_: LinkageError) {
                status = PocketCaptionStatus.NATIVE_ERROR
                null
            } catch (_: Exception) {
                status = PocketCaptionStatus.NATIVE_ERROR
                null
            }
            if (ready == null && status == PocketCaptionStatus.BUFFERING) status = PocketCaptionStatus.PACK_UNAVAILABLE
            val held = if (ready == null) FloatArray(0) else FloatArray(PocketCaptionPolicy.MAX_PHRASE_FRAMES)
            // Read the selected delegate voice after prepareForPlayback/selectVoice succeeded.
            // A resident multilingual engine deliberately survives a change of output language.
            val languageTag = captionLanguageTag
            var streamFrames = 0L
            var nativeAvailable = ready != null
            fun note(next: PocketCaptionStatus) {
                if (status == PocketCaptionStatus.BUFFERING || status == PocketCaptionStatus.ALIGNED) status = next
            }
            fun flush(count: Int, cues: List<VoiceWordCue>) {
                var offset = 0
                while (offset < count) {
                    val end = minOf(count, offset + PocketCaptionPolicy.OUTPUT_PACKET_FRAMES)
                    forward(VoicePcmChunk(held.copyOfRange(offset, end), wordCues = if (offset == 0) cues else emptyList()), emit)
                    streamFrames += end - offset
                    offset = end
                }
            }
            fun segmentPcm(part: PocketCaptionPart, partStart: Long, samples: FloatArray) {
                var offset = 0
                while (offset < samples.size) {
                    val end = minOf(samples.size, offset + PocketCaptionPolicy.OUTPUT_PACKET_FRAMES)
                    val endFrame = streamFrames + end - offset
                    val cue = PocketCaptionPolicy.segment(part, partStart, endFrame, finalEnd = false)
                    forward(VoicePcmChunk(samples.copyOfRange(offset, end), wordCues = listOfNotNull(cue)), emit)
                    streamFrames = endFrame
                    offset = end
                }
            }
            fun finishSegment(part: PocketCaptionPart, partStart: Long) {
                PocketCaptionPolicy.segment(part, partStart, streamFrames)?.let { cue ->
                    timedSegments++
                    forward(VoicePcmChunk(FloatArray(0), wordCues = listOf(cue)), emit)
                }
            }
            fun validate(chunk: VoicePcmChunk) {
                require(chunk.sampleRate == VOICE_PCM_SAMPLE_RATE) { "POCKET_CAPTION_SAMPLE_RATE" }
                require(chunk.samples.all(Float::isFinite)) { "STREAM_PCM_INVALID" }
            }
            try {
                for (part in parts) {
                    checkActive()
                    phase(VoiceSpeechStage.SYNTHESIS)
                    val partStart = streamFrames
                    if (!nativeAvailable) {
                        delegate.stream(part.text, speaker, speed) { chunk ->
                            checkActive()
                            validate(chunk)
                            segmentPcm(part, partStart, chunk.samples)
                            true
                        }
                        checkActive()
                        finishSegment(part, partStart)
                        continue
                    }
                    var heldFrames = 0
                    var overflow = false
                    delegate.stream(part.text, speaker, speed) { chunk ->
                        checkActive()
                        validate(chunk)
                        if (!overflow && heldFrames.toLong() + chunk.samples.size > held.size) {
                            overflow = true
                            note(PocketCaptionStatus.AUDIO_LIMIT)
                            segmentPcm(part, partStart, held.copyOf(heldFrames))
                            heldFrames = 0
                        }
                        if (overflow) {
                            segmentPcm(part, partStart, chunk.samples)
                        } else {
                            chunk.samples.copyInto(held, heldFrames)
                            heldFrames += chunk.samples.size
                        }
                        true
                    }
                    checkActive()
                    if (overflow) {
                        finishSegment(part, partStart)
                        continue
                    }
                    val samples = held.copyOf(heldFrames)
                    val started = nanoTime()
                    phase(VoiceSpeechStage.VALIDATING)
                    val alignment = try {
                        val current = checkNotNull(ready)
                        synchronized(alignmentLock) {
                            checkActive()
                            check(activeAlignment == null)
                            activeAlignment = current
                        }
                        try {
                            current.align(part.text, samples, languageTag, ::checkActive)
                        } finally {
                            synchronized(alignmentLock) { activeAlignment = null }
                        }
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: PocketCaptionCleanupFailure) {
                        quarantine(failure)
                    } catch (_: LinkageError) {
                        nativeAvailable = false
                        PocketCaptionAlignment(PocketCaptionStatus.NATIVE_ERROR)
                    } catch (_: Exception) {
                        nativeAvailable = false
                        PocketCaptionAlignment(PocketCaptionStatus.NATIVE_ERROR)
                    } finally {
                        alignmentMs += (nanoTime() - started).coerceAtLeast(0) / 1_000_000
                        samples.fill(0f)
                    }
                    checkActive()
                    if (alignment.status == PocketCaptionStatus.MEMORY_NOT_ADMITTED || alignment.status == PocketCaptionStatus.NATIVE_ERROR) nativeAvailable = false
                    if (!nativeAvailable) {
                        try {
                            checkNotNull(ready).close()
                            aligner = null
                        } catch (failure: Throwable) {
                            quarantine(failure)
                        }
                    }
                    note(alignment.status)
                    val cues = alignment.cues.map { cue ->
                        cue.copy(startByte = cue.startByte + part.startByte, endByte = cue.endByte + part.startByte, startFrame = cue.startFrame + partStart, endFrame = cue.endFrame + partStart)
                    }
                    alignedWords += cues.size
                    phase(VoiceSpeechStage.READY)
                    val timed = cues.ifEmpty {
                        listOfNotNull(PocketCaptionPolicy.segment(part, partStart, partStart + heldFrames)).also { timedSegments += it.size }
                    }
                    flush(heldFrames, timed)
                }
            } finally {
                held.fill(0f)
            }
        } finally {
            progress = progress?.copy(active = false)
            publishCaptionEvidence()
        }
    }

    override fun resetCancellation() = synchronized(owner) {
        check(!closed && cleanupFailure == null)
        cancelled.set(false)
        delegate.resetCancellation()
    }

    override fun cancel() {
        cancelled.set(true)
        // Keep the ownership check and interrupt atomic with releasing this wait. A pooled
        // synthesis thread may otherwise start another playback before a delayed interrupt.
        synchronized(inputWaitLock) {
            waitingInput?.takeIf { it !== Thread.currentThread() }?.interrupt()
        }
        // Retirement cannot clear this owner and start another invocation between the
        // ownership check and cancellation. Never take the long synthesis lock here.
        synchronized(alignmentLock) { activeAlignment?.cancel() }
        delegate.cancel()
    }

    override fun close() {
        cancel()
        synchronized(owner) {
            cleanupFailure?.let { throw PocketCaptionCleanupFailure(this, it) }
            if (closed) return
            val failures = listOfNotNull(aligner, delegate).mapNotNull { runCatching { it.close() }.exceptionOrNull() }
            if (failures.isNotEmpty()) quarantine(failures.first())
            aligner = null
            closed = true
        }
    }

    private fun checkActive() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) throw CancellationException("Pocket caption alignment cancelled")
    }

    private fun forward(chunk: VoicePcmChunk, emit: (VoicePcmChunk) -> Boolean): Boolean {
        checkActive()
        publishCaptionEvidence()
        if (!emit(chunk)) {
            cancel()
            throw CancellationException("Pocket caption playback cancelled")
        }
        return true
    }

    private fun phase(stage: VoiceSpeechStage) {
        progress = progress?.let { it.copy(phaseStarted = nanoTime(), sequence = it.sequence + 1, stage = stage) }
    }

    private fun publishCaptionEvidence() {
        captionEvidence = if (enabled && captionAttemptId > 0 && captionImplementationId != null && captionModelSha256 != null) {
            VoiceCaptionAlignmentEvidence(captionAttemptId, captionImplementationId, captionModelSha256, captionLanguageTag, status.name, alignedWords, timedSegments, alignmentMs)
        } else {
            null
        }
    }

    private fun quarantine(failure: Throwable): Nothing {
        cleanupFailure = failure
        onNativeCleanupFailed(this)
        throw PocketCaptionCleanupFailure(this, failure)
    }

    private companion object {
        val captionAttempts = AtomicLong()
    }
}
