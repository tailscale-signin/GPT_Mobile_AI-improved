package dev.chungjungsoo.gptmobile.data.voice

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import dev.chungjungsoo.gptmobile.caption.CaptionIdentity
import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import dev.chungjungsoo.gptmobile.caption.CaptionSnapshot
import dev.chungjungsoo.gptmobile.caption.CaptionStartupBudget
import dev.chungjungsoo.gptmobile.caption.CaptionTransport
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareGovernor
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.update

/**
 * Keep only the newest presentation observation when the main thread is busy.
 * The audio writer never waits for UI, and a delayed UI must not replay old words
 * in a burst. Each playback owns its own mailbox.
 */
internal class VoiceCaptionDeliveryMailbox<T : Any> {
    private val pending = AtomicReference<T?>(null)

    /** True means the producer must schedule one delivery. */
    fun offer(value: T): Boolean = pending.getAndSet(value) == null

    fun take(): T? = pending.getAndSet(null)
}

/** Bounded settling opportunities on the normal audio route; never bypass platform focus. */
internal fun voiceReplyFocusRetryDelay(attempt: Int, mode: Int?): Long? =
    kokoroFocusRetryDelay(attempt, mode) ?: if (mode == AudioManager.MODE_NORMAL) {
        when (attempt) {
            3 -> 1_500L
            4 -> 2_500L
            else -> null
        }
    } else {
        null
    }

internal fun createKokoroVoiceOutput(
    context: Context,
    models: LocalVoiceModelStore,
    attributes: () -> AudioAttributes,
    rate: () -> Float,
    privacy: () -> ConversationPrivacyContext? = ConversationPrivacyContext::capture
): KokoroOutput {
    val levels = kotlinx.coroutines.flow.MutableStateFlow<Float?>(null)
    val feedback = kotlinx.coroutines.flow.MutableStateFlow(VoiceSynthesisFeedback())
    return DeferredKokoroOutput(levels, feedback) {
        try {
            KokoroVoiceOutput(context, models, attributes, rate, levels, feedback, privacy)
        } catch (error: LinkageError) {
            AppLogRecorder.record("VoiceEngine", "kokoro_startup_failed · type=${error.javaClass.simpleName}", "W")
            null
        }
    }
}

/**
 * Keeps sherpa-onnx/JNI completely out of Voice screen startup. Configuration and disposal are
 * cheap until Kokoro is actually selected for warmup or playback.
 */
internal class DeferredKokoroOutput(
    override val outputLevel: kotlinx.coroutines.flow.StateFlow<Float?>? = null,
    override val synthesisFeedback: kotlinx.coroutines.flow.StateFlow<VoiceSynthesisFeedback>? = null,
    private val factory: () -> KokoroOutput?
) : KokoroOutput {
    private val lock = Any()
    private var attempted = false
    private var closed = false
    private var threads = VoiceCpuSchedulingPolicy.AUTO
    private var pause = VoicePauseDuration.SHORT
    private var performance = VoicePerformanceMode.BALANCED
    private var replyId: String? = null
    private var diagnosticProbe: VoiceDiagnosticTrace.Probe? = null
    private var spokenRange: SpokenRangeObserver? = null
    private var timedSpokenRange: TimedSpokenRangeObserver? = null
    private var playbackStarted: (() -> Unit)? = null
    private var delegate: KokoroOutput? = null
    private var retiring: KokoroOutput? = null
    private var closeFailed = false
    private var pronunciations: Map<String, String> = emptyMap()
    private var pronunciationLanguage = "en"
    private var captionOffset = 0
    private var captionAlignmentEnabled = true
    private var speechVolume = VoiceSpeechVolume.DEFAULT
    private var pendingCaptionCalibration: Int? = null
    private var speechFactory: VoicePhraseEngineFactory = TimedKokoroPhraseEngineFactory

    // The deferred native output reports playback-head consumption without loading JNI here.
    override val reportsPlaybackStart: Boolean get() = existing()?.reportsPlaybackStart ?: true
    override val transportAvailable: Boolean get() = existing()?.transportAvailable == true
    override fun setPlaybackPaused(paused: Boolean): Boolean = existing()?.setPlaybackPaused(paused) == true
    override fun setPlaybackSpeed(speed: Float): Boolean = existing()?.setPlaybackSpeed(speed) == true
    override fun bindPlaybackStarted(started: (() -> Unit)?) {
        synchronized(lock) {
            if (closed) return
            playbackStarted = started
            delegate?.bindPlaybackStarted(started)
        }
    }

    override fun bindSpokenRange(spoken: SpokenRangeObserver?) {
        synchronized(lock) {
            if (closed) return
            spokenRange = spoken
            delegate?.bindSpokenRange(spoken)
        }
    }

    override fun bindTimedSpokenRange(spoken: TimedSpokenRangeObserver?) {
        synchronized(lock) {
            if (closed) return
            timedSpokenRange = spoken
            delegate?.bindTimedSpokenRange(spoken)
        }
    }

    private fun existing(): KokoroOutput? = synchronized(lock) { delegate }
    override val presentedAudioMs: Long? get() = existing()?.presentedAudioMs
    override val renderedDurationMs: Long? get() = existing()?.renderedDurationMs

    private fun output(): KokoroOutput? = synchronized(lock) {
        if (closed) return@synchronized null
        if (!attempted) {
            attempted = true
            delegate = factory()?.also { output ->
                output.configureThreads(threads)
                output.configurePacing(pause, performance)
                output.configurePronunciation(pronunciations, pronunciationLanguage)
                output.configureSpeechVolume(speechVolume)
                output.configureCaptionOffset(captionOffset)
                output.configureCaptionAlignment(captionAlignmentEnabled)
                pendingCaptionCalibration?.let(output::calibrateCaptionOffset)
                pendingCaptionCalibration = null
                output.configureEngine(speechFactory)
                replyId?.let(output::bindReply)
                output.bindDiagnostics(diagnosticProbe)
                output.bindPlaybackStarted(playbackStarted)
                output.bindSpokenRange(spokenRange)
                output.bindTimedSpokenRange(timedSpokenRange)
            }
        }
        delegate
    }

    override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) =
        speakWithFailure(text, voice, complete) { failure, canFallback -> error(failure.message, canFallback) }

    override fun speakWithFailure(text: String, voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit) {
        output()?.speakWithFailure(text, voice, complete, error)
            ?: error(VoicePlaybackFailure("Kokoro playback is unavailable. Check the downloaded voice files and try again."), true)
    }

    override fun speakProjected(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) =
        speakProjectedWithFailure(text, voice, complete) { failure, canFallback -> error(failure.message, canFallback) }

    override fun speakProjectedWithFailure(text: String, voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit) {
        output()?.speakProjectedWithFailure(text, voice, complete, error)
            ?: error(VoicePlaybackFailure("Kokoro playback is unavailable. Check the downloaded voice files and try again."), true)
    }

    override fun openReply(voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit): VoiceReplyPlayback? =
        openReplyWithFailure(voice, complete) { failure, canFallback -> error(failure.message, canFallback) }

    override fun openReplyWithFailure(voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit): VoiceReplyPlayback? =
        output()?.openReplyWithFailure(voice, complete, error)

    override fun configureThreads(value: Int) {
        val bounded = VoiceCpuSchedulingPolicy.choice(value)
        synchronized(lock) { threads = bounded }
        existing()?.configureThreads(bounded)
    }

    override fun configurePacing(pause: VoicePauseDuration, performance: VoicePerformanceMode) {
        synchronized(lock) {
            this.pause = pause
            this.performance = performance
            delegate?.configurePacing(pause, performance)
        }
    }

    override fun configurePronunciation(overrides: Map<String, String>, language: String) {
        synchronized(lock) {
            pronunciations = VoicePronunciationOverrides.clean(overrides)
            pronunciationLanguage = language
            delegate?.configurePronunciation(pronunciations, language)
        }
    }

    override fun configureCaptionOffset(milliseconds: Int) {
        synchronized(lock) {
            captionOffset = milliseconds.coerceIn(-500, 500)
            if (pendingCaptionCalibration != captionOffset) pendingCaptionCalibration = null
            delegate?.configureCaptionOffset(captionOffset)
        }
    }

    override fun configureSpeechVolume(value: Float) {
        synchronized(lock) {
            if (closed) return
            speechVolume = VoiceSpeechVolume.normalize(value)
            delegate?.configureSpeechVolume(speechVolume)
        }
    }

    override fun configureCaptionAlignment(enabled: Boolean) {
        synchronized(lock) {
            if (closed) return
            captionAlignmentEnabled = enabled
            delegate?.configureCaptionAlignment(enabled)
        }
    }

    override fun calibrateCaptionOffset(milliseconds: Int) {
        synchronized(lock) {
            if (closed) return
            captionOffset = milliseconds.coerceIn(-500, 500)
            val output = delegate
            if (output == null) pendingCaptionCalibration = captionOffset else output.calibrateCaptionOffset(captionOffset)
        }
    }

    override fun configureEngine(factory: VoicePhraseEngineFactory) {
        synchronized(lock) {
            speechFactory = factory
            delegate?.configureEngine(factory)
        }
    }

    override fun benchmark(voice: KokoroVoice, completed: (String) -> Unit) {
        val current = output()
        if (current == null) completed("Install the voice model before calibration.") else current.benchmark(voice, completed)
    }

    override fun prewarm(voice: KokoroVoice, assetsOnly: Boolean) {
        output()?.prewarm(voice, assetsOnly)
    }

    override fun cancelPrewarm() {
        existing()?.cancelPrewarm()
    }

    override fun releaseWarmModel() {
        existing()?.releaseWarmModel()
    }

    override fun releaseWarmModel(completed: () -> Unit) {
        val current = synchronized(lock) {
            if (closed || closeFailed) return
            delegate ?: run {
                // A never-created owner has nothing to retire. A failed factory
                // attempt is not proof that partially initialized work retired.
                if (!attempted && retiring == null) completed()
                return
            }
        }
        current.releaseWarmModel {
            synchronized(lock) {
                if (!closed && !closeFailed && delegate === current && retiring == null) completed()
            }
        }
    }

    override fun stop() = stop("audio_stop")

    override fun stop(reason: String) {
        existing()?.stop(reason)
    }

    override fun bindReply(id: String) {
        synchronized(lock) {
            if (closed) return
            replyId = id
            delegate?.bindReply(id)
        }
    }

    override fun bindDiagnostics(probe: VoiceDiagnosticTrace.Probe?) {
        synchronized(lock) {
            if (closed) return
            diagnosticProbe = probe
            delegate?.bindDiagnostics(probe)
        }
    }

    override fun close() {
        val current = synchronized(lock) {
            if (closed) return
            closed = true
            delegate.also {
                retiring = it
                delegate = null
            }
        }
        runCatching { current?.close() }.onFailure { synchronized(lock) { closeFailed = true } }
    }

    override fun awaitClosed(timeoutMs: Long): Boolean {
        val current = synchronized(lock) {
            check(closed)
            if (closeFailed) return false
            retiring
        }
        if (current?.awaitClosed(timeoutMs) == false) return false
        synchronized(lock) { if (retiring === current) retiring = null }
        return true
    }
}

