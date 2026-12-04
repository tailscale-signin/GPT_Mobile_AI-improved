package dev.chungjungsoo.gptmobile.data.voice

import com.google.mediapipe.tasks.core.Delegate
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException

/** Playback benchmarks use the same optional installed caption packs as ordinary Pocket. */
internal fun mediaPipeSpeechBenchmarkFactory(
    models: MediaPipeSpeechModelStore,
    captionModels: PocketCaptionModelStore,
    configuration: VoiceSpeechBenchmarkConfiguration,
    backend: VoiceSpeechBackend,
    forcedAlignmentModelStore: PocketForcedAlignmentModelStore? = null,
    forcedAlignmentAdmission: ((Boolean) -> Boolean)? = null
): MediaPipeVoicePhraseEngineFactory = MediaPipeVoicePhraseEngineFactory(
    models,
    checkNotNull(configuration.engine.mediaPipeEngine()),
    backend,
    configuration.speechRate,
    checkNotNull(configuration.engineVoiceId),
    kokoroBucket = configuration.kokoroBucket,
    incrementalInput = configuration.incrementalInput,
    captionModelStore = captionModels,
    forcedAlignmentModelStore = forcedAlignmentModelStore,
    forcedAlignmentAdmission = forcedAlignmentAdmission
)

