package dev.chungjungsoo.gptmobile.data.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.util.Locale

/** Created only in an enabled, visible voice session. Audio is never recorded to an app file. */
class AndroidVoiceAudio internal constructor(
    private val context: Context,
    private val speechWork: java.util.concurrent.Executor,
    private val speechFactory: (Context, TextToSpeech.OnInitListener) -> TextToSpeech,
    private val recognitionService: RecognitionService,
    private val recognitionGate: RecognitionStartGate,
    private val diagnostics: (String, String, String) -> Unit = { tag, message, level -> dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(tag, message, level) }
) : VoiceAudio,
    VoicePlaybackTransport {
    internal constructor(context: Context, speechWork: java.util.concurrent.Executor, speechFactory: (Context, TextToSpeech.OnInitListener) -> TextToSpeech) :
        this(context, speechWork, speechFactory, AndroidRecognitionService(context), sharedRecognitionGate)
    internal constructor(context: Context, speechFactory: (Context, TextToSpeech.OnInitListener) -> TextToSpeech) :
        this(context, java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "VoiceSpeech").apply { isDaemon = true } }, speechFactory)
    constructor(context: Context) : this(context, { owner, listener -> TextToSpeech(owner, listener) })

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var recognizerInstance: Long? = null
    private var recognizerOnDevice: Boolean? = null
    private var recognizerReleaseFailure: Throwable? = null
    private var recognitionActive = false
    private var cachedRecognitionSupport: Pair<RecognitionRequestKey, RecognitionQualification>? = null

    @Volatile private var tts: TextToSpeech? = null

    private val speechStateLock = Any()

    @Volatile private var speechState = SpeechEngineState.UNINITIALIZED

    @Volatile private var speechGeneration = 0L
    private val speechReady: Boolean get() = speechState == SpeechEngineState.READY || speechState == SpeechEngineState.SPEAKING

    @Volatile private var closed = false

    @Volatile private var generation = 0L
    private var diagnosticProbe: VoiceDiagnosticTrace.Probe? = null
    private var conversationPrivacy: () -> ConversationPrivacyContext? = ConversationPrivacyContext::capture
    internal fun bindConversationPrivacy(capture: () -> ConversationPrivacyContext?) {
        conversationPrivacy = capture
    }
    private var playbackStarted: (() -> Unit)? = null
    private var spokenRange: ((Int, String, IntRange) -> Unit)? = null

    @Volatile private var pronunciations = VoicePronunciationDictionary.EMPTY
    override fun configurePronunciation(overrides: Map<String, String>, language: String) {
        pronunciations = VoicePronunciationDictionary(overrides, language)
    }
    override fun bindSpokenRange(spoken: ((Int, String, IntRange) -> Unit)?) {
        spokenRange = spoken
    }
    override val reportsPlaybackStart: Boolean get() = true
    override fun bindPlaybackStarted(started: (() -> Unit)?) {
        playbackStarted = started
    }
    override fun bindDiagnostics(probe: VoiceDiagnosticTrace.Probe?) {
        diagnosticProbe = probe
    }

    // TextToSpeech has no native pause operation. A bookmark restarts the owning
    // word, or the current utterance when a service does not report word ranges.
    // All mutations happen on main. Workers capture an immutable offset per ticket.
    private class SpeechBookmark(
        val base: SpeechConfiguration,
        val restart: (SpeechBookmark) -> Unit
    ) {
        var offset = 0
        var speed = 1f
        var paused = false
    }

    private var bookmark: SpeechBookmark? = null
    override val transportAvailable: Boolean get() = !closed && bookmark != null

    override fun setPlaybackPaused(paused: Boolean): Boolean {
        val current = bookmark ?: return false
        if (closed) return false
        if (current.paused == paused) return true
        current.paused = paused
        if (paused) {
            stop()
            bookmark = current
        } else {
            current.restart(current)
        }
        return bookmark === current
    }

    override fun setPlaybackSpeed(speed: Float): Boolean {
        val current = bookmark ?: return false
        if (closed || current.paused || speed !in .75f..1.5f || current.base.rate * speed !in .5f..2f) return false
        if (current.speed == speed) return true
        current.speed = speed
        current.restart(current)
        return bookmark === current
    }

    private var pendingSpeech: (() -> Unit)? = null
    private var playbackError: ((VoicePlaybackFailure) -> Unit)? = null
    private var speechInitializationTimeout: Runnable? = null
    private class SpeechInitialization(val generation: Long) {
        val result = java.util.concurrent.atomic.AtomicReference<Int?>()
        val handled = java.util.concurrent.atomic.AtomicBoolean()
        val shutdown = java.util.concurrent.atomic.AtomicBoolean()

        @Volatile var engine: TextToSpeech? = null

        @Volatile var retireAfterInitialization = false
    }
    private var speechInitialization: SpeechInitialization? = null
    companion object {
        private val sharedRecognitionGate = RecognitionStartGate()
        private val nextRecognizerInstance = java.util.concurrent.atomic.AtomicLong()
        private val activeRecognizerOwners = java.util.concurrent.atomic.AtomicInteger()
        private val activeSpeechOwners = java.util.concurrent.atomic.AtomicInteger()
        private const val SPEECH_LIMIT_MESSAGE = "Android's speech service reached a request or connection limit. Automatic retries are paused. Use local voice, retry later, or continue typing in chat."
    }
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null
    private val sessionId = java.util.UUID.randomUUID().toString()
    private val communicationRoute = VoiceCommunicationRoute(audioManager)
    var routeChanged: (() -> Unit)? = null
    private var knownDevices: Set<Int>? = null
    private var selectingCommunicationRoute = false
    private fun notifyRouteChanged() {
        if (!selectingCommunicationRoute) routeChanged?.invoke()
    }
    private val routeCallback = object : AudioDeviceCallback() {
        private fun changed() {
            val devices = audioManager?.getDevices(AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS).orEmpty().map { it.id }.toSet()
            val previous = knownDevices
            knownDevices = devices
            if (previous != null && devices != previous && !closed) {
                stop()
                notifyRouteChanged()
            }
        }
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = changed()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = changed()
    }
    init {
        audioManager?.registerAudioDeviceCallback(routeCallback, main)
    }
    private data class SpeechConfiguration(val language: String, val voice: String?, val online: Boolean, val rate: Float, val communication: Boolean)

    // Only the serial speech worker touches the configuration cache or calls TTS Binder APIs.
    private var configuredEngine: TextToSpeech? = null
    private var configuredSpeech: SpeechConfiguration? = null

    @Volatile private var installedVoices: Set<android.speech.tts.Voice> = emptySet()
    private var operation: Pair<String, Long>? = null
    private fun started(kind: String, ticket: Long) {
        operation = kind to ticket
        event("${kind}_start", ticket)
    }
    private fun terminal(reason: String) {
        operation?.let { (kind, ticket) -> event("${kind}_terminal · outcome=$reason", ticket) }
        operation = null
    }
    private val mutableVoices = kotlinx.coroutines.flow.MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val voiceChoices: kotlinx.coroutines.flow.StateFlow<List<Pair<String, String>>> = mutableVoices
    private val mutableVoiceCatalog = kotlinx.coroutines.flow.MutableStateFlow(SpeechVoiceCatalogState.UNINITIALIZED)
    internal val voiceCatalogState: kotlinx.coroutines.flow.StateFlow<SpeechVoiceCatalogState> = mutableVoiceCatalog
    private var voiceQueryInFlight: Long? = null
    private fun eligibleVoices(voices: Collection<android.speech.tts.Voice>, language: String = synthesisLanguageTag ?: languageTag, online: Boolean = allowOnlineSpeech && conversationPrivacy()?.enabled != true) = voices
        .filter { (online || !it.isNetworkConnectionRequired) && it.locale.language == Locale.forLanguageTag(language).language && "notInstalled" !in it.features.orEmpty() }
        .sortedWith(compareByDescending<android.speech.tts.Voice> { it.quality }.thenByDescending { it.locale.toLanguageTag() == language }.thenBy { it.latency }.thenBy { it.name })
    fun voices(): List<Pair<String, String>> = eligibleVoices(installedVoices).take(12).mapIndexed { index, voice ->
        voice.name to "Voice ${index + 1} · ${voice.locale.displayName} · ${if (voice.quality >= android.speech.tts.Voice.QUALITY_HIGH) "High quality" else "Standard quality"}${if (voice.isNetworkConnectionRequired) " · Online" else " · On device"}"
    }

    fun prepareVoices() {
        if (closed) return
        if (tts == null) initializeSpeech()
        val engine = tts?.takeIf { speechReady } ?: return
        val version = speechGeneration
        if (voiceQueryInFlight == version) return
        voiceQueryInFlight = version
        mutableVoiceCatalog.value = SpeechVoiceCatalogState.CHECKING
        speechWork.execute {
            if (closed || version != speechGeneration || tts !== engine || !speechReady) return@execute
            val catalogResult = runCatching { engine.voices?.toSet() }
            val catalog = catalogResult.getOrNull()
            main.post {
                if (!closed && version == speechGeneration && tts === engine) {
                    voiceQueryInFlight = null
                    if (catalog == null) {
                        unavailableSpeechCatalog(engine, version, catalogResult.exceptionOrNull())
                        return@post
                    }
                    installedVoices = catalog
                    mutableVoices.value = voices()
                    mutableVoiceCatalog.value = if (catalog.isEmpty()) SpeechVoiceCatalogState.EMPTY else SpeechVoiceCatalogState.AVAILABLE
                }
            }
        }
    }

    private fun unavailableSpeechCatalog(engine: TextToSpeech, version: Long, cause: Throwable? = null) {
        if (closed || version != speechGeneration || tts !== engine) return
        val failed = playbackError
        val wasPlaying = operation?.first == "tts"
        event("tts_catalog_unavailable")
        // A null/throwing voice query is Android's observable signal that this
        // initialized binder has already disconnected. Calling shutdown() again
        // only performs another failed binder transaction and logs "not bound".
        releaseSpeech(SpeechVoiceCatalogState.UNAVAILABLE, knownUnbound = true)
        if (wasPlaying) {
            terminal("catalog_unavailable")
            stop()
            failed?.invoke(systemFailure("The speech engine disconnected. Review Android speech settings, then recheck spoken replies. Captions remain available.", "CATALOG_UNAVAILABLE", VoicePlaybackFailureStage.CATALOG, cause))
        }
    }
    private fun event(name: String, ticket: Long = generation) = diagnostics("VoiceTiming", "$name · incidentId=voice:$sessionId:$ticket · session=$sessionId · attempt=$ticket · elapsedMs=${android.os.SystemClock.elapsedRealtime()}", "I")
    private fun recognitionFailure(code: String, stage: String, dispatched: Boolean, ticket: Long = generation, error: Int? = null) {
        val locale = languageTag.takeIf { it.matches(Regex("[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8}){0,4}")) } ?: "und"
        val confidence = when (error) {
            null -> "NOT_REPORTED"
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "CAUSE_UNCONFIRMED"
            else -> "PLATFORM_REPORTED"
        }
        diagnostics(
            "VoiceRecognition",
            "recognition_error=${error ?: "not_reported"} · errorCode=$code · failedStage=$stage · dispatched=$dispatched · classificationConfidence=$confidence · retryDelaySource=LOCAL_BACKOFF · providerReset=NOT_SUPPLIED · incidentId=voice:$sessionId:$ticket · retryAfterMs=${recognitionGate.remainingMillis()} · locale=$locale · onDevice=${recognizerOnDevice ?: (translationLanguages.isNotEmpty() || !allowOnlineSpeech || conversationPrivacy()?.enabled == true)}",
            "W"
        )
    }
    private var watchdog: Runnable? = null
    private var requestRecognitionFinish: (() -> Unit)? = null
    var synthesisLanguageTag: String? = null
    var languageTag: String = Locale.getDefault().toLanguageTag()

    /** Empty keeps single-source recognition. A pair requests qualified offline Android language switching. */
    var translationLanguages: List<String> = emptyList()
    var translationListening: Boolean = false
    var allowOnlineSpeech: Boolean = false
    var speechRate: Float = 1f

    @Volatile private var speechVolume = VoiceSpeechVolume.DEFAULT
    override fun configureSpeechVolume(value: Float) {
        speechVolume = VoiceSpeechVolume.platform(value)
    }
    var selectedVoice: String? = null
    val processingLocation: String get() = if (translationLanguages.isEmpty() && allowOnlineSpeech && conversationPrivacy()?.enabled != true) "System speech service may use the network" else "On device speech only"
    fun routeName(): String = runCatching { audioManager?.communicationDevice?.productName?.toString() }.getOrNull() ?: "System audio route"
    fun routes(): List<Pair<Int, String>> = audioManager?.availableCommunicationDevices.orEmpty().map { device ->
        val name = runCatching { device.productName?.toString()?.takeIf(String::isNotBlank) }.getOrNull()
        device.id to (name ?: "Audio device")
    }
    fun ownsCommunicationRoute(): Boolean = communicationRoute.ownsCurrent()
    fun selectRoute(id: Int): Boolean = runCatching {
        if (closed) return@runCatching false
        // An invalid choice must not stop the active session or notify route observers.
        if (audioManager?.availableCommunicationDevices.orEmpty().none { it.id == id }) return@runCatching false
        // Retrying the same requested route does not change the conversation's route.
        if (communicationRoute.hasSelection(id)) return@runCatching communicationRoute.select(id)
        selectingCommunicationRoute = true
        try {
            stop()
            communicationRoute.select(id)
        } finally {
            selectingCommunicationRoute = false
            // Changing the selected device can leave the device inventory unchanged.
            routeChanged?.invoke()
        }
    }.getOrDefault(false)
    override fun retryAfterMillis(): Long = recognitionGate.remainingMillis()
    private fun armWatchdog(timeout: Long, fail: () -> Unit) {
        watchdog?.let(main::removeCallbacks)
        watchdog = Runnable { fail() }.also { main.postDelayed(it, timeout) }
    }

    override fun listen(listener: VoiceAudio.Listener) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (closed || recognitionActive) return
        val privacy = conversationPrivacy()
        stop()
        if (reportUnconfirmedRecognitionRelease(listener)) return
        val translationPair = translationRecognitionLanguages(translationLanguages)
        if (translationPair == null || translationPair.isNotEmpty() && Build.VERSION.SDK_INT < 34) {
            listener.failure(
                if (translationPair == null) {
                    "Choose two different speech languages for automatic translation, or choose one source language manually."
                } else {
                    "Automatic translation recognition requires Android 14 or later with both offline speech languages installed. Choose the source language manually on this device."
                },
                "VOICE_RECOGNIZER_LANGUAGE_UNAVAILABLE",
                recoveryAction = VoiceRecoveryAction.SPEECH_LANGUAGE
            )
            return
        }
        val automaticTranslation = translationPair.isNotEmpty()
        val recognitionLanguage = translationPair.firstOrNull() ?: languageTag
        val onDevice = automaticTranslation || !allowOnlineSpeech || privacy?.enabled == true
        val requestKey = RecognitionRequestKey(recognitionLanguage, translationPair, onDevice)
        val observations = diagnosticProbe
        observations?.engine(VoiceDiagnosticTrace.Engine.SYSTEM)
        observations?.focus(VoiceDiagnosticTrace.Focus.NOT_REQUESTED)
        if (!recognitionGate.acquire(sessionId)) {
            val block = recognitionGate.blocked()
            val limited = block?.reason == RecognitionStartGate.BlockReason.RATE_LIMITED
            val unavailable = block?.reason == RecognitionStartGate.BlockReason.SERVICE_UNAVAILABLE
            listener.failure(
                when {
                    limited -> SPEECH_LIMIT_MESSAGE
                    unavailable -> "The Android speech service is recovering. Wait before trying again, or review its settings. Your chat is still available."
                    else -> "Speech service is busy. Your chat is still available."
                },
                when {
                    limited -> "VOICE_RECOGNIZER_RATE_LIMITED"
                    unavailable -> "VOICE_RECOGNIZER_UNAVAILABLE"
                    else -> "VOICE_MICROPHONE_BUSY"
                },
                block?.remainingMillis ?: recognitionGate.remainingMillis(),
                recoveryAction = if (limited || unavailable) VoiceRecoveryAction.SPEECH_SERVICE else null
            )
            return
        }
        if (closed) {
            recognitionGate.release(sessionId)
            return
        }
        fun microphonePermitted(): Boolean {
            val permitted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            observations?.permission(permitted)
            if (!permitted) {
                recognitionFailure("SPEECH_PERMISSION_REQUIRED", "permission_precheck", false, error = SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
                stop()
                listener.failure("Microphone permission is needed for voice chat.", "VOICE_MICROPHONE_PERMISSION_REQUIRED", recoveryAction = VoiceRecoveryAction.MICROPHONE_PERMISSION)
            }
            return permitted
        }
        if (!microphonePermitted()) return
        val microphoneAdmission = VoiceMicrophoneLease.acquireObserved(
            sessionId,
            VoiceMicrophoneLease.OwnerKind.SYSTEM_RECOGNITION,
            generation,
            VoiceMicrophoneLease.CaptureIdentity(sessionGeneration = observations?.generation, captureAttempt = generation)
        )
        if (!microphoneAdmission.acquired) {
            recognitionGate.release(sessionId)
            listener.failure(
                "Another voice session is using the microphone. Pause it before trying again.",
                "VOICE_MICROPHONE_BUSY",
                500,
                cause = LocalVoiceCaptureException("Microphone ownership is already held", "MICROPHONE_LEASE_HELD", "capture_lease", microphoneObservation = microphoneAdmission.blocker)
            )
            return
        }
        recognitionActive = true
        val ticket = generation
        var failedStage = "service_availability"
        var dispatched = false
        fun failedStart(failure: Exception) {
            // A grant can be revoked between support inspection and startListening.
            if (closed || ticket != generation || !microphonePermitted()) return
            event("recognition_start_failed_${failure.javaClass.simpleName}", ticket)
            terminal("start_failed")
            recognitionGate.bindingFailed(sessionId)
            recognitionFailure("SPEECH_SERVICE_START_FAILED", failedStage, dispatched, ticket)
            stop()
            listener.failure(
                "The Android speech service could not start. Review its settings or continue typing in chat.",
                "VOICE_RECOGNIZER_UNAVAILABLE",
                recognitionGate.remainingMillis(),
                recoveryAction = VoiceRecoveryAction.SPEECH_SERVICE,
                cause = failure
            )
        }
        try {
            if (!recognitionService.available(onDevice)) {
                recognitionGate.bindingFailed(sessionId)
                recognitionFailure("SPEECH_SERVICE_UNAVAILABLE", failedStage, false, ticket)
                stop()
                listener.failure(
                    if (automaticTranslation) {
                        "Automatic translation needs an on-device Android speech service and both offline speech languages. Install them in Android speech settings, choose a source language manually, or continue typing."
                    } else if (onDevice) {
                        "On device speech is unavailable. Choose a compatible speech service, or explicitly allow online speech in Voice settings. You can continue typing in chat."
                    } else {
                        "Speech recognition is unavailable. Install or enable a speech service in Android settings, or continue typing in chat."
                    },
                    "VOICE_RECOGNIZER_UNAVAILABLE",
                    recognitionGate.remainingMillis(),
                    recoveryAction = VoiceRecoveryAction.SPEECH_SERVICE
                )
                return
            }
            failedStage = "service_creation"
            if (recognizerOnDevice != onDevice && !retireRecognizer()) {
                recognitionActive = false
                recognitionGate.release(sessionId)
                reportUnconfirmedRecognitionRelease(listener)
                return
            }
            val engine = recognizer ?: recognitionService.create(onDevice).also {
                recognizer = it
                recognizerOnDevice = onDevice
                recognizerInstance = nextRecognizerInstance.incrementAndGet()
                event("recognizer_created · engineInstance=$recognizerInstance · activeOwnedEngines=${activeRecognizerOwners.incrementAndGet()} · engineMode=${if (onDevice) "on_device" else "system"}", ticket)
            }
            failedStage = "listener_configuration"
            var becameReady = false
            var finalizing = false
            val detectedLanguages = mutableSetOf<String>()
            var ambiguousLanguage = false
            fun active() = !closed && recognitionActive && ticket == generation && recognizer === engine
            fun finalizeCapture() {
                if (!active() || finalizing) return
                finalizing = true
                listener.ending()
                if (!active()) return
                armWatchdog(8000) {
                    if (active()) {
                        terminal("timeout_final")
                        recognitionFailure("SPEECH_FINALIZATION_TIMEOUT", "finalization", true, ticket)
                        stop()
                        listener.failure("Speech did not finish. Retry microphone or continue in chat.", "VOICE_RECOGNIZER_TIMED_OUT")
                    }
                }
            }
            fun requestFinalWords() {
                if (!active() || finalizing) return
                finalizeCapture()
                if (!active()) return
                if (!dispatched) {
                    // A delayed qualification must never start capture after Done speaking.
                    terminal("finished_before_start")
                    stop()
                    listener.final("")
                    return
                }
                try {
                    engine.stopListening()
                } catch (failure: Exception) {
                    terminal("finalization_failed")
                    recognitionGate.bindingFailed(sessionId)
                    recognitionFailure("SPEECH_FINALIZATION_FAILED", "finalization", true, ticket)
                    stop()
                    listener.failure(
                        "The speech service could not finish this turn. Your captured words are kept; review its settings or continue in chat.",
                        "VOICE_RECOGNIZER_UNAVAILABLE",
                        recognitionGate.remainingMillis(),
                        recoveryAction = VoiceRecoveryAction.SPEECH_SERVICE,
                        cause = failure
                    )
                }
            }
            requestRecognitionFinish = ::requestFinalWords
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (active() && !becameReady && !finalizing) {
                        becameReady = true
                        // Match the bounded local capture turn. A service can become ready
                        // and then lose its terminal callback; request its final words before
                        // falling back to the existing finalization timeout and draft recovery.
                        armWatchdog(30_000) {
                            if (active() && !finalizing) {
                                event("recognition_capture_deadline", ticket)
                                requestFinalWords()
                            }
                        }
                        event("recognition_ready")
                        listener.ready()
                    }
                }
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) {
                    if (active()) listener.level(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
                }
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    finalizeCapture()
                }
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onPartialResults(partialResults: Bundle?) {
                    if (active()) listener.partial(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
                }
                override fun onLanguageDetection(results: Bundle) {
                    if (!active() || !dispatched || !automaticTranslation || Build.VERSION.SDK_INT < 34) return
                    if (translationRecognitionLanguages(translationLanguages) != translationPair) {
                        listener.detectedLanguage(null)
                        return
                    }
                    val confidence = results.getInt(SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL, SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_UNKNOWN)
                    val confident = confidence == SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_CONFIDENT || confidence == SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_HIGHLY_CONFIDENT
                    val language = if (confident) {
                        results.getString(SpeechRecognizer.DETECTED_LANGUAGE)?.let { tag ->
                            runCatching { Locale.Builder().setLanguageTag(tag).build().language }.getOrNull()
                                ?.takeIf { it.isNotEmpty() && it != "und" }
                        }
                    } else {
                        null
                    }
                    val selected = translationPair.firstOrNull { Locale.forLanguageTag(it).language == language }
                    if (language != null) {
                        detectedLanguages += language
                        // Android reports the latest audio chunk. Several confidently
                        // detected languages cannot identify this whole turn's source.
                        if (detectedLanguages.size > 1 || selected == null) ambiguousLanguage = true
                    }
                    val switchResult = results.getInt(SpeechRecognizer.LANGUAGE_SWITCH_RESULT, SpeechRecognizer.LANGUAGE_SWITCH_RESULT_NOT_ATTEMPTED)
                    val usableSwitch = switchResult == SpeechRecognizer.LANGUAGE_SWITCH_RESULT_NOT_ATTEMPTED || switchResult == SpeechRecognizer.LANGUAGE_SWITCH_RESULT_SUCCEEDED
                    // Missing/uncertain language or a failed switch revokes earlier
                    // evidence. Never substitute the request's initial locale.
                    listener.detectedLanguage(selected?.takeIf { !ambiguousLanguage && usableSwitch })
                }
                override fun onResults(results: Bundle?) {
                    if (!active()) return
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) recognitionGate.succeeded(sessionId)
                    event("recognition_final", ticket)
                    terminal("completed")
                    // A terminal result releases capture but keeps this qualified service
                    // for the next turn. VoiceSession and TTS also call stop() here.
                    recognitionActive = false
                    stop()
                    listener.final(text)
                }
                override fun onError(error: Int) {
                    if (!active()) return
                    event("recognition_error_$error", ticket)
                    terminal("error_$error")
                    // Error 10 can denote request throttling or connection capacity.
                    // It always requires deliberate recovery, even after onReady.
                    val bindingFailure = !becameReady && error in setOf(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS, SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
                    if (error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS) {
                        recognitionGate.failed(true, sessionId, serviceStartUnconfirmed = !becameReady)
                    } else if (bindingFailure) {
                        recognitionGate.bindingFailed(sessionId)
                    } else {
                        recognitionGate.failed(false, sessionId)
                    }
                    // A quiet turn is a normal terminal response, not a broken Binder.
                    // Reuse its qualified service just as onResults does. Recreating it
                    // after every silent turn adds support/bind requests and can exhaust
                    // Android's connection/request allowance during translation.
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        recognitionActive = false
                    }
                    stop()
                    val code = when {
                        bindingFailure -> "SPEECH_SERVICE_START_FAILED"
                        error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "SPEECH_RATE_LIMITED"
                        error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "SPEECH_PERMISSION_REQUIRED"
                        error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "SPEECH_SERVICE_BUSY"
                        error == SpeechRecognizer.ERROR_NETWORK -> "SPEECH_NETWORK_FAILED"
                        error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "SPEECH_NETWORK_TIMEOUT"
                        error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "SPEECH_NO_RESULT"
                        error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "SPEECH_LANGUAGE_UNAVAILABLE"
                        else -> "SPEECH_RECOGNITION_FAILED"
                    }
                    recognitionFailure(code, if (becameReady) "recognition" else failedStage, dispatched, ticket, error)
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        listener.final("")
                        return
                    }
                    val repair = when {
                        error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS || bindingFailure -> VoiceRecoveryAction.SPEECH_SERVICE
                        error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceRecoveryAction.MICROPHONE_PERMISSION
                        error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> VoiceRecoveryAction.SPEECH_LANGUAGE
                        else -> null
                    }
                    val reportCode = when {
                        bindingFailure -> "VOICE_RECOGNIZER_UNAVAILABLE"
                        error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "VOICE_RECOGNIZER_RATE_LIMITED"
                        error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "VOICE_MICROPHONE_PERMISSION_REQUIRED"
                        error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "VOICE_MICROPHONE_BUSY"
                        error == SpeechRecognizer.ERROR_NETWORK -> "VOICE_RECOGNIZER_NETWORK_FAILED"
                        error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "VOICE_RECOGNIZER_TIMED_OUT"
                        repair == VoiceRecoveryAction.SPEECH_LANGUAGE -> "VOICE_RECOGNIZER_LANGUAGE_UNAVAILABLE"
                        else -> "VOICE_RECOGNIZER_FAILED"
                    }
                    listener.failure(
                        if (bindingFailure) {
                            "The Android speech service could not start. It may be unavailable or limiting connections. Automatic retries are paused; check your speech service in Android settings or continue typing."
                        } else if (error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS) {
                            SPEECH_LIMIT_MESSAGE
                        } else {
                            when (error) {
                                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The speech service is busy. Wait a moment before trying again."
                                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "I didn’t catch that. Retry microphone when you are ready."
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is needed for voice chat."
                                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "The speech service could not connect. Tap to try again."
                                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "This speech language is unavailable. Review your Android speech settings."
                                else -> "The speech service stopped. Retry microphone when you are ready."
                            }
                        },
                        reportCode,
                        recognitionGate.remainingMillis(),
                        retryable = repair == null && error in setOf(SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT),
                        recoveryAction = repair,
                        cause = AndroidRecognitionFailure(
                            platformError = error,
                            stage = when {
                                !dispatched -> AndroidRecognitionFailure.Stage.SUPPORT_CHECK
                                becameReady -> AndroidRecognitionFailure.Stage.RECOGNITION
                                else -> AndroidRecognitionFailure.Stage.STARTING
                            },
                            dispatched = dispatched,
                            attemptId = "voice:$sessionId:$ticket",
                            localBackoffMillis = recognitionGate.remainingMillis()
                        )
                    )
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, recognitionLanguage)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice)
                if (translationListening) {
                    // Recognition services may ignore endpoint hints. Allow short utterances
                    // and pauses inside a sentence during live translation.
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 250L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
                }
                if (automaticTranslation && Build.VERSION.SDK_INT >= 34) {
                    putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                    putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, ArrayList(translationPair))
                    putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_HIGH_PRECISION)
                    putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, ArrayList(translationPair))
                }
            }
            started("recognition", ticket)
            failedStage = "support_check"
            var qualified = false
            armWatchdog(10_000) {
                if (active()) {
                    terminal("timeout_support")
                    recognitionGate.bindingFailed(sessionId)
                    recognitionFailure("SPEECH_SUPPORT_TIMEOUT", "support_check", false, ticket)
                    stop()
                    listener.failure("The speech service did not confirm support for this language. Review Android speech settings or continue typing.", "VOICE_RECOGNIZER_TIMED_OUT", recognitionGate.remainingMillis(), recoveryAction = VoiceRecoveryAction.SPEECH_SERVICE)
                }
            }
            val handleSupport: (RecognitionQualification) -> Unit = supportResult@{ support ->
                if (!active() || qualified) return@supportResult
                qualified = true
                event("recognition_support_${support.status.name.lowercase()}", ticket)
                if (support.status != RecognitionSupportStatus.SUPPORTED && (automaticTranslation || support.status != RecognitionSupportStatus.UNVERIFIED)) {
                    terminal("support_unavailable")
                    val limited = support.errorCode == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS
                    if (limited) recognitionGate.failed(true, sessionId, serviceStartUnconfirmed = true) else recognitionGate.bindingFailed(sessionId)
                    recognitionFailure(if (limited) "SPEECH_SERVICE_START_FAILED" else "SPEECH_SUPPORT_${support.status.name}", "support_check", false, ticket, support.errorCode)
                    stop()
                    val repair = when {
                        support.errorCode == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceRecoveryAction.MICROPHONE_PERMISSION
                        support.status in setOf(RecognitionSupportStatus.LANGUAGE_UNAVAILABLE, RecognitionSupportStatus.UNSUPPORTED) || support.errorCode in setOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) || automaticTranslation && support.status == RecognitionSupportStatus.UNVERIFIED -> VoiceRecoveryAction.SPEECH_LANGUAGE
                        else -> VoiceRecoveryAction.SPEECH_SERVICE
                    }
                    listener.failure(
                        when (repair) {
                            VoiceRecoveryAction.MICROPHONE_PERMISSION -> "Microphone permission is needed for voice chat."
                            VoiceRecoveryAction.SPEECH_LANGUAGE -> if (automaticTranslation) {
                                "Both selected offline speech languages must be confirmed before automatic translation can listen. Install them in Android speech settings, choose the source language manually, or continue typing."
                            } else {
                                "The selected speech language is not ready for this service. Install or select a supported language in Android speech settings."
                            }
                            VoiceRecoveryAction.SPEECH_SERVICE -> "The Android speech service could not confirm this recognition configuration. It may be unavailable or limiting connections. Automatic retries are paused; review its settings or continue typing."
                            VoiceRecoveryAction.LOCAL_MODEL -> "Install a local speech model in Voice settings, or select Android speech."
                        },
                        when {
                            repair == VoiceRecoveryAction.MICROPHONE_PERMISSION -> "VOICE_MICROPHONE_PERMISSION_REQUIRED"
                            repair == VoiceRecoveryAction.SPEECH_LANGUAGE -> "VOICE_RECOGNIZER_LANGUAGE_UNAVAILABLE"
                            else -> "VOICE_RECOGNIZER_UNAVAILABLE"
                        },
                        recognitionGate.remainingMillis(),
                        recoveryAction = repair,
                        cause = AndroidRecognitionFailure(
                            platformError = support.errorCode,
                            stage = AndroidRecognitionFailure.Stage.SUPPORT_CHECK,
                            dispatched = false,
                            attemptId = "voice:$sessionId:$ticket",
                            localBackoffMillis = recognitionGate.remainingMillis()
                        )
                    )
                    return@supportResult
                }
                if (!microphonePermitted()) return@supportResult
                val currentPair = translationRecognitionLanguages(translationLanguages)
                // The checked intent keeps its captured language and transport. Changing the
                // automatic translation selection invalidates it; online authorization is rechecked below.
                if (currentPair == null || currentPair != translationPair) {
                    stop()
                    listener.failure("Speech languages changed before recording started. Tap the microphone to use the current selection.", "VOICE_RECOGNIZER_LANGUAGE_UNAVAILABLE", recoveryAction = VoiceRecoveryAction.SPEECH_LANGUAGE)
                    return@supportResult
                }
                if (!onDevice) {
                    val currentPrivacy = conversationPrivacy()
                    if (!allowOnlineSpeech || currentPrivacy?.enabled == true || currentPrivacy?.chatId != privacy?.chatId) {
                        stop()
                        listener.failure("Voice settings changed before recording started. Tap the microphone to start with the current settings.", "VOICE_RECOGNIZER_UNAVAILABLE")
                        return@supportResult
                    }
                }
                cachedRecognitionSupport = requestKey to support
                try {
                    armWatchdog(15_000) {
                        if (active()) {
                            terminal("timeout_ready")
                            recognitionGate.bindingFailed(sessionId)
                            recognitionFailure("SPEECH_SERVICE_START_TIMEOUT", "service_start", true, ticket)
                            stop()
                            listener.failure("Microphone did not become ready. Check the Android speech service, or continue typing in chat.", "VOICE_RECOGNIZER_TIMED_OUT", recognitionGate.remainingMillis(), recoveryAction = VoiceRecoveryAction.SPEECH_SERVICE)
                        }
                    }
                    failedStage = "service_start"
                    dispatched = true
                    observations?.captureAttempt()
                    ConversationPrivacyContext.withCaptured(privacy) {
                        if (!onDevice) dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
                        engine.startListening(intent)
                    }
                } catch (failure: Exception) {
                    failedStart(failure)
                }
            }
            val cached = cachedRecognitionSupport?.takeIf { it.first == requestKey }
            if (cached != null) {
                event("recognition_support_reused · engineInstance=$recognizerInstance", ticket)
                handleSupport(cached.second)
            } else {
                recognitionService.checkSupport(engine, intent, onDevice, handleSupport)
            }
        } catch (failure: Exception) {
            failedStart(failure)
        }
    }

    internal fun playbackAttributes() = AudioAttributes.Builder()
        .setUsage(if (communicationRoute.isSelected) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) =
        speakWithFailure(text, complete) { error(it.message) }

    override fun speakWithFailure(text: String, complete: () -> Unit, error: (VoicePlaybackFailure) -> Unit) =
        speak(text, allowOnlineSpeech, complete, error)

    internal fun captureOfflineSpeech(): VoiceOfflineSpeech {
        val dictionary = pronunciations
        return { text, complete, error -> speak(text, false, complete, error, dictionary) }
    }

    private fun systemFailure(message: String, code: String, stage: VoicePlaybackFailureStage, cause: Throwable? = null, platformErrorCode: Int? = null) =
        VoicePlaybackFailure(message, cause, code, "system", stage = stage, platformErrorCode = platformErrorCode)

    private fun androidSpeechFailureCode(code: Int): String = when (code) {
        TextToSpeech.ERROR_SYNTHESIS -> "SYNTHESIS_FAILED"
        TextToSpeech.ERROR_SERVICE -> "SERVICE_FAILED"
        TextToSpeech.ERROR_OUTPUT -> "AUDIO_FAILED"
        TextToSpeech.ERROR_NETWORK -> "NETWORK_FAILED"
        TextToSpeech.ERROR_NETWORK_TIMEOUT -> "NETWORK_TIMEOUT"
        TextToSpeech.ERROR_INVALID_REQUEST -> "INVALID_REQUEST"
        TextToSpeech.ERROR_NOT_INSTALLED_YET -> "VOICE_NOT_INSTALLED"
        else -> "ENGINE_FAILED"
    }

    private fun speak(text: String, online: Boolean, complete: () -> Unit, error: (VoicePlaybackFailure) -> Unit, pronunciation: VoicePronunciationDictionary = pronunciations, retryFocus: Boolean = true, resumed: SpeechBookmark? = null) {
        val privacy = conversationPrivacy()
        stop()
        if (closed) return
        val ticket = generation
        val observations = diagnosticProbe
        val audioStarted = playbackStarted
        val original = resumed ?: SpeechBookmark(
            SpeechConfiguration(synthesisLanguageTag ?: languageTag, selectedVoice, online && privacy?.enabled != true, speechRate.coerceIn(.5f, 2f), communicationRoute.isSelected)
        ) { saved ->
            if (conversationPrivacy()?.chatId != privacy?.chatId) {
                stop()
                error(systemFailure("Voice session changed.", "SESSION_CHANGED", VoicePlaybackFailureStage.PLAYBACK))
            } else {
                speak(text, saved.base.online && allowOnlineSpeech, complete, error, pronunciation, retryFocus = false, resumed = saved)
            }
        }
        val resumeFrom = original.offset
        val rangeObserver = spokenRange
        var reportedStart = false
        observations?.engine(VoiceDiagnosticTrace.Engine.SYSTEM)
        val wasWarm = speechReady
        playbackError = error
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(playbackAttributes())
            .setOnAudioFocusChangeListener({ change ->
                if (change < 0 && !closed && ticket == generation && focus != null) {
                    observations?.playbackFailure("AUDIO_FOCUS_LOST")
                    stop()
                    error(systemFailure("Audio paused because another app needs the speaker.", "AUDIO_FOCUS_LOST", VoicePlaybackFailureStage.AUDIO_FOCUS))
                }
            }, main).build()
        val focusAttempt = runCatching { audioManager?.requestAudioFocus(request) }
        val focusResult = focusAttempt.getOrNull()
        observations?.playbackFocus(
            when (focusResult) {
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> VoiceDiagnosticTrace.Focus.GRANTED
                null -> VoiceDiagnosticTrace.Focus.ERROR
                else -> VoiceDiagnosticTrace.Focus.DENIED
            },
            if (retryFocus) 1 else 2
        )
        if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            playbackError = null
            runCatching { audioManager?.abandonAudioFocusRequest(request) }
            // Only retry a denied acquisition, never replay after speech starts.
            // stop(), close() and a newer utterance all invalidate this ticket.
            if (retryFocus && focusResult == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
                val queued = main.postDelayed({
                    if (!closed && ticket == generation) {
                        if (conversationPrivacy()?.chatId == privacy?.chatId) {
                            speak(text, online && allowOnlineSpeech && privacy?.enabled != true, complete, error, pronunciation, retryFocus = false)
                        } else {
                            error(systemFailure("Voice session changed.", "AUDIO_FOCUS_DENIED", VoicePlaybackFailureStage.AUDIO_FOCUS))
                        }
                    }
                }, 300L)
                if (queued) return
            }
            observations?.playbackFailure("AUDIO_FOCUS_DENIED")
            error(systemFailure("Audio output is unavailable. Your answer is available in captions.", "AUDIO_FOCUS_DENIED", VoicePlaybackFailureStage.AUDIO_FOCUS, focusAttempt.exceptionOrNull()))
            return
        }
        focus = request
        observations?.warmupStarted()
        started("tts", ticket)
        fun fail(
            message: String,
            retireEngine: Boolean = false,
            code: String = "ENGINE_FAILED",
            stage: VoicePlaybackFailureStage = VoicePlaybackFailureStage.PREPARATION,
            cause: Throwable? = null,
            platformErrorCode: Int? = null
        ) {
            main.post {
                if (!closed && ticket == generation) {
                    terminal("failed")
                    // A rejected Binder operation means the old engine cannot be
                    // assumed bound. Retire it before stop() so another reply can
                    // initialize a fresh engine without repeated stop warnings.
                    if (retireEngine) releaseSpeech(SpeechVoiceCatalogState.UNAVAILABLE)
                    stop()
                    observations?.playbackFailure(code)
                    error(systemFailure(message, code, stage, cause, platformErrorCode))
                }
            }
        }
        val config = original.base.copy(online = original.base.online && online && privacy?.enabled != true, rate = original.base.rate * original.speed)
        if (resumed != null) bookmark = original
        val play: () -> Unit = play@{
            val engine = tts?.takeIf { speechReady } ?: return@play
            if (!closed && ticket == generation) observations?.engineReady(wasWarm)
            val engineVersion = speechGeneration
            armWatchdog(15_000) {
                if (!closed && ticket == generation) {
                    terminal("timeout_start")
                    stop()
                    observations?.playbackFailure("TIMEOUT")
                    error(systemFailure("Speech playback did not start. Your answer remains in chat.", "TIMEOUT", VoicePlaybackFailureStage.PREPARATION))
                }
            }
            speechWork.execute work@{
                try {
                    if (closed || ticket != generation || engineVersion != speechGeneration || tts !== engine || !speechReady) return@work
                    if (configuredEngine !== engine || configuredSpeech != config) {
                        configuredSpeech = null
                        if (engine.setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(if (config.communication) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                            ) == TextToSpeech.ERROR
                        ) {
                            fail("The speech engine is unavailable. Captions remain available.", retireEngine = true)
                            return@work
                        }
                        val voiceResult = runCatching { engine.voices?.toSet() }
                        val voices = voiceResult.getOrNull()
                        if (voices == null) {
                            main.post {
                                if (ticket == generation) unavailableSpeechCatalog(engine, engineVersion, voiceResult.exceptionOrNull())
                            }
                            return@work
                        }
                        main.post {
                            if (!closed && engineVersion == speechGeneration && tts === engine) {
                                installedVoices = voices
                                mutableVoices.value = this@AndroidVoiceAudio.voices()
                                mutableVoiceCatalog.value = if (voices.isEmpty()) SpeechVoiceCatalogState.EMPTY else SpeechVoiceCatalogState.AVAILABLE
                            }
                        }
                        val locale = Locale.forLanguageTag(config.language)
                        if (engine.setLanguage(locale) < 0) {
                            fail("A voice for this language is not installed. Captions are still available.", code = "LANGUAGE_UNAVAILABLE", stage = VoicePlaybackFailureStage.CATALOG)
                            return@work
                        }
                        val eligible = eligibleVoices(voices, config.language, config.online)
                        val voice = eligible.firstOrNull { it.name == config.voice } ?: eligible.firstOrNull()
                        if (!config.online && voice == null) {
                            fail("No offline voice is installed for this language. Your answer remains in chat.", code = "OFFLINE_VOICE_UNAVAILABLE", stage = VoicePlaybackFailureStage.CATALOG)
                            return@work
                        }
                        if (voice != null && engine.setVoice(voice) == TextToSpeech.ERROR) {
                            fail("The selected voice is unavailable. Choose an installed voice; captions remain available.", code = "VOICE_UNAVAILABLE", stage = VoicePlaybackFailureStage.CATALOG)
                            return@work
                        }
                        if (engine.setSpeechRate(config.rate) == TextToSpeech.ERROR) {
                            fail("The speech engine could not apply this rate. Captions remain available.")
                            return@work
                        }
                        configuredEngine = engine
                        configuredSpeech = config
                    }
                    // Cancellation/configuration changes during a blocking Binder call must not start old audio.
                    if (closed || ticket != generation) return@work
                    val end = minOf(text.length, 12000).let { if (it > 0 && text[it - 1].isHighSurrogate()) it - 1 else it }
                    val spoken = text.substring(0, end) + if (text.length > 12000) " ${VoiceSpeechText.LIMIT_NOTICE}" else ""
                    val projection = pronunciation.project(spoken, englishFallback = Locale.forLanguageTag(config.language).language == "en")
                    val chunks = speechChunks(projection.text, minOf(3000, TextToSpeech.getMaxSpeechInputLength()))
                    var chunkOffset = 0
                    val chunkStarts = chunks.map { chunk -> chunkOffset.also { chunkOffset += chunk.length } }
                    val finalId = "$ticket:${chunks.lastIndex}"
                    val skipped = chunks.indices.map { (resumeFrom - chunkStarts[it]).coerceIn(0, chunks[it].length) }
                    val utteranceIds = chunks.indices.filter { skipped[it] < chunks[it].length }.mapTo(hashSetOf()) { "$ticket:$it" }
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onBeginSynthesis(utteranceId: String?, sampleRateInHz: Int, audioFormat: Int, channelCount: Int) {
                            if (!closed && ticket == generation && engineVersion == speechGeneration && tts === engine && utteranceId in utteranceIds) {
                                observations?.synthesisStarted()
                            }
                        }
                        override fun onStart(utteranceId: String?) {
                            if (!closed && ticket == generation && engineVersion == speechGeneration && tts === engine && utteranceId in utteranceIds) {
                                observations?.firstAudio(VoiceDiagnosticTrace.FirstAudio.UTTERANCE_START)
                            }
                            main.post {
                                if (!closed && ticket == generation && engineVersion == speechGeneration && tts === engine && utteranceId in utteranceIds) {
                                    event("tts_audio_started · utterance=$utteranceId", ticket)
                                    val index = utteranceId?.substringAfterLast(':')?.toIntOrNull()
                                    val length = index?.let(chunks::getOrNull)?.length ?: 3000
                                    bookmark = original
                                    if (index != null) original.offset = maxOf(original.offset, chunkStarts[index])
                                    armWatchdog((length * 150L + 15_000).coerceIn(30_000, 480_000)) {
                                        if (!closed && ticket == generation) {
                                            terminal("timeout_playback")
                                            stop()
                                            observations?.playbackFailure("TIMEOUT")
                                            error(systemFailure("Speech playback stopped responding. Your answer remains in chat.", "TIMEOUT", VoicePlaybackFailureStage.PLAYBACK))
                                        }
                                    }
                                    if (!reportedStart) {
                                        reportedStart = true
                                        audioStarted?.invoke()
                                    }
                                }
                            }
                        }
                        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                            if (utteranceId !in utteranceIds) return
                            val index = utteranceId?.substringAfterLast(':')?.toIntOrNull() ?: return
                            val utterance = chunks.getOrNull(index) ?: return
                            if (start !in 0 until end || end > utterance.length - skipped[index]) return
                            val from = start + skipped[index]
                            val endExclusive = end + skipped[index]
                            if (utterance[from].isLowSurrogate() || utterance[endExclusive - 1].isHighSurrogate()) return
                            main.post {
                                if (!closed && ticket == generation && engineVersion == speechGeneration && tts === engine) {
                                    original.offset = maxOf(original.offset, chunkStarts[index] + from)
                                    val callback = rangeObserver ?: return@post
                                    if (projection.text == spoken) {
                                        callback(index, utterance, from until endExclusive)
                                    } else {
                                        // Multiple engine chunks still refer to one unchanged displayed
                                        // segment, including corrections expanded across a chunk break.
                                        val offset = chunkStarts[index]
                                        projection.sourceRange(offset + from, offset + endExclusive)?.let { callback(0, spoken, it) }
                                    }
                                }
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            main.post {
                                if (!closed && ticket == generation && engineVersion == speechGeneration && tts === engine && utteranceId in utteranceIds) {
                                    event("tts_utterance_completed · utterance=$utteranceId", ticket)
                                    if (utteranceId == finalId) {
                                        val finished = synchronized(speechStateLock) {
                                            if (closed || ticket != generation || engineVersion != speechGeneration || tts !== engine || speechState != SpeechEngineState.SPEAKING) {
                                                false
                                            } else {
                                                // Natural completion has already drained this engine's
                                                // queue. Cleanup must not issue an idle Binder stop.
                                                speechState = SpeechEngineState.READY
                                                true
                                            }
                                        }
                                        if (!finished) return@post
                                        terminal("completed")
                                        stop()
                                        complete()
                                    }
                                }
                            }
                        }

                        @Deprecated("Platform compatibility callback")
                        override fun onError(utteranceId: String?) {
                            if (engineVersion == speechGeneration && tts === engine && (utteranceId == null || utteranceId in utteranceIds)) {
                                fail("Could not play this response. Turn off the speaker to continue with captions.", retireEngine = true, code = "AUDIO_FAILED", stage = VoicePlaybackFailureStage.PLAYBACK)
                            }
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            if (engineVersion == speechGeneration && tts === engine && (utteranceId == null || utteranceId in utteranceIds)) {
                                fail(
                                    "Could not play this response. Turn off the speaker to continue with captions.",
                                    retireEngine = true,
                                    code = androidSpeechFailureCode(errorCode),
                                    stage = VoicePlaybackFailureStage.PLAYBACK,
                                    platformErrorCode = errorCode
                                )
                            }
                        }
                    })
                    for ((index, chunk) in chunks.withIndex()) {
                        if (skipped[index] == chunk.length) continue
                        val admitted = synchronized(speechStateLock) {
                            if (closed || ticket != generation || engineVersion != speechGeneration || tts !== engine || !speechReady) {
                                false
                            } else {
                                speechState = SpeechEngineState.SPEAKING
                                true
                            }
                        }
                        if (!admitted) return@work
                        if (!config.online && engine.voice?.isNetworkConnectionRequired != false) {
                            fail("Choose an installed offline voice. Captions are still available.", retireEngine = true, code = "OFFLINE_VOICE_UNAVAILABLE", stage = VoicePlaybackFailureStage.CATALOG)
                            return@work
                        }
                        val parameters = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, speechVolume) }
                        if (engine.speak(chunk.drop(skipped[index]), TextToSpeech.QUEUE_ADD, parameters, "$ticket:$index") == TextToSpeech.ERROR) {
                            fail("Could not play this response. Captions are still available.", retireEngine = true, code = "AUDIO_FAILED", stage = VoicePlaybackFailureStage.PLAYBACK, platformErrorCode = TextToSpeech.ERROR)
                            break
                        }
                    }
                } catch (failure: Exception) {
                    fail("The speech engine stopped. Turn off the speaker or try again.", retireEngine = true, cause = failure)
                }
            }
        }
        if (speechReady) {
            play()
            return
        }
        pendingSpeech = play
        initializeSpeech()
    }

    private fun initializeSpeech() {
        if (tts != null || closed || speechState == SpeechEngineState.INITIALIZING) return
        speechState = SpeechEngineState.INITIALIZING
        mutableVoiceCatalog.value = SpeechVoiceCatalogState.CHECKING
        val initialization = ++speechGeneration
        val initializationLease = SpeechInitialization(initialization)
        speechInitialization = initializationLease
        // Voice-settings discovery also binds TTS without a pending utterance.
        // A missing initialization callback must not leave its catalogue checking forever.
        speechInitializationTimeout = Runnable {
            if (!closed && initialization == speechGeneration && speechState == SpeechEngineState.INITIALIZING) {
                val failed = playbackError
                val pending = pendingSpeech
                event("tts_initialization_timeout · engineInstance=$initialization")
                releaseSpeech(SpeechVoiceCatalogState.UNAVAILABLE)
                if (pending != null) {
                    terminal("timeout_initialization")
                    stop()
                    failed?.invoke(systemFailure("The speech engine did not initialize. Your answer remains in chat.", "TIMEOUT", VoicePlaybackFailureStage.INITIALIZATION))
                }
            }
        }.also { main.postDelayed(it, 10_000) }
        try {
            val engine = speechFactory(context) listener@{ status ->
                // Android may deliver duplicate or late callbacks. Only the first result owns
                // this engine; a late successful bind is shut down after it becomes bound.
                if (!initializationLease.result.compareAndSet(null, status)) return@listener
                dispatchSpeechInitialization(initializationLease, status)
            }
            initializationLease.engine = engine
            tts = engine
            event("tts_engine_created · engineInstance=$initialization · activeOwnedEngines=${activeSpeechOwners.incrementAndGet()} · state=INITIALIZING")
            // Test doubles and vendor engines may call onInit before their constructor returns.
            // Re-dispatch after publishing engine/tts; handled fences the normal async path.
            initializationLease.result.get()?.let { dispatchSpeechInitialization(initializationLease, it) }
        } catch (failure: Exception) {
            speechInitialization = null
            val failed = playbackError
            val pending = pendingSpeech
            pendingSpeech = null
            playbackError = null
            releaseSpeech(SpeechVoiceCatalogState.UNAVAILABLE)
            if (pending != null) {
                // Constructor failure must retire the same watchdog and audio
                // focus as an asynchronous initialization failure before notifying.
                terminal("initialization_failed")
                stop()
                failed?.invoke(systemFailure("Could not start text-to-speech. Install a voice or continue with captions.", "INITIALIZATION_FAILED", VoicePlaybackFailureStage.INITIALIZATION, failure))
            }
        }
    }

    private fun dispatchSpeechInitialization(initialization: SpeechInitialization, status: Int) {
        main.post {
            val initializedEngine = initialization.engine ?: return@post
            if (!initialization.handled.compareAndSet(false, true)) return@post
            if (initialization.retireAfterInitialization || closed || initialization.generation != speechGeneration || speechState != SpeechEngineState.INITIALIZING || tts !== initializedEngine) {
                if (status == TextToSpeech.SUCCESS) {
                    retireInitializedSpeech(initialization, "late_initialization")
                } else {
                    // No Binder connection exists, and no later callback can supersede the
                    // first terminal result. Break the listener/engine reference cycle.
                    initialization.engine = null
                }
                return@post
            }
            speechInitializationTimeout?.let(main::removeCallbacks)
            speechInitializationTimeout = null
            speechState = if (status == TextToSpeech.SUCCESS) SpeechEngineState.READY else SpeechEngineState.UNINITIALIZED
            event("tts_initialization_result · engineInstance=${initialization.generation} · state=${speechState.name}")
            val pending = pendingSpeech
            pendingSpeech = null
            if (speechReady) {
                if (pending != null) {
                    watchdog?.let(main::removeCallbacks)
                    watchdog = null
                    pending.invoke()
                } else {
                    prepareVoices()
                }
            } else {
                val failed = playbackError
                playbackError = null
                releaseSpeech(SpeechVoiceCatalogState.UNAVAILABLE, awaitLateInitialization = false)
                if (pending != null) {
                    terminal("initialization_failed")
                    stop()
                    failed?.invoke(systemFailure("Text-to-speech is unavailable. Install a voice or continue with captions.", "INITIALIZATION_FAILED", VoicePlaybackFailureStage.INITIALIZATION, platformErrorCode = status))
                }
            }
        }
    }

    private fun releaseSpeech(
        catalogState: SpeechVoiceCatalogState = SpeechVoiceCatalogState.UNINITIALIZED,
        awaitLateInitialization: Boolean = true,
        knownUnbound: Boolean = false
    ) {
        speechInitializationTimeout?.let(main::removeCallbacks)
        speechInitializationTimeout = null
        val previous = synchronized(speechStateLock) {
            val retired = tts?.let { engine ->
                Triple(engine, speechGeneration, speechInitialization?.takeIf { it.engine === engine })
            }
            speechGeneration++
            speechState = if (closed) SpeechEngineState.CLOSED else SpeechEngineState.UNINITIALIZED
            tts = null
            speechInitialization = null
            retired
        }
        installedVoices = emptySet()
        mutableVoices.value = emptyList()
        voiceQueryInFlight = null
        mutableVoiceCatalog.value = catalogState
        if (previous != null) {
            val (engine, version, initialization) = previous
            event("tts_engine_retired · engineInstance=$version · activeOwnedEngines=${activeSpeechOwners.decrementAndGet()} · state=${speechState.name}")
            if (knownUnbound) {
                initialization?.engine = null
                speechWork.execute {
                    if (configuredEngine === engine) {
                        configuredEngine = null
                        configuredSpeech = null
                    }
                }
                event("tts_shutdown_skipped · engineInstance=$version · reason=already_disconnected")
            } else {
                when (initialization?.result?.get()) {
                    TextToSpeech.SUCCESS -> retireInitializedSpeech(initialization, "retired")
                    null -> {
                        // shutdown() before onInit(SUCCESS) produces Android's misleading
                        // "not bound" warning. Defer until a late successful bind, if one arrives.
                        initialization?.retireAfterInitialization = awaitLateInitialization
                        event("tts_shutdown_deferred · engineInstance=$version · awaitingInitialization=$awaitLateInitialization")
                    }
                    else -> {
                        initialization.engine = null
                        event("tts_shutdown_skipped · engineInstance=$version · reason=initialization_failed")
                    }
                }
            }
        }
    }

    private fun retireInitializedSpeech(initialization: SpeechInitialization, reason: String) {
        val engine = initialization.engine ?: return
        if (!initialization.shutdown.compareAndSet(false, true)) return
        val cleanup = Runnable {
            if (configuredEngine === engine) {
                configuredEngine = null
                configuredSpeech = null
            }
            runCatching { engine.shutdown() }
        }
        try {
            speechWork.execute(cleanup)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // A close can retire the worker before a late platform callback. This one bounded
            // Binder cleanup is preferable to retaining an initialized engine for the process.
            cleanup.run()
        }
        event("tts_shutdown_dispatched · engineInstance=${initialization.generation} · reason=$reason")
    }

    override fun stop() {
        if (closed) return
        bookmark = null
        terminal("interrupted")
        val cancelledSpeech = synchronized(speechStateLock) {
            generation++
            tts?.takeIf { speechReady }?.let { it to speechGeneration }
        }
        watchdog?.let(main::removeCallbacks)
        watchdog = null
        requestRecognitionFinish = null
        focus?.let { runCatching { audioManager?.abandonAudioFocusRequest(it) } }
        focus = null
        pendingSpeech = null
        playbackError = null
        val interruptedRecognition = recognitionActive
        recognitionActive = false
        VoiceMicrophoneLease.requestRelease(sessionId)
        val released = if (interruptedRecognition) retireRecognizer() else recognizerReleaseFailure == null
        recognitionGate.release(sessionId)
        if (released) VoiceMicrophoneLease.release(sessionId) else VoiceMicrophoneLease.releaseUnconfirmed(sessionId)
        // Queue cancellation behind configuration/admission on the same worker.
        // Inspect state there: a stop racing a final admission must still cancel
        // its queued audio, while INITIALIZING/idle engines never receive stop().
        cancelledSpeech?.let { (speech, engineVersion) ->
            speechWork.execute {
                val needsStop = synchronized(speechStateLock) {
                    if (tts === speech && engineVersion == speechGeneration && speechState == SpeechEngineState.SPEAKING) {
                        speechState = SpeechEngineState.READY
                        true
                    } else {
                        false
                    }
                }
                if (needsStop) {
                    val stopped = runCatching { speech.stop() }.getOrDefault(TextToSpeech.ERROR)
                    if (stopped == TextToSpeech.ERROR) {
                        main.post {
                            if (tts === speech && engineVersion == speechGeneration) releaseSpeech(SpeechVoiceCatalogState.UNAVAILABLE)
                        }
                    }
                }
            }
        }
    }

    override fun finishListening() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (!closed && recognitionActive) requestRecognitionFinish?.invoke()
    }

    /** Release an idle system service before changing backends or leaving the voice screen. */
    internal fun releaseRecognition(preservePlayback: Boolean = false) {
        if (!preservePlayback || recognitionActive) stop()
        retireRecognizer()
    }

    private fun reportUnconfirmedRecognitionRelease(listener: VoiceAudio.Listener): Boolean {
        val failure = recognizerReleaseFailure ?: return false
        listener.failure(
            "Microphone release could not be confirmed. Restart the app before using Voice again. Your conversation is retained.",
            "VOICE_MICROPHONE_RELEASE_UNCONFIRMED",
            cause = LocalVoiceCaptureException("Android speech service release was not confirmed", "MICROPHONE_RELEASE_UNCONFIRMED", "capture_release", cause = failure, microphoneObservation = VoiceMicrophoneLease.observeOwned(sessionId))
        )
        return true
    }

    private fun retireRecognizer(): Boolean {
        // A failed destruction cannot be retried by stop/close or another listen call.
        if (recognizerReleaseFailure != null) return false
        val previous = recognizer ?: return true
        val previousInstance = recognizerInstance
        cachedRecognitionSupport = null
        runCatching { previous.cancel() }
        val failure = runCatching { previous.destroy() }.exceptionOrNull()
        if (failure != null) {
            recognizerReleaseFailure = failure
            VoiceMicrophoneLease.releaseUnconfirmed(sessionId)
            recognitionFailure("VOICE_MICROPHONE_RELEASE_UNCONFIRMED", "capture_release", true)
            event("recognizer_release_unconfirmed · engineInstance=$previousInstance · activeOwnedEngines=${activeRecognizerOwners.get()} · destroyCompleted=false")
            return false
        }
        recognizer = null
        recognizerInstance = null
        recognizerOnDevice = null
        if (previousInstance != null) event("recognizer_retired · engineInstance=$previousInstance · activeOwnedEngines=${activeRecognizerOwners.decrementAndGet()} · destroyCompleted=true")
        return true
    }

    override fun close() {
        if (closed) return
        terminal("disposed")
        releaseRecognition()
        closed = true
        runCatching { audioManager?.unregisterAudioDeviceCallback(routeCallback) }
        communicationRoute.release()
        releaseSpeech()
        (speechWork as? java.util.concurrent.ExecutorService)?.shutdown()
        main.removeCallbacksAndMessages(null)
    }
}