/** The synthesis worker owns the JNI model. The output worker drains one track per reply. */
@Suppress("DEPRECATION")
internal class KokoroVoiceOutput(
    context: Context,
    private val models: LocalVoiceModelStore,
    private val attributes: () -> AudioAttributes,
    private val rate: () -> Float,
    private val measuredOutput: kotlinx.coroutines.flow.MutableStateFlow<Float?> = kotlinx.coroutines.flow.MutableStateFlow(null),
    private val measuredSynthesis: kotlinx.coroutines.flow.MutableStateFlow<VoiceSynthesisFeedback> = kotlinx.coroutines.flow.MutableStateFlow(VoiceSynthesisFeedback()),
    private val privacy: () -> ConversationPrivacyContext? = ConversationPrivacyContext::capture,
    private val measurements: VoicePlaybackMeasurementObserver? = null,
    private val preparationDiagnostics: (String, String, String) -> Unit = { tag, message, level -> AppLogRecorder.record(tag, message, level) }
) : KokoroOutput {
    private val application = context.applicationContext
    private val audioManager = application.getSystemService(AudioManager::class.java)
    private val powerManager = application.getSystemService(PowerManager::class.java)
    private val calibration by lazy { application.getSharedPreferences(VoiceCpuCalibrationProtocol.PREFERENCES, Context.MODE_PRIVATE) }

    @Volatile private var calibrationLoaded = false
    override val synthesisFeedback: kotlinx.coroutines.flow.StateFlow<VoiceSynthesisFeedback> = measuredSynthesis
    private val main = Handler(Looper.getMainLooper())
    private val synthesis = Executors.newSingleThreadExecutor { task -> Thread(task, "KokoroSynthesis").apply { isDaemon = true } }
    private val output = Executors.newSingleThreadExecutor { task -> Thread(task, "KokoroPlayback").apply { isDaemon = true } }

    @Volatile private var closed = false

    @Volatile private var warmupGeneration = 0L

    // A cancellation can repeat while native close is still pending. Only new work
    // or a factory replacement supersedes proof that this owner retired.
    private val modelAcquisitionEpoch = AtomicLong()

    @Volatile private var loaded: LoadedModel? = null

    @Volatile private var quarantinedModel: LoadedModel? = null

    @Volatile private var quarantinedPreparation: VoicePhraseEngineFactory? = null

    @Volatile private var speechFactory: VoicePhraseEngineFactory = TimedKokoroPhraseEngineFactory

    // A per-turn voice can replace the selected factory while its shared model is opening.
    // Cancellation must still reach that original owner until create() has returned.
    @Volatile private var openingFactory: VoicePhraseEngineFactory? = null

    @Volatile private var openingPreparation: VoicePreparationObservation? = null

    @Volatile private var pronunciations = VoicePronunciationDictionary.EMPTY

    @Volatile private var captionOffset = 0

    @Volatile private var captionAlignmentEnabled = true

    @Volatile private var speechVolume = VoiceSpeechVolume.DEFAULT
    private val captionCalibration = VoiceCaptionCalibration()
    private val routeCalibration = VoiceCaptionRouteCalibration()

    @Volatile private var calibrationTicket = 0L

    @Volatile private var calibrating = false

    @Volatile private var active: Playback? = null
    override val presentedAudioMs: Long? get() = active?.let { it.presentedFrames * 1_000 / VOICE_PCM_SAMPLE_RATE }
    override val renderedDurationMs: Long? get() = active?.takeIf { it.synthesisDone }?.let { it.enqueuedFrames.get() * 1_000 / VOICE_PCM_SAMPLE_RATE }

    @Volatile private var warmupRequest: WarmupKey? = null

    // Main-thread handoff from an unheard acknowledgment to the immediately following answer.
    private var preparingForAnswer: ModelKey? = null

    private val silentWarmup = VoiceSilentWarmup()

    private var threadChoice = VoiceCpuSchedulingPolicy.AUTO
    private val threadCount get() = VoiceCpuSchedulingPolicy.initial(threadChoice)
    private var pause = VoicePauseDuration.SHORT
    private var performance = VoicePerformanceMode.BALANCED

    override fun configurePacing(pause: VoicePauseDuration, performance: VoicePerformanceMode) {
        this.pause = pause
        this.performance = performance
    }
    private var replyId: String? = null
    private var diagnosticProbe: VoiceDiagnosticTrace.Probe? = null
    private var spokenRange: SpokenRangeObserver? = null
    private var timedSpokenRange: TimedSpokenRangeObserver? = null
    private var playbackStarted: (() -> Unit)? = null
    override fun bindSpokenRange(spoken: SpokenRangeObserver?) {
        spokenRange = spoken
    }

    override fun bindTimedSpokenRange(spoken: TimedSpokenRangeObserver?) {
        timedSpokenRange = spoken
    }

    override val reportsPlaybackStart: Boolean get() = true
    override val transportAvailable: Boolean get() = !closed && active != null

    /** User and Android focus pauses are separate holds on this exact track. */
    override fun setPlaybackPaused(paused: Boolean): Boolean {
        val playback = active ?: return false
        return playback.trackLock.withLock {
            val track = playback.track ?: return false
            if (active !== playback || closed || paused && playback.drain.startedAt != null) return false
            if (paused == playback.userPaused) return true
            val changed = runCatching {
                if (!playback.focusState.paused && playback.trackPrimed) {
                    if (paused) track.pause() else track.play()
                }
            }.isSuccess
            if (!changed) return false
            playback.userPausedAt = if (paused) SystemClock.elapsedRealtime() else null
            playback.clockInterrupted.set(true)
            playback.lastProgress = SystemClock.elapsedRealtime()
            if (paused) measuredOutput.value = 0f else playback.resumed.signalAll()
            true
        }
    }

    override fun setPlaybackSpeed(speed: Float): Boolean {
        val playback = active ?: return false
        if (speed !in .75f..1.5f) return false
        return playback.trackLock.withLock {
            val track = playback.track ?: return false
            if (active !== playback || closed || playback.held || !playback.trackPrimed || playback.drain.startedAt != null) return false
            // Android time-stretches the output. PCM, alignment windows and cue indices
            // stay in their original coordinate system at every multiplier.
            runCatching {
                track.playbackParams = track.playbackParams
                    .setAudioFallbackMode(android.media.PlaybackParams.AUDIO_FALLBACK_MODE_FAIL)
                    .setPitch(1f)
                    .setSpeed(speed)
                playback.playbackSpeed = speed
                playback.clockInterrupted.set(true)
            }.isSuccess
        }
    }
    override fun bindPlaybackStarted(started: (() -> Unit)?) {
        playbackStarted = started
    }

    override fun bindDiagnostics(probe: VoiceDiagnosticTrace.Probe?) {
        diagnosticProbe = probe
    }

    override fun bindReply(id: String) {
        replyId = id.takeIf { it.matches(Regex("[A-Za-z0-9:_-]{1,128}")) }
    }

    override fun configureThreads(value: Int) {
        val bounded = VoiceCpuSchedulingPolicy.choice(value)
        if (threadChoice == bounded) return
        threadChoice = bounded
        releaseWarmModel()
    }

    override fun configurePronunciation(overrides: Map<String, String>, language: String) {
        pronunciations = VoicePronunciationDictionary(overrides, language)
    }

    override fun configureSpeechVolume(value: Float) {
        speechVolume = VoiceSpeechVolume.normalize(value)
    }

    /** Do not take the synthesis monitor on the main thread, even in a long incremental reply. */
    override fun configureCaptionAlignment(enabled: Boolean) {
        captionAlignmentEnabled = enabled
        active?.let { playback ->
            playback.captionAlignmentEnabled = enabled
            if (!enabled) {
                playback.captionEngine?.stopCaptionAlignment()
            } else if (playback.onRange != null || playback.onTimedRange != null) {
                playback.captionEngine?.resumeCaptionAlignment()
            }
        }
    }

    /** Hydrates the global default without changing any device-specific saved calibration. */
    override fun configureCaptionOffset(milliseconds: Int) {
        captionCalibration.useSavedRoutes()
        val bounded = milliseconds.coerceIn(-500, 500)
        captionOffset = bounded
        routeCalibration.configureDefault(bounded)
        val playback = active
        if (playback?.captionRouteKey == null) playback?.captionOffsetMs = bounded
        measuredSynthesis.update { it.copy(captionOffsetMs = playback?.captionOffsetMs ?: bounded) }
    }

    /** The next AudioTrack observation owns this edit, even if the device just changed while idle. */
    override fun calibrateCaptionOffset(milliseconds: Int) {
        if (closed) return
        val bounded = milliseconds.coerceIn(-500, 500)
        captionCalibration.useSavedRoutes()
        captionOffset = bounded
        routeCalibration.request(bounded)
        active?.captionOffsetMs = bounded
        measuredSynthesis.update { it.copy(captionOffsetMs = bounded) }
    }

    private fun persistCaptionCalibration(write: VoiceCaptionRouteCalibration.Write?) {
        if (write == null || closed) return
        runCatching { synthesis.execute { calibration.edit().putInt(write.routeKey, write.offsetMs).apply() } }
    }

    /** Isolates a benchmark from saved route settings without changing those preferences. */
    internal fun configureFixedCaptionOffset(milliseconds: Int) {
        val bounded = milliseconds.coerceIn(-500, 500)
        captionCalibration.fixed(bounded)
        captionOffset = bounded
        active?.captionOffsetMs = bounded
        measuredSynthesis.update { it.copy(captionOffsetMs = bounded) }
    }

    /** Captures the user's default and observes saved route overrides without persisting a benchmark setting. */
    internal fun configureSavedRouteCaptionOffset(milliseconds: Int) {
        check(active == null)
        captionCalibration.useSavedRoutes()
        captionOffset = milliseconds.coerceIn(-500, 500)
        measuredSynthesis.update { it.copy(captionOffsetMs = captionOffset) }
    }

    override fun configureEngine(factory: VoicePhraseEngineFactory) {
        if (factory.identity == speechFactory.identity) return
        modelAcquisitionEpoch.incrementAndGet()
        val residencyChanged = factory.residentIdentity != speechFactory.residentIdentity
        val pendingWarmup = warmupRequest?.takeUnless { it.assetsOnly }?.model ?: preparingForAnswer
        val compatibleWarmup = pendingWarmup?.takeIf {
            active == null &&
                !calibrating &&
                !residencyChanged &&
                it.factory.requiresKokoroAssets == factory.requiresKokoroAssets
        }
        stopPlayback("engine_changed", compatibleWarmup)
        speechFactory = factory
        if (residencyChanged) releaseWarmModel()
    }

    private fun calibrationKey(voice: KokoroVoice, speed: Float) = VoiceCpuCalibrationProtocol.key(speechFactory.cpuCalibrationFactory.identity, voice, speed)

    private fun effectiveThreads(voice: KokoroVoice, speed: Float): Int {
        val adaptive = threadChoice == VoiceCpuSchedulingPolicy.AUTO && speechFactory.selectedBackend.supportsCpuThreadCalibration
        val hardware = if (adaptive) DeviceHardwareGovernor.inspectHardwareState(application) else null
        return VoiceCpuSchedulingPolicy.threads(
            threadCount,
            if (adaptive && calibrationLoaded) calibration.getInt(calibrationKey(voice, speed), 0).takeIf { it in VoiceCpuSchedulingPolicy.supported } else null,
            adaptive,
            hardware?.isModeratePressure == true,
            hardware?.isThrottlingRequired == true
        ).let { if (speechFactory.selectedBackend == VoiceSpeechBackend.PORTUGUESE_CPU) it.coerceIn(1, 4) else it }
    }

    override fun benchmark(voice: KokoroVoice, completed: (String) -> Unit) {
        if (closed || !models.isInstalled()) return completed("Install the voice model before calibration.")
        if (active != null || calibrating) return completed("Pause playback and finish the current calibration first.")
        if (!speechFactory.selectedBackend.supportsCpuThreadCalibration) return completed("Select on-device CPU or Auto speech to calibrate CPU threads.")
        val hardware = DeviceHardwareGovernor.inspectHardwareState(application)
        if (!hardware.telemetryAvailable) return completed("Device readings are unavailable: ${hardware.unavailableReadings.joinToString(", ")}. Refresh readings before calibrating speech.")
        if (!hardware.allowsOptionalWork) return completed("Wait for stable temperature and battery headroom before calibrating speech.")
        modelAcquisitionEpoch.incrementAndGet()
        cancelPrewarm()
        calibrating = true
        val ticket = ++calibrationTicket
        val selectionIdentity = speechFactory.identity
        val factory = speechFactory.cpuCalibrationFactory
        val speed = VoiceCpuCalibrationProtocol.rate(rate())
        val key = VoiceCpuCalibrationProtocol.key(factory.identity, voice, speed)
        val capturedPrivacy = privacy()
        synthesis.execute {
            var result = "Speech calibration was cancelled."
            try {
                ConversationPrivacyContext.withCaptured(capturedPrivacy) {
                    val seed = calibration.getInt(VoiceCpuCalibrationProtocol.ORDER_KEY, 0)
                    val processors = VoiceCpuSchedulingPolicy.deviceLimit()
                    val cycle = VoiceCpuCalibrationProtocol.candidates(processors).size * 2
                    calibration.edit().putInt(VoiceCpuCalibrationProtocol.ORDER_KEY, (Math.floorMod(seed, cycle) + 1) % cycle).apply()
                    val samples = VoiceNativeEngineGate.exclusive {
                        var candidate: VoicePhraseEngine? = null
                        VoiceCpuCalibrationProtocol.measure(
                            seed,
                            speed,
                            active = { !closed && calibrationTicket == ticket && active == null && speechFactory.identity == selectionIdentity && DeviceHardwareGovernor.inspectHardwareState(application).allowsOptionalWork },
                            thermalStatus = { powerManager?.currentThermalStatus },
                            prepare = { threads ->
                                candidate = loadModel(ModelKey(voice.lexicon, threads, factory)).engine.also { it.resetCancellation() }
                            },
                            generate = { text, selectedRate ->
                                val audio = checkNotNull(candidate).generate(text, voice.speakerId, selectedRate)
                                require(audio.samples.isNotEmpty() && audio.samples.all(Float::isFinite) && audio.samples.any { it != 0f })
                                kokoroWordFrames(audio.durations, audio.wordTokens, audio.wordTokens.size / 2, audio.samples.size)
                            },
                            nanoTime = SystemClock::elapsedRealtimeNanos,
                            processors = processors
                        )
                    }
                    if (!closed && calibrationTicket == ticket && active == null && speechFactory.identity == selectionIdentity && DeviceHardwareGovernor.inspectHardwareState(application).allowsOptionalWork) {
                        val selected = VoiceCpuCalibration.select(samples)
                        calibration.edit().putInt(key, selected).apply()
                        measuredSynthesis.update { it.copy(threads = selected) }
                        result = "Calibration complete at $speed×: Auto uses $selected CPU threads for ${voice.label}. Slowest measured warm phrase: ${samples.getValue(selected).max()} ms."
                    }
                }
            } catch (stopped: VoiceCalibrationInterrupted) {
                result = when (stopped.reason) {
                    VoiceCalibrationStop.CANCELLED -> "Speech calibration was cancelled; the previous setting is retained."
                    VoiceCalibrationStop.THERMAL -> "The phone warmed up during calibration; the previous setting is retained. Let it cool and try again."
                    VoiceCalibrationStop.THERMAL_UNAVAILABLE -> "Temperature could not be verified; the previous calibration is retained."
                }
            } catch (_: Exception) {
                result = if (calibrationTicket != ticket || closed) "Speech calibration was cancelled." else "Speech calibration failed; the previous setting is retained."
            } finally {
                calibrating = false
                releaseModel()
                main.post { completed(result) }
            }
        }
    }

    internal data class ModelKey(val lexicon: String, val threads: Int, val factory: VoicePhraseEngineFactory) {
        fun sameResident(other: ModelKey): Boolean = factory.residentIdentity == other.factory.residentIdentity &&
            factory.requiresKokoroAssets == other.factory.requiresKokoroAssets &&
            (!(factory.selectedBackend.isCompiledPocket || factory.selectedBackend == VoiceSpeechBackend.PORTUGUESE_CPU) || threads == other.threads) &&
            (!factory.requiresKokoroAssets || lexicon == other.lexicon && threads == other.threads)
    }
    private data class WarmupKey(val model: ModelKey, val speaker: Int, val rateBits: Int, val assetsOnly: Boolean, val performance: VoicePerformanceMode)
    private data class NativePhraseInFlight(val startedAt: Long, val words: Int)

    // The pack and its pinned digest belong to this output. Accessed only on the synthesis worker.
    private var preparedLexicon: Pair<String, Set<String>>? = null
    private class LexiconUnavailable : IllegalStateException()
    private class LoadedModel(val key: ModelKey, val engine: VoicePhraseEngine, val words: Set<String>, val leasedKokoroAssets: Boolean) {
        val warmupIdentity = Any()
    }

    private data class CaptionDelivery(val cue: VoicePcmCue, val timing: VoiceCaptionTiming)

    private class Playback(
        val runId: String?,
        val voice: KokoroVoice,
        val key: ModelKey,
        val focus: AudioFocusRequest,
        val watchdog: Runnable,
        val complete: () -> Unit,
        val error: (VoicePlaybackFailure, Boolean) -> Unit,
        val diagnostics: VoiceDiagnosticTrace.Probe?,
        val audioStarted: (() -> Unit)?,
        val onRange: SpokenRangeObserver?,
        val onTimedRange: TimedSpokenRangeObserver?,
        @Volatile var captionAlignmentEnabled: Boolean,
        val pause: VoicePauseDuration,
        val performance: VoicePerformanceMode,
        val rate: Float,
        val privacy: ConversationPrivacyContext?,
        val pronunciations: VoicePronunciationDictionary,
        val requestedThreads: Int,
        val measurements: VoicePlaybackMeasurementObserver?
    ) {
        val id = UUID.randomUUID().toString()
        val startedAt = SystemClock.elapsedRealtime()
        val pocketCaptions = PocketCaptionSync(id).takeIf {
            key.factory.selectedBackend.let { it == VoiceSpeechBackend.POCKET_CPU || it == VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU || it.isCompiledPocket }
        }
        val captionIdentity = CaptionIdentity(id, id)
        val captionStartupBudget = CaptionStartupBudget(captionIdentity)
        var lastCaptionSnapshot: CaptionSnapshot? = null
        val captionDiagnosticEpoch = AppLogRecorder.operationCaptureEpoch().takeIf {
            key.factory.hasAcousticWordTiming && privacy?.enabled != true
        }
        val captions = VoicePcmCaptions(
            preferAcousticCorrections = key.factory.hasAcousticWordTiming,
            observeCorrections = captionDiagnosticEpoch != null
        )
        val captionHealth = VoiceLiveCaptionHealth()
        val captionDelivery = VoiceCaptionDeliveryMailbox<CaptionDelivery>()
        val captionWindowObservations = AtomicLong()
        val captionWindowsAccepted = AtomicLong()
        val captionWordsScheduled = AtomicLong()
        val captionWordsExpired = AtomicLong()
        val estimatedCueCrossings = AtomicLong()
        val acousticCueCrossings = AtomicLong()
        val segments = VoiceReplyTextQueue(MAX_SEGMENTS)
        val pcm = ArrayBlockingQueue<VoicePcmSlice>(KokoroPcmBatches.QUEUE_BATCHES)
        val firstPcmOrTerminal = CountDownLatch(1)
        val adaptive = VoiceAdaptivePlayback(performance)

        @Volatile var captionEngine: VoicePhraseEngine? = null

        @Volatile var nativePhrase: NativePhraseInFlight? = null
        val enqueuedFrames = AtomicLong()
        val consumedFrames = AtomicLong()
        val writtenFrames = AtomicLong()

        @Volatile var captionPresentedFrames = 0L

        @Volatile var captionObservedAtNanos: Long? = null

        @Volatile var presentedFrames = 0L
        var lastCaptionFrame = 0L
        var lastCaptionUpdate = 0L
        var lastCaptionRouteEpoch = -1L
        var captionPlaying: Boolean? = null
        val clockInterrupted = AtomicBoolean()
        val timestamp = AudioTimestamp()
        val clock = VoicePlaybackClock(VOICE_PCM_SAMPLE_RATE)
        var routeId = -1

        @Volatile var route = "unknown"

        @Volatile var captionRouteKey: String? = null
        var clockBasis = "unknown"

        @Volatile var captionOffsetMs = 0
        val drain = VoicePlaybackDrain()

        @Volatile var cancelledAt: Long? = null

        // D8 can emit invalid monitor regions for inlined synchronized blocks in playback cleanup.
        val trackLock = ReentrantLock()
        val resumed = trackLock.newCondition()

        @Volatile var userPausedAt: Long? = null

        @Volatile var playbackSpeed = 1f
        val userPaused: Boolean get() = userPausedAt != null
        val held: Boolean get() = userPaused || focusState.paused

        @Volatile var lastProgress = startedAt

        @Volatile var sealed = false

        @Volatile var synthesizing = true

        @Volatile var awaitingIncrementalText = false

        @Volatile var incrementalText: VoiceReplyStreamText? = null

        @Volatile var preparing = true

        @Volatile var synthesisDone = false

        @Volatile var queuedAudio = false

        val waitingForText: Boolean
            get() = !sealed &&
                (awaitingIncrementalText || !synthesizing) &&
                queuedAudio &&
                enqueuedFrames.get() <= consumedFrames.get() &&
                segments.isEmpty()

        @Volatile var focusState = KokoroFocusState()

        // Guarded with trackLock; queuedAudio records historical output, not current readiness.
        var trackPrimed = false

        var track: AudioTrack? = null
        var underruns: Int? = null
        val underrunCounter = VoicePlaybackUnderruns()
        var underrunsAvailable = false
        var lastUnderrunObservation = 0L

        @Volatile var refilling = false

        @Volatile var bufferRestarts = 0

        @Volatile var longestRefillMs = 0L
        var firstPcm = false
        var firstTrackWrite = false
        var firstFrame = false
        var warmAtRequest = false

        @Volatile var nativeFallback: VoicePlaybackFailure? = null

        @Volatile var nativeFallbackSucceeded = false
        val energyWindows = ArrayDeque<PcmEnergy>()
        var lastEnergyUpdate = 0L
        var lastFeedbackUpdate = 0L
        var playbackHeadWraps = 0L
        var lastPlaybackHead = 0L
        var inputChars = 0

        @Volatile var knownWords = 0

        @Volatile var initialisms = 0

        @Volatile var unknownWords = 0

        @Volatile var spelledLetters = 0

        @Volatile var removedFormatCharacters = 0

        val foregroundWork = VoicePlaybackWork.acquire()
    }

    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
        override fun onLowMemory() = trimMemory()
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) trimMemory()
        }
    }

    init {
        application.registerComponentCallbacks(memoryCallbacks)
        // SharedPreferences may touch disk on its first access. The screen can construct
        // and prewarm the deferred output on main without doing that read there.
        synthesis.execute {
            calibration.contains(VoiceCpuCalibrationProtocol.ORDER_KEY)
            calibrationLoaded = true
        }
    }

    private fun trimMemory() {
        main.post {
            active?.let { playback -> fail(playback, "memory_pressure", "Kokoro released its model to free memory. You can replay the reply.") }
            releaseWarmModel()
        }
    }

    override fun cancelPrewarm() {
        preparingForAnswer = null
        warmupGeneration++
        warmupRequest = null
        silentWarmup.cancel()
        if (active == null && !calibrating) cancelPendingPreparation(origin = VoicePreparationCancellationOrigin.PREWARM_CANCELLED)
    }

    private fun cancelPendingPreparation(factory: VoicePhraseEngineFactory = speechFactory, origin: VoicePreparationCancellationOrigin) {
        openingPreparation?.cancel(origin)
        factory.cancelPending()
        openingFactory?.takeUnless { it === factory }?.cancelPending()
    }

    override fun prewarm(voice: KokoroVoice, assetsOnly: Boolean) = prepareWarmup(voice, assetsOnly, true, null)

    internal fun prewarmForBenchmark(voice: KokoroVoice, mode: VoiceSpeechPrewarmMode, done: (Boolean) -> Unit) =
        prepareWarmup(voice, false, mode == VoiceSpeechPrewarmMode.FIRST_INFERENCE, done)

    private fun prepareWarmup(voice: KokoroVoice, assetsOnly: Boolean, infer: Boolean, done: ((Boolean) -> Unit)?) {
        val factory = speechFactory
        if (closed || active != null || calibrating || !factory.isReady() || factory.requiresKokoroAssets && !models.isInstalled()) {
            done?.invoke(false)
            return
        }
        val speed = VoiceCpuCalibrationProtocol.rate(rate())
        val key = WarmupKey(ModelKey(voice.lexicon, threadCount, factory), voice.speakerId, speed.toBits(), assetsOnly, performance)
        if (warmupRequest == key) {
            done?.invoke(false)
            return
        }
        modelAcquisitionEpoch.incrementAndGet()
        warmupRequest = key
        val generation = ++warmupGeneration
        val capturedPrivacy = privacy()
        synthesis.execute {
            var prepared = false
            try {
                if (warmupRequest != key || warmupGeneration != generation) return@execute
                ConversationPrivacyContext.withCaptured(capturedPrivacy) {
                    // Parse the large verified pronunciation dictionary before waiting behind Moonshine.
                    // The real model still acquires its own validated installation lease before JNI opens it.
                    if (factory.requiresKokoroAssets && reusableModel(key.model) == null && preparedLexicon?.first != voice.lexicon) {
                        if (!models.acquireUse()) return@withCaptured
                        try {
                            readLexicon(voice.lexicon)
                        } finally {
                            models.releaseUse()
                        }
                    }
                    if (assetsOnly) {
                        if (reusableModel(key.model) == null) {
                            fun current() = warmupGeneration == generation && !closed
                            if (!factory.requiresKokoroAssets) factory.prefetchAssets(::current)
                            if (current()) factory.preloadRuntime()
                        }
                        return@withCaptured
                    }
                    if (warmupGeneration != generation) return@withCaptured
                    var captionWarmModel: LoadedModel? = null
                    VoiceNativeEngineGate.exclusive {
                        if (!closed && active == null && !calibrating && warmupRequest == key && warmupGeneration == generation) {
                            // Preference hydration precedes this task on the same worker. Resolve
                            // its measured thread choice now, instead of warming the startup fallback.
                            val resolved = key.model.copy(threads = effectiveThreads(voice, speed))
                            val model = loadModelExclusive(resolved)
                            prepared = !infer || warmFirstInference(model, voice, speed, generation, factory.identity)
                            captionWarmModel = model
                        }
                    }
                    // Keep explicit benchmark cold/warm modes unchanged. Ordinary
                    // Pocket preparation can open the optional independent
                    // acoustic session while awaiting an answer, off the speech gate.
                    val warmModel = captionWarmModel
                    if (done == null &&
                        factory.hasAcousticWordTiming &&
                        captionAlignmentEnabled &&
                        powerManager?.currentThermalStatus in 0..1 &&
                        warmModel != null
                    ) {
                        val hardware = DeviceHardwareGovernor.inspectHardwareState(application)
                        if (hardware.allowsOptionalWork) {
                            (warmModel.engine as? PocketCaptionVoicePhraseEngine)?.prewarmCaptionAlignment {
                                !closed &&
                                    active == null &&
                                    !calibrating &&
                                    captionAlignmentEnabled &&
                                    warmupGeneration == generation &&
                                    loaded === warmModel
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                main.post { if (warmupGeneration == generation) warmupRequest = null }
            } catch (_: LinkageError) {
                main.post { if (warmupGeneration == generation) warmupRequest = null }
            } catch (_: OutOfMemoryError) {
                main.post { if (warmupGeneration == generation) warmupRequest = null }
            } finally {
                done?.invoke(prepared && warmupGeneration == generation)
            }
        }
    }

    private fun warmFirstInference(model: LoadedModel, voice: KokoroVoice, speed: Float, generation: Long, configurationId: String): Boolean {
        val selected = model.key.factory.selectedBackend
        val nativeCpu = (selected == VoiceSpeechBackend.CPU || selected == VoiceSpeechBackend.AUTO) && model.engine.executionProvider == "cpu"
        if ((!nativeCpu && !selected.isLiteRtKokoro) || powerManager?.currentThermalStatus !in 0..1) return false
        val hardware = DeviceHardwareGovernor.inspectHardwareState(application)
        if (!hardware.allowsOptionalWork) return false
        fun authorized() = !closed && active == null && !calibrating && warmupGeneration == generation && loaded === model
        val attempt = silentWarmup.begin(model.warmupIdentity, voice.speakerId, speed, configurationId, ::authorized, model.engine::resetCancellation, model.engine::cancel) ?: return false
        val deadline = Runnable { silentWarmup.cancel(attempt) }
        main.postDelayed(deadline, VoiceSilentWarmup.CANCELLATION_DEADLINE_MS)
        var succeeded = false
        try {
            if (silentWarmup.isCurrent(attempt, ::authorized)) succeeded = model.engine.warmFirstInference(voice.speakerId, speed)
        } finally {
            silentWarmup.finish(attempt, succeeded, ::authorized)
            main.removeCallbacks(deadline)
        }
        return succeeded
    }

    override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) =
        speakWithFailure(text, voice, complete) { failure, canFallback -> error(failure.message, canFallback) }

    override fun speakWithFailure(text: String, voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit) {
        openReplyWithFailure(voice, complete, error)?.let {
            VoiceSpeechBuffer(preserveLiteralTerms = true).append(text, final = true).orEmpty().forEach(it::enqueue)
            it.finish()
        }
    }

    override fun speakProjected(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) =
        speakProjectedWithFailure(text, voice, complete) { failure, canFallback -> error(failure.message, canFallback) }

    override fun speakProjectedWithFailure(text: String, voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit) {
        openReplyWithFailure(voice, complete, error)?.let {
            it.enqueue(text)
            it.finish()
        }
    }

    override fun openReply(voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit): VoiceReplyPlayback? =
        openReplyWithFailure(voice, complete) { failure, canFallback -> error(failure.message, canFallback) }

    override fun openReplyWithFailure(voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit): VoiceReplyPlayback? {
        if (closed) return null
        modelAcquisitionEpoch.incrementAndGet()
        // A queued or active optional inference yields to the actual reply. Its
        // worker still owns the model until native cancellation has returned.
        val warming = warmupRequest
        val requestKey = ModelKey(voice.lexicon, threadCount, speechFactory)
        val handoff = preparingForAnswer
        preparingForAnswer = null
        val compatibleHandoff = handoff?.sameResident(requestKey) == true
        if (handoff != null && !compatibleHandoff) handoff.factory.cancelPending()
        if (compatibleHandoff || warming != null && !warming.assetsOnly && warming.model.sameResident(requestKey)) {
            warmupGeneration++
            warmupRequest = null
            silentWarmup.cancel()
        } else {
            cancelPrewarm()
        }
        if (calibrating) {
            calibrationTicket++
            runCatching { loaded?.engine?.cancel() }
        }
        active?.let { end(it, "replaced") }
        val playbackAttributes = attributes()
        val speed = rate().takeIf(Float::isFinite)?.coerceIn(.5f, 2f) ?: 1f
        lateinit var playback: Playback
        var delayedAttempt: Int? = null
        var synthesisStarted = false
        fun startSynthesis(attempt: Int) {
            if (active !== playback || synthesisStarted) return
            synthesisStarted = true
            delayedAttempt = null
            playback.diagnostics?.playbackFocus(VoiceDiagnosticTrace.Focus.GRANTED, attempt)
            playback.lastProgress = SystemClock.elapsedRealtime()
            main.removeCallbacks(playback.watchdog)
            main.postDelayed(playback.watchdog, 1_000)
            // Android can allocate the output track while the synthesis worker loads the model.
            output.execute {
                VoicePlaybackWork.acquire().use { play(playback, playbackAttributes, VOICE_PCM_SAMPLE_RATE) }
            }
            synthesis.execute {
                VoicePlaybackWork.acquire().use {
                    ConversationPrivacyContext.withCaptured(playback.privacy) { synthesize(playback, speed) }
                }
            }
        }
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(playbackAttributes)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener({ change ->
                if (active === playback) {
                    val focusAction = kokoroFocusAction(change)
                    playback.diagnostics?.playbackFocusTransition(focusAction.name)
                    when (focusAction) {
                        KokoroFocusAction.RESTORE -> {
                            val failed = runCatching {
                                playback.trackLock.withLock {
                                    val resume = playback.focusState.resumeOnGain(playback.trackPrimed)
                                    playback.focusState = playback.focusState.transition(focusAction, SystemClock.elapsedRealtime())
                                    playback.lastProgress = SystemClock.elapsedRealtime()
                                    playback.track?.setVolume(1f)
                                    if (resume && !playback.userPaused) {
                                        playback.track?.play()
                                        runCatching { playback.measurements?.trackPlayRequested() }
                                    }
                                }
                            }.exceptionOrNull()
                            if (failed != null) {
                                fail(playback, "audio_focus_resume_failed", "Audio could not resume. Your reply is available in chat.", canFallback = false, cause = failed)
                            } else {
                                delayedAttempt?.let(::startSynthesis)
                            }
                        }
                        KokoroFocusAction.PAUSE -> {
                            playback.trackLock.withLock {
                                playback.focusState = playback.focusState.transition(focusAction, SystemClock.elapsedRealtime())
                                runCatching { playback.track?.pause() }
                                playback.clockInterrupted.set(true)
                            }
                            measuredOutput.value = 0f
                            timing("audio_focus_paused", playback)
                        }
                        KokoroFocusAction.DUCK -> {
                            playback.trackLock.withLock {
                                playback.focusState = playback.focusState.transition(focusAction, SystemClock.elapsedRealtime())
                                runCatching { playback.track?.setVolume(0.2f) }
                            }
                            timing("audio_focus_ducked", playback)
                        }
                        KokoroFocusAction.STOP -> fail(
                            playback,
                            "audio_focus_lost",
                            "Audio stopped because another app needs the speaker. Your reply is available in chat.",
                            canFallback = false
                        )
                        KokoroFocusAction.IGNORE -> Unit
                    }
                }
            }, main).build()
        val watchdog = object : Runnable {
            override fun run() {
                if (active !== playback) return
                if (delayedAttempt != null) {
                    fail(playback, "audio_focus_timeout", "Audio output is still in use. You can replay the reply.", canFallback = false)
                    return
                }
                if (playback.focusState.paused) {
                    if (playback.focusState.pauseExpired(SystemClock.elapsedRealtime())) {
                        fail(playback, "audio_focus_timeout", "Playback was interrupted by another app. You can replay the reply.", canFallback = false)
                    } else {
                        main.postDelayed(this, 1_000)
                    }
                    return
                }
                val pausedAt = playback.userPausedAt
                if (pausedAt != null) {
                    // A deliberate pause applies bounded backpressure to synthesis.
                    // Retire a forgotten player rather than retaining native work indefinitely.
                    if (SystemClock.elapsedRealtime() - pausedAt >= 300_000L) {
                        fail(playback, "playback_pause_expired", "Playback was paused for five minutes. Tap replay to listen again.", canFallback = false)
                    } else {
                        main.postDelayed(this, 1_000)
                    }
                    return
                }
                val progress = runCatching { loaded?.takeIf { it.key.sameResident(playback.key) }?.engine?.executionProgress }.getOrNull()
                progress?.let { runCatching { playback.measurements?.executionProgress(it) } }
                val expired = VoicePlaybackDeadlines.exceeded(
                    progress,
                    SystemClock.elapsedRealtime() - playback.lastProgress,
                    playback.preparing,
                    playback.key.factory.preparationTimeoutMs
                )
                // Once buffered audio has drained, an open reply may legitimately wait for
                // more LLM text. First PCM and every sealed reply keep their normal deadlines.
                if (!playback.waitingForText && (playback.synthesizing || playback.sealed || !playback.segments.isEmpty()) && expired != null) {
                    fail(playback, "timeout", "Speech playback timed out. Your answer remains in chat.", cause = expired)
                } else {
                    main.postDelayed(this, 1_000)
                }
            }
        }
        playback = Playback(replyId, voice, ModelKey(voice.lexicon, effectiveThreads(voice, speed), speechFactory), focus, watchdog, complete, error, diagnosticProbe, playbackStarted, spokenRange, timedSpokenRange, captionAlignmentEnabled, pause, performance, speed, privacy(), speechFactory.playbackDictionary(pronunciations), threadCount, measurements?.forPlayback())
        active = playback
        playback.warmAtRequest = reusableModel(playback.key) != null
        measuredSynthesis.value = VoiceSynthesisFeedback(threads = playback.key.threads, warmAtRequest = playback.warmAtRequest, bufferState = "preparing")
        playback.diagnostics?.engine(
            when {
                playback.key.factory.selectedBackend == VoiceSpeechBackend.PORTUGUESE_CPU -> VoiceDiagnosticTrace.Engine.PORTUGUESE
                playback.key.factory.selectedBackend.isCompiledPocket -> VoiceDiagnosticTrace.Engine.COMPILED_POCKET
                playback.key.factory.selectedBackend.isStreamingLocal -> VoiceDiagnosticTrace.Engine.MEDIAPIPE
                else -> VoiceDiagnosticTrace.Engine.KOKORO
            }
        )
        playback.diagnostics?.selectedSpeechBackend(playback.key.factory.selectedBackend.name)
        fun acquireFocus(attempt: Int) {
            if (active !== playback || synthesisStarted) return
            val focusRequest = runCatching { audioManager?.requestAudioFocus(focus) }
            val focusResult = focusRequest.getOrNull()
            when (focusResult) {
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> startSynthesis(attempt)
                AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                    delayedAttempt = attempt
                    playback.diagnostics?.playbackFocus(null, attempt)
                    main.postDelayed(watchdog, KOKORO_FOCUS_PAUSE_MAX_MS)
                }
                else -> {
                    val mode = runCatching { audioManager?.mode }.getOrNull()
                    playback.diagnostics?.playbackFocus(
                        if (focusResult == null) VoiceDiagnosticTrace.Focus.ERROR else VoiceDiagnosticTrace.Focus.DENIED,
                        attempt,
                        VoiceDiagnosticTrace.PlaybackAudioMode.observed(mode)
                    )
                    val retryDelay = voiceReplyFocusRetryDelay(attempt, mode)
                    if (focusResult == AudioManager.AUDIOFOCUS_REQUEST_FAILED && retryDelay != null) {
                        main.postDelayed({ acquireFocus(attempt + 1) }, retryDelay)
                    } else {
                        val message = if (focusResult == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
                            if (mode == AudioManager.MODE_NORMAL) {
                                "Android denied audio focus. When audio is available, tap replay on this reply."
                            } else {
                                "Android denied audio focus. When the call or other audio ends, return to Voice and tap replay on this reply."
                            }
                        } else {
                            "Android audio focus is unavailable. Reopen Voice to replay this reply."
                        }
                        main.post {
                            if (active === playback && !synthesisStarted) {
                                fail(playback, "audio_focus_denied", message, canFallback = false, cause = focusRequest.exceptionOrNull())
                            }
                        }
                    }
                }
            }
        }
        acquireFocus(1)
        return object : VoiceReplyPlayback {
            override fun enqueue(text: String) {
                if (active !== playback || playback.sealed || text.isBlank()) return
                val remaining = MAX_REPLY_CHARS - playback.inputChars
                if (remaining <= 0) return
                val bounded = text.take(remaining).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
                if (bounded.isEmpty()) return
                playback.inputChars += bounded.length
                playback.lastProgress = SystemClock.elapsedRealtime()
                if (!playback.segments.offer(bounded)) {
                    fail(playback, "text_queue_full", "The voice playback queue is full. Your answer remains in chat.")
                }
            }

            override fun finish() {
                if (active === playback && !playback.sealed) {
                    // The final SDK flush gets its own idle window after an open text wait.
                    // Do not extend a stalled preparation or an active synthesis deadline.
                    if (playback.waitingForText) playback.lastProgress = SystemClock.elapsedRealtime()
                    playback.sealed = true
                    playback.segments.finish()
                    timing("input_complete", playback)
                }
            }
        }
    }

    private fun synthesize(playback: Playback, speed: Float) {
        if (active !== playback) return
        val queueWait = SystemClock.elapsedRealtime() - playback.startedAt
        var performanceHint: VoiceSynthesisPerformanceHint? = null
        try {
            val wasWarm = reusableModel(playback.key) != null
            playback.diagnostics?.warmupStarted()
            val gateStarted = SystemClock.elapsedRealtime()
            val model = VoiceNativeEngineGate.exclusive {
                if (active !== playback) return@exclusive null
                val gateWait = SystemClock.elapsedRealtime() - gateStarted
                playback.diagnostics?.preparation("GATE_WAIT", gateWait)
                runCatching { playback.measurements?.preparationPhase("GATE_WAIT", gateWait) }
                val loadStarted = SystemClock.elapsedRealtime()
                loadModelExclusive(playback.key).also {
                    val loadMs = SystemClock.elapsedRealtime() - loadStarted
                    playback.diagnostics?.preparation("MODEL_LOAD", loadMs)
                    runCatching { playback.measurements?.preparationPhase("MODEL_LOAD", loadMs) }
                }
            } ?: return
            if (active !== playback) return
            model.engine.resetCancellation()
            if (active !== playback) return
            playback.captionEngine = model.engine
            updateCaptionPlayback(playback)
            model.engine.setCaptionAlignmentEnabled(playback.captionAlignmentEnabled && (playback.onRange != null || playback.onTimedRange != null))
            // A main-thread toggle may arrive while the synthesis owner configures itself.
            if (!playback.captionAlignmentEnabled) {
                model.engine.stopCaptionAlignment()
            } else if (playback.onRange != null || playback.onTimedRange != null) {
                model.engine.resumeCaptionAlignment()
            }
            if (active !== playback) return
            playback.preparing = false
            measuredSynthesis.value = VoiceSynthesisFeedback(threads = playback.key.threads, warm = wasWarm, warmAtRequest = playback.warmAtRequest, engineReused = wasWarm, executionProvider = model.engine.executionProvider, bufferState = "preparing")
            playback.diagnostics?.speechProvider(model.engine.executionProvider)
            playback.diagnostics?.engineReady(wasWarm)
            runCatching { playback.measurements?.nativePreparation(SystemClock.elapsedRealtime() - gateStarted, playback.requestedThreads, playback.key.threads) }
            runCatching { playback.measurements?.engineReady(wasWarm) }
            publishExecution(playback, model.engine)
            playback.lastProgress = SystemClock.elapsedRealtime()
            timing("model_ready", playback, "warm=$wasWarm · warmAtRequest=${playback.warmAtRequest} · engineReused=$wasWarm · queueWaitMs=$queueWait")
            val sampleRate = VOICE_PCM_SAMPLE_RATE
            val silence = playback.pause.maxQuietMs?.let { VoiceQuietLimiter(sampleRate, it) }
            if (playback.performance == VoicePerformanceMode.AUTO && playback.key.factory.selectedBackend == VoiceSpeechBackend.CPU && !model.engine.supportsStreaming) {
                performanceHint = VoiceSynthesisPerformanceHint.open(application)
            }
            // The engine owns input boundaries and prosody. Captions observe the resulting PCM.
            if (model.engine.supportsIncrementalInput && !playback.key.factory.requiresKokoroAssets) {
                if (streamReplyInput(playback, model.engine, speed, silence)) playback.synthesisDone = true
                return
            }
            var segmentIndex = -1
            // This worker consumes one playback's ordered queue. Its bounded pronunciation
            // context dies with that playback, including cancellation or a failed phrase.
            val speechContext = KokoroSpeechContext()
            val joins = VoiceSpeechJoinTracker()
            var waitingForTextMs = 0L
            while (active === playback) {
                playback.synthesizing = false
                updateCaptionPlayback(playback)
                val waitingSince = SystemClock.elapsedRealtime()
                val segment = playback.segments.next() ?: break
                waitingForTextMs += SystemClock.elapsedRealtime() - waitingSince
                playback.synthesizing = true
                updateCaptionPlayback(playback)
                if (model.engine.supportsStreaming && !playback.key.factory.requiresKokoroAssets) {
                    segmentIndex++
                    val portuguese = model.engine.synthesisLanguageTag == "pt-PT"
                    val plan = VoiceStreamingPhrasePlan(segment, playback.pronunciations, speed, englishFallback = !portuguese, preferCompleteClauses = portuguese)
                    while (active === playback) {
                        val words = if (portuguese) {
                            24
                        } else {
                            playback.adaptive.phraseWords(bufferedAudioMs(playback))
                        }
                        val phrase = plan.next(words) ?: break
                        if (!streamPhrase(playback, model.engine, segmentIndex, segment, phrase.text, null, speed, silence, phrase.sourceCharacters)) return
                    }
                    if (active !== playback) return
                    if (playback.sealed && playback.segments.isEmpty()) break
                    continue
                }
                val projection = speechContext.project(
                    segment,
                    model.words::contains,
                    playback.pronunciations,
                    playback.performance.followUpWords,
                    playback.onRange != null || playback.onTimedRange != null
                )
                val observation = projection.observation
                playback.knownWords += observation.knownWords
                playback.initialisms += observation.initialisms
                playback.unknownWords += observation.unknownWords
                playback.spelledLetters += observation.spelledLetters
                playback.removedFormatCharacters += observation.removedFormatCharacters
                val phrases = projection.phrases
                if (phrases == null) {
                    playback.diagnostics?.pronunciationFailure(
                        playback.unknownWords,
                        playback.initialisms,
                        playback.queuedAudio,
                        playback.firstFrame,
                        observation.failure,
                        observation.unknownWordLength
                    )
                    timing("pronunciation_unavailable", playback, "reason=${observation.failure?.name ?: "UNKNOWN"} · unknownWords=${playback.unknownWords} · normalizedFormats=${playback.removedFormatCharacters}")
                    main.post {
                        // A verified on-device speech fallback may read the complete buffered reply
                        // only before the Kokoro output head has started. Replaying an
                        // already audible phrase would duplicate private speech.
                        fail(playback, "pronunciation_unavailable", "A word in this reply is not supported by the installed voice. The complete answer is available in chat.")
                    }
                    return
                }
                segmentIndex++
                val plan = KokoroPhrasePlan(phrases)
                val tokenRetries = ArrayDeque<KokoroPhrase>()
                while (true) {
                    if (active !== playback) return
                    val firstPhrase = !playback.firstPcm
                    val phrase = tokenRetries.removeFirstOrNull() ?: plan.next(
                        if (firstPhrase) 4 else playback.adaptive.phraseWords(bufferedAudioMs(playback)),
                        finishSlack = if (firstPhrase) 2 else 3
                    ) ?: break
                    if (model.engine.supportsStreaming) {
                        val ranges = phrase.wordRanges.takeIf { playback.onRange != null || playback.onTimedRange != null }
                        if (!streamPhrase(playback, model.engine, segmentIndex, segment, phrase.speech, ranges, speed, silence)) return
                        continue
                    }
                    playback.diagnostics?.synthesisStarted()
                    val reserveAtStartMs = bufferedAudioMs(playback)
                    val synthesisStarted = SystemClock.elapsedRealtime()
                    playback.nativePhrase = NativePhraseInFlight(synthesisStarted, phrase.groups.size)
                    val encoded = try {
                        model.engine.preparePhrase(phrase.speech)
                    } catch (failure: dev.melo.kokoro.TimedKokoro.Failure) {
                        playback.nativePhrase = null
                        if (failure.code != "FRONTEND_TOKEN_LIMIT") throw failure
                        val parts = phrase.splitAtGroup() ?: throw failure
                        tokenRetries.addFirst(parts.second)
                        tokenRetries.addFirst(parts.first)
                        continue
                    }
                    val generate = { model.engine.generatePrepared(phrase.speech, encoded, playback.voice.speakerId, speed) }
                    val generated = performanceHint?.measure(VoiceCpuSchedulingPolicy.targetNanos(!playback.queuedAudio, bufferedAudioMs(playback)), generate) ?: generate()
                    if (active !== playback) return
                    val provider = model.engine.executionProvider
                    playback.diagnostics?.speechProvider(provider)
                    require(generated.samples.isNotEmpty() && generated.samples.size <= sampleRate * 30 && generated.samples.all(Float::isFinite))
                    require(generated.wordTokens.isNotEmpty() && generated.wordTokens.size % 2 == 0)
                    val synthesisMs = SystemClock.elapsedRealtime() - synthesisStarted
                    val measuredBoundaries = kokoroWordFrames(generated.durations, generated.wordTokens, generated.wordTokens.size / 2, generated.samples.size)
                    val timedCaptions = playback.onRange != null || playback.onTimedRange != null
                    if (timedCaptions) require(phrase.wordRanges.size * 2 == measuredBoundaries.size)
                    publishExecution(playback, model.engine, completedPhrase = true)
                    val boundaries = if (timedCaptions) measuredBoundaries else IntArray(0)
                    val samples = silence?.filter(generated.samples, boundaries) ?: generated.samples
                    val audioMs = samples.size.toLong() * 1_000 / sampleRate
                    val join = joins.observe(
                        phrase.speech.last(),
                        phrase.endBoundary,
                        generated.samples,
                        samples,
                        playback.enqueuedFrames.get(),
                        reserveAtStartMs,
                        waitingForTextMs,
                        sampleRate
                    )
                    waitingForTextMs = 0
                    if (join != null) {
                        playback.measurements?.phraseJoin(join)
                        timing("phrase_join", playback, "boundary=${join.boundary} · punctuation=${join.punctuation} · rawQuietMs=${join.rawQuietMs} · retainedQuietMs=${join.retainedQuietMs} · rawTailFrames=${join.rawTailFrames} · rawHeadFrames=${join.rawHeadFrames} · retainedTailFrames=${join.retainedTailFrames} · retainedHeadFrames=${join.retainedHeadFrames} · headroomMs=${join.headroomMs} · textWaitMs=${join.textWaitMs}")
                    }
                    runCatching { playback.measurements?.pcmReady(synthesisMs, samples.size, sampleRate, model.engine.executionEvidence) }
                    // Reserve against the retained PCM duration, since trimming silence also
                    // removes time during which the following phrase could be synthesized.
                    playback.nativePhrase = null
                    playback.adaptive.observe(synthesisMs, audioMs, recurringSpeechCostMs(model.engine.executionEvidence, synthesisMs), generated.wordTokens.size / 2)
                    measuredSynthesis.update {
                        it.copy(synthesisMs = synthesisMs, generatedAudioMs = audioMs, warm = it.warm && it.executionProvider == provider, engineReused = it.engineReused && it.executionProvider == provider, executionProvider = provider)
                    }
                    if (timedCaptions) {
                        val sync = playback.pocketCaptions
                        if (sync == null) {
                            playback.captions.append(segmentIndex, segment, phrase.wordRanges, boundaries, samples.size)
                        } else {
                            val start = sync.streamStart()
                            sync.append(segmentIndex, segment, start, emptyList(), samples.size)
                        }
                        runCatching {
                            playback.measurements?.captionsPrepared(segmentIndex, phrase.wordRanges)
                            phrase.wordRanges.forEach { playback.measurements?.captionTimingObserved(segmentIndex, it, VoiceWordCueProvenance.NATIVE_DURATION) }
                        }
                    }
                    publishFeedback(playback)
                    if (!queuePcm(playback, samples, sampleRate, phrase.speech.length)) return
                }
                // A sealed reply has no later input. Publish completion immediately so the
                // final hardware drain cannot be mistaken for an active producer stall.
                if (playback.sealed && playback.segments.isEmpty()) break
            }
            playback.synthesisDone = true
        } catch (_: java.util.concurrent.CancellationException) {
            playback.cancelledAt?.let { stopped -> measuredSynthesis.update { it.copy(cancellationMs = SystemClock.elapsedRealtime() - stopped) } }
        } catch (error: LexiconUnavailable) {
            main.post { fail(playback, "lexicon_unavailable", "The installed voice dictionary is incomplete. Repair the Kokoro voice pack in Voice settings and retry.", canFallback = false, cause = error) }
        } catch (error: Exception) {
            if (error is VoiceSpeechPreparationFailure) {
                publishExecutionEvidence(playback, error.executionEvidence)
            } else {
                loaded?.takeIf { it.key.sameResident(playback.key) }?.engine?.let { publishExecution(playback, it) }
            }
            if (playback.key.factory.selectedBackend == VoiceSpeechBackend.PORTUGUESE_CPU) {
                val problem = portuguesePlaybackProblem(
                    nativeCode = (error as? dev.melo.kokoro.TinyVocaPortuguese.Failure)?.code,
                    preparing = playback.preparing,
                    packReady = playback.key.factory.isReady(),
                    retirementPending = playback.key.factory.nativeCleanupPending
                )
                main.post { fail(playback, problem.reason, problem.message, canFallback = false, cause = error) }
                return
            }
            val pocketPreparation = error as? PocketCompiledPreparationFailure
            val message = if (pocketPreparation != null) {
                val backend = if (pocketPreparation.backend == VoiceSpeechBackend.POCKET_GPU) "Pocket GPU" else "Pocket NPU"
                val graph = when (pocketPreparation.graph) {
                    PocketCompiledPreparationGraph.ENVIRONMENT -> "the local runtime"
                    PocketCompiledPreparationGraph.LANGUAGE_MODEL -> "the language model"
                    PocketCompiledPreparationGraph.DECODER_TRANSFORMER -> "the audio decoder"
                    PocketCompiledPreparationGraph.VOCODER -> "the audio generator"
                    PocketCompiledPreparationGraph.HOST_ASSETS -> "the voice data"
                }
                "$backend could not prepare $graph. Choose another speech backend in Voice settings and retry."
            } else {
                GatewayVoiceCapabilityUnavailable.find(error)?.userMessage
                    ?: "The selected voice could not synthesize this reply. Your answer remains in chat."
            }
            main.post { fail(playback, if (pocketPreparation == null) "synthesis_failed" else "engine_failed", message, canFallback = pocketPreparation == null, cause = error) }
        } catch (error: LinkageError) {
            releaseModel()
            val portuguese = playback.key.factory.selectedBackend == VoiceSpeechBackend.PORTUGUESE_CPU
            val message = if (portuguese) "The installed app cannot load the local Portuguese speech runtime. Update the app and replay the reply." else "Voice playback is unavailable. Your answer remains in chat."
            main.post { fail(playback, "engine_failed", message, canFallback = !portuguese, cause = error) }
        } catch (error: OutOfMemoryError) {
            releaseModel()
            val portuguese = playback.key.factory.selectedBackend == VoiceSpeechBackend.PORTUGUESE_CPU
            val message = if (portuguese) "Portuguese speech could not allocate audio. Close another large model and replay the reply." else "Voice playback could not allocate audio. Your answer remains in chat."
            main.post { fail(playback, "memory_pressure", message, canFallback = !portuguese, cause = error) }
        } finally {
            playback.firstPcmOrTerminal.countDown()
            performanceHint?.close()
            playback.synthesizing = false
            updateCaptionPlayback(playback)
            playback.cancelledAt?.let { stopped -> measuredSynthesis.update { it.copy(cancellationMs = SystemClock.elapsedRealtime() - stopped) } }
        }
    }

    /** One incremental SDK stream spans stable text arrivals and keeps original segment captions. */
    private fun streamReplyInput(playback: Playback, engine: VoicePhraseEngine, speed: Float, silence: VoiceQuietLimiter?): Boolean {
        val text = VoiceReplyStreamText(SystemClock::elapsedRealtime)
        playback.incrementalText = text
        val frames = VoiceStreamFrames.incremental(text.projection)
        val stream = VoiceStreamPause(frames, silence)
        val streamStart = playback.pocketCaptions?.streamStart() ?: playback.captions.streamStart()
        val timedCaptions = playback.onRange != null || playback.onTimedRange != null
        var segmentIndex = -1
        var segment = ""
        var plan: VoiceStreamingPhrasePlan? = null
        val started = SystemClock.elapsedRealtime()
        var callbackMs = 0L
        var lastProducedAt = started
        var lastDelivery = text.deliveryClockMs()
        playback.adaptive.beginStream(incrementalInput = true)
        playback.synthesizing = true
        playback.diagnostics?.synthesisStarted()
        try {
            consumeVoiceInputStream(
                engine,
                {
                    var next: String? = null
                    while (active === playback && next == null) {
                        val phrase = plan?.next(playback.adaptive.phraseWords(bufferedAudioMs(playback)))
                        if (phrase != null) {
                            playback.awaitingIncrementalText = false
                            next = text.append(segmentIndex, segment, phrase)
                            playback.pocketCaptions?.source(segmentIndex, segment)
                            updateCaptionPlayback(playback)
                        } else {
                            playback.awaitingIncrementalText = true
                            updateCaptionPlayback(playback)
                            val queued = playback.segments.next() ?: break
                            playback.awaitingIncrementalText = false
                            playback.lastProgress = SystemClock.elapsedRealtime()
                            segmentIndex++
                            segment = queued
                            plan = VoiceStreamingPhrasePlan(segment, playback.pronunciations, speed, englishFallback = true)
                        }
                    }
                    if (playback.sealed) playback.awaitingIncrementalText = false
                    next
                },
                playback.voice.speakerId,
                speed,
                { active === playback },
                if (timedCaptions) {
                    { update -> updateStreamCaptions(playback, stream, streamStart, update, text::captions) }
                } else {
                    null
                }
            ) { chunk ->
                runCatching { engine.captionAlignmentEvidence?.let { playback.measurements?.captionAlignmentObserved(it) } }
                val callbackStarted = SystemClock.elapsedRealtime()
                val productionMs = (callbackStarted - lastProducedAt).coerceAtLeast(0)
                val delivery = text.deliveryClockMs()
                val retained = synchronized(stream) {
                    val retained = stream.accept(if (playback.pocketCaptions != null) chunk.forPocketCaptionPlayback() else chunk)
                    text.observeRenderedText(chunk.wordCues, frames.frames)
                    playback.adaptive.observeStreamDelivery((delivery - lastDelivery).coerceAtLeast(0), retained.samples.size)
                    val captions = if (timedCaptions) text.captions(retained.cues) else emptyList()
                    if (captions.isEmpty()) {
                        appendStreamCaptions(playback, 0, "", streamStart, emptyList(), retained.samples.size)
                    } else {
                        captions.forEachIndexed { index, caption ->
                            appendStreamCaptions(playback, caption.segment, caption.text, streamStart, listOf(caption.cue), if (index == 0) retained.samples.size else 0)
                            runCatching {
                                playback.measurements?.captionsPrepared(caption.segment, listOf(caption.cue.range))
                                playback.measurements?.captionTimingObserved(caption.segment, caption.cue.range, caption.cue.provenance, caption.cue.revision)
                            }
                        }
                    }
                    if (timedCaptions) {
                        playback.pocketCaptions?.let { sync ->
                            text.firstPhrase(stream.retainedFrames)?.let { sync.phrase(streamStart, it) }
                            sync.displayHints(stream, streamStart, chunk, text::displayHint)
                        }
                    }
                    retained
                }
                // Frame/source mapping must exist before optional results can arrive.
                // Submit analysis before queuePcm can spend the generated lead waiting
                // for playback space; the callback never waits for acoustic inference.
                if (active === playback) runCatching { chunk.onTimelineAccepted?.invoke() }
                measuredSynthesis.update {
                    it.copy(synthesisMs = (callbackStarted - started - callbackMs).coerceAtLeast(0), generatedAudioMs = stream.retainedFrames * 1_000 / chunk.sampleRate, executionProvider = engine.executionProvider)
                }
                val accepted = if (retained.samples.isNotEmpty()) {
                    runCatching { playback.measurements?.pcmReady(productionMs, retained.samples.size, chunk.sampleRate, engine.executionEvidence) }
                    queuePcm(playback, retained.samples, chunk.sampleRate, playback.inputChars)
                } else {
                    active === playback
                }
                val returnedAt = SystemClock.elapsedRealtime()
                callbackMs += returnedAt - callbackStarted
                lastProducedAt = returnedAt
                lastDelivery = text.deliveryClockMs()
                accepted
            }
        } finally {
            runCatching { engine.captionAlignmentEvidence?.let { playback.measurements?.captionAlignmentObserved(it) } }
        }
        if (active !== playback) return false
        stream.finish()
        val finished = SystemClock.elapsedRealtime()
        playback.adaptive.endStream((text.deliveryClockMs() - lastDelivery).coerceAtLeast(0))
        playback.adaptive.observe((finished - started - callbackMs).coerceAtLeast(1), stream.retainedFrames * 1_000 / VOICE_PCM_SAMPLE_RATE)
        publishExecution(playback, engine, completedPhrase = true)
        publishFeedback(playback)
        return true
    }

    /** Pull-style engines cannot outrun the bounded PCM queue; no complete streamed waveform is retained. */
    private fun streamPhrase(playback: Playback, engine: VoicePhraseEngine, segmentIndex: Int, segment: String, text: String, ranges: List<IntRange>?, speed: Float, silence: VoiceQuietLimiter?, sourceCharacters: List<IntRange>? = null): Boolean {
        val frames = VoiceStreamFrames(text, ranges, sourceCharacters)
        val stream = VoiceStreamPause(frames, silence)
        val streamStart = playback.pocketCaptions?.streamStart() ?: playback.captions.streamStart()
        playback.pocketCaptions?.source(segmentIndex, segment)
        val timedCaptions = playback.onRange != null || playback.onTimedRange != null
        val phraseRange = if (timedCaptions && playback.pocketCaptions != null) frames.fixedPhraseRange() else null
        val started = SystemClock.elapsedRealtime()
        var callbackMs = 0L
        var lastProducedAt = started
        playback.adaptive.beginStream()
        playback.diagnostics?.synthesisStarted()
        try {
            consumeVoiceStream(
                engine,
                text,
                playback.voice.speakerId,
                speed,
                { active === playback },
                if (timedCaptions) {
                    { update ->
                        updateStreamCaptions(playback, stream, streamStart, update) { cues ->
                            cues.map { VoiceReplyStreamCaption(segmentIndex, segment, it.lexicalRange(segment)) }
                        }
                    }
                } else {
                    null
                }
            ) { chunk ->
                runCatching { engine.captionAlignmentEvidence?.let { playback.measurements?.captionAlignmentObserved(it) } }
                val callbackStarted = SystemClock.elapsedRealtime()
                val productionMs = (callbackStarted - lastProducedAt).coerceAtLeast(0)
                val retained = synchronized(stream) {
                    val retained = stream.accept(if (playback.pocketCaptions != null) chunk.forPocketCaptionPlayback() else chunk)
                    playback.adaptive.observeStreamDelivery(productionMs, retained.samples.size)
                    // Native text projection omits source ranges when captions are disabled. Its
                    // expanded speech offsets then belong to the normalized input, not the segment.
                    val captions = if (timedCaptions) retained.cues.map { it.lexicalRange(segment) } else emptyList()
                    appendStreamCaptions(playback, segmentIndex, segment, streamStart, captions, retained.samples.size)
                    if (timedCaptions) {
                        playback.pocketCaptions?.let { sync ->
                            if (phraseRange != null && stream.retainedFrames > 0 && captions.none { it.provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT }) {
                                val cue = VoiceStreamCue(phraseRange, 0, stream.retainedFrames, VoiceWordCueProvenance.SYNTHESIS_SEGMENT, finalEnd = false)
                                sync.phrase(streamStart, VoiceReplyStreamCaption(segmentIndex, segment, cue))
                            }
                            sync.displayHints(stream, streamStart, chunk) { hint ->
                                if (hint.range.first < 0 || hint.range.last >= segment.length) null else VoiceReplyStreamCaption(segmentIndex, segment, hint.lexicalRange(segment))
                            }
                        }
                        runCatching {
                            playback.measurements?.captionsPrepared(segmentIndex, captions.map { it.range })
                            captions.forEach { playback.measurements?.captionTimingObserved(segmentIndex, it.range, it.provenance, it.revision) }
                        }
                    }
                    retained
                }
                if (active === playback) runCatching { chunk.onTimelineAccepted?.invoke() }
                measuredSynthesis.update {
                    it.copy(synthesisMs = (callbackStarted - started - callbackMs).coerceAtLeast(0), generatedAudioMs = stream.retainedFrames * 1_000 / chunk.sampleRate, executionProvider = engine.executionProvider)
                }
                val accepted = if (retained.samples.isNotEmpty()) {
                    runCatching { playback.measurements?.pcmReady(productionMs, retained.samples.size, chunk.sampleRate, engine.executionEvidence) }
                    queuePcm(playback, retained.samples, chunk.sampleRate, text.length)
                } else {
                    active === playback
                }
                val returnedAt = SystemClock.elapsedRealtime()
                callbackMs += returnedAt - callbackStarted
                lastProducedAt = returnedAt
                accepted
            }
        } finally {
            runCatching { engine.captionAlignmentEvidence?.let { playback.measurements?.captionAlignmentObserved(it) } }
        }
        if (active !== playback) return false
        stream.finish()
        val finished = SystemClock.elapsedRealtime()
        playback.adaptive.endStream((finished - lastProducedAt).coerceAtLeast(0))
        val synthesisMs = (finished - started - callbackMs).coerceAtLeast(1)
        val audioMs = stream.retainedFrames * 1_000 / VOICE_PCM_SAMPLE_RATE
        playback.adaptive.observe(synthesisMs, audioMs, spokenWords = Regex("\\S+").findAll(text).count())
        publishExecution(playback, engine, completedPhrase = true)
        publishFeedback(playback)
        return true
    }

    private fun appendStreamCaptions(playback: Playback, segment: Int, text: String, streamStart: Long, cues: List<VoiceStreamCue>, frames: Int) {
        val sync = playback.pocketCaptions
        if (sync != null) {
            sync.append(segment, text, streamStart, cues, frames)
        } else {
            playback.captions.appendStream(segment, text, streamStart, cues, frames)
        }
    }

    /** Caption workers can refine a live reply, but cannot enter PCM, focus or track control. */
    private fun updateStreamCaptions(
        playback: Playback,
        stream: VoiceStreamPause,
        streamStart: Long,
        update: VoiceCaptionUpdate,
        project: (List<VoiceStreamCue>) -> List<VoiceReplyStreamCaption>
    ) {
        if (active !== playback || closed) return
        playback.captionHealth.alignmentStatus(playback.clock.routeEpoch, update.alignmentEvidence?.status?.let { value -> PocketCaptionStatus.entries.firstOrNull { it.name == value } })
        runCatching { update.alignmentEvidence?.let { playback.measurements?.captionAlignmentObserved(it) } }
        if (active !== playback || closed) return
        // Only the small frame-history read shares the producer's stream monitor.
        // Projection, replacement and observer callbacks cannot hold the next PCM packet.
        val mapped = stream.captionUpdate(update)
        if (mapped == null) {
            captionWindowDiagnostic(playback, update, if (update.wordCues.isEmpty()) "NO_ACOUSTIC_CUES" else "FRAME_MAP_REJECTED")
            return
        }
        val captions = try {
            project(mapped.cues)
        } catch (_: IllegalArgumentException) {
            captionWindowDiagnostic(playback, update, "SOURCE_MAP_REJECTED")
            return
        } catch (_: IllegalStateException) {
            captionWindowDiagnostic(playback, update, "SOURCE_MAP_REJECTED")
            return
        }
        val replacement = captions.map { (segment, text, cue) ->
            VoicePcmCue(streamStart + cue.startFrame, segment, text, cue.range, streamStart + cue.endFrame, cue.provenance, streamStart, cue.startByte, cue.endByte)
        }
        if (active !== playback || closed) return
        val observation = playback.pocketCaptions?.align(streamStart, replacement, update.replayed)
            ?: if (playback.pocketCaptions == null) {
                playback.captions.replaceStreamObserved(streamStart, mapped.startByte, mapped.endByte, replacement, replayed = update.replayed)
            } else {
                null
            }
        if (observation == null) {
            captionWindowDiagnostic(playback, update, "QUEUE_REJECTED")
            return
        }
        val observedPresentation = if (playback.pocketCaptions != null) playback.captionPresentedFrames else playback.presentedFrames
        val observedRoute = playback.clock.routeEpoch
        for (cue in replacement) playback.captionHealth.aligned(cue.healthIdentity(), cue.frame, cue.endFrame, observedPresentation, observedRoute)
        captionWindowDiagnostic(playback, update, "QUEUE_ACCEPTED", observation)
        runCatching {
            for ((segment, _, cue) in captions) {
                playback.measurements?.captionsPrepared(segment, listOf(cue.range))
                playback.measurements?.captionTimingObserved(segment, cue.range, cue.provenance)
            }
        }
    }

    /** Opt-in bounded diagnostics; never include reply text, audio or source bytes. */
    private fun captionWindowDiagnostic(playback: Playback, update: VoiceCaptionUpdate, outcome: String, observation: VoiceCaptionReplacementObservation? = null) {
        val epoch = playback.captionDiagnosticEpoch ?: return
        if (active !== playback || !AppLogRecorder.operationCaptureCurrent(epoch)) return
        val ordinal = playback.captionWindowObservations.incrementAndGet()
        if (observation != null) {
            playback.captionWindowsAccepted.incrementAndGet()
            playback.captionWordsScheduled.addAndGet(observation.queuedWords.toLong())
            playback.captionWordsExpired.addAndGet(observation.expiredWords.toLong())
        }
        if (ordinal > 32) return
        val status = update.alignmentEvidence?.status?.takeIf { value -> PocketCaptionStatus.entries.any { it.name == value } } ?: "UNOBSERVED"
        val compared = observation?.comparedEstimates ?: 0
        val minimum = observation?.minimumOnsetShiftFrames
        val maximum = observation?.maximumOnsetShiftFrames
        AppLogRecorder.recordCaptured(
            epoch,
            "VoiceTiming",
            "kokoro_caption_window · playbackId=${playback.id} · window=$ordinal · outcome=$outcome · alignmentStatus=$status" +
                " · selectedBackend=${playback.key.factory.selectedBackend.name} · windowStartFrame=${update.startFrame} · windowEndFrame=${update.endFrame}" +
                " · measuredWords=${update.wordCues.size} · captionFrameAtApply=${observation?.captionFrame ?: "unobserved"}" +
                " · presentedFrameAtObservation=${playback.presentedFrames} · scheduledWords=${observation?.queuedWords ?: "unobserved"}" +
                " · expiredWords=${observation?.expiredWords ?: "unobserved"} · sourceBlockedWords=${observation?.sourceBlockedWords ?: "unobserved"}" +
                " · recoveredWords=${observation?.recoveredWords ?: "unobserved"} · comparedEstimates=$compared" +
                " · minimumOnsetShiftMs=${minimum?.let { it * 1_000 / VOICE_PCM_SAMPLE_RATE } ?: "unobserved"}" +
                " · maximumOnsetShiftMs=${maximum?.let { it * 1_000 / VOICE_PCM_SAMPLE_RATE } ?: "unobserved"}" +
                " · alignmentElapsedMs=${update.alignmentEvidence?.elapsedMs ?: "unobserved"} · alignmentElapsedScope=ATTEMPT_CUMULATIVE"
        )
    }

    private fun captionTerminalDiagnostic(playback: Playback) {
        val epoch = playback.captionDiagnosticEpoch ?: return
        if (!AppLogRecorder.operationCaptureCurrent(epoch)) return
        val evidence = playback.captionEngine?.captionAlignmentEvidence
        val status = evidence?.status?.takeIf { value -> PocketCaptionStatus.entries.any { it.name == value } } ?: "UNOBSERVED"
        AppLogRecorder.recordCaptured(
            epoch,
            "VoiceTiming",
            "kokoro_caption_summary · playbackId=${playback.id} · alignmentStatus=$status" +
                " · selectedBackend=${playback.key.factory.selectedBackend.name}" +
                " · windowsObserved=${playback.captionWindowObservations.get()} · windowsAccepted=${playback.captionWindowsAccepted.get()}" +
                " · scheduledWords=${playback.captionWordsScheduled.get()} · expiredWords=${playback.captionWordsExpired.get()}" +
                " · estimatedCueCrossings=${playback.estimatedCueCrossings.get()} · acousticCueCrossings=${playback.acousticCueCrossings.get()}" +
                " · modelAlignedWords=${evidence?.alignedWords ?: "unobserved"} · alignmentElapsedMs=${evidence?.elapsedMs ?: "unobserved"}" +
                " · captionOffsetMs=${playback.captionOffsetMs} · clockBasis=${playback.clockBasis} · presentedFrames=${playback.presentedFrames}"
        )
    }

    /** The synthesis worker owns the phrase. A full queue applies backpressure off main. */
    private fun queuePcm(playback: Playback, samples: FloatArray, sampleRate: Int, segmentChars: Int): Boolean {
        fun offer(batch: VoicePcmSlice): Boolean {
            while (active === playback) {
                if (playback.pcm.offer(batch, POLL_MS, TimeUnit.MILLISECONDS)) {
                    playback.enqueuedFrames.addAndGet(batch.size.toLong())
                    updateCaptionPlayback(playback)
                    if (active !== playback) {
                        playback.pcm.remove(batch)
                        return false
                    }
                    playback.lastProgress = SystemClock.elapsedRealtime()
                    if (!playback.firstPcm) {
                        playback.firstPcm = true
                        runCatching { playback.measurements?.pcmQueued() }
                        playback.diagnostics?.firstPcm()
                        playback.firstPcmOrTerminal.countDown()
                        timing("first_pcm", playback, "segmentChars=$segmentChars · pcmQueueLimitMs=${KokoroPcmBatches.QUEUE_LIMIT_MS}")
                    }
                    return true
                }
            }
            return false
        }
        return KokoroPcmBatches.slices(samples, sampleRate, ::offer)
    }

    private fun play(playback: Playback, playbackAttributes: AudioAttributes, sampleRate: Int) {
        if (active !== playback) return
        try {
            val setupStarted = SystemClock.elapsedRealtime()
            val format = AudioFormat.Builder().setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            val minBytes = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            check(minBytes > 0)
            val track = AudioTrack.Builder().setAudioAttributes(playbackAttributes).setAudioFormat(format)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(minBytes, sampleRate * 2)).build()
            try {
                check(track.state == AudioTrack.STATE_INITIALIZED)
                val registered = playback.trackLock.withLock {
                    if (active !== playback) return@withLock false
                    playback.track = track
                    if (playback.focusState.ducked) track.setVolume(0.2f)
                    true
                }
                if (!registered) return
                val setupMs = SystemClock.elapsedRealtime() - setupStarted
                playback.diagnostics?.preparation("AUDIO_TRACK_SETUP", setupMs)
                runCatching { playback.measurements?.preparationPhase("AUDIO_TRACK_SETUP", setupMs) }
                playback.firstPcmOrTerminal.await()
                if (active !== playback) return
                observeUnderruns(track, playback, "startup")
                writeReply(track, playback, sampleRate)
            } finally {
                playback.trackLock.withLock {
                    observeUnderruns(track, playback, force = true)
                    playback.track = null
                    playback.trackPrimed = false
                    silence(track)
                    track.release()
                }
            }
            main.post {
                if (active === playback) {
                    end(playback, "complete")
                    playback.complete()
                }
            }
        } catch (error: Exception) {
            main.post { fail(playback, "audio_failed", "Voice audio output stopped. Your answer remains in chat.", cause = error) }
        }
    }

    private data class PcmEnergy(val startFrame: Long, val endFrame: Long, val level: Float)

    private fun publishExecution(playback: Playback, engine: VoicePhraseEngine, completedPhrase: Boolean = false) {
        val evidence = engine.executionEvidence ?: return
        publishExecutionEvidence(playback, evidence, completedPhrase)
    }

    private fun publishExecutionEvidence(playback: Playback, evidence: VoiceSpeechExecutionEvidence, completedPhrase: Boolean = false) {
        if (active !== playback) return
        playback.diagnostics?.selectedSpeechBackend(evidence.selectedBackend.name)
        measuredSynthesis.update { it.copy(executionEvidence = evidence) }
        timing("execution", playback, evidence.diagnostics().entries.joinToString(" · ") { (key, value) -> "$key=$value" })
        if (evidence.failure != null && evidence.effectiveProvider == "cpu" && evidence.failedProvider in setOf("qnn-gpu", "qnn-htp")) {
            if (playback.nativeFallback == null) {
                val failure = VoicePlaybackFailure(
                    "The selected accelerator could not prepare or execute this phrase.",
                    code = if (evidence.failureStage == VoiceSpeechStage.SYNTHESIS) "SYNTHESIS_FAILED" else "ENGINE_FAILED",
                    sourceProvider = evidence.failedProvider,
                    requestedBackend = evidence.selectedBackend.name,
                    stage = if (evidence.failureStage == VoiceSpeechStage.SYNTHESIS) VoicePlaybackFailureStage.SYNTHESIS else VoicePlaybackFailureStage.PREPARATION
                )
                playback.nativeFallback = failure
                playback.diagnostics?.playbackFallback(failure, "STARTED", "KOKORO_CPU")
            }
            if (completedPhrase && evidence.verifiedAudio && !playback.nativeFallbackSucceeded) {
                playback.nativeFallbackSucceeded = true
                playback.diagnostics?.playbackFallback(requireNotNull(playback.nativeFallback), "SUCCEEDED", "KOKORO_CPU")
            }
        }
    }

    private fun bufferedAudioMs(playback: Playback): Long =
        (playback.enqueuedFrames.get() - playback.consumedFrames.get()).coerceAtLeast(0) * 1_000 / VOICE_PCM_SAMPLE_RATE

    private fun speechProducerPending(playback: Playback): Boolean {
        val waitingForWords = playback.awaitingIncrementalText && playback.incrementalText?.allSubmittedTextRendered() == true
        return !playback.segments.isEmpty() || playback.synthesizing && !waitingForWords
    }

    private fun updateCaptionPlayback(playback: Playback) {
        if (active !== playback) return
        playback.captionEngine?.updateCaptionPlaybackState(
            VoiceCaptionPlaybackState(
                bufferedAudioMs(playback),
                playback.adaptive.bufferMs().toLong(),
                !playback.synthesisDone && speechProducerPending(playback),
                replyPending = !playback.synthesisDone,
                presentedFrame = playback.captionPresentedFrames,
                observedAtNanos = playback.captionObservedAtNanos,
                acceptedFrame = playback.writtenFrames.get()
            )
        )
    }

    private fun publishFeedback(playback: Playback) {
        if (active !== playback) return
        val buffered = bufferedAudioMs(playback)
        measuredSynthesis.update {
            it.copy(
                bufferedAudioMs = buffered,
                suggestedFollowUpWords = playback.adaptive.phraseWords(buffered),
                bufferMs = playback.adaptive.bufferMs(startup = !playback.firstFrame),
                productionRatio = playback.adaptive.ratio(),
                predictedNextSynthesisMs = playback.adaptive.predictedSynthesisMs(startup = !playback.firstFrame),
                route = playback.route,
                clockBasis = playback.clockBasis,
                underruns = playback.underruns ?: playback.bufferRestarts,
                captionHealth = playback.captionHealth.snapshot(playback.captionAlignmentEnabled && playback.key.factory.hasAcousticWordTiming, playback.captionEngine?.captionWorkState)
            )
        }
    }

    /** Suspend the output worker without flushing PCM or polling a full hardware buffer. */
    private fun awaitResume(playback: Playback): Boolean {
        if (playback.userPaused) {
            playback.trackLock.withLock {
                while (active === playback && playback.userPaused) playback.resumed.await()
            }
        }
        return active === playback
    }

    private fun writeReply(track: AudioTrack, playback: Playback, sampleRate: Int) {
        var gain: VoiceSpeechGain? = null
        // Transform only the next 20 ms on this worker. Captions analyze the original
        // synthesis amplitude; trimming and timing are finalized before this stage.
        // Frame coordinates stay untouched; edits reach a partially written batch.
        val audible = FloatArray((sampleRate / 50).coerceAtLeast(1))
        var framesWritten = 0L
        var playing = false
        var drainedAt: Long? = null
        var drainedFrame = 0L
        while (awaitResume(playback)) {
            val first = playback.pcm.poll(POLL_MS, TimeUnit.MILLISECONDS)
            if (first == null) {
                val consumed = playedFrames(track, playback)
                if (playback.userPaused) continue
                if (playback.synthesisDone && playback.pcm.isEmpty()) {
                    playback.pocketCaptions?.finishInput()
                    val complete = playback.drain.complete(framesWritten, consumed, playback.presentedFrames, SystemClock.elapsedRealtime(), playback.captionOffsetMs) {
                        track.setStartThresholdInFrames(1)
                    }
                    if (complete) {
                        // A final short reply may have no advancing clock left to
                        // trigger another caption refresh. Deliver without waiting.
                        playedFrames(track, playback, terminalCaptionRefresh = true)
                        return
                    }
                    continue
                }
                if (playing && VoicePlaybackClock.drained(framesWritten, consumed, playback.presentedFrames)) {
                    // A hardware timestamp can trail the consumed head. Keep its tail
                    // moving before pausing, otherwise a late end-of-input seals a
                    // paused clock that can never reach the completion boundary.
                    observeUnderruns(track, playback, "active")
                    playback.trackLock.withLock {
                        if (active === playback) track.pause()
                        playback.clockInterrupted.set(true)
                        playback.trackPrimed = false
                    }
                    playing = false
                    playback.refilling = true
                    drainedAt = SystemClock.elapsedRealtime()
                    drainedFrame = framesWritten
                    measuredSynthesis.update { it.copy(bufferState = "refilling") }
                    playback.adaptive.underrun(producerPending = speechProducerPending(playback))
                    publishFeedback(playback)
                }
                continue
            }
            if (!playing) awaitReserve(playback, track, sampleRate, drainedAt)
            // Software reserves cover synthesis latency; hardware buffering remains small
            // enough for prompt interruption and cannot exceed this track's capacity.
            val requestedFrames = (sampleRate * playback.performance.bufferMs / 1_000).coerceAtLeast(1)
            val primeFrames = minOf(track.bufferCapacityInFrames, requestedFrames)
            val batches = if (playing) listOf(first) else KokoroPcmBatches.primeReady(playback.pcm, first, primeFrames)
            var startThreshold = minOf(primeFrames, batches.sumOf { it.size })
            var primeWritten = 0
            if (!playing) {
                val effectiveBuffer = track.setBufferSizeInFrames(minOf(track.bufferCapacityInFrames, maxOf(startThreshold * 2, requestedFrames)))
                    .takeIf { it > 0 } ?: track.bufferSizeInFrames
                check(effectiveBuffer > 0)
                // A route change can shrink the writable buffer. Waiting to prime its
                // previous capacity would block the first play request indefinitely.
                startThreshold = minOf(startThreshold, effectiveBuffer)
                startThreshold = minOf(startThreshold, track.setStartThresholdInFrames(startThreshold))
            }
            for (batch in batches) {
                var offset = 0
                var preparedSize = 0
                var preparedOffset = 0
                while (offset < batch.size) {
                    if (!awaitResume(playback)) return
                    if (preparedOffset == preparedSize) {
                        preparedSize = minOf(audible.size, batch.size - offset)
                        preparedOffset = 0
                        val volume = speechVolume
                        val processor = gain ?: VoiceSpeechGain(volume, sampleRate).also { gain = it }
                        processor.apply(batch.samples, batch.offset + offset, preparedSize, volume, audible)
                    }
                    val written = playback.trackLock.withLock {
                        if (active !== playback) return
                        track.write(audible, preparedOffset, preparedSize - preparedOffset, AudioTrack.WRITE_NON_BLOCKING).also { count ->
                            if (count > 0 && !playback.firstTrackWrite) {
                                playback.firstTrackWrite = true
                                runCatching { playback.measurements?.firstAudioTrackWrite() }
                            }
                            if (!playing && primeWritten + count >= startThreshold) {
                                playback.trackPrimed = true
                                if (!playback.held) {
                                    track.play()
                                    runCatching { playback.measurements?.trackPlayRequested() }
                                }
                                drainedAt?.let { drained ->
                                    playback.bufferRestarts++
                                    val refillMs = SystemClock.elapsedRealtime() - drained
                                    playback.longestRefillMs = maxOf(playback.longestRefillMs, refillMs)
                                    if (!playback.held) playback.measurements?.refillAt(drainedFrame, refillMs)
                                }
                                drainedAt = null
                                playback.queuedAudio = true
                                playing = true
                                playback.refilling = false
                                measuredSynthesis.update { it.copy(bufferState = "playing") }
                            }
                        }
                    }
                    check(written >= 0)
                    if (written == 0) {
                        Thread.sleep(POLL_MS)
                    } else {
                        var squared = 0.0
                        var measured = 0
                        val stride = (written / 64).coerceAtLeast(1)
                        for (i in preparedOffset until preparedOffset + written step stride) {
                            val sample = audible[i]
                            squared += sample * sample
                            measured++
                        }
                        val startFrame = framesWritten
                        preparedOffset += written
                        offset += written
                        primeWritten += written
                        framesWritten += written
                        playback.writtenFrames.set(framesWritten)
                        playback.energyWindows.addLast(PcmEnergy(startFrame, framesWritten, kotlin.math.sqrt(squared / measured).toFloat()))
                        if (playback.energyWindows.size > 512) playback.energyWindows.removeFirst()
                        playback.lastProgress = SystemClock.elapsedRealtime()
                    }
                    playedFrames(track, playback)
                }
            }
        }
    }

    /** Wait with the bounded queue intact. Moving it into a second list would double its limit. */
    private fun awaitReserve(playback: Playback, track: AudioTrack, sampleRate: Int, drainedAt: Long?) {
        val startup = !playback.firstFrame
        val phase = if (startup) "startup" else "refill"
        measuredSynthesis.update { it.copy(bufferState = if (startup) "preparing" else "refilling") }
        val started = SystemClock.elapsedRealtime()
        val starvedMs = drainedAt?.let { started - it } ?: 0L
        var proposedWait = 0L
        var waitMs = 0L
        var target = 0L
        fun refreshTarget(): Long {
            proposedWait = playback.adaptive.primeWaitMs(startup, starvedMs, bufferedAudioMs(playback))
            // A slower SDK delivery can arrive while this reserve is waiting. Use
            // the new measured cadence, but never restart the elapsed wait or its
            // absolute first-audio budget after model preparation.
            waitMs = if (startup) VoiceAdaptivePlayback.startupWaitMs(started - playback.startedAt, proposedWait) else proposedWait
            target = sampleRate.toLong() * playback.adaptive.bufferMs(startup) / 1_000
            return target
        }
        refreshTarget()
        val exit = KokoroPcmBatches.awaitReserve(
            queue = playback.pcm,
            targetFrames = ::refreshTarget,
            acceptedFrames = { playback.enqueuedFrames.get() - playback.consumedFrames.get() },
            canWait = { active === playback && !playback.synthesisDone },
            producerPending = { speechProducerPending(playback) },
            deadlineReached = { SystemClock.elapsedRealtime() - started >= waitMs },
            nativeReserveExit = {
                val now = SystemClock.elapsedRealtime()
                playback.nativePhrase?.let { phrase ->
                    playback.adaptive.nativeReserveExit(bufferedAudioMs(playback), waitMs - (now - started), now - phrase.startedAt, phrase.words)
                }
            },
            poll = {
                playedFrames(track, playback)
                Thread.sleep(POLL_MS)
            }
        )
        val reason = when (exit) {
            VoicePcmReserveExit.STOPPED -> if (playback.synthesisDone) "producer_done" else "cancelled"
            VoicePcmReserveExit.DEADLINE -> if (waitMs < proposedWait) "first_audio_budget" else "deadline"
            else -> exit.name.lowercase(java.util.Locale.ROOT)
        }
        if (startup && playback.pocketCaptions != null) {
            val identity = playback.captionIdentity
            var remaining = playback.captionStartupBudget.request(
                identity,
                System.nanoTime(),
                alignerResident = playback.captionAlignmentEnabled && playback.captionEngine?.captionWorkState?.modelResident == true,
                playbackStarted = playback.firstFrame || playback.firstTrackWrite
            )
            // One optional allowance for this playback. No cold model wait, retry
            // replenishment, mid-stream hold or audio speed adjustment is allowed.
            while (remaining > 0 &&
                active === playback &&
                !playback.held &&
                playback.pocketCaptions.diagnostics().acceptedWords == 0L &&
                !playback.pocketCaptions.hasDisplayHint()
            ) {
                Thread.sleep(minOf(POLL_MS, (remaining / 1_000_000).coerceAtLeast(1)))
                remaining = playback.captionStartupBudget.remaining(identity, System.nanoTime())
            }
            playback.captionStartupBudget.release(identity)
        }
        runCatching {
            playback.measurements?.reserveCompleted(phase, SystemClock.elapsedRealtime() - started, target * 1_000 / sampleRate, bufferedAudioMs(playback), reason)
        }
    }

    private fun loadModel(key: ModelKey): LoadedModel = VoiceNativeEngineGate.exclusive { loadModelExclusive(key) }

    private fun reusableModel(key: ModelKey): LoadedModel? = loaded?.takeIf {
        it.key.sameResident(key) && (it.engine as? VoiceFailoverPhraseEngine)?.canReuse != false
    }

    private fun readLexicon(name: String): Set<String> {
        preparedLexicon?.takeIf { it.first == name }?.let { return it.second }
        val words = File(models.modelDirectory(), name).useLines(block = KokoroLexicon::words)
        val missing = KokoroLexicon.missingRequiredWords(words)
        AppLogRecorder.record("VoiceEngine", "kokoro_lexicon · lexicon=$name · entries=${words.size} · missingRequiredWords=$missing · projectionVersion=2")
        if (missing != 0) throw LexiconUnavailable()
        preparedLexicon = name to words
        return words
    }

    private fun loadModelExclusive(key: ModelKey): LoadedModel {
        check(!closed)
        check(quarantinedModel == null && quarantinedPreparation == null) { "Previous native speech retirement failed; restart the app before opening another model." }
        reusableModel(key)?.let {
            key.factory.prepareForPlayback(it.engine)
            return it
        }
        releaseModel()
        check(quarantinedModel == null && quarantinedPreparation == null) { "Previous native speech retirement failed; restart the app before opening another model." }
        // Installation state is a UI snapshot. The lease below or the selected factory
        // verifies the files and owns their lifetime on the playback thread.
        val leasedKokoroAssets = key.factory.requiresKokoroAssets
        if (leasedKokoroAssets) check(models.acquireUse()) { "Install or repair the selected Kokoro model in Voice settings." }
        val engineId = java.util.UUID.randomUUID().toString()
        val started = SystemClock.elapsedRealtime()
        val preparation = VoicePreparationObservation(key.factory, engineId)
        var preparationFailure: Throwable? = null
        var prepared = false
        runCatching { preparationDiagnostics("VoiceEngine", "speech_preparation_start · operationId=$engineId · engineId=$engineId · selectedBackend=${key.factory.selectedBackend.name} · threads=${key.threads}", "I") }
        try {
            val directory = if (leasedKokoroAssets) models.modelDirectory() else application.noBackupFilesDir
            val words = if (leasedKokoroAssets) readLexicon(key.lexicon) else emptySet()
            val engine = try {
                openingFactory = key.factory
                openingPreparation = preparation
                key.factory.create(directory, key.lexicon, key.threads)
            } finally {
                openingPreparation = null
                openingFactory = null
            }
            return LoadedModel(key, engine, words, leasedKokoroAssets).also {
                loaded = it
                prepared = true
            }
        } catch (error: Throwable) {
            preparationFailure = error
            // Preserve CancellationException identity. The owning executor boundary can
            // finish cancellation without converting it to synthesis failure or fallback.
            throw error
        } finally {
            if (loaded == null) {
                if (key.factory.nativeCleanupPending) {
                    // A factory may have opened native weights before preparation failed.
                    // Keep both the factory's failed owner and the surrounding asset lease.
                    quarantinedPreparation = key.factory
                } else if (leasedKokoroAssets) {
                    models.releaseUse()
                }
            }
            runCatching {
                val (message, level) = preparation.terminal(preparationFailure, prepared, key.factory.nativeCleanupPending, SystemClock.elapsedRealtime() - started)
                preparationDiagnostics("VoiceEngine", message, level)
            }
        }
    }

    private fun playedFrames(track: AudioTrack, playback: Playback, terminalCaptionRefresh: Boolean = false): Long {
        val head = Integer.toUnsignedLong(track.playbackHeadPosition)
        if (head < playback.lastPlaybackHead && playback.lastPlaybackHead - head > (1L shl 31)) playback.playbackHeadWraps++
        playback.lastPlaybackHead = head
        val frames = (playback.playbackHeadWraps shl 32) + head
        playback.consumedFrames.set(frames)
        updateCaptionPlayback(playback)
        val now = SystemClock.elapsedRealtime()
        val route = track.routedDevice
        if (route == null && playback.routeId != -1) {
            playback.routeId = -1
            playback.route = "unknown"
            playback.captionRouteKey = null
            playback.clock.routeChanged()
            playback.captionHealth.route(playback.clock.routeEpoch)
            runCatching { playback.measurements?.outputRouteIdentity(null) }
            publishFeedback(playback)
        } else if (route != null && (route.id != playback.routeId || captionCalibration.usesSavedRoutes && routeCalibration.hasPending)) {
            val changed = route.id != playback.routeId
            playback.routeId = route.id
            playback.route = routeName(route.type)
            val address = runCatching { route.address }.getOrDefault("")
            val product = runCatching { route.productName.toString() }.getOrDefault("")
            val routeKey = VoiceCaptionRouteIdentity.key(playback.route, route.type, address, product, VOICE_PCM_SAMPLE_RATE)
            playback.captionRouteKey = routeKey
            if (changed) {
                playback.clock.routeChanged()
                playback.captionHealth.route(playback.clock.routeEpoch)
            }
            playback.captionOffsetMs = captionCalibration.resolve(captionOffset) {
                val resolved = routeCalibration.observed(routeKey) {
                    calibration.getInt(routeKey, calibration.getInt("caption:${playback.route}", captionOffset))
                }
                persistCaptionCalibration(resolved.write)
                resolved.offsetMs
            }
            runCatching {
                playback.measurements?.calibration(playback.route, playback.captionOffsetMs, playback.clock.routeEpoch)
                playback.measurements?.outputRouteIdentity(VoiceCaptionRouteIdentity.observedRoute(routeKey, address, product))
            }
            measuredSynthesis.update { it.copy(captionOffsetMs = playback.captionOffsetMs) }
            timing(if (changed) "route_changed" else "caption_calibrated", playback, "route=${playback.route} · captionOffsetMs=${playback.captionOffsetMs}")
            publishFeedback(playback)
        }
        val trackPlaying = !playback.held && track.playState == AudioTrack.PLAYSTATE_PLAYING
        val interrupted = playback.clockInterrupted.getAndSet(false)
        val probe = playback.clock.timestampDue(now, trackPlaying, interrupted)
        // getTimestamp leaves the supplied object unchanged on failure. Never feed
        // a previous sample back into acquisition as if Android had advanced it.
        val observed = probe && runCatching { track.getTimestamp(playback.timestamp) }.getOrDefault(false)
        val observedAtNanos = System.nanoTime()
        val position = playback.clock.position(
            frames,
            playback.timestamp.framePosition.takeIf { observed },
            playback.timestamp.nanoTime.takeIf { observed },
            observedAtNanos,
            trackPlaying,
            interrupted,
            acceptedFrames = playback.writtenFrames.get(),
            probeAtMs = now.takeIf { probe },
            speed = playback.playbackSpeed
        )
        playback.clockBasis = position.basis
        val previousPresented = playback.presentedFrames
        val presented = position.frames
        playback.presentedFrames = presented
        playback.captionPresentedFrames = position.captionFrames
        playback.captionObservedAtNanos = observedAtNanos
        updateCaptionPlayback(playback)
        observeUnderruns(track, playback)
        if (now - playback.lastFeedbackUpdate >= 100) {
            playback.lastFeedbackUpdate = now
            publishFeedback(playback)
        }
        if (presented > 0 && now - playback.lastEnergyUpdate >= 34 && active === playback) {
            while (playback.energyWindows.firstOrNull()?.let { it.endFrame <= presented } == true) playback.energyWindows.removeFirst()
            val level = playback.energyWindows.firstOrNull()?.takeIf { presented >= it.startFrame }?.level ?: 0f
            playback.lastEnergyUpdate = now
            main.post { if (active === playback && !playback.userPaused) measuredOutput.value = playback.focusState.outputLevel(level) }
        }
        if (presented > 0 && !playback.firstFrame) {
            playback.firstFrame = true
            runCatching { playback.measurements?.firstPresented(position.basis, playback.route) }
            playback.diagnostics?.firstAudio(if (position.basis == "audio_timestamp") VoiceDiagnosticTrace.FirstAudio.AUDIO_TIMESTAMP else VoiceDiagnosticTrace.FirstAudio.PLAYBACK_HEAD)
            measuredSynthesis.update { it.copy(firstAudioMs = now - playback.startedAt, clockBasis = position.basis, route = playback.route) }
            timing("first_audio", playback, "clockBasis=${position.basis}")
            main.post {
                if (!closed && active === playback) playback.audioStarted?.invoke()
            }
        }
        if (playback.pocketCaptions != null) {
            presentPocketCaptions(playback, position, observedAtNanos, now, trackPlaying, terminalCaptionRefresh)
            return frames
        }
        val accepted = playback.enqueuedFrames.get()
        val requireVerifiedWordTiming = playback.key.factory.selectedBackend.let {
            it == VoiceSpeechBackend.POCKET_CPU || it == VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU || it.isCompiledPocket
        }
        val advancing = VoicePlaybackClock.captionsMayConsume(position, previousPresented, playback.drain.startedAt != null)
        val captionFrames = if (advancing) {
            maxOf(
                playback.lastCaptionFrame,
                VoicePlaybackClock.captionFrames(
                    presented,
                    VOICE_PCM_SAMPLE_RATE,
                    playback.captionOffsetMs,
                    playback.drain.startedAt?.let { now - it } ?: 0,
                    accepted,
                    limitToPresented = requireVerifiedWordTiming
                )
            )
        } else {
            playback.lastCaptionFrame
        }
        playback.lastCaptionFrame = captionFrames
        // A late cue can describe audio already presented at a stationary playhead.
        // Reconcile only within that observed position, outside focus pauses and refills.
        val reconcilePresentedCue = trackPlaying &&
            !interrupted &&
            !playback.held &&
            !playback.refilling &&
            playback.clock.hasPresentedSinceInterruption() &&
            captionFrames in 1L..presented
        // Neither an ahead calibration offset nor newly generated PCM may move a
        // paused word. A refill may only clear an already-presented finalized word;
        // an explicit focus pause retains its current caption until focus returns.
        val onWordCrossed: ((VoicePcmCue) -> Unit)? = if (playback.measurements != null || playback.captionDiagnosticEpoch != null) {
            { cue ->
                playback.measurements?.captionClockCrossed(cue.segment, cue.range)
                if (playback.captionDiagnosticEpoch != null) {
                    when (cue.provenance) {
                        VoiceWordCueProvenance.ESTIMATED -> playback.estimatedCueCrossings.incrementAndGet()
                        VoiceWordCueProvenance.FORCED_ALIGNMENT, VoiceWordCueProvenance.ASR_ALIGNMENT -> playback.acousticCueCrossings.incrementAndGet()
                        else -> Unit
                    }
                }
                Unit
            }
        } else {
            null
        }
        val changedCue = if (!advancing && reconcilePresentedCue) {
            playback.captions.reconcilePresented(captionFrames, presented, onWordCrossed)
        } else {
            playback.captions.consumed(
                captionFrames,
                advancing,
                completedThrough = minOf(captionFrames, presented).takeIf { playback.refilling && !playback.held },
                onWordCrossed = onWordCrossed
            )
        }
        val canAdvance = VoicePlaybackClock.captionsAdvancing(position.presenting, presented, captionFrames, accepted, playback.drain.startedAt != null)
        val refresh = VoicePlaybackClock.captionRefreshRequired(
            changedCue != null,
            playback.captionPlaying,
            canAdvance,
            now,
            playback.lastCaptionUpdate,
            routeChanged = playback.lastCaptionRouteEpoch != playback.clock.routeEpoch,
            terminal = terminalCaptionRefresh
        )
        playback.captionPlaying = canAdvance
        if (refresh) {
            val acousticTimingSelected = playback.captionAlignmentEnabled && playback.key.factory.hasAcousticWordTiming
            val presentation = if (requireVerifiedWordTiming && playback.onTimedRange != null) {
                playback.captions.pocketPresentation(
                    presented,
                    acousticTimingSelected,
                    terminal = terminalCaptionRefresh || playback.drain.startedAt != null
                )
            } else {
                playback.captions.active()?.let { VoicePcmPresentation(it) }
            }
            presentation?.let { selected ->
                val cue = selected.cue
                playback.lastCaptionUpdate = now
                playback.lastCaptionRouteEpoch = playback.clock.routeEpoch
                val snapshot = VoiceCaptionTiming(
                    playback.id, cue.frame, cue.endFrame, captionFrames, VOICE_PCM_SAMPLE_RATE,
                    observedAtNanos, canAdvance, playback.clock.routeEpoch,
                    maxOf(captionFrames, accepted), cue.provenance, cue.reconcilesEstimate,
                    acousticWordTimingSelected = acousticTimingSelected,
                    rawPresentedFrame = presented,
                    completedWordRange = cue.completedWordRange,
                    retractsWord = cue.retractsWord,
                    requireVerifiedWordTiming = requireVerifiedWordTiming,
                    estimatedFallback = selected.estimatedFallback
                )
                val timed = playback.onTimedRange
                if (timed != null) {
                    if (playback.captionDelivery.offer(CaptionDelivery(cue, snapshot))) {
                        main.post {
                            val delivery = playback.captionDelivery.take()
                            if (delivery != null && active === playback && !closed && delivery.timing.routeEpoch == playback.clock.routeEpoch) {
                                val latest = delivery.cue
                                observeCaptionDelivery(playback, latest, delivery.timing)
                                timed(latest.segment, latest.text, latest.range, delivery.timing)
                            }
                        }
                    }
                } else {
                    main.post {
                        if (active === playback && !closed && snapshot.routeEpoch == playback.clock.routeEpoch) {
                            observeCaptionDelivery(playback, cue, snapshot)
                            if (changedCue != null) playback.onRange?.invoke(cue.segment, cue.text, cue.range)
                        }
                    }
                }
            }
        }
        return frames
    }

    private fun presentPocketCaptions(playback: Playback, position: VoicePlaybackPosition, observedAtNanos: Long, now: Long, trackPlaying: Boolean, terminal: Boolean) {
        val sync = playback.pocketCaptions ?: return
        val transport = when {
            playback.held -> CaptionTransport.PAUSED
            playback.refilling -> CaptionTransport.BUFFERING
            playback.drain.startedAt != null -> CaptionTransport.DRAINING
            !trackPlaying -> CaptionTransport.PREPARING
            else -> CaptionTransport.PLAYING
        }
        val accepted = playback.writtenFrames.get()
        val snapshot = sync.present(position, accepted, observedAtNanos, playback.clock.routeEpoch, transport, terminal, playback.captionOffsetMs)
        val previous = playback.lastCaptionSnapshot
        val changed = previous == null ||
            previous.cueId != snapshot.cueId ||
            previous.segment != snapshot.segment ||
            previous.precision != snapshot.precision ||
            previous.heldLastWord != snapshot.heldLastWord ||
            previous.clockEpoch != snapshot.clockEpoch ||
            previous.routeEpoch != snapshot.routeEpoch ||
            previous.transport != snapshot.transport ||
            previous.phraseRange != snapshot.phraseRange
        playback.lastCaptionSnapshot = snapshot
        playback.captionPlaying = position.captionPresenting && transport in setOf(CaptionTransport.PLAYING, CaptionTransport.DRAINING)
        if (!changed && !terminal && now - playback.lastCaptionUpdate < VOICE_CAPTION_REFRESH_INTERVAL_MS) return
        val (cue, timing) = snapshot.voiceTiming(VOICE_PCM_SAMPLE_RATE, accepted, position.captionFrames.coerceIn(0, accepted)) ?: return
        playback.lastCaptionUpdate = now
        playback.lastCaptionRouteEpoch = snapshot.routeEpoch
        if (changed && snapshot.precision == CaptionPrecision.WORD_ALIGNED && !snapshot.heldLastWord) {
            runCatching { playback.measurements?.captionClockCrossed(cue.segment, cue.range) }
            playback.acousticCueCrossings.incrementAndGet()
        } else if (changed && snapshot.precision == CaptionPrecision.ESTIMATED_WORD) {
            playback.estimatedCueCrossings.incrementAndGet()
        }
        if (playback.captionDelivery.offer(CaptionDelivery(cue, timing))) {
            main.post {
                val delivery = playback.captionDelivery.take() ?: return@post
                if (active !== playback ||
                    closed ||
                    delivery.timing.routeEpoch != playback.clock.routeEpoch ||
                    delivery.timing.captionSyncClockEpoch != sync.snapshot().clockEpoch
                ) {
                    return@post
                }
                val latest = delivery.cue
                observeCaptionDelivery(playback, latest, delivery.timing)
                val timed = playback.onTimedRange
                if (timed != null) {
                    timed(latest.segment, latest.text, latest.range, delivery.timing)
                } else {
                    // Legacy callbacks carry no provenance, so never promote a visual hint.
                    playback.onRange?.invoke(latest.segment, latest.text, latest.range.takeIf { delivery.timing.captionSyncPrecision == CaptionPrecision.WORD_ALIGNED && delivery.timing.allowsWordHighlight() } ?: IntRange.EMPTY)
                }
            }
        }
    }

    private fun observeCaptionDelivery(playback: Playback, cue: VoicePcmCue, timing: VoiceCaptionTiming) {
        if (cue.range.isEmpty()) return
        if (timing.captionSyncPrecision == CaptionPrecision.PHRASE_ONLY) {
            if (playback.onTimedRange != null && timing.captionSyncPhraseRange == cue.range) {
                playback.captionHealth.phraseDelivered(
                    cue.healthIdentity(),
                    timing.routeEpoch,
                    timing.playing && !playback.held && !playback.refilling
                )
            }
            return
        }
        if (timing.captionSyncPrecision != null && (!timing.allowsWordHighlight() || timing.captionSyncHeldWord)) return
        playback.captionHealth.presented(
            cue.healthIdentity(),
            cue.provenance,
            cue.frame,
            cue.endFrame,
            when (timing.captionSyncPrecision) {
                CaptionPrecision.ESTIMATED_WORD -> timing.presentedFrame
                null -> maxOf(timing.rawPresentedFrame ?: timing.presentedFrame, playback.presentedFrames)
                else -> timing.rawPresentedFrame ?: timing.presentedFrame
            },
            timing.routeEpoch,
            timing.playing && playback.captionPlaying == true && !playback.held
        )
    }

    private fun routeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "bluetooth"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "usb"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired"
        else -> "type_$type"
    }

    private fun timing(stage: String, playback: Playback, detail: String = "") {
        val fields = if (detail.isBlank()) "" else " · $detail"
        AppLogRecorder.record(
            "VoiceTiming",
            "kokoro_$stage · playbackId=${playback.id} · nativeOperationId=${playback.id} · runId=${playback.runId ?: "not_recorded"} · voice=${playback.voice.name} · threads=${playback.key.threads} · durationMs=${SystemClock.elapsedRealtime() - playback.startedAt}$fields"
        )
    }

    private fun silence(track: AudioTrack) {
        runCatching { track.pause() }
        runCatching { track.flush() }
    }

    private fun observeUnderruns(track: AudioTrack, playback: Playback, observedPhase: String? = null, force: Boolean = false) = playback.trackLock.withLock {
        val now = SystemClock.elapsedRealtime()
        if (observedPhase == null && !force && (playback.measurements == null || now - playback.lastUnderrunObservation < 100)) return@withLock
        playback.lastUnderrunObservation = now
        val total = runCatching { track.underrunCount }.getOrNull()?.takeIf { it >= 0 }
        playback.underruns = total?.let { maxOf(it, playback.underruns ?: 0) } ?: playback.underruns
        if (total == null) return@withLock
        if (!playback.underrunsAvailable) {
            playback.underrunsAvailable = true
            for (phase in listOf("startup", "active", "refill", "draining", "paused", "cancelled")) {
                runCatching { playback.measurements?.underrunObserved(0, phase) }
            }
        }
        val delta = playback.underrunCounter.observe(total)
        if (delta > 0) {
            val phase = observedPhase ?: VoicePlaybackUnderruns.phase(
                playback.firstFrame,
                playback.synthesisDone,
                playback.enqueuedFrames.get(),
                playback.consumedFrames.get(),
                playback.refilling,
                playback.held
            )
            runCatching { playback.measurements?.underrunObserved(delta, phase) }
        }
    }

    private fun releaseModel() {
        // The synthesis worker is the single owner. An empty teardown must not queue behind capture.
        if (loaded == null) return
        VoiceNativeEngineGate.exclusive {
            val model = loaded ?: return@exclusive
            loaded = null
            val failure = runCatching { model.engine.close() }.exceptionOrNull()
            if (failure == null) {
                if (model.leasedKokoroAssets) models.releaseUse()
            } else {
                quarantinedModel = model
                AppLogRecorder.record("VoiceEngine", "kokoro_release_failed · type=${failure.javaClass.simpleName}", "W")
            }
        }
    }

    override fun releaseWarmModel() = releaseWarmModelWhenRetired(null)

    override fun releaseWarmModel(completed: () -> Unit) = releaseWarmModelWhenRetired(completed)

    private fun releaseWarmModelWhenRetired(completed: (() -> Unit)?) {
        if (closed) return
        preparingForAnswer = null
        val acquisitionEpoch = modelAcquisitionEpoch.get()
        warmupGeneration++
        warmupRequest = null
        silentWarmup.cancel()
        cancelPendingPreparation(origin = VoicePreparationCancellationOrigin.MODEL_RELEASE_REQUESTED)
        if (calibrating) {
            calibrationTicket++
            runCatching { loaded?.engine?.cancel() }
        }
        try {
            synthesis.execute {
                preparedLexicon = null
                releaseModel()
                if (completed != null) {
                    try {
                        // The microphone/benchmark owner also needs the previous
                        // AudioTrack worker to leave its finally block first.
                        output.execute {
                            main.post {
                                if (!closed &&
                                    modelAcquisitionEpoch.get() == acquisitionEpoch &&
                                    active == null &&
                                    !calibrating &&
                                    loaded == null &&
                                    quarantinedModel == null &&
                                    quarantinedPreparation == null &&
                                    !speechFactory.nativeCleanupPending
                                ) {
                                    completed()
                                }
                            }
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        // A concurrent close owns retirement; it cannot acknowledge this handoff.
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // A concurrent close owns retirement; the caller retains its handoff lease.
        }
    }

    private fun end(playback: Playback, reason: String, cancellationOrigin: String? = null, cancelPreparation: Boolean = true) {
        if (active !== playback) return
        playback.cancelledAt = SystemClock.elapsedRealtime()
        active = null
        try {
            playback.firstPcmOrTerminal.countDown()
            measuredOutput.value = null
            measuredSynthesis.update { it.copy(bufferState = "idle", captionHealth = playback.captionHealth.snapshot(playback.captionAlignmentEnabled && playback.key.factory.hasAcousticWordTiming, playback.captionEngine?.captionWorkState)) }
            main.removeCallbacks(playback.watchdog)
            playback.segments.cancel()
            playback.pcm.clear()
            val underruns = playback.trackLock.withLock {
                playback.resumed.signalAll()
                playback.track?.let { track ->
                    observeUnderruns(track, playback, if (reason == "complete") "draining" else "cancelled")
                    silence(track)
                }
                playback.underruns
            }
            runCatching { playback.pocketCaptions?.let { playback.measurements?.captionSyncObserved(it.metrics(playback.writtenFrames.get())) } }
            runCatching { playback.measurements?.terminal(underruns, playback.bufferRestarts, playback.longestRefillMs, playback.clockBasis, playback.route) }
            runCatching { captionTerminalDiagnostic(playback) }
            playback.pocketCaptions?.cancel()
            if (cancelPreparation) cancelPendingPreparation(playback.key.factory, if (reason == "session_closed") VoicePreparationCancellationOrigin.OUTPUT_CLOSED else VoicePreparationCancellationOrigin.PLAYBACK_ENDED)
            runCatching { loaded?.engine?.cancel() }
            runCatching { audioManager?.abandonAudioFocusRequest(playback.focus) }
            timing("terminal", playback, "reason=$reason · cancellationOrigin=${cancellationOrigin ?: "none"} · textChars=${playback.inputChars} · firstPcm=${playback.firstPcm} · firstOutputFrame=${playback.firstFrame} · inputComplete=${playback.sealed} · drainComplete=${reason == "complete"} · underruns=${underruns ?: "unmeasured"} · bufferRestarts=${playback.bufferRestarts} · longestRefillMs=${playback.longestRefillMs} · rate=${playback.rate} · performance=${playback.performance.name} · pause=${playback.pause.name} · knownWords=${playback.knownWords} · initialisms=${playback.initialisms} · unknownWords=${playback.unknownWords} · spelledLetters=${playback.spelledLetters} · normalizedFormats=${playback.removedFormatCharacters}")
        } finally {
            playback.foregroundWork.close()
        }
    }

    private fun fail(playback: Playback, reason: String, message: String, canFallback: Boolean = true, cause: Throwable? = null) {
        if (active !== playback) return
        val currentFailure = VoicePlaybackFailure(
            message,
            cause,
            reason.uppercase(java.util.Locale.ROOT),
            loaded?.takeIf { it.key.sameResident(playback.key) }?.engine?.executionProvider,
            requestedBackend = playback.key.factory.selectedBackend.name,
            stage = when {
                reason.startsWith("audio_focus") -> VoicePlaybackFailureStage.AUDIO_FOCUS
                playback.preparing -> VoicePlaybackFailureStage.PREPARATION
                reason == "audio_failed" -> VoicePlaybackFailureStage.PLAYBACK
                else -> VoicePlaybackFailureStage.SYNTHESIS
            }
        )
        val failure = playback.nativeFallback?.takeUnless { playback.nativeFallbackSucceeded }?.afterFallback(currentFailure) ?: currentFailure
        playback.diagnostics?.playbackFailure(failure)
        playback.nativeFallback?.takeUnless { playback.nativeFallbackSucceeded }?.let {
            playback.diagnostics?.playbackFallback(failure, "FAILED", "KOKORO_CPU")
        }
        end(playback, reason)
        // end() waits for an in-flight track write/play to finish. A fallback decision
        // taken before that barrier could replay audio that started during the failure.
        playback.error(failure, canFallback && !playback.queuedAudio)
    }

    override fun stop() = stop("audio_stop")

    override fun stop(reason: String) = stopPlayback(reason)

    private fun stopPlayback(reason: String, compatibleWarmup: ModelKey? = null) {
        warmupGeneration++
        warmupRequest = null
        silentWarmup.cancel()
        val playback = active
        // Retire all optional PCM immediately. A local graph already opening for these same
        // weights can finish on the synthesis worker and serve the answer without a second cold load.
        preparingForAnswer = compatibleWarmup ?: playback?.takeIf { reason == "answer_ready" && it.preparing && it.key.factory.selectedBackend != VoiceSpeechBackend.GATEWAY_CUDA }?.key
        if (preparingForAnswer == null) cancelPendingPreparation(origin = VoicePreparationCancellationOrigin.STOP_REQUESTED)
        calibrationTicket++
        if (calibrating) runCatching { loaded?.engine?.cancel() }
        val origin = reason.takeIf { it.matches(Regex("[a-z_]{1,64}")) } ?: "unspecified"
        if (playback != null) end(playback, "interrupted", origin, cancelPreparation = preparingForAnswer == null)
    }

    override fun close() {
        if (closed) return
        active?.let { end(it, "session_closed") }
        releaseWarmModel()
        closed = true
        try {
            application.unregisterComponentCallbacks(memoryCallbacks)
        } finally {
            synthesis.shutdown()
            output.shutdown()
        }
    }

    /** A benchmark keeps its audio lease until both native synthesis and playback have actually retired. */
    override fun awaitClosed(timeoutMs: Long): Boolean {
        check(closed)
        // Both workers share one monotonic observation budget. A short reaper
        // poll remains short, and an explicit longer wait is not truncated.
        val started = System.nanoTime()
        val budget = TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0))
        if (!synthesis.awaitTermination(budget, TimeUnit.NANOSECONDS)) return false
        val remaining = (budget - (System.nanoTime() - started).coerceAtLeast(0)).coerceAtLeast(0)
        val playbackStopped = output.awaitTermination(remaining, TimeUnit.NANOSECONDS)
        return playbackStopped && quarantinedModel == null && quarantinedPreparation == null
    }

    private companion object {
        const val MAX_REPLY_CHARS = 12_100
        const val MAX_SEGMENTS = MAX_REPLY_CHARS
        const val POLL_MS = 12L
    }
}