/** The selected SDK engine owns its model lease; it never opens the native Kokoro pack or lexicon. */
internal class MediaPipeVoicePhraseEngineFactory(
    private val modelStore: MediaPipeSpeechModelStore,
    private val engine: MediaPipeSpeechEngine,
    private val backend: VoiceSpeechBackend,
    private val speakingRate: Float,
    private val voiceId: String = MediaPipeSpeechCatalog.model(engine).defaultVoice,
    val kokoroBucket: MediaPipeKokoroBucket = MediaPipeKokoroBucket.AUTO,
    val incrementalInput: Boolean = true,
    private val onPlaybackDelegate: ((VoiceSpeechBackend) -> Unit)? = null,
    private val onValidatedSynthesis: ((String, VoiceSpeechBackend) -> Unit)? = null,
    private val captionModelStore: PocketCaptionModelStore? = null,
    private val forcedAlignmentModelStore: PocketForcedAlignmentModelStore? = null,
    private val forcedAlignmentAdmission: ((Boolean) -> Boolean)? = null,
    private val portugueseProfile: VoicePortugueseProfile = VoicePortugueseProfile(),
    private val taskFactory: (MediaPipeSpeechTaskConfiguration) -> MediaPipeSpeechTask = ::AndroidMediaPipeSpeechTask
) : VoicePhraseEngineFactory {
    private class UnavailableVoice(message: String) : IOException(message)

    private val model = MediaPipeSpeechCatalog.model(engine)
    private val generation = AtomicLong()
    private val reportedBackend = AtomicReference<VoiceSpeechBackend?>()

    @Volatile var playbackMeasurement: VoiceSpeechPlaybackMeasurement? = null
    private val pendingLock = Any()
    private var pending: MediaPipeSpeechTask? = null
    private val cleanupPending = AtomicBoolean()
    private var unretiredTask: MediaPipeSpeechTask? = null
    private var unretiredCaptionEngine: Any? = null

    init {
        require(speakingRate.isFinite() && speakingRate in .5f..2f)
        require(voiceId.isNotBlank())
        require(
            when (engine) {
                MediaPipeSpeechEngine.KOKORO -> backend in setOf(VoiceSpeechBackend.LITERT_KOKORO_CPU, VoiceSpeechBackend.LITERT_KOKORO_GPU, VoiceSpeechBackend.LITERT_KOKORO_NPU)
                MediaPipeSpeechEngine.KOKORO_GPU -> backend == VoiceSpeechBackend.LITERT_KOKORO_GPU_OPTIMIZED
                MediaPipeSpeechEngine.KOKORO_SM8750 -> backend == VoiceSpeechBackend.LITERT_KOKORO_SM8750
                MediaPipeSpeechEngine.PHONON -> backend == VoiceSpeechBackend.PHONON_CPU
                MediaPipeSpeechEngine.POCKET -> backend == VoiceSpeechBackend.POCKET_CPU
                MediaPipeSpeechEngine.POCKET_MULTILINGUAL -> backend == VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU
            }
        )
    }

    override val selectedBackend: VoiceSpeechBackend get() = backend
    override val requiresKokoroAssets: Boolean get() = false
    override val nativeCleanupPending: Boolean get() = cleanupPending.get()
    private val canUseStandardPack = onPlaybackDelegate != null &&
        (engine == MediaPipeSpeechEngine.KOKORO_GPU || engine == MediaPipeSpeechEngine.KOKORO_SM8750)

    override fun isReady(): Boolean = if (regionalVoice) modelStore.portugal.isInstalled() else modelStore.isReady(engine) || (canUseStandardPack && modelStore.isReady(MediaPipeSpeechEngine.KOKORO))
    override fun preloadRuntime() {
        if (regionalVoice) System.loadLibrary("timed_kokoro") else super.preloadRuntime()
    }
    override fun prefetchAssets(current: () -> Boolean) {
        if (regionalVoice) return
        if (modelStore.prefetchInstalled(engine, current) == 0 && canUseStandardPack && current()) {
            modelStore.prefetchInstalled(MediaPipeSpeechEngine.KOKORO, current)
        }
    }
    val effectiveTargetBucket: Int = if (engine.isKokoro) kokoroBucket.sdkValue else 0
    private val isPocket = engine == MediaPipeSpeechEngine.POCKET || engine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL

    // English and multilingual Pocket share the verified acoustic pack. Keep the older
    // English pack usable when it is the only installed aligner; never download on playback.
    private val useForcedAlignment = engine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL ||
        engine == MediaPipeSpeechEngine.POCKET &&
        forcedAlignmentModelStore?.isReady() == true
    override val hasAcousticWordTiming: Boolean
        get() = when {
            !isPocket -> false
            useForcedAlignment -> forcedAlignmentAdmission != null && forcedAlignmentModelStore?.isReady() == true
            else -> captionModelStore?.isReady() == true
        }

    private val captionIdentity = if (isPocket) {
        val alignment = when {
            useForcedAlignment && forcedAlignmentModelStore != null ->
                "${PocketForcedCaptionAligner.IMPLEMENTATION_ID}:${PocketForcedAlignmentModelStore.IMPLEMENTATION_ID}:${PocketForcedAlignmentModelStore.MODEL_SHA256}:${PocketForcedAlignmentModelStore.TOKENS_SHA256}:admission=${forcedAlignmentAdmission != null}"
            engine == MediaPipeSpeechEngine.POCKET && captionModelStore != null ->
                "${PocketCaptionModelStore.IMPLEMENTATION_ID}:${PocketCaptionModelStore.MODEL_SHA256}"
            else -> "phrase-only"
        }
        ":captions=${PocketCaptionPolicy.IMPLEMENTATION_ID}:$alignment"
    } else {
        ""
    }
    private val regionalVoice = engine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL && voiceId == PocketPortugal.VOICE
    private val packIdentity = if (regionalVoice) PocketPortugal.REVISION else model.sha256
    override fun playbackDictionary(dictionary: VoicePronunciationDictionary): VoicePronunciationDictionary =
        if (regionalVoice) dictionary.forPocketPortugal(portugueseProfile) else dictionary

    override val residentIdentity = "${MediaPipeSpeechCatalog.RUNTIME_ID}:$packIdentity:${backend.name}:synthesis=1:tempo=${VoiceTempoProcessor.IMPLEMENTATION_ID}:bucket=$effectiveTargetBucket:incremental=$incrementalInput:allowCpuFallback=${onPlaybackDelegate != null}$captionIdentity"
    override val identity = "$residentIdentity:rate=${speakingRate.toBits()}:voice=$voiceId" + if (regionalVoice) ":$portugueseProfile" else ""

    override fun prepareForPlayback(engine: VoicePhraseEngine) {
        if (engine is PocketCaptionVoicePhraseEngine) {
            engine.prepareDelegate(::prepareForPlayback)
        } else if (engine is MediaPipePlaybackRecovery) {
            engine.prepare(voiceId, ::reportBackend)
        } else if (engine is MediaPipeVoicePhraseEngine) {
            engine.selectVoice(voiceId, onPlaybackDelegate != null)
            reportBackend(engine)
        } else {
            engine.selectVoice(voiceId)
        }
    }

    private fun reportBackend(engine: MediaPipeVoicePhraseEngine) {
        engine.onValidatedSynthesis = onValidatedSynthesis
        val report = onPlaybackDelegate ?: return
        if (reportedBackend.getAndSet(engine.configuredBackend) != engine.configuredBackend) {
            runCatching { report(engine.configuredBackend) }
        }
    }

    override fun cancelPending() {
        generation.incrementAndGet()
        synchronized(pendingLock) { pending?.cancel() }
    }

    override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine {
        check(!nativeCleanupPending) { "Native speech cleanup is unconfirmed; restart the app before another preparation." }
        // directory/lexicon/threads belong to the legacy engine contract. The SDK exposes no
        // thread-count control, and its model/voice frontend is wholly inside the verified bundle.
        val ticket = generation.get()
        val request = if (canUseStandardPack && !modelStore.isReady(engine) && modelStore.isReady(MediaPipeSpeechEngine.KOKORO)) fallbackBackend(backend) else backend
        if (isPocket) {
            val prepared = if (regionalVoice) {
                modelStore.openPortugal(threads).also { opened ->
                    try {
                        checkTicket(ticket)
                    } catch (failure: Throwable) {
                        opened.close()
                        throw failure
                    }
                }
            } else {
                open(request, ticket).also(::reportBackend)
            }

            val forcedAlignment = useForcedAlignment
            val retain: (Any) -> Unit = { retained ->
                unretiredCaptionEngine = retained
                cleanupPending.set(true)
            }
            return PocketCaptionVoicePhraseEngine(
                prepared,
                { checkActive ->
                    if (forcedAlignment) {
                        forcedAlignmentModelStore?.let { PocketForcedCaptionAligner.open(it, checkActive, retain, forcedAlignmentAdmission) }
                    } else {
                        captionModelStore?.takeIf { engine == MediaPipeSpeechEngine.POCKET }?.let { PocketCaptionAligner.open(it, checkActive, retain) }
                    }
                },
                retain,
                captionImplementationId = if (forcedAlignment) PocketForcedCaptionAligner.IMPLEMENTATION_ID else PocketCaptionModelStore.IMPLEMENTATION_ID,
                captionModelSha256 = if (forcedAlignment) PocketForcedAlignmentModelStore.MODEL_SHA256 else PocketCaptionModelStore.MODEL_SHA256,
                sourceWordTiming = !regionalVoice,
                acousticContextFrames = if (engine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL) VOICE_PCM_SAMPLE_RATE / 4 else 0,
                maxPendingCaptionWindows = if (engine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL) 3 else 1,
                phraseClock = engine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL
            )
        }
        val prepared = open(request, ticket).also(::reportBackend)
        return if (onPlaybackDelegate != null && prepared.configuredBackend.isMediaPipeAccelerator) {
            MediaPipePlaybackRecovery(prepared, voiceId, ::reportBackend, { selected -> open(VoiceSpeechBackend.LITERT_KOKORO_CPU, generation.get(), selected) }, ::cancelPending)
        } else {
            prepared
        }
    }

    private fun open(request: VoiceSpeechBackend, ticket: Long, requestedVoice: String = voiceId): MediaPipeVoicePhraseEngine {
        checkTicket(ticket)
        val selectedEngine = when (request) {
            VoiceSpeechBackend.LITERT_KOKORO_CPU, VoiceSpeechBackend.LITERT_KOKORO_GPU, VoiceSpeechBackend.LITERT_KOKORO_NPU -> MediaPipeSpeechEngine.KOKORO
            else -> engine
        }
        val observer = playbackMeasurement
        fun <T> timed(stage: String, operation: () -> T): T {
            if (observer == null) return operation()
            val start = System.nanoTime()
            try {
                return operation()
            } finally {
                observer.preparationPhase(stage, (System.nanoTime() - start).coerceAtLeast(0) / 1_000_000)
            }
        }
        val selectedModel = MediaPipeSpeechCatalog.model(selectedEngine)
        var acquired: MediaPipeSpeechModelStore.ModelLease? = null
        var task: MediaPipeSpeechTask? = null
        try {
            val lease = timed("MODEL_LEASE") { modelStore.acquire(selectedEngine, request, 1f, requestedVoice, effectiveTargetBucket) }
            acquired = lease
            observer?.cacheObserved(lease.directoryPresentAtEntry, lease.evictionsOnAcquire)
            timed("DELEGATE_SETUP") {
                if (request == VoiceSpeechBackend.LITERT_KOKORO_SM8750) modelStore.requireSm8750()
                if (request == VoiceSpeechBackend.LITERT_KOKORO_NPU || request == VoiceSpeechBackend.LITERT_KOKORO_SM8750) modelStore.prepareNpu()
            }
            checkTicket(ticket)
            val opened = timed("SDK_TASK_OPEN") {
                taskFactory(
                    MediaPipeSpeechTaskConfiguration(
                        lease.file,
                        lease.cacheDirectory,
                        when (request) {
                            VoiceSpeechBackend.LITERT_KOKORO_NPU, VoiceSpeechBackend.LITERT_KOKORO_SM8750 -> Delegate.NPU
                            VoiceSpeechBackend.LITERT_KOKORO_GPU, VoiceSpeechBackend.LITERT_KOKORO_GPU_OPTIMIZED -> Delegate.GPU
                            else -> Delegate.CPU
                        },
                        1f,
                        if (regionalVoice) PocketPortugal.VOICE else selectedModel.defaultVoice,
                        effectiveTargetBucket
                    )
                )
            }
            task = opened
            synchronized(pendingLock) {
                pending = opened
                checkTicket(ticket)
            }
            val voices = timed("VOICE_ENUMERATION") { opened.voiceIds() }
            val selectedVoice = SpeechLanguages.availableVoice(requestedVoice, voices, onPlaybackDelegate != null)
                ?: throw UnavailableVoice("No installed voice matches the selected language in ${selectedModel.title}.")
            synchronized(pendingLock) {
                checkTicket(ticket)
                pending = null
            }
            return MediaPipeVoicePhraseEngine(task, lease, request, 1f, selectedVoice, incrementalInput, voices, onPlaybackDelegate != null && request.isMediaPipeAccelerator)
        } catch (failure: Throwable) {
            synchronized(pendingLock) { if (pending === task) pending = null }
            val closeFailure = runCatching { task?.close() }.exceptionOrNull()
            if (closeFailure == null) {
                acquired?.close()
            } else {
                unretiredTask = task
                cleanupPending.set(true)
                if (closeFailure !== failure) failure.addSuppressed(closeFailure)
            }
            // Opening the model, initializing the delegate and enumerating voices can all load
            // native libraries. Retry only after retirement, before publishing a playback handle.
            val specialized = selectedEngine != MediaPipeSpeechEngine.KOKORO
            if (closeFailure == null &&
                onPlaybackDelegate != null &&
                request.isMediaPipeAccelerator &&
                (acquired != null || specialized) &&
                (failure !is UnavailableVoice || specialized) &&
                failure !is CancellationException &&
                failure !is InterruptedException &&
                (failure is Exception || failure is LinkageError)
            ) {
                checkTicket(ticket)
                return try {
                    open(fallbackBackend(request), ticket, requestedVoice)
                } catch (fallbackFailure: Throwable) {
                    if (fallbackFailure !== failure) fallbackFailure.addSuppressed(failure)
                    throw fallbackFailure
                }
            }
            throw failure
        }
    }

    private fun fallbackBackend(request: VoiceSpeechBackend): VoiceSpeechBackend = when (request) {
        VoiceSpeechBackend.LITERT_KOKORO_GPU_OPTIMIZED -> VoiceSpeechBackend.LITERT_KOKORO_GPU
        VoiceSpeechBackend.LITERT_KOKORO_SM8750 -> VoiceSpeechBackend.LITERT_KOKORO_NPU
        else -> VoiceSpeechBackend.LITERT_KOKORO_CPU
    }

    private fun checkTicket(ticket: Long) {
        if (generation.get() != ticket || Thread.currentThread().isInterrupted) throw CancellationException("Speech preparation cancelled.")
    }
}
