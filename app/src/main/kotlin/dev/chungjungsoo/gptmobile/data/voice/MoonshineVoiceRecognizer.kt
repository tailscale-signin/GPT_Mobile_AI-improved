package dev.chungjungsoo.gptmobile.data.voice

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Embedded ASR. No SpeechRecognizer, provider quota, model downloader, or network inference.
 * Native calls, including close, run on one serial worker. In particular, stop/close never
 * free an in-flight decoder (upstream Moonshine issue #223). Capture has a bounded PCM queue.
 */
internal class MoonshineVoiceRecognizer internal constructor(
    private val modelsReady: () -> Boolean,
    private val modelDirectory: () -> File,
    private val releaseModel: () -> Unit,
    private val hasPermission: () -> Boolean,
    private val post: (() -> Unit) -> Unit,
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val decoderFactory: () -> LocalSpeechDecoder,
    private val captureFactory: () -> LocalVoiceCapture,
    private val worker: ExecutorService,
    private val supportsLanguage: (String) -> Boolean = LocalVoiceModelStore::supportsLanguage,
    private val modelName: String = LocalVoiceModelStore.MODEL_NAME,
    private val observeExecution: (Map<String, String>) -> Unit = {},
    private val retirement: VoiceRecognitionRetirement = VoiceRecognitionRetirement(),
    private val interruptionMonitor: VoiceInterruptionMonitor? = null,
    private val leaseId: () -> String = { "local-voice:${UUID.randomUUID()}" },
    private val supportsAutomaticLanguages: (List<String>) -> Boolean = { false }
) : LocalVoiceRecognitionInput,
    VoiceInterruptionInput {
    constructor(context: Context, modelStore: LocalVoiceModelStore, ownsCommunicationRoute: () -> Boolean = { false }) : this(
        modelsReady = modelStore::acquireUse,
        modelDirectory = modelStore::modelDirectory,
        releaseModel = modelStore::releaseUse,
        hasPermission = { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
        post = { action -> main.post { action() } },
        schedule = { delay, action ->
            val task = Runnable { action() }
            main.postDelayed(task, delay)
            val cancel: () -> Unit = { main.removeCallbacks(task) }
            cancel
        },
        decoderFactory = ::MoonshineStreamDecoder,
        captureFactory = { AndroidVoiceCapture(context.applicationContext, ownsCommunicationRoute = ownsCommunicationRoute) },
        worker = Executors.newSingleThreadExecutor { task -> Thread(task, "LocalVoiceDecoder").apply { isDaemon = true } },
        retirement = VoiceRecognitionRetirement.process,
        interruptionMonitor = VoiceInterruptionMonitor(context.applicationContext, ownsCommunicationRoute = ownsCommunicationRoute)
    ) {
        observeMemoryPressure(context.applicationContext)
    }

    constructor(context: Context, modelStore: RecognitionModelStore, observeExecution: (Map<String, String>) -> Unit = {}, ownsCommunicationRoute: () -> Boolean = { false }, decoderFactory: () -> LocalSpeechDecoder) : this(
        modelsReady = modelStore::acquireUse,
        modelDirectory = modelStore::modelDirectory,
        releaseModel = modelStore::releaseUse,
        hasPermission = { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
        post = { action -> main.post { action() } },
        schedule = { delay, action ->
            val task = Runnable { action() }
            main.postDelayed(task, delay)
            val cancel: () -> Unit = { main.removeCallbacks(task) }
            cancel
        },
        decoderFactory = decoderFactory,
        captureFactory = { AndroidVoiceCapture(context.applicationContext, ownsCommunicationRoute = ownsCommunicationRoute) },
        worker = Executors.newSingleThreadExecutor { task -> Thread(task, "LocalVoiceDecoder").apply { isDaemon = true } },
        supportsLanguage = modelStore.model::supportsLanguage,
        supportsAutomaticLanguages = modelStore.model::supportsAutomaticLanguages,
        modelName = modelStore.model.title,
        observeExecution = observeExecution,
        retirement = VoiceRecognitionRetirement.process,
        interruptionMonitor = VoiceInterruptionMonitor(context.applicationContext, ownsCommunicationRoute = ownsCommunicationRoute)
    ) {
        observeMemoryPressure(context.applicationContext)
    }

    @Volatile private var closed = false

    @Volatile private var active: CaptureRun? = null
    private var retainedDecoder: LocalSpeechDecoder? = null
    private var retainedStyle: VoiceListeningStyle? = null

    @Volatile private var retirementFailure: Throwable? = null

    @Volatile private var quarantinedCapture: LocalVoiceCapture? = null
    private val modelEpoch = AtomicLong()
    private val prewarmQueued = AtomicBoolean()
    private val pendingCaptureReleases = AtomicInteger()
    val retirementUnconfirmed: Boolean get() = retirementFailure != null || quarantinedCapture != null || interruptionMonitor?.retirementUnconfirmed == true
    val isRetired: Boolean get() = closed && worker.isTerminated && !retirementUnconfirmed && retainedDecoder == null && interruptionMonitor?.isRetired != false
    fun awaitClosed(timeoutMs: Long): Boolean {
        if (!closed) return false
        val started = System.nanoTime()
        val budget = TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0))
        if (!worker.awaitTermination(budget, TimeUnit.NANOSECONDS)) return false
        val remaining = TimeUnit.NANOSECONDS.toMillis((budget - (System.nanoTime() - started)).coerceAtLeast(0))
        return interruptionMonitor?.awaitClosed(remaining) != false && isRetired
    }
    private var memoryContext: Context? = null
    private var memoryCallbacks: ComponentCallbacks2? = null
    private val unavailableInterruption = MutableStateFlow(VoiceInterruptionStatus.UNAVAILABLE)
    private val pendingPreRoll = AtomicReference<List<VoicePreRoll>>(emptyList())
    override val interruptionState: StateFlow<VoiceInterruptionStatus>
        get() = interruptionMonitor?.state ?: unavailableInterruption

    @Volatile override var listeningStyle: VoiceListeningStyle = VoiceListeningStyle.NATURAL
        set(value) {
            if (field == value) return
            field = value
            releaseWarmModel()
        }

    @Volatile override var translationSensitivity: Boolean = false

    @Volatile override var captureBatchMs: Int = 40
        set(value) {
            require(value in setOf(20, 40, 80, 100))
            field = value
        }
    private var diagnosticProbe: VoiceDiagnosticTrace.Probe? = null
    override fun bindDiagnostics(probe: VoiceDiagnosticTrace.Probe?) {
        diagnosticProbe = probe
    }
    override var languageTag: String = Locale.getDefault().toLanguageTag()
        set(value) {
            if (field != value) {
                stop()
                releaseWarmModel()
            }
            field = value
        }

    @Volatile override var automaticLanguages: List<String> = emptyList()
        set(value) {
            val next = value.toList()
            if (field == next) return
            stop()
            releaseWarmModel()
            field = next
        }

    private fun supportsCaptureLanguages(tag: String, automatic: List<String>): Boolean =
        if (automatic.isEmpty()) supportsLanguage(tag) else supportsAutomaticLanguages(automatic)

    @Volatile private var vocabulary: List<String> = emptyList()
    override fun configureVocabulary(words: List<String>) {
        val cleaned = words.map(String::trim).filter { it.isNotEmpty() && it.length <= 100 && it.none(Char::isISOControl) }.distinct().take(128)
        if (cleaned == vocabulary) return
        stop()
        vocabulary = cleaned
        releaseWarmModel()
    }

    private data class RecognitionFailure(val code: String, val message: String, val cause: Throwable? = null) {
        val priority: Int get() = when (code) {
            "NO_SPEECH" -> 0
            "MICROPHONE_RELEASE_UNCONFIRMED" -> 3
            "MICROPHONE_PERMISSION_CHANGED", "NATIVE_RUNTIME_LINKAGE", "NATIVE_MEMORY_PRESSURE" -> 2
            else -> 1
        }
    }

    private data class CapturedAudio(val samples: FloatArray, val capturedNanos: Long, val recycle: (FloatArray) -> Unit)
    private class CaptureRun(
        val listener: VoiceAudio.Listener,
        val diagnostics: VoiceDiagnosticTrace.Probe?,
        val feedback: (() -> Boolean)?,
        val style: VoiceListeningStyle,
        val batchMs: Int,
        val translationSensitivity: Boolean,
        val modelEpoch: Long,
        val preRoll: List<VoicePreRoll>,
        val languageTag: String,
        val vocabulary: List<String>,
        val automaticLanguages: List<String>,
        val lease: String
    ) {
        val translationGain = if (translationSensitivity) TranslationSpeechGain() else null
        val startedNanos = System.nanoTime()
        val cancelled = AtomicBoolean()
        val ending = AtomicBoolean()
        val speechDetected = AtomicBoolean()
        val silenceDeadlineReached = AtomicBoolean()
        val partialDetected = AtomicBoolean()
        val acceptedChunks = AtomicInteger()
        val capturedChunks = AtomicInteger()
        val captureAttempts = AtomicInteger()
        val failure = AtomicReference<RecognitionFailure?>()
        val pendingCaptureRecovery = AtomicReference<LocalVoiceCaptureException?>()
        val decoderFailureObserved = AtomicBoolean()

        // A cold model can initialize while the already requested microphone captures
        // the beginning of the turn. Never drop its first words or grow without bound.
        val audio = ArrayBlockingQueue<CapturedAudio>(STARTUP_AUDIO_MILLIS / batchMs)
        val steadyAudioCapacity = STEADY_AUDIO_MILLIS / batchMs
        val audioCapacity = AtomicInteger(STARTUP_AUDIO_MILLIS / batchMs)
        val decoderReady = AtomicBoolean()
        val captureReadyAttempt = AtomicInteger()
        val silenceDeadlineAttempt = AtomicInteger()
        val audioOrEnd = Semaphore(0)
        val captureEnding = CountDownLatch(1)
        val finalQueued = AtomicBoolean()
        val captureReleaseUnconfirmed = AtomicBoolean()

        @Volatile var lastAcceptedAudioNanos = 0L

        @Volatile var capture: LocalVoiceCapture? = null

        @Volatile var captureThread: Thread? = null

        @Volatile var decoder: LocalSpeechDecoder? = null

        @Volatile var cancelSilenceDeadline: (() -> Unit)? = null

        @Volatile var cancelTurnDeadline: (() -> Unit)? = null

        @Volatile var transcript = ""

        @Volatile var timedTranscript: VoiceRecognitionTranscript? = null
        var revisions: VoiceRecognitionRevisions? = null

        fun offerAudio(chunk: CapturedAudio): Boolean {
            if (audio.size >= audioCapacity.get() || !audio.offer(chunk)) return false
            audioOrEnd.release()
            return true
        }

        fun decodingStarted() {
            decoderReady.set(true)
            // Allow the initial backlog to drain, then restore the normal four-second
            // limit. A warm decoder receives only that normal budget from the start.
            audioCapacity.set((audio.size + steadyAudioCapacity).coerceAtMost(STARTUP_AUDIO_MILLIS / batchMs))
        }

        fun shrinkAudioCapacity() {
            if (audio.size < steadyAudioCapacity) audioCapacity.set(steadyAudioCapacity)
        }
    }

    private fun recordFailure(run: CaptureRun, code: String, message: String, cause: Throwable? = null) {
        val failure = RecognitionFailure(code, message, cause)
        // A silence deadline can race an in-flight native/capture call. Preserve the
        // actual failure atomically so a late fatal error cannot become an automatic retry.
        run.failure.updateAndGet { previous ->
            if (previous == null || failure.priority > previous.priority) failure else previous
        }
    }

    override fun listen(listener: VoiceAudio.Listener) =
        listenWithFeedback(listener, if (manualFeedback.getAndSet(false)) onManualCaptureReady else null)

    override fun listenWithFeedback(listener: VoiceAudio.Listener, feedback: (() -> Boolean)?) {
        if (closed) return
        if (retirementUnconfirmed || retirement.blocked) {
            listener.failure("Local speech could not confirm that its previous microphone or native model was released. Restart the app before changing or removing this model.", "VOICE_RECOGNIZER_RETIREMENT_UNCONFIRMED", recoveryAction = VoiceRecoveryAction.LOCAL_MODEL)
            return
        }
        val diagnostics = diagnosticProbe
        diagnostics?.captureRequested()
        diagnostics?.engine(VoiceDiagnosticTrace.Engine.LOCAL)
        val automatic = automaticLanguages
        if (!supportsCaptureLanguages(languageTag, automatic)) {
            listener.failure(
                if (automatic.isEmpty()) {
                    "$modelName does not support the selected recognition language. Choose a compatible model or language in Voice settings."
                } else {
                    "$modelName cannot automatically recognize both translation languages. Choose Nemotron or select the language being spoken."
                },
                "VOICE_RECOGNIZER_LANGUAGE_UNAVAILABLE",
                recoveryAction = VoiceRecoveryAction.LOCAL_MODEL
            )
            return
        }
        val permitted = hasPermission()
        diagnostics?.permission(permitted)
        if (!permitted) {
            listener.failure("Microphone permission is needed for voice chat.", "VOICE_MICROPHONE_PERMISSION_REQUIRED", recoveryAction = VoiceRecoveryAction.MICROPHONE_PERMISSION)
            return
        }
        if (active != null) return
        val preRoll = pendingPreRoll.getAndSet(emptyList()).takeIf { samples ->
            samples.lastOrNull()?.let { elapsedMillis(it.capturedNanos) < 2000 } == true
        }.orEmpty()
        val run = CaptureRun(listener, diagnostics, feedback, listeningStyle, captureBatchMs, translationSensitivity, modelEpoch.get(), preRoll, languageTag, vocabulary, automatic, leaseId())
        val microphoneAdmission = VoiceMicrophoneLease.acquireObserved(
            run.lease,
            VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION,
            run.modelEpoch,
            VoiceMicrophoneLease.CaptureIdentity(sessionGeneration = run.diagnostics?.generation, modelEpoch = run.modelEpoch, captureAttempt = 0)
        )
        if (!microphoneAdmission.acquired) {
            listener.failure(
                "Another voice capture still owns the microphone. Stop it or wait for it to finish releasing, then try again.",
                "VOICE_MICROPHONE_BUSY",
                retryMillis = 500,
                retryable = true,
                cause = LocalVoiceCaptureException("Microphone ownership is already held", "MICROPHONE_LEASE_HELD", "capture_lease", retryable = true, microphoneObservation = microphoneAdmission.blocker)
            )
            return
        }
        pendingCaptureReleases.incrementAndGet()
        active = run
        observeExecution(emptyMap())
        engineEvent(run, "queued")
        try {
            worker.execute { recognize(run) }
        } catch (failure: java.util.concurrent.RejectedExecutionException) {
            active = null
            VoiceMicrophoneLease.release(run.lease)
            pendingCaptureReleases.decrementAndGet()
            listener.failure("Local speech has closed. Reopen Voice to continue.", "VOICE_RECOGNIZER_UNAVAILABLE", cause = failure)
        }
    }

    private fun deliver(run: CaptureRun, action: () -> Unit) = post {
        if (!closed && active === run && !run.cancelled.get()) action()
    }

    private fun requestEnd(run: CaptureRun) {
        if (run.ending.compareAndSet(false, true)) {
            VoiceMicrophoneLease.requestRelease(run.lease)
            run.captureEnding.countDown()
            run.audioOrEnd.release()
            run.capture?.stop()
            deliver(run) { run.listener.ending() }
        }
    }

    private fun recognize(run: CaptureRun) {
        engineEvent(run, "native_gate_wait")
        val started = System.nanoTime()
        VoiceNativeEngineGate.exclusive {
            run.diagnostics?.preparation("GATE_WAIT", elapsedMillis(started))
            recognizeExclusive(run)
        }
    }

    private fun recognizeExclusive(run: CaptureRun) {
        var decoder: LocalSpeechDecoder? = null
        var missingModel = false
        var modelAcquired = false
        try {
            if (run.cancelled.get() || run.ending.get()) return
            if (retirementUnconfirmed || retirement.blocked) {
                throw VoiceRecognitionRuntimeException(
                    "ASR_RETIREMENT_UNCONFIRMED",
                    "Local speech could not confirm that its previous microphone or native model was released. Restart the app before changing or removing this model."
                )
            }
            val verificationStarted = System.nanoTime()
            val ready = modelsReady()
            run.diagnostics?.preparation("VERIFICATION", elapsedMillis(verificationStarted))
            if (!ready) {
                releaseRetainedDecoder()
                missingModel = true
                return
            }
            modelAcquired = true
            if (run.cancelled.get() || run.ending.get()) return
            engineEvent(run, "native_gate_acquired")
            if (retainedStyle != run.style) releaseRetainedDecoder()
            val warm = retainedDecoder != null
            decoder = retainedDecoder ?: decoderFactory()
            run.decoder = decoder
            // A retained decoder already owns an installation lease; this acquisition
            // validates the unchanged generation and is released after this turn.
            if (!warm) engineEvent(run, "decoder_create")
            decoder.configure(run.style)
            decoder.configureAutomaticLanguages(run.automaticLanguages)
            decoder.configureRecognition(run.languageTag, run.vocabulary)
            // Asset admission and native ownership are already confirmed. Capture need
            // not wait for the cold decoder to construct its model/stream.
            val recording = Thread({ record(run) }, "LocalVoiceCapture").apply { isDaemon = true }
            run.captureThread = recording
            recording.start()
            engineEvent(run, "model_load_start", mapOf("warm" to warm))
            val loadStarted = System.nanoTime()
            run.diagnostics?.warmupStarted()
            decoder.start(modelDirectory()) captureEvent@{ supplied ->
                val event = admitEvent(run, supplied) ?: return@captureEvent
                if (!run.cancelled.get()) {
                    when (event) {
                        LocalSpeechEvent.Speech -> {
                            if (run.speechDetected.compareAndSet(false, true)) engineEvent(run, "speech_detected")
                            run.cancelSilenceDeadline?.invoke()
                        }
                        is LocalSpeechEvent.Partial -> {
                            run.timedTranscript = event.transcript?.takeIf { it.text == event.text }?.trimmed()
                            run.transcript = run.timedTranscript?.text ?: event.text.take(8000)
                            if (run.partialDetected.compareAndSet(false, true)) engineEvent(run, "first_partial")
                            val observed = run.timedTranscript
                            deliver(run) {
                                if (observed == null) run.listener.partial(event.text.take(8000)) else run.listener.partialTranscript(observed)
                            }
                        }
                        is LocalSpeechEvent.Final -> {
                            val finalized = event.text.take(8000)
                            // Some native decoders emit a blank final flush after useful partials.
                            // Preserve the last recognized text rather than converting speech into VOICE_NO_SPEECH.
                            if (finalized.isNotBlank()) {
                                run.timedTranscript = event.transcript?.takeIf { it.text == event.text }?.trimmed()
                                run.transcript = run.timedTranscript?.text ?: finalized
                            }
                            engineEvent(
                                run,
                                "final_transcript",
                                mapOf(
                                    "finalTranscriptChars" to finalized.length,
                                    "retainedTranscriptChars" to run.transcript.length,
                                    "emptyFinalPreservedPartial" to (finalized.isBlank() && run.transcript.isNotBlank())
                                )
                            )
                            requestEnd(run)
                        }
                        is LocalSpeechEvent.SpeechEnd -> {
                            val queueAge = if (run.lastAcceptedAudioNanos > 0) elapsedMillis(run.lastAcceptedAudioNanos) else 0
                            run.diagnostics?.acousticSpeechEnded(event.elapsedAgoMs + queueAge)
                        }
                        is LocalSpeechEvent.Failure -> {
                            run.decoderFailureObserved.set(true)
                            recordFailure(run, event.code, "Local speech stopped unexpectedly. Your captured text is retained; tap to try again.")
                            engineEvent(run, "decoder_callback_failure")
                            requestEnd(run)
                        }
                    }
                }
            }
            engineEvent(run, "model_load_complete")
            run.diagnostics?.preparation("MODEL_LOAD", elapsedMillis(loadStarted))
            run.diagnostics?.engineReady(warm = warm)
            if (run.cancelled.get()) return
            run.decodingStarted()
            armSilenceDeadline(run)
            for (chunk in run.preRoll) {
                if (run.cancelled.get() || run.failure.get()?.code?.let { it != "MICROPHONE_CAPTURE_SILENCED" } == true) break
                acceptAudio(run, decoder, CapturedAudio(chunk.samples, chunk.capturedNanos) {})
            }
            while (!run.cancelled.get() && run.failure.get() == null && (!run.ending.get() || run.audio.isNotEmpty())) {
                run.audioOrEnd.acquire()
                if (run.cancelled.get() || run.failure.get() != null) break
                val chunk = run.audio.poll() ?: continue
                acceptAudio(run, decoder, chunk)
            }
            requestEnd(run)
            // stop is capture-only. It never calls native stop/free from this thread's callers.
            joinCapture(run)
            // Creating a replacement recorder does not prove that Android restored
            // microphone input. Done speaking may arrive during its route handoff,
            // before the next read reports silencing. Keep the actual capture cause
            // until a replacement has delivered PCM instead of finalizing no input.
            if (!run.cancelled.get()) {
                run.pendingCaptureRecovery.get()?.let { failure ->
                    recordFailure(run, failure.code, requireNotNull(failure.message), failure)
                }
            }
            val interruptedInput = run.failure.get()?.code == "MICROPHONE_CAPTURE_SILENCED" &&
                (run.acceptedChunks.get() > 0 || run.audio.isNotEmpty())
            if (!run.cancelled.get() && (run.failure.get() == null || interruptedInput)) {
                // Done speaking can race a partially filled recorder batch. Capture
                // flushes that last batch before closing, so consume it before finalize.
                while (true) {
                    val remainder = run.audio.poll() ?: break
                    acceptAudio(run, decoder, remainder)
                }
                engineEvent(run, "decoder_finish_start")
                decoder.finish()
                observeExecution(decoder.executionEvidence().toMap())
                engineEvent(run, "decoder_finish_complete")
                if (run.silenceDeadlineReached.get() && run.transcript.isBlank() && run.failure.get() == null) {
                    recordFailure(run, "NO_SPEECH", "No speech was detected. Tap the microphone and try again.")
                }
                // Only finalized text may start the AI request. Microphone ownership
                // ends first; native stream cleanup remains serialized behind this gate.
                if (run.transcript.isNotBlank() && run.failure.get() == null) {
                    VoiceMicrophoneLease.release(run.lease)
                    run.finalQueued.set(true)
                    deliver(run) {
                        active = null
                        deliverFinal(run)
                    }
                }
            }
        } catch (failure: SecurityException) {
            recordFailure(run, "MICROPHONE_PERMISSION_CHANGED", "Microphone permission changed. Allow microphone access in Android settings and try again.", failure)
        } catch (failure: LinkageError) {
            run.decoderFailureObserved.set(true)
            recordFailure(run, "NATIVE_RUNTIME_LINKAGE", "The local speech runtime could not load on this device. Select the Android speech service or update the app.", failure)
        } catch (failure: OutOfMemoryError) {
            run.decoderFailureObserved.set(true)
            recordFailure(run, "NATIVE_MEMORY_PRESSURE", "Local speech could not load because memory is low. Close other heavy apps or select the Android speech service.", failure)
        } catch (failure: Exception) {
            // A prior capture failure can win the user-facing failure priority.
            // That must never hide a later decoder fault from the reuse policy.
            run.decoderFailureObserved.set(true)
            recordFailure(
                run,
                when (failure) {
                    is LocalVoiceCaptureException -> "MICROPHONE_CAPTURE_FAILED"
                    is VoiceRecognitionRuntimeException -> failure.code
                    else -> "LOCAL_DECODER_FAILED"
                },
                failure.message?.takeIf { failure is LocalVoiceCaptureException || failure is VoiceRecognitionRuntimeException } ?: "Local speech stopped unexpectedly. Your captured text is retained; tap to try again.",
                failure
            )
        } catch (failure: Throwable) {
            run.decoderFailureObserved.set(true)
            throw failure
        } finally {
            run.decoder = null
            run.ending.set(true)
            run.captureEnding.countDown()
            run.capture?.stop()
            joinCapture(run)
            run.cancelSilenceDeadline?.invoke()
            run.cancelTurnDeadline?.invoke()
            // Model reuse never overlaps native inference or stream release.
            val captureOnlyFailure = run.failure.get()?.let {
                it.cause is LocalVoiceCaptureException && it.code in setOf("MICROPHONE_CAPTURE_SILENCED", "MICROPHONE_DEAD_OBJECT", "MICROPHONE_START_FAILED", "MICROPHONE_NOT_RECORDING")
            } == true
            val keepWarm = decoder?.supportsReuse == true &&
                !closed &&
                !run.decoderFailureObserved.get() &&
                (run.failure.get() == null || captureOnlyFailure && run.decoderReady.get() && !run.captureReleaseUnconfirmed.get()) &&
                run.modelEpoch == modelEpoch.get()
            try {
                if (decoder != null && keepWarm) {
                    decoder.releaseStream()
                    if (retainedDecoder == null) {
                        retainedDecoder = decoder
                        retainedStyle = run.style
                        modelAcquired = false // transfer this installation lease to the resident model
                    }
                    engineEvent(run, "model_retained")
                } else if (decoder != null) {
                    engineEvent(run, "decoder_close_start")
                    if (retainedDecoder === decoder) releaseRetainedDecoder() else decoder.close()
                    engineEvent(run, "decoder_close_complete")
                }
            } catch (failure: Throwable) {
                recordFailure(run, "DECODER_CLOSE_FAILED", "Local speech could not finish releasing its model. Reopen Voice or select the Android speech service.", failure)
                retirementFailure = failure
                retirement.block()
                if (retainedDecoder !== decoder && modelAcquired) {
                    retainedDecoder = decoder
                    retainedStyle = run.style
                    modelAcquired = false // Native retirement is unconfirmed; keep its installation pinned.
                }
            }
            if (modelAcquired) releaseModel()
            if (run.failure.get() != null) engineEvent(run, "failure")
            if (decoder != null) engineEvent(run, if (keepWarm) "stream_released" else "released")
            while (true) {
                val queued = run.audio.poll() ?: break
                queued.recycle(queued.samples)
            }
            if (!run.captureReleaseUnconfirmed.get()) VoiceMicrophoneLease.release(run.lease)
            pendingCaptureReleases.decrementAndGet()
            if (!run.finalQueued.get()) {
                deliver(run) {
                    active = null
                    when {
                        missingModel -> run.listener.failure("Install $modelName in Voice settings to use this offline recognizer.", "VOICE_MODEL_REQUIRED", recoveryAction = VoiceRecoveryAction.LOCAL_MODEL)
                        run.failure.get() != null -> {
                            if (run.failure.get()?.code == "MICROPHONE_CAPTURE_SILENCED" && run.transcript.isNotBlank()) {
                                run.listener.partial(run.transcript)
                            }
                            deliverFailure(run)
                        }
                        run.transcript.isBlank() -> run.listener.failure("No speech was detected. Tap the microphone and try again.", "VOICE_NO_SPEECH", retryMillis = 500, retryable = true)
                        else -> deliverFinal(run)
                    }
                }
            }
        }
    }

    /** Admission precedes retained-text mutation; rejected callbacks cannot become a later final. */
    private fun admitEvent(run: CaptureRun, event: LocalSpeechEvent): LocalSpeechEvent? {
        val supplied = when (event) {
            is LocalSpeechEvent.Partial -> event.transcript
            is LocalSpeechEvent.Final -> event.transcript
            else -> return event
        } ?: return event
        if (event is LocalSpeechEvent.Partial && supplied.isFinal) return null
        val text = when (event) {
            is LocalSpeechEvent.Partial -> event.text
            is LocalSpeechEvent.Final -> event.text
            else -> return event
        }
        val ledger = run.revisions ?: VoiceRecognitionRevisions(supplied.streamId).also { run.revisions = it }
        val admitted = ledger.accept(supplied.withText(text.take(8000)).trimmed()) ?: return null
        return when (event) {
            is LocalSpeechEvent.Partial -> event.copy(text = admitted.text, transcript = admitted)
            is LocalSpeechEvent.Final -> event.copy(text = admitted.text, transcript = admitted)
            else -> event
        }
    }

    private fun deliverFinal(run: CaptureRun) {
        val timed = run.timedTranscript?.takeIf { it.text == run.transcript }
        if (timed == null) run.listener.final(run.transcript) else run.listener.finalTranscript(timed.copy(isFinal = true, revision = timed.revision + 1))
    }

    private fun acceptAudio(run: CaptureRun, decoder: LocalSpeechDecoder, chunk: CapturedAudio) {
        run.lastAcceptedAudioNanos = chunk.capturedNanos
        run.diagnostics?.captureQueue(elapsedMillis(chunk.capturedNanos))
        try {
            decoder.accept(run.translationGain?.process(chunk.samples) ?: chunk.samples)
            observeExecution(decoder.executionEvidence().toMap())
            run.acceptedChunks.incrementAndGet()
        } finally {
            chunk.recycle(chunk.samples)
            run.shrinkAudioCapacity()
        }
    }

    private fun deliverFailure(run: CaptureRun) {
        val failure = requireNotNull(run.failure.get())
        val failureCode = failure.code
        val captureFailure = failure.cause as? LocalVoiceCaptureException
        // A focus handoff can settle after playback stops. Retry at the session's
        // bounded backoff, never by immediately recreating the same denied request.
        val retryInput = failureCode == "MICROPHONE_FOCUS_DENIED" &&
            run.pendingCaptureRecovery.get() == null &&
            captureFailure?.retryable == true &&
            captureFailure.capturedSamples == 0L &&
            run.capturedChunks.get() == 0
        val repair = when (failureCode) {
            "MICROPHONE_PERMISSION_CHANGED" -> VoiceRecoveryAction.MICROPHONE_PERMISSION
            "NATIVE_RUNTIME_LINKAGE", "NATIVE_MEMORY_PRESSURE" -> VoiceRecoveryAction.LOCAL_MODEL
            else -> if (failure.cause is VoiceRecognitionRuntimeException) VoiceRecoveryAction.LOCAL_MODEL else null
        }
        val code = when (failureCode) {
            "MICROPHONE_PERMISSION_CHANGED" -> "VOICE_MICROPHONE_PERMISSION_REQUIRED"
            "MICROPHONE_RELEASE_UNCONFIRMED" -> "VOICE_MICROPHONE_RELEASE_UNCONFIRMED"
            "NATIVE_RUNTIME_LINKAGE" -> "VOICE_RECOGNIZER_UNAVAILABLE"
            "NATIVE_MEMORY_PRESSURE" -> "VOICE_RECOGNIZER_MEMORY_PRESSURE"
            "NO_SPEECH" -> "VOICE_NO_SPEECH"
            "AUDIO_QUEUE_OVERFLOW" -> "VOICE_AUDIO_QUEUE_OVERFLOW"
            "MICROPHONE_CAPTURE_SILENCED" -> if (captureFailure?.systemMicrophoneMuted == true) "VOICE_MICROPHONE_SYSTEM_MUTED" else "VOICE_MICROPHONE_POLICY_SILENCED"
            else -> if (failure.cause is LocalVoiceCaptureException) "VOICE_${failure.code}" else "VOICE_RECOGNIZER_FAILED"
        }
        run.listener.failure(
            failure.message,
            code,
            retryMillis = if (retryInput) {
                1_000
            } else if (failureCode == "NO_SPEECH") {
                500
            } else {
                0
            },
            retryable = retryInput || failureCode == "NO_SPEECH",
            recoveryAction = repair,
            cause = failure.cause
        )
    }

    private fun engineEvent(run: CaptureRun, stage: String, extra: Map<String, Any?> = emptyMap()) {
        val durationMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - run.startedNanos)
        val failure = run.failure.get()
        val fields = mapOf(
            "stage" to stage, "nativeOperationId" to run.lease, "engineId" to run.lease, "recognitionModel" to modelName,
            "incidentId" to run.lease, "durationMs" to durationMillis, "cancelled" to run.cancelled.get(),
            "ending" to run.ending.get(), "acceptedChunks" to run.acceptedChunks.get(),
            "capturedChunks" to run.capturedChunks.get(), "captureAttempts" to run.captureAttempts.get(),
            "decoderFailureObserved" to run.decoderFailureObserved.get(),
            "silenceDeadlineReached" to run.silenceDeadlineReached.get(),
            "queuedChunks" to run.audio.size, "transcriptChars" to run.transcript.length,
            "captureRecoveryCode" to run.pendingCaptureRecovery.get()?.code,
            "failureCode" to (failure?.code ?: "none"), "permissionGranted" to hasPermission()
        ) + (failure?.cause as? LocalVoiceCaptureException)?.diagnosticFields().orEmpty() + extra
        if (stage in nativeBoundaryStages) {
            // Persist before entering the native call; a SIGABRT cannot drain the async queue.
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.checkpoint(
                "VoiceEngine",
                dev.chungjungsoo.gptmobile.data.diagnostics.structuredDiagnosticEventMessage("recognition_$stage", fields)
            )
        } else {
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordEvent("VoiceEngine", "recognition_$stage", fields)
        }
    }

    private fun record(run: CaptureRun) {
        while (!run.cancelled.get() && !run.ending.get()) {
            var capture: LocalVoiceCapture? = null
            try {
                val permitted = hasPermission()
                run.diagnostics?.permission(permitted)
                if (!permitted) throw SecurityException("Microphone permission was revoked before capture started.")
                VoiceMicrophoneLease.captureAttempt(run.lease, run.captureAttempts.incrementAndGet().toLong())
                run.diagnostics?.captureAttempt()
                capture = captureFactory()
                capture.bindDiagnostics(run.diagnostics)
                capture.configure(run.batchMs)
                run.capture = capture
                captureAudio(run, capture)
                return
            } catch (caught: LocalVoiceCaptureException) {
                val failure = caught.withMicrophoneObservation(VoiceMicrophoneLease.observeOwned(run.lease))
                if (!run.cancelled.get() &&
                    !run.ending.get() &&
                    mayRecreateVoiceCapture(failure, run.captureAttempts.get(), run.capturedChunks.get())
                ) {
                    run.pendingCaptureRecovery.set(failure)
                    engineEvent(run, "capture_recreate", failure.diagnosticFields())
                    // The finally block confirms physical retirement before another attempt.
                    // Input-policy silencing is never eligible: its same-recorder grace is spent.
                    continue
                }
                if (!run.cancelled.get() && !run.ending.get()) {
                    recordFailure(run, failure.code, requireNotNull(failure.message), failure)
                    requestEnd(run)
                }
                return
            } catch (failure: SecurityException) {
                run.diagnostics?.permission(hasPermission())
                recordFailure(run, "MICROPHONE_PERMISSION_CHANGED", "Microphone permission changed. Allow microphone access and try again.", failure)
                requestEnd(run)
                return
            } catch (failure: OutOfMemoryError) {
                recordFailure(run, "NATIVE_MEMORY_PRESSURE", "Local speech could not record because memory is low. Close other heavy apps or select the Android speech service.", failure)
                requestEnd(run)
                return
            } catch (failure: Exception) {
                if (!run.cancelled.get() && !run.ending.get()) {
                    recordFailure(run, "MICROPHONE_READ_FAILED", "The microphone could not record audio. Check your audio route and try again.", failure)
                    requestEnd(run)
                }
                return
            } finally {
                run.cancelSilenceDeadline?.invoke()
                run.cancelTurnDeadline?.invoke()
                try {
                    if (run.ending.get() && !run.cancelled.get() && (run.failure.get() == null || run.failure.get()?.code == "MICROPHONE_CAPTURE_SILENCED")) {
                        val remainder = capture?.drainPending() ?: FloatArray(0)
                        if (remainder.isNotEmpty()) {
                            run.pendingCaptureRecovery.set(null)
                            if (!run.offerAudio(CapturedAudio(remainder, System.nanoTime()) {})) {
                                recordFailure(run, "AUDIO_QUEUE_OVERFLOW", "Local speech could not keep up with the microphone. Your captured text is retained; close other heavy apps and try again.")
                            }
                        }
                    }
                } catch (failure: Throwable) {
                    recordFailure(run, "MICROPHONE_DRAIN_FAILED", "Local speech could not finish capturing the last audio. Your captured text is retained; tap to try again.", failure)
                } finally {
                    if (closeCapture(run, capture) && run.capture === capture) run.capture = null
                }
            }
        }
    }

    private fun closeCapture(run: CaptureRun, recorder: LocalVoiceCapture?): Boolean {
        if (recorder == null) return true
        return try {
            recorder.close()
            true
        } catch (failure: Throwable) {
            // A stop request is not evidence that AudioRecord released the microphone.
            // Preserve the recorder, lease and retirement barrier after failed destruction.
            quarantinedCapture = recorder
            retirementFailure = failure
            retirement.block()
            run.captureReleaseUnconfirmed.set(true)
            VoiceMicrophoneLease.releaseUnconfirmed(run.lease)
            recordFailure(run, "MICROPHONE_RELEASE_UNCONFIRMED", "Local speech could not confirm microphone release. Restart the app before trying voice again.", failure)
            run.ending.set(true)
            run.captureEnding.countDown()
            run.audioOrEnd.release()
            engineEvent(run, "capture_release_unconfirmed")
            false
        }
    }

    @Volatile var onManualCaptureReady: (() -> Boolean)? = null
    private val manualFeedback = java.util.concurrent.atomic.AtomicBoolean()

    fun armManualCaptureFeedback() {
        manualFeedback.set(true)
    }

    fun clearManualCaptureFeedback() {
        manualFeedback.set(false)
    }

    private fun captureAudio(run: CaptureRun, capture: LocalVoiceCapture) {
        if (run.cancelled.get() || run.ending.get()) return
        capture.start()
        if (run.cancelled.get() || run.ending.get()) return
        engineEvent(run, "capture_started")
        val attempt = run.captureAttempts.get()
        run.captureReadyAttempt.set(attempt)
        armSilenceDeadline(run)
        run.cancelTurnDeadline = schedule(30_000) {
            if (run.capture === capture && run.captureAttempts.get() == attempt && !run.cancelled.get()) requestEnd(run)
        }
        var captureReady = false
        var cueEnd = 0L
        while (!run.cancelled.get() && !run.ending.get()) {
            val samples = capture.read()
            if (samples.isEmpty()) continue
            val readinessSample = !captureReady
            if (!captureReady) {
                // Recorder state and granted focus do not prove that Android is
                // delivering input. Announce readiness only after admitted PCM.
                captureReady = true
                run.pendingCaptureRecovery.set(null)
                engineEvent(run, "capture_ready")
                run.diagnostics?.microphoneReady()
                val cuePlayed = run.feedback?.invoke() == true
                cueEnd = if (cuePlayed) System.nanoTime() + 150_000_000 else 0
                deliver(run) { run.listener.ready() }
            }
            if (!readinessSample && System.nanoTime() < cueEnd) {
                capture.recycle(samples)
                continue
            }
            run.pendingCaptureRecovery.set(null)
            if (run.capturedChunks.incrementAndGet() == 1) engineEvent(run, "first_pcm")
            if (!run.offerAudio(CapturedAudio(samples, System.nanoTime(), capture::recycle))) {
                capture.recycle(samples)
                recordFailure(run, "AUDIO_QUEUE_OVERFLOW", "Local speech could not keep up with the microphone. Your captured text is retained; close other heavy apps and try again.")
                requestEnd(run)
                break
            }
            val rms = sqrt(samples.sumOf { (it * it).toDouble() } / samples.size).toFloat()
            deliver(run) { run.listener.level((rms * 4).coerceIn(0f, 1f)) }
        }
    }

    /** A cold model cannot classify silence yet; its loading time is not user silence. */
    private fun armSilenceDeadline(run: CaptureRun) {
        if (!run.decoderReady.get() || run.cancelled.get() || run.ending.get()) return
        val capture = run.capture ?: return
        val attempt = run.captureAttempts.get()
        if (run.captureReadyAttempt.get() != attempt || run.silenceDeadlineAttempt.getAndUpdate { maxOf(it, attempt) } >= attempt) return
        run.cancelSilenceDeadline = schedule(12_000) {
            if (run.capture === capture && run.captureAttempts.get() == attempt && !run.cancelled.get() && !run.ending.get() && !run.speechDetected.get() && run.transcript.isBlank()) {
                // A streaming recognizer may return its first words only when its
                // buffered tail is finalized. End capture, drain accepted PCM and
                // flush the healthy decoder before deciding this was silence.
                run.silenceDeadlineReached.set(true)
                engineEvent(run, "silence_deadline", mapOf("finalizationPending" to true))
                requestEnd(run)
            }
        }
    }

    private fun joinCapture(run: CaptureRun) {
        val recording = run.captureThread ?: return
        var interrupted = false
        while (recording.isAlive) {
            try {
                recording.join()
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    override fun stop() {
        val run = active ?: return
        VoiceMicrophoneLease.requestRelease(run.lease)
        run.cancelled.set(true)
        run.captureEnding.countDown()
        run.audioOrEnd.release()
        active = null
        runCatching { run.decoder?.cancel() }
        run.capture?.stop()
        run.cancelSilenceDeadline?.invoke()
        run.cancelTurnDeadline?.invoke()
        // The lease remains held until the worker finishes native cleanup; no overlapping mic starts.
    }

    override fun stopCapture(released: (Boolean) -> Unit) = stopCapture(VoiceCaptureHandoff.TIMEOUT_MILLIS, released)

    override fun stopCapture(timeoutMs: Long, released: (Boolean) -> Unit) {
        stop()
        // stop() is only a cancellation request. Keep the next backend out until
        // the recording thread and native worker have actually returned its lease.
        // A stalled worker produces an explicit failure after eight seconds.
        VoiceCaptureHandoff.awaitRelease(
            timeoutMs,
            state = { true.takeIf { pendingCaptureReleases.get() == 0 } },
            schedule = { delay, check -> schedule(delay, check) },
            released = released
        )
    }

    override fun finishListening() {
        val run = active ?: return
        if (!run.cancelled.get()) requestEnd(run)
    }

    override fun releaseWarmModel(completed: (() -> Unit)?) {
        modelEpoch.incrementAndGet()
        try {
            if (!worker.isShutdown) {
                worker.execute {
                    val released = runCatching { VoiceNativeEngineGate.exclusive { releaseRetainedDecoder() } }.isSuccess
                    if (released && !retirementUnconfirmed && !retirement.blocked) completed?.let { post(it) }
                }
            } else if (worker.isTerminated && !retirementUnconfirmed && retainedDecoder == null && !retirement.blocked) {
                completed?.let { post(it) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // A concurrent close already schedules release before shutting the worker.
        }
    }

    /** Loads a verified model without requesting microphone access or retaining captured audio. */
    override fun prewarm() {
        if (closed || active != null || retirementUnconfirmed || retirement.blocked || !supportsCaptureLanguages(languageTag, automaticLanguages) || !prewarmQueued.compareAndSet(false, true)) return
        val epoch = modelEpoch.get()
        val style = listeningStyle
        val language = languageTag
        val automatic = automaticLanguages
        val words = vocabulary
        try {
            worker.execute {
                try {
                    VoiceNativeEngineGate.exclusive {
                        if (closed || active != null || retirementUnconfirmed || retirement.blocked || epoch != modelEpoch.get() || retainedDecoder != null || !modelsReady()) return@exclusive
                        var prepared: LocalSpeechDecoder? = null
                        var transferred = false
                        try {
                            prepared = decoderFactory()
                            prepared.configure(style)
                            prepared.configureAutomaticLanguages(automatic)
                            prepared.configureRecognition(language, words)
                            prepared.start(modelDirectory()) {}
                            prepared.releaseStream()
                            if (prepared.supportsReuse && !closed && epoch == modelEpoch.get()) {
                                retainedDecoder = prepared
                                retainedStyle = style
                                transferred = true
                            }
                        } finally {
                            if (!transferred) {
                                try {
                                    prepared?.close()
                                    releaseModel()
                                } catch (failure: Throwable) {
                                    retainedDecoder = prepared
                                    retainedStyle = style
                                    retirementFailure = failure
                                    retirement.block()
                                    // The native call may have only partially retired. Do not retry
                                    // destruction or permit its mapped files to be removed.
                                    throw failure
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Listen owns the actionable error; speculative warmup never marks a route qualified.
                } catch (_: LinkageError) {
                    // Unsupported native binaries are reported by the explicitly requested capture.
                } catch (_: OutOfMemoryError) {
                    // No background warmup failure may take down an otherwise usable chat.
                } finally {
                    prewarmQueued.set(false)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            prewarmQueued.set(false)
        }
    }

    override fun startInterruptionMonitoring(outputLevel: () -> Float?, interrupted: () -> Unit) {
        if (closed) return
        interruptionMonitor?.start(outputLevel) { samples ->
            pendingPreRoll.set(samples)
            interrupted()
        }
    }

    override fun stopInterruptionMonitoring() {
        interruptionMonitor?.stop()
    }

    override fun afterInterruptionStopped(released: () -> Unit) {
        if (closed) return
        val monitor = interruptionMonitor
        if (monitor == null) released() else monitor.stop(released)
    }

    override fun stopInterruptionMonitoring(timeoutMs: Long, released: (Boolean) -> Unit) {
        val monitor = interruptionMonitor
        if (monitor == null) released(true) else monitor.stopCapture(timeoutMs, released)
    }

    private fun releaseRetainedDecoder() {
        retirementFailure?.let { throw IllegalStateException("Native model retirement is unconfirmed; restart the app before replacing it.", it) }
        val previous = retainedDecoder ?: return
        try {
            previous.close()
        } catch (failure: Throwable) {
            retirementFailure = failure
            retirement.block()
            throw failure
        }
        retainedDecoder = null
        retainedStyle = null
        releaseModel()
    }

    private fun observeMemoryPressure(context: Context) {
        val callbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() = releaseWarmModel()
            override fun onTrimMemory(level: Int) {
                if (level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) releaseWarmModel()
            }
        }
        memoryContext = context
        memoryCallbacks = callbacks
        context.registerComponentCallbacks(callbacks)
    }

    override fun close() {
        if (closed) return
        closed = true
        interruptionMonitor?.close()
        pendingPreRoll.set(emptyList())
        stop()
        memoryCallbacks?.let { memoryContext?.unregisterComponentCallbacks(it) }
        releaseWarmModel()
        worker.shutdown()
    }

    private fun elapsedMillis(started: Long): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started).coerceAtLeast(0)

    companion object {
        private const val STARTUP_AUDIO_MILLIS = 30_000
        private const val STEADY_AUDIO_MILLIS = 4_000
        private val main by lazy { Handler(Looper.getMainLooper()) }
        private val nativeBoundaryStages = setOf("model_load_start", "decoder_finish_start", "decoder_close_start")
    }
}

internal sealed interface LocalSpeechEvent {
    data object Speech : LocalSpeechEvent
    data class Partial(val text: String, val transcript: VoiceRecognitionTranscript? = null) : LocalSpeechEvent
    data class Final(val text: String, val transcript: VoiceRecognitionTranscript? = null) : LocalSpeechEvent
    data class SpeechEnd(val elapsedAgoMs: Long) : LocalSpeechEvent
    data class Failure(val code: String) : LocalSpeechEvent
}

internal interface LocalSpeechDecoder {
    val supportsReuse: Boolean get() = false
    val runtimeEvidence: String? get() = null
    fun executionEvidence(): Map<String, String> = emptyMap()
    fun configure(style: VoiceListeningStyle) = Unit
    fun configureRecognition(languageTag: String, vocabulary: List<String>) = Unit
    fun configureAutomaticLanguages(languages: List<String>) {
        require(languages.isEmpty()) { "This decoder does not support automatic language recognition." }
    }
    fun releaseStream() = Unit
    fun start(directory: File, events: (LocalSpeechEvent) -> Unit)
    fun accept(samples: FloatArray)
    fun finish()

    /** May request interruption from another thread; destruction still belongs to the worker. */
    fun cancel() = Unit
    fun close()
}

internal interface LocalVoiceCapture {
    fun configure(batchMs: Int) = Unit
    fun recycle(samples: FloatArray) = Unit
    fun drainPending(): FloatArray = FloatArray(0)
    fun bindDiagnostics(probe: VoiceDiagnosticTrace.Probe?) = Unit
    fun start()
    fun read(): FloatArray
    fun stop()
    fun close()
}

/** Capture release is owned by the recording thread; stop only unblocks capture. No PCM is persisted. */
internal class AndroidVoiceCapture(
    private val context: Context,
    private val manager: AudioManager? = context.getSystemService(AudioManager::class.java),
    private val minimumBufferSize: () -> Int = { AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) },
    private val allowPlayback: Boolean = false,
    private val ownsCommunicationRoute: () -> Boolean = { false },
    private val createRecorder: (Int) -> AudioRecord = { bufferSize -> createAudioRecorder(context, bufferSize, allowPlayback) }
) : LocalVoiceCapture {
    private val lock = Any()
    private var diagnosticProbe: VoiceDiagnosticTrace.Probe? = null
    override fun bindDiagnostics(probe: VoiceDiagnosticTrace.Probe?) {
        diagnosticProbe = probe
    }
    private var recorder: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    @Volatile private var focus: AudioFocusRequest? = null
    private var focusResult: Int? = null
    private var buffer = ShortArray(1600)
    private var pool = VoiceCaptureBufferPool(buffer.size)
    override fun configure(batchMs: Int) {
        require(batchMs in setOf(20, 40, 80, 100))
        check(recorder == null)
        buffer = ShortArray(batchMs * 16)
        pool = VoiceCaptureBufferPool(buffer.size)
    }
    override fun recycle(samples: FloatArray) = pool.release(samples)
    private var filled = 0
    private var capturedSamples = 0L
    private var remainingInputRoutePolls = 40
    private var releaseFailure: Throwable? = null

    @Volatile private var stopped = false

    @Volatile private var focusLost = false

    override fun start() = synchronized(lock) {
        if (stopped) return@synchronized
        diagnosticProbe?.captureReadsAvailable()
        // Model loading can outlive the earlier UI permission check.
        val permitted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        diagnosticProbe?.permission(permitted)
        if (!permitted) {
            throw SecurityException("Microphone permission was revoked before capture started.")
        }
        if (!allowPlayback) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener { change ->
                    if (change != AudioManager.AUDIOFOCUS_GAIN && focus != null && !stopped) {
                        focusLost = true
                        stop()
                    }
                }
                .build()
            // Output focus reduces interruptions; Android admits microphone input separately
            // through RECORD_AUDIO, foreground access and the AudioRecord capture policy.
            focus = request
            focusResult = try {
                manager?.requestAudioFocus(request)
            } catch (_: RuntimeException) {
                null
            }
            diagnosticProbe?.focus(
                when (focusResult) {
                    AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> VoiceDiagnosticTrace.Focus.GRANTED
                    null -> VoiceDiagnosticTrace.Focus.ERROR
                    else -> VoiceDiagnosticTrace.Focus.DENIED
                }
            )
            if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                focus = null
                runCatching { manager?.abandonAudioFocusRequest(request) }
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordEvent(
                    "VoiceEngine",
                    "microphone_output_focus_unavailable",
                    mapOf("audioFocusResult" to focusResult)
                )
            }
        }
        if (focusLost) throw focusLostFailure()
        if (stopped) return@synchronized
        val minimum = minimumBufferSize()
        if (minimum <= 0) throw LocalVoiceCaptureException("This microphone route does not support local speech. Select another audio route.", "MICROPHONE_FORMAT_UNSUPPORTED", "capture_configuration", platformCode = minimum)
        val record = try {
            createRecorder(maxOf(minimum, 16_000))
        } catch (failure: SecurityException) {
            diagnosticProbe?.permission(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            throw failure
        }
        recorder = record
        if (stopped) return@synchronized
        if (record.state != AudioRecord.STATE_INITIALIZED) throw captureFailure(record, "MICROPHONE_UNINITIALIZED", "capture_initialization", "The microphone could not initialize. Check your audio route.", retryable = true)
        if (allowPlayback) {
            echoCanceler = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId) else null
            val echo = echoCanceler
            if (echo == null || !echo.hasControl() || echo.setEnabled(true) != 0 || !echo.enabled) {
                throw captureFailure(record, "MICROPHONE_ECHO_UNAVAILABLE", "echo_configuration", "Hands-free interruption needs echo cancellation on this audio route. Tap the microphone to interrupt.")
            }
            noiseSuppressor = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId)?.also { it.setEnabled(true) } else null
        }
        try {
            record.startRecording()
        } catch (failure: SecurityException) {
            diagnosticProbe?.permission(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            throw failure
        } catch (failure: IllegalStateException) {
            throw captureFailure(record, "MICROPHONE_START_FAILED", "capture_start", "The microphone did not start recording. Check microphone access.", retryable = true, cause = failure)
        }
        if (stopped) return@synchronized
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw captureFailure(record, "MICROPHONE_NOT_RECORDING", "capture_start", "The microphone did not start recording. Check microphone access.", retryable = true)
        requireCaptureNotSilenced(record, "capture_start", beforeRead = true)
    }

    override fun read(): FloatArray {
        if (focusLost) throw focusLostFailure()
        if (stopped) return FloatArray(0)
        val record = synchronized(lock) { recorder } ?: return FloatArray(0)
        requireCaptureNotSilenced(record, "capture_read", beforeRead = true)
        if (stopped) return FloatArray(0)
        val count = record.read(buffer, filled, buffer.size - filled, AudioRecord.READ_NON_BLOCKING)
        if (count <= 0) diagnosticProbe?.read(0, 0)
        if (count < 0 && !stopped) {
            val code = when (count) {
                AudioRecord.ERROR_DEAD_OBJECT -> "MICROPHONE_DEAD_OBJECT"
                AudioRecord.ERROR_BAD_VALUE -> "MICROPHONE_BAD_VALUE"
                AudioRecord.ERROR_INVALID_OPERATION -> "MICROPHONE_INVALID_OPERATION"
                else -> "MICROPHONE_READ_FAILED"
            }
            throw captureFailure(record, code, "capture_read", "Microphone capture stopped. Reconnect your audio device and try again.", count, retryable = count == AudioRecord.ERROR_DEAD_OBJECT)
        }
        if (count <= 0) {
            Thread.sleep(10)
            return FloatArray(0)
        }
        // The platform can change input policy during a nonblocking read.
        // If the first route settles, discard that buffer and read again on
        // the same recorder; it is not evidence of valid user speech.
        var accepted = 0
        try {
            if (!requireCaptureNotSilenced(record, "capture_read", beforeRead = true) || stopped) return FloatArray(0)
            accepted = count
        } finally {
            diagnosticProbe?.read(accepted, (filled until filled + accepted).count { buffer[it] != 0.toShort() })
        }
        capturedSamples += count
        filled += count
        if (stopped) return FloatArray(0)
        if (filled < buffer.size) return FloatArray(0)
        filled = 0
        return pool.acquire().also { samples ->
            for (index in buffer.indices) samples[index] = buffer[index] / 32768f
        }
    }

    override fun drainPending(): FloatArray {
        // Called only by the capture thread after its read loop exits.
        val count = filled
        filled = 0
        return FloatArray(count) { index -> buffer[index] / 32768f }
    }

    /** False means this observation was interrupted, even if the route subsequently recovered. */
    private fun requireCaptureNotSilenced(record: AudioRecord, phase: String, beforeRead: Boolean = false): Boolean {
        // A missing configuration is unknown, not evidence of permission or silencing.
        val silenced = record.activeRecordingConfiguration?.isClientSilenced
        if (!stopped && silenced != null) diagnosticProbe?.inputSilenced(silenced)
        if (stopped) return false
        if (silenced != true) return true
        requirePermissionWhileSilenced()
        // Android can briefly silence a newly opened input while it transfers the normal
        // recording route. Share the grace period across fluctuations before the first accepted PCM.
        if (beforeRead &&
            capturedSamples == 0L &&
            maySettleInputRoute()
        ) {
            while (remainingInputRoutePolls > 0) {
                if (stopped) return false
                remainingInputRoutePolls--
                Thread.sleep(25)
                if (stopped) return false
                requirePermissionWhileSilenced()
                // Do not wait through a newly activated call or system mute.
                if (!maySettleInputRoute()) break
                val stillSilenced = record.activeRecordingConfiguration?.isClientSilenced
                if (stopped) return false
                requirePermissionWhileSilenced()
                if (stillSilenced == false) {
                    diagnosticProbe?.inputSilenced(false)
                    return false
                }
            }
        }
        val systemMuted = runCatching { manager?.isMicrophoneMute }.getOrNull()
        diagnosticProbe?.captureSilenced(
            phase.uppercase(java.util.Locale.ROOT),
            systemMuted,
            VoiceDiagnosticTrace.PlaybackAudioMode.observed(runCatching { manager?.mode }.getOrNull())
        )
        val failure = captureFailure(
            record,
            "MICROPHONE_CAPTURE_SILENCED",
            phase,
            "Android is silencing microphone input even though recording started. Check the system microphone access switch, keep Voice in the foreground, finish any active call or other recording, and try again.",
            // Recreating the same input after this bounded wait cannot change
            // Android's capture policy. A later explicit retry starts a new wait.
            retryable = false,
            inputSilenced = true,
            systemMicrophoneMuted = systemMuted
        )
        stop()
        throw failure
    }

    private fun requirePermissionWhileSilenced() {
        // Permission can change after startRecording or while Android settles the
        // input. Preserve the permission-repair path instead of retaining the
        // earlier granted observation and reporting another microphone as busy.
        val permitted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        diagnosticProbe?.permission(permitted)
        if (!permitted) {
            stop()
            throw SecurityException("Microphone permission was revoked while capture was silenced.")
        }
    }

    private fun maySettleInputRoute(): Boolean {
        val audio = manager ?: return false
        if (audio.isMicrophoneMute) return false
        return when (audio.mode) {
            AudioManager.MODE_NORMAL -> true
            // Our selected headset/speaker route also uses communication mode.
            // Only its explicit owner may allow the existing bounded startup wait;
            // an unrelated call must retain the immediate policy-failure behavior.
            AudioManager.MODE_IN_COMMUNICATION -> ownsCommunicationRoute()
            else -> false
        }
    }

    private fun focusLostFailure() = LocalVoiceCaptureException(
        "Voice paused because another app needs audio. Tap to resume when it is available.",
        "MICROPHONE_FOCUS_LOST",
        "audio_focus",
        capturedSamples = capturedSamples,
        audioFocusResult = focusResult
    )

    private fun captureFailure(
        record: AudioRecord,
        code: String,
        phase: String,
        message: String,
        platformCode: Int? = null,
        retryable: Boolean = false,
        cause: Throwable? = null,
        inputSilenced: Boolean? = null,
        systemMicrophoneMuted: Boolean? = null
    ) = LocalVoiceCaptureException(
        message, code, phase, platformCode, record.state, record.recordingState, retryable, cause, capturedSamples, focusResult,
        inputSilenced = inputSilenced, systemMicrophoneMuted = systemMicrophoneMuted
    )

    override fun stop() {
        // Publish cancellation before waiting for a platform call held by start().
        stopped = true
        synchronized(lock) { runCatching { recorder?.stop() } }
    }

    override fun close() = synchronized(lock) {
        // A failed native release is not proof of retirement. Keep the recorder
        // and surface the original failure to the owner; never retry destruction.
        releaseFailure?.let { throw it }
        stop()
        runCatching { echoCanceler?.release() }
        runCatching { noiseSuppressor?.release() }
        echoCanceler = null
        noiseSuppressor = null
        val recorderFailure = runCatching { recorder?.release() }.exceptionOrNull()
        if (recorderFailure == null) recorder = null
        // Give up output focus even when native microphone release failed.
        val focusFailure = runCatching { focus?.let { manager?.abandonAudioFocusRequest(it) } }.exceptionOrNull()
        if (focusFailure == null) focus = null
        val failure = recorderFailure ?: focusFailure
        if (failure != null) {
            if (recorderFailure != null && focusFailure != null && recorderFailure !== focusFailure) {
                recorderFailure.addSuppressed(focusFailure)
            }
            releaseFailure = failure
            throw failure
        }
        Unit
    }
}

internal fun createAudioRecorder(context: Context, bufferSize: Int, echoCancellation: Boolean = false): AudioRecord {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
        throw SecurityException("Microphone permission was revoked before recorder creation.")
    }
    return AudioRecord.Builder()
        .setAudioSource(if (echoCancellation) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION)
        // Voice is an explicit private conversation. VOICE_RECOGNITION is not
        // privacy-sensitive by default, so another private recorder can silence
        // even our foreground capture despite permission and granted output focus.
        // Request the platform's private-input policy for recognition as well as
        // interruption monitoring; permission, mute and call arbitration still apply.
        .setPrivacySensitive(true)
        .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setBufferSizeInBytes(bufferSize)
        .build()
}
