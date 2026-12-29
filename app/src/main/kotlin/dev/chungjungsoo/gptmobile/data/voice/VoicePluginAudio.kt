package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal interface KokoroOutput : VoicePlaybackTransport {
    /** Presentation clock of the active utterance. A streaming total is unknown until the final PCM batch. */
    val presentedAudioMs: Long? get() = null
    val renderedDurationMs: Long? get() = null
    val outputLevel: kotlinx.coroutines.flow.StateFlow<Float?>? get() = null
    val synthesisFeedback: kotlinx.coroutines.flow.StateFlow<VoiceSynthesisFeedback>? get() = null
    val reportsPlaybackStart: Boolean get() = false
    fun bindPlaybackStarted(started: (() -> Unit)?) = Unit
    fun bindSpokenRange(spoken: SpokenRangeObserver?) = Unit
    fun bindTimedSpokenRange(spoken: TimedSpokenRangeObserver?) = Unit
    fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, canFallback: Boolean) -> Unit)
    fun speakProjected(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, canFallback: Boolean) -> Unit) = speak(text, voice, complete, error)
    fun openReply(voice: KokoroVoice, complete: () -> Unit, error: (String, canFallback: Boolean) -> Unit): VoiceReplyPlayback? = null
    fun speakWithFailure(text: String, voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, canFallback: Boolean) -> Unit) =
        speak(text, voice, complete) { message, canFallback -> error(VoicePlaybackFailure(message), canFallback) }
    fun speakProjectedWithFailure(text: String, voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, canFallback: Boolean) -> Unit) =
        speakProjected(text, voice, complete) { message, canFallback -> error(VoicePlaybackFailure(message), canFallback) }
    fun openReplyWithFailure(voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, canFallback: Boolean) -> Unit): VoiceReplyPlayback? =
        openReply(voice, complete) { message, canFallback -> error(VoicePlaybackFailure(message), canFallback) }
    fun configureThreads(value: Int) = Unit
    fun configurePacing(pause: VoicePauseDuration, performance: VoicePerformanceMode) = Unit
    fun configurePronunciation(overrides: Map<String, String>, language: String = "en") = Unit
    fun configureSpeechVolume(value: Float) = Unit
    fun configureCaptionOffset(milliseconds: Int) = Unit
    fun configureCaptionAlignment(enabled: Boolean) = Unit
    fun calibrateCaptionOffset(milliseconds: Int) = configureCaptionOffset(milliseconds)
    fun configureEngine(factory: VoicePhraseEngineFactory) = Unit
    fun benchmark(voice: KokoroVoice, completed: (String) -> Unit) = completed("This speech engine does not support calibration.")
    fun prewarm(voice: KokoroVoice, assetsOnly: Boolean = false) = Unit
    fun cancelPrewarm() = Unit
    fun releaseWarmModel() = Unit

    /** Acknowledgement requires confirmed model and playback retirement from an open owner. */
    fun releaseWarmModel(completed: () -> Unit) = releaseWarmModel()
    fun stop()
    fun stop(reason: String) = stop()
    fun bindReply(id: String) = Unit
    fun bindDiagnostics(probe: VoiceDiagnosticTrace.Probe?) = Unit
    fun close()

    /** Call off main after close. A native retirement failure never authorizes replacement. */
    fun awaitClosed(timeoutMs: Long): Boolean = true
}

internal typealias VoiceOfflineSpeech = (String, () -> Unit, (VoicePlaybackFailure) -> Unit) -> Unit

