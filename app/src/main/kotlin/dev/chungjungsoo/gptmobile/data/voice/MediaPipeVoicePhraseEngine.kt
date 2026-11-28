package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** A single SDK task with serialized synthesis and explicit native stream cancellation. */
internal class MediaPipeVoicePhraseEngine(
    private val task: MediaPipeSpeechTask,
    private val modelLease: AutoCloseable,
    val configuredBackend: VoiceSpeechBackend,
    private val speakingRate: Float,
    private var voiceId: String,
    override val supportsIncrementalInput: Boolean = true,
    availableVoices: Set<String>? = null,
    private val allowDelegateRecovery: Boolean = false
) : VoicePhraseEngine {
    @Volatile var onValidatedSynthesis: ((String, VoiceSpeechBackend) -> Unit)? = null
    private val voices by lazy { availableVoices ?: task.voiceIds() }
    private val operationLock = Any()
    private val stateLock = Any()
    private var activeStream: MediaPipeSpeechStream? = null
    private var owner: Thread? = null
    private var inputOwner: Thread? = null
    private var quarantinedStream: MediaPipeSpeechStream? = null
    private var opening = false
    private var cancellationRequested = false
    private var closing = false
    private var closed = false
    private var retirementFailed = false
    private var captionAlignmentEnabled = false
    private var attemptId = 0L
    private var attemptStarted = 0L
    private var readSequence = 0L
    private var readStarted: Long? = null
    private var readStopRequested: Long? = null
    private var readStopLatency: Long? = null
    override val sdkCancelToReadReturnMs: Long? get() = synchronized(stateLock) { readStopLatency }

    override val executionProgress: VoiceSpeechProgress?
        get() = synchronized(stateLock) {
            readStarted?.let { start ->
                val now = System.nanoTime()
                VoiceSpeechProgress(VoiceSpeechStage.SDK_STREAM_CALL, attemptId, readSequence, (now - start).coerceAtLeast(0) / 1_000_000, (now - attemptStarted).coerceAtLeast(0) / 1_000_000, cancellationRequested)
            }
        }

    override val supportsStreaming: Boolean = true
    override val synthesisLanguageTag: String?
        get() = synchronized(operationLock) { SpeechLanguages.forVoice(voiceId)?.tag }

    // A requested delegate is not evidence of actual kernel placement. The SDK provides
    // no such evidence or public thread-count control, so neither is manufactured here.
    override val executionProvider: String = when (configuredBackend) {
        VoiceSpeechBackend.LITERT_KOKORO_CPU -> "mediapipe-kokoro-cpu-requested"
        VoiceSpeechBackend.LITERT_KOKORO_GPU_OPTIMIZED, VoiceSpeechBackend.LITERT_KOKORO_GPU -> "mediapipe-kokoro-gpu-requested"
        VoiceSpeechBackend.LITERT_KOKORO_SM8750, VoiceSpeechBackend.LITERT_KOKORO_NPU -> "mediapipe-kokoro-npu-requested"
        VoiceSpeechBackend.PHONON_CPU -> "mediapipe-phonon-cpu-requested"
        VoiceSpeechBackend.POCKET_CPU -> "mediapipe-pocket-cpu-requested"
        VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU -> "mediapipe-pocket-multilingual-cpu-requested"
        else -> error("Unsupported MediaPipe speech backend")
    }

    override fun selectVoice(voiceId: String) = selectVoice(voiceId, sameLanguageFallback = false)

    override fun setCaptionAlignmentEnabled(enabled: Boolean) = synchronized(operationLock) {
        synchronized(stateLock) {
            check(!closing && !closed && !retirementFailed && owner == null) { "Speech engine is not idle." }
            captionAlignmentEnabled = enabled
        }
    }

    fun selectVoice(voiceId: String, sameLanguageFallback: Boolean) {
        synchronized(operationLock) {
            synchronized(stateLock) {
                check(!closing && !closed && !retirementFailed && owner == null) { "Speech engine is not idle." }
            }
            this.voiceId = requireNotNull(SpeechLanguages.availableVoice(voiceId, voices, sameLanguageFallback)) {
                "The selected voice is unavailable in this model."
            }
        }
    }

    override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
        require(text.isNotBlank()) { "Speech text is empty." }
        produce(text, null, speed, emit)
    }

    override fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
        check(supportsIncrementalInput) { "Incremental speech input is disabled for this experiment." }
        produce("", nextText, speed, emit)
    }

    override fun warmFirstInference(speaker: Int, speed: Float): Boolean {
        val sample = SpeechLanguages.forVoice(voiceId)?.takeUnless { it.tag.startsWith("en-") }?.preview ?: VoiceSilentWarmup.PHRASE
        produce(sample, null, speed, { true }, publishEvidence = false)
        return true
    }

    private fun produce(text: String, nextText: (() -> String?)?, speed: Float, emit: (VoicePcmChunk) -> Boolean, publishEvidence: Boolean = true) {
        require(speed.isFinite() && speed in .5f..2f) { "Invalid speech tempo." }
        require(speakingRate == 1f) { "Streaming synthesis must stay at normal pitch and rate." }
        synchronized(operationLock) {
            synchronized(stateLock) {
                check(!closing && !closed && !retirementFailed) { "Speech engine is closed or could not retire a native stream." }
                checkCancellation()
                owner = Thread.currentThread()
                opening = true
                attemptId++
                attemptStarted = System.nanoTime()
                readSequence = 0
            }
            var stream: MediaPipeSpeechStream? = null
            var feeder: Thread? = null
            val inputFailure = AtomicReference<Throwable?>()
            val inputFinished = AtomicBoolean(nextText == null)
            val frameLimit = if (nextText == null) VoiceStreamFrames.MAX_STREAM_FRAMES else VoiceIncrementalStreamLimits.MAX_FRAMES
            val sourceFrameLimit = VoiceTempoProcessor.inputFrameLimit(speed, frameLimit)
            val cueLimit = if (nextText == null) VoiceStreamFrames.MAX_CUES else VoiceIncrementalStreamLimits.MAX_CUES
            val packetLimit = if (nextText == null) MAX_NATIVE_PACKETS else MAX_INCREMENTAL_PACKETS
            var captionBuffer: MediaPipeCaptionBuffer? = null
            var completed = false
            try {
                // Allocation belongs to the retirement guard, including memory-admission failures.
                // Silent warmup and captions-off playback retain immediate streaming without it.
                val buffered = if (captionAlignmentEnabled && publishEvidence) MediaPipeCaptionBuffer().also { captionBuffer = it } else null
                val cues = MediaPipeWordCueMapper(text, sourceFrameLimit, cueLimit)
                val tempo = VoiceTempoProcessor(speed, frameLimit, cueLimit)
                fun forward(chunk: VoicePcmChunk) = tempo.accept(chunk) { emitChecked(it, emit) }
                fun forwardBuffered(samples: FloatArray) {
                    val readyCues = cues.accept(emptyList(), requireNotNull(buffered).forwardedFrames)
                    forward(VoicePcmChunk(samples, wordCues = readyCues))
                }
                stream = nativeStreamCall { if (nextText == null) task.openStream(text, voiceId) else task.openIncrementalStream(voiceId) }
                val opened = stream
                synchronized(stateLock) {
                    activeStream = opened
                    opening = false
                    if (cancellationRequested) opened.cancel()
                    checkCancellation()
                }
                if (nextText != null) {
                    val privacy = ConversationPrivacyContext.capture()
                    feeder = Thread({
                        ConversationPrivacyContext.withCaptured(privacy) {
                            try {
                                var deltas = 0
                                while (true) {
                                    synchronized(stateLock) { checkCancellation() }
                                    val delta = nextText() ?: break
                                    synchronized(stateLock) { checkCancellation() }
                                    require(delta.isNotEmpty() && ++deltas <= VoiceIncrementalStreamLimits.MAX_CUES) { "STREAM_INPUT_LIMIT" }
                                    // Publish byte boundaries before native synthesis can emit their cues.
                                    // appendText enforces the whole reply's input-byte ceiling without truncation.
                                    cues.appendText(delta)
                                    nativeStreamCall { opened.pushText(delta) }
                                }
                                synchronized(stateLock) { checkCancellation() }
                                inputFinished.set(true)
                                nativeStreamCall { opened.finishInput() }
                            } catch (failure: Throwable) {
                                inputFailure.compareAndSet(null, failure)
                                synchronized(stateLock) { runCatching { activeStream?.cancel() } }
                            }
                        }
                    }, "SpeechTextInput").apply { isDaemon = true }
                    synchronized(stateLock) {
                        inputOwner = feeder
                        checkCancellation()
                    }
                    feeder.start()
                }
                var frames = 0L
                var nonSilent = false
                val checkClipping = configuredBackend.isMediaPipeAccelerator
                var fullScaleRun = 0
                var packets = 0
                var finalSeen = false
                while (true) {
                    synchronized(stateLock) { checkCancellation() }
                    inputFailure.get()?.let { throw it }
                    // Only the SDK read is observable. Callback backpressure and text arrival are outside this interval.
                    synchronized(stateLock) {
                        checkCancellation()
                        readSequence++
                        readStarted = System.nanoTime()
                    }
                    val chunk = try {
                        nativeStreamCall { opened.readNext() }
                    } finally {
                        val returned = System.nanoTime()
                        synchronized(stateLock) {
                            readStopRequested?.let { readStopLatency = (returned - it).coerceAtLeast(0) / 1_000_000 }
                            readStarted = null
                        }
                    } ?: break
                    synchronized(stateLock) { checkCancellation() }
                    inputFailure.get()?.let { throw it }
                    require(!finalSeen) { "Speech SDK returned audio after its final chunk." }
                    require(++packets <= packetLimit) { "Speech stream packet limit exceeded." }
                    nativeStreamCall { require(chunk.sampleRateHz == VOICE_PCM_SAMPLE_RATE) { "Speech SDK must return 24 kHz mono PCM." } }
                    require(frames + chunk.samples.size <= sourceFrameLimit) { "Speech stream frame limit exceeded." }
                    nativeStreamCall {
                        // Inspect the whole SDK packet before forwarding its audio or captions.
                        for (sample in chunk.samples) {
                            require(sample.isFinite()) { "Speech SDK returned invalid PCM." }
                            val magnitude = kotlin.math.abs(sample)
                            if (checkClipping) {
                                fullScaleRun = if (magnitude >= 1f) fullScaleRun + 1 else 0
                                require(magnitude <= 1f && fullScaleRun < FULL_SCALE_RUN_LIMIT) { "Speech accelerator returned clipped PCM." }
                            }
                            if (magnitude >= 1e-5f) nonSilent = true
                        }
                    }
                    if (buffered != null) {
                        // Stage timestamps at the playback-facing watermark. Mapper prefixes and
                        // revisions are published with the PCM they describe, before it can be heard.
                        val readyCues = cues.accept(chunk.wordTimestamps, buffered.forwardedFrames)
                        if (readyCues.isNotEmpty()) forward(VoicePcmChunk(FloatArray(0), wordCues = readyCues))
                        frames += chunk.samples.size
                        buffered.accept(chunk.samples, cues.timestampedThroughFrame, ::forwardBuffered)
                    } else if (chunk.samples.isEmpty()) {
                        val readyCues = cues.accept(chunk.wordTimestamps, frames)
                        if (readyCues.isNotEmpty()) forward(VoicePcmChunk(FloatArray(0), wordCues = readyCues))
                    } else {
                        var offset = 0
                        while (offset < chunk.samples.size) {
                            val end = minOf(offset + VOICE_PCM_SAMPLE_RATE, chunk.samples.size)
                            frames += end - offset
                            val readyCues = cues.accept(if (offset == 0) chunk.wordTimestamps else emptyList(), frames)
                            // The native SDK owns its array. Queue slices get independent ownership.
                            forward(VoicePcmChunk(chunk.samples.copyOfRange(offset, end), wordCues = readyCues))
                            offset = end
                        }
                    }
                    finalSeen = chunk.isFinal
                }
                synchronized(stateLock) { checkCancellation() }
                inputFailure.get()?.let { throw it }
                nativeStreamCall {
                    require(inputFinished.get()) { "Speech SDK ended before incremental text input finished." }
                    require(frames > 0 && nonSilent) { "Speech SDK returned no audible PCM." }
                }
                buffered?.finish(::forwardBuffered)
                cues.finish()?.let { end -> forward(VoicePcmChunk(FloatArray(0), wordCues = listOf(end))) }
                tempo.finish { emitChecked(it, emit) }
                completed = true
            } catch (failure: Throwable) {
                synchronized(stateLock) {
                    runCatching { activeStream?.cancel() }
                    if (cancellationRequested && failure !is CancellationException) {
                        throw CancellationException("Speech stream cancelled.").also { it.initCause(failure) }
                    }
                }
                throw inputFailure.get()?.takeUnless { it is InterruptedException && failure is CancellationException } ?: failure
            } finally {
                captionBuffer?.close()
                try {
                    // Both pushText/finishInput and readNext must return before native destruction.
                    // A stuck input callback/native push quarantines the stream and model lease.
                    val worker = feeder
                    if (worker?.isAlive == true) {
                        if (!completed) {
                            worker.interrupt()
                            runCatching { stream?.cancel() }
                        }
                        retireInput(worker)
                        if (worker.isAlive && completed) {
                            worker.interrupt()
                            runCatching { stream?.cancel() }
                            retireInput(worker)
                        }
                    }
                    synchronized(stateLock) {
                        inputOwner = null
                        activeStream = null
                        opening = false
                        if (worker?.isAlive == true) {
                            quarantinedStream = stream
                            retirementFailed = true
                        }
                    }
                    check(worker?.isAlive != true) { "Native speech input retirement failed; restart the app before another preparation." }
                    try {
                        stream?.close()
                    } catch (failure: Throwable) {
                        synchronized(stateLock) { retirementFailed = true }
                        throw failure
                    }
                    if (completed) inputFailure.get()?.let { throw it }
                } finally {
                    synchronized(stateLock) { owner = null }
                }
            }
            if (publishEvidence) runCatching { onValidatedSynthesis?.invoke(voiceId, configuredBackend) }
        }
    }

    private inline fun <T> nativeStreamCall(operation: () -> T): T {
        try {
            return operation()
        } catch (failure: Exception) {
            if (!allowDelegateRecovery || failure is CancellationException || failure is InterruptedException) throw failure
            throw MediaPipeDelegateFailure(failure)
        } catch (failure: LinkageError) {
            if (!allowDelegateRecovery) throw failure
            throw MediaPipeDelegateFailure(failure)
        }
    }

    private fun retireInput(worker: Thread) {
        val deadline = System.nanoTime() + INPUT_RETIREMENT_MS * 1_000_000
        var interrupted = false
        while (worker.isAlive) {
            val remaining = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(0)
            if (remaining == 0L) break
            try {
                worker.join(remaining)
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun emitChecked(chunk: VoicePcmChunk, emit: (VoicePcmChunk) -> Boolean) {
        synchronized(stateLock) { checkCancellation() }
        if (!emit(chunk)) {
            cancel()
            throw CancellationException("Speech playback cancelled.")
        }
        synchronized(stateLock) { checkCancellation() }
    }

    override fun resetCancellation() {
        synchronized(stateLock) {
            check(!closing && !closed && !retirementFailed && owner == null) { "Speech synthesis must retire before it is reset." }
            cancellationRequested = false
            readStopRequested = null
            readStopLatency = null
        }
    }

    override fun cancel() {
        synchronized(stateLock) {
            if (closed) return
            if (readStarted != null && readStopRequested == null) readStopRequested = System.nanoTime()
            cancellationRequested = true
            inputOwner?.interrupt()
            cancelNative()
        }
    }

    override fun close() {
        synchronized(stateLock) {
            if (closed || closing) return
            cancellationRequested = true
            inputOwner?.interrupt()
            cancelNative()
            check(owner !== Thread.currentThread()) { "Speech owner must return before the engine is closed." }
            closing = true
        }
        // cancel() remains reachable while readNext blocks. Destruction and model unlinking
        // wait until the synthesis owner has closed its stream and retired.
        synchronized(operationLock) {
            synchronized(stateLock) {
                closed = true
                // The C API exposes separate stream/task destruction with no promise that
                // destroying a task retires an outstanding stream. Keep both mapped on failure.
                check(!retirementFailed) { "Native speech stream retirement failed; restart the app before removing its model." }
            }
            task.close()
            // If native destruction throws, retain the lease: unlinking a possibly mapped
            // model is less safe than leaving it installed until the process exits.
            modelLease.close()
        }
    }

    /** Only called with stateLock held, so cancellation cannot race native handle destruction. */
    private fun cancelNative() {
        activeStream?.cancel() ?: if (opening) task.cancel() else Unit
    }

    /** Only called with stateLock held. */
    private fun checkCancellation() {
        if (cancellationRequested || Thread.currentThread().isInterrupted) throw CancellationException("Speech stream cancelled.")
    }

    private companion object {
        // A single normalized full-scale peak is representable. Repeated full scale signals saturation.
        const val FULL_SCALE_RUN_LIMIT = 4
        const val MAX_NATIVE_PACKETS = 4_096
        const val MAX_INCREMENTAL_PACKETS = 32_768
        const val INPUT_RETIREMENT_MS = 1_000L
    }
}