/** Owns the microphone and playback backend for the visible voice session. */
internal class VoicePluginAudio(
    private val system: VoiceAudio,
    private val local: VoiceRecognitionInput,
    private val kokoro: KokoroOutput?,
    private val captureOfflineSpeech: () -> VoiceOfflineSpeech,
    private val releaseSystemRecognition: () -> Unit,
    private val nowNanos: () -> Long = System::nanoTime
) : VoiceAudio,
    VoicePlaybackTransport {
    constructor(
        system: VoiceAudio,
        local: VoiceRecognitionInput,
        kokoro: KokoroOutput? = null,
        offlineSpeech: VoiceOfflineSpeech = { _, _, error ->
            error(VoicePlaybackFailure("No offline Android voice is available.", code = "OFFLINE_VOICE_UNAVAILABLE", sourceProvider = "system", stage = VoicePlaybackFailureStage.CATALOG))
        },
        releaseSystemRecognition: () -> Unit
    ) : this(system, local, kokoro, captureOfflineSpeech = { offlineSpeech }, releaseSystemRecognition)

    private var closed = false
    var requireLocalOutput: Boolean = false
    private var playbackGeneration = 0L
    private var playbackStarted: (() -> Unit)? = null
    private var spokenRange: SpokenRangeObserver? = null
    private var timedSpokenRange: TimedSpokenRangeObserver? = null
    private var captionSourceReset: (() -> Unit)? = null
    private var diagnosticProbe: VoiceDiagnosticTrace.Probe? = null
    private val interruption = local as? VoiceInterruptionInput
    private val unavailableInterruption = MutableStateFlow(VoiceInterruptionStatus.UNAVAILABLE)
    val interruptionState: StateFlow<VoiceInterruptionStatus>
        get() = if (recognitionBackend == VoiceRecognitionBackend.LOCAL_MOONSHINE) interruption?.interruptionState ?: unavailableInterruption else unavailableInterruption
    private var interruptionEnabled = false
    private var interrupted: (() -> Unit)? = null
    private var monitoringTicket: Long? = null
    private var interruptionEpoch = 0L
    private var playingTicket: Long? = null
    private var playingTransport: VoicePlaybackTransport? = null
    private var transportPaused = false
    override val transportAvailable: Boolean
        get() = !closed && playingTicket == playbackGeneration && playingTransport?.transportAvailable == true

    override fun setPlaybackPaused(paused: Boolean): Boolean {
        val ticket = playingTicket ?: return false
        if (!transportAvailable || playingTransport?.setPlaybackPaused(paused) != true || playbackGeneration != ticket) return false
        transportPaused = paused
        if (paused) {
            stopMonitoring(clearPlayback = false)
        } else if (playingTransport === kokoro) {
            // Android TTS reacquires focus and reports its own fresh playback start.
            startMonitoring(ticket)
        }
        return true
    }

    override fun setPlaybackSpeed(speed: Float): Boolean {
        val ticket = playingTicket ?: return false
        return transportAvailable && playingTransport?.setPlaybackSpeed(speed) == true && playbackGeneration == ticket
    }

    private var playbackLevel: () -> Float? = { null }
    private val mutablePlaybackHasMeter = MutableStateFlow(false)

    /** Route capability, not the latest sample: a quiet or refilling local meter stays metered. */
    val playbackHasMeter: StateFlow<Boolean> get() = mutablePlaybackHasMeter
    var listeningStyle: VoiceListeningStyle
        get() = (local as? LocalVoiceRecognitionInput)?.listeningStyle ?: VoiceListeningStyle.NATURAL
        set(value) {
            (local as? LocalVoiceRecognitionInput)?.listeningStyle = value
        }
    var translationSensitivity: Boolean
        get() = (local as? LocalVoiceRecognitionInput)?.translationSensitivity ?: false
        set(value) {
            (local as? LocalVoiceRecognitionInput)?.translationSensitivity = value
        }
    var captureBatchMs: Int
        get() = (local as? LocalVoiceRecognitionInput)?.captureBatchMs ?: 40
        set(value) {
            (local as? LocalVoiceRecognitionInput)?.captureBatchMs = value
        }

    override fun configureInterruption(enabled: Boolean, interrupted: (() -> Unit)?) {
        interruptionEnabled = enabled
        this.interrupted = interrupted
        if (!enabled) stopMonitoring(clearPlayback = false) else playingTicket?.let(::startMonitoring)
    }

    private fun playbackBegan(ticket: Long, meter: StateFlow<Float?>? = null, route: VoicePlaybackTransport? = system as? VoicePlaybackTransport) {
        if (closed || playbackGeneration != ticket) return
        playingTransport = route
        playingTicket = ticket
        playbackLevel = { meter?.value }
        mutablePlaybackHasMeter.value = meter != null
        playbackStarted?.invoke()
        startMonitoring(ticket)
    }

    private fun startMonitoring(ticket: Long) {
        if (closed || transportPaused || !interruptionEnabled || recognitionBackend != VoiceRecognitionBackend.LOCAL_MOONSHINE || monitoringTicket == ticket || playbackGeneration != ticket) return
        monitoringTicket = ticket
        val epoch = ++interruptionEpoch
        interruption?.startInterruptionMonitoring(playbackLevel) {
            if (!closed && interruptionEnabled && playbackGeneration == ticket && interruptionEpoch == epoch) {
                interruptionEpoch++
                monitoringTicket = null
                interrupted?.invoke()
            }
        }
    }

    private fun stopMonitoring(clearPlayback: Boolean = true) {
        interruptionEpoch++
        monitoringTicket = null
        if (clearPlayback) {
            playingTicket = null
            playingTransport = null
            transportPaused = false
            mutablePlaybackHasMeter.value = false
        }
        interruption?.stopInterruptionMonitoring()
    }

    private fun playbackFinished(ticket: Long, action: () -> Unit) {
        if (closed || playbackGeneration != ticket) return
        stopMonitoring()
        playbackGeneration++
        action()
    }
    override fun bindPlaybackStarted(started: (() -> Unit)?) {
        playbackStarted = started
    }

    override fun bindSpokenRange(spoken: ((Int, String, IntRange) -> Unit)?) {
        spokenRange = spoken
        if (spoken == null) {
            system.bindSpokenRange(null)
            kokoro?.bindSpokenRange(null)
        }
    }

    override fun configurePronunciation(overrides: Map<String, String>, language: String) {
        val cleaned = VoicePronunciationOverrides.clean(overrides)
        system.configurePronunciation(cleaned, language)
        kokoro?.configurePronunciation(cleaned, language)
    }

    override fun configureSpeechVolume(value: Float) {
        if (closed) return
        val volume = VoiceSpeechVolume.normalize(value)
        system.configureSpeechVolume(volume)
        kokoro?.configureSpeechVolume(volume)
    }

    /** Recognition receives the written forms, not output phonetic substitutions. */
    fun configureRecognitionVocabulary(words: List<String>) = local.configureVocabulary(words)

    override fun bindTimedSpokenRange(spoken: ((Int, String, IntRange, VoiceCaptionTiming) -> Unit)?) {
        timedSpokenRange = spoken
        if (spoken == null) kokoro?.bindTimedSpokenRange(null)
    }

    override fun bindCaptionSourceReset(reset: (() -> Unit)?) {
        captionSourceReset = reset
    }

    private fun bindSystemCaptions(current: () -> Boolean) {
        val observer = spokenRange
        system.bindSpokenRange(if (observer == null) null else { index, text, range -> if (current()) observer(index, text, range) })
    }

    private fun bindLocalCaptions(current: () -> Boolean) {
        val observer = spokenRange
        val timed = timedSpokenRange
        kokoro?.bindSpokenRange(if (observer == null) null else { index, text, range -> if (current()) observer(index, text, range) })
        kokoro?.bindTimedSpokenRange(if (timed == null) null else { index, text, range, timing -> if (current()) timed(index, text, range, timing) })
    }

    // offlineSpeech belongs to the same Android output and shares its start observer.
    override val reportsPlaybackStart: Boolean
        get() = system.reportsPlaybackStart && (kokoroVoice == null || kokoro == null || kokoro.reportsPlaybackStart)
    var synthesisSupported: Boolean = true
    var kokoroVoice: KokoroVoice? = null
        set(value) {
            if (closed || field == value) return
            stop()
            if (value == null || value.lexicon != field?.lexicon) kokoro?.releaseWarmModel()
            field = value
        }
    var recognitionBackend: VoiceRecognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE
        set(value) {
            if (closed || field == value) return
            stop()
            if (field == VoiceRecognitionBackend.LOCAL_MOONSHINE && value == VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE) {
                // The Android route no longer needs the resident local model. Its owner
                // queues native retirement; changing routes does not confirm completion.
                (local as? LocalVoiceRecognitionInput)?.releaseWarmModel()
            }
            releaseSystemRecognition()
            field = value
        }

    override fun retryAfterMillis(): Long = if (recognitionBackend == VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE) system.retryAfterMillis() else 0

    override val streamsReplies: Boolean get() = !closed && kokoro != null && kokoroVoice != null && synthesisSupported

    override fun openReply(complete: () -> Unit, error: (String) -> Unit): VoiceReplyPlayback? =
        openReplyWithFailure(complete) { error(it.message) }

    override fun openReplyWithFailure(complete: () -> Unit, error: (VoicePlaybackFailure) -> Unit): VoiceReplyPlayback? {
        if (!streamsReplies) return null
        val output = kokoro ?: return null
        val voice = kokoroVoice ?: return null
        stopMonitoring()
        local.stop()
        system.stop()
        val ticket = ++playbackGeneration
        val fallbackText = StringBuilder()
        val offlineSpeech = captureOfflineSpeech()
        val resetCaptions = captionSourceReset
        var useFallback = false
        var fallbackStarted = false
        var fallbackFailure: VoicePlaybackFailure? = null
        val origin = diagnosticProbe
        var finished = false
        fun current() = !closed && playbackGeneration == ticket
        bindLocalCaptions { current() && !useFallback }
        bindSystemCaptions { current() && useFallback }
        output.bindPlaybackStarted { if (current() && !useFallback) playbackBegan(ticket, output.outputLevel, output) }
        system.bindPlaybackStarted { if (current() && useFallback) playbackBegan(ticket) }
        fun finishFallback() {
            if (!current() || fallbackStarted) return
            val original = fallbackFailure ?: return
            fallbackStarted = true
            origin?.playbackFallback(original, "STARTED")
            resetCaptions?.invoke()
            if (!current()) return
            offlineSpeech(fallbackText.toString(), {
                if (current()) origin?.playbackFallback(original, "SUCCEEDED")
                playbackFinished(ticket, complete)
            }, {
                val chain = original.afterFallback(it)
                if (current()) origin?.playbackFallback(chain, "FAILED")
                playbackFinished(ticket) { error(chain) }
            })
        }
        val reply = output.openReplyWithFailure(voice, complete = {
            // The original producer no longer owns completion once recovery is selected.
            if (!useFallback) playbackFinished(ticket, complete)
        }, error = { failure, canFallback ->
            if (current() && !useFallback) {
                stopMonitoring()
                if (canFallback && !requireLocalOutput) {
                    useFallback = true
                    fallbackFailure = failure
                    if (finished) finishFallback()
                } else {
                    playbackFinished(ticket) { error(failure) }
                }
            }
        }) ?: return null
        return object : VoiceReplyPlayback {
            override fun enqueue(text: String) {
                if (finished || !current()) return
                fallbackText.append(text)
                if (!useFallback) reply.enqueue(text)
            }

            override fun finish() {
                if (finished || !current()) return
                finished = true
                if (useFallback) finishFallback() else reply.finish()
            }
        }
    }

    override fun listen(listener: VoiceAudio.Listener) = listenWithFeedback(listener, null)

    override fun listenWithFeedback(listener: VoiceAudio.Listener, feedback: (() -> Boolean)?) {
        if (closed) return
        stopMonitoring()
        val ticket = ++playbackGeneration
        kokoro?.stop("microphone_started")
        awaitCaptureRelease(ticket) { released ->
            if (!released) {
                listener.failure(
                    "The previous microphone session has not finished releasing. Your words are kept; wait before retrying or reopen Voice.",
                    "VOICE_MICROPHONE_BUSY",
                    cause = LocalVoiceCaptureException("Microphone release was not confirmed", "MICROPHONE_RELEASE_TIMEOUT", "capture_release")
                )
                return@awaitCaptureRelease
            }
            when (recognitionBackend) {
                VoiceRecognitionBackend.LOCAL_MOONSHINE -> {
                    system.stop()
                    releaseSystemRecognition()
                    local.listenWithFeedback(listener, feedback)
                }
                VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE -> {
                    system.listenWithFeedback(listener, feedback)
                }
            }
        }
    }

    /** A route change must not reconfigure Android while either local recorder still owns capture. */
    fun changeRoute(select: () -> Boolean, complete: (Boolean) -> Unit) {
        if (closed) return
        stop("audio_route_changed")
        releaseSystemRecognition()
        awaitCaptureRelease(playbackGeneration) { released -> complete(released && select()) }
    }

    private fun awaitCaptureRelease(ticket: Long, complete: (Boolean) -> Unit) {
        val handoffStarted = nowNanos()
        val completed = AtomicBoolean()
        fun remainingWait() = (VoiceCaptureHandoff.TIMEOUT_MILLIS - TimeUnit.NANOSECONDS.toMillis((nowNanos() - handoffStarted).coerceAtLeast(0))).coerceIn(0, VoiceCaptureHandoff.TIMEOUT_MILLIS)
        fun releaseCapture() {
            if (closed || playbackGeneration != ticket) return
            local.stopCapture(remainingWait()) { released ->
                if (closed || playbackGeneration != ticket || !completed.compareAndSet(false, true)) return@stopCapture
                complete(released)
            }
        }
        if (interruption == null) {
            releaseCapture()
        } else {
            val interruptionCompleted = AtomicBoolean()
            interruption.stopInterruptionMonitoring(remainingWait()) { released ->
                if (closed || playbackGeneration != ticket || !interruptionCompleted.compareAndSet(false, true)) return@stopInterruptionMonitoring
                if (released) {
                    releaseCapture()
                } else if (completed.compareAndSet(false, true)) {
                    complete(false)
                }
            }
        }
    }

    override fun finishListening() {
        if (closed) return
        when (recognitionBackend) {
            VoiceRecognitionBackend.LOCAL_MOONSHINE -> local.finishListening()
            VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE -> system.finishListening()
        }
    }

    override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) =
        speakWithFailure(text, complete) { error(it.message) }

    override fun speakWithFailure(text: String, complete: () -> Unit, error: (VoicePlaybackFailure) -> Unit) {
        if (closed) return
        stopMonitoring()
        local.stop()
        val ticket = ++playbackGeneration
        val origin = diagnosticProbe
        val offlineSpeech = captureOfflineSpeech()
        val resetCaptions = captionSourceReset
        fun current() = !closed && ticket == playbackGeneration
        bindSystemCaptions(::current)
        system.bindPlaybackStarted { if (current()) playbackBegan(ticket) }
        val voice = kokoroVoice
        if (voice == null) {
            if (requireLocalOutput) {
                error(VoicePlaybackFailure("Choose a Kokoro voice in Voice settings to read this response."))
                return
            }
            system.speakWithFailure(text, { playbackFinished(ticket, complete) }, { playbackFinished(ticket) { error(it) } })
            return
        }
        if (kokoro == null || !synthesisSupported) {
            if (requireLocalOutput) {
                error(VoicePlaybackFailure("Local voice playback is unavailable. Check Kokoro in Voice settings; your response is kept in chat."))
                return
            }
            offlineSpeech(text, { playbackFinished(ticket, complete) }, { playbackFinished(ticket) { error(it) } })
            return
        }
        system.stop()
        bindLocalCaptions(::current)
        kokoro.bindPlaybackStarted { if (current()) playbackBegan(ticket, kokoro.outputLevel, kokoro) }
        kokoro.speakProjectedWithFailure(text, voice, complete = {
            if (!closed && ticket == playbackGeneration) {
                stopMonitoring()
                playbackGeneration++
                complete()
            }
        }, error = { failure, canFallback ->
            if (!closed && ticket == playbackGeneration) {
                stopMonitoring()
                val fallbackTicket = ++playbackGeneration
                fun fallbackCurrent() = !closed && fallbackTicket == playbackGeneration
                if (canFallback && !requireLocalOutput) {
                    origin?.playbackFallback(failure, "STARTED")
                    bindSystemCaptions(::fallbackCurrent)
                    system.bindPlaybackStarted { if (fallbackCurrent()) playbackBegan(fallbackTicket) }
                    resetCaptions?.invoke()
                    if (fallbackCurrent()) {
                        offlineSpeech(text, {
                            if (fallbackCurrent()) origin?.playbackFallback(failure, "SUCCEEDED")
                            playbackFinished(fallbackTicket, complete)
                        }, {
                            val chain = failure.afterFallback(it)
                            if (fallbackCurrent()) origin?.playbackFallback(chain, "FAILED")
                            playbackFinished(fallbackTicket) { error(chain) }
                        })
                    }
                } else {
                    error(failure)
                }
            }
        })
    }

    override fun bindReply(id: String) {
        kokoro?.bindReply(id)
    }

    override fun bindDiagnostics(probe: VoiceDiagnosticTrace.Probe?) {
        diagnosticProbe = probe
        system.bindDiagnostics(probe)
        local.bindDiagnostics(probe)
        kokoro?.bindDiagnostics(probe)
    }

    override fun stop() = stop("audio_stop")

    override fun stop(reason: String) {
        if (closed) return
        stopMonitoring()
        playbackGeneration++
        local.stop()
        kokoro?.stop(reason)
        system.stop()
    }

    override fun close() {
        if (closed) return
        stopMonitoring()
        closed = true
        local.close()
        kokoro?.close()
        system.close()
    }
}
