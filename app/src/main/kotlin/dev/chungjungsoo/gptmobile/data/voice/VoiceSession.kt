package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord

/** Main-thread input for one reply. stop() on the owning VoiceAudio cancels the stream. */
interface VoiceReplyPlayback {
    fun enqueue(text: String)
    fun finish()
}

/** Versioned boundary shared by installed local recognition and Android speech. */
interface VoiceAudio {
    interface Listener {
        fun ending() = Unit
        fun failure(message: String, retryMillis: Long) = error(message)
        fun retryableFailure(message: String, retryMillis: Long) = failure(message, retryMillis)
        fun repairRequired(message: String, retryMillis: Long, action: VoiceRecoveryAction) = failure(message, retryMillis)
        fun failure(
            message: String,
            code: String,
            retryMillis: Long = 0,
            retryable: Boolean = false,
            recoveryAction: VoiceRecoveryAction? = null,
            cause: Throwable? = null
        ) {
            when {
                recoveryAction != null -> repairRequired(message, retryMillis, recoveryAction)
                retryable -> retryableFailure(message, retryMillis)
                else -> failure(message, retryMillis)
            }
        }
        fun ready()
        fun level(value: Float)
        fun partial(text: String)
        fun final(text: String)

        /** Only confident observed capture language is evidence; null revokes it. A configured locale is not detection. */
        fun detectedLanguage(languageTag: String?) = Unit
        fun partialTranscript(transcript: VoiceRecognitionTranscript) = partial(transcript.text)
        fun finalTranscript(transcript: VoiceRecognitionTranscript) = final(transcript.text)
        fun error(message: String)
    }
    fun retryAfterMillis(): Long = 0
    fun listen(listener: Listener)

    /** Backends with PCM access suppress the cue at capture; other backends announce their ready event. */
    fun listenWithFeedback(listener: Listener, feedback: (() -> Boolean)?) = listen(listener.withCaptureFeedback(feedback))

    fun finishListening() = Unit
    fun configureInterruption(enabled: Boolean, interrupted: (() -> Unit)?) = Unit
    fun configurePronunciation(overrides: Map<String, String>, language: String = "en") = Unit
    fun configureSpeechVolume(value: Float) = Unit
    fun speak(text: String, complete: () -> Unit, error: (String) -> Unit)

    /** Older backends keep their message-only contract; typed producers retain their actual cause. */
    fun speakWithFailure(text: String, complete: () -> Unit, error: (VoicePlaybackFailure) -> Unit) =
        speak(text, complete) { error(VoicePlaybackFailure(it)) }

    /** True only when this backend reports its first audible-output event. */
    val reportsPlaybackStart: Boolean get() = false

    /** Snapshot this observer for each operation; cancelled operations must never invoke it. */
    fun bindPlaybackStarted(started: (() -> Unit)?) = Unit
    fun bindSpokenRange(spoken: ((Int, String, IntRange) -> Unit)?) = Unit
    fun bindTimedSpokenRange(spoken: ((Int, String, IntRange, VoiceCaptionTiming) -> Unit)?) = Unit

    /** An authorized output fallback can restart the source with different utterance boundaries. */
    fun bindCaptionSourceReset(reset: (() -> Unit)?) = Unit
    val streamsReplies: Boolean get() = false
    fun openReply(complete: () -> Unit, error: (String) -> Unit): VoiceReplyPlayback? = null
    fun openReplyWithFailure(complete: () -> Unit, error: (VoicePlaybackFailure) -> Unit): VoiceReplyPlayback? =
        openReply(complete) { error(VoicePlaybackFailure(it)) }
    fun stop()

    /** Diagnostic origin accompanies intentional cancellation; generation completion is not a stop. */
    fun stop(reason: String) = stop()
    fun bindReply(id: String) = Unit
    fun bindDiagnostics(probe: VoiceDiagnosticTrace.Probe?) = Unit
    fun close()
}

enum class VoicePhase { PAUSED, STARTING, LISTENING, FINALIZING, REVIEWING, THINKING, PREPARING, SPEAKING, ERROR, CLOSED }
enum class VoiceRecoveryAction { MICROPHONE_PERMISSION, SPEECH_SERVICE, SPEECH_LANGUAGE, LOCAL_MODEL }

/** The same capture keeps its visual identity through partial recognition, corrections and playback. */
data class VoiceTranslationPrompt(val captureId: Long, val text: String)

/** Preparation does not dispatch. Its commit runs only while the exact draft still owns submission. */
internal data class VoiceDraftPreparation(val rejection: String? = null, val commit: () -> Unit = {})

data class VoiceState(
    val phase: VoicePhase = VoicePhase.PAUSED,
    val transcript: String = "",
    val reply: String = "",
    val level: Float = 0f,
    val muted: Boolean = false,
    val speaker: Boolean = true,
    val notice: String? = null,
    val retryAtMillis: Long = 0,
    val hasAudioLevel: Boolean = false,
    val awaitingReply: Boolean = false,
    val hasDraft: Boolean = false,
    val recoveryAction: VoiceRecoveryAction? = null,
    val spokenRange: IntRange? = null,
    val submittedDraftRequestId: String? = null,
    val playbackCaption: String? = null,
    val readingDetails: Boolean = false,
    val replyComplete: Boolean = false,
    val followUpsReady: Boolean = false,
    /** Stable through preview, playback and pause; a new reply or explicit replay gets a new owner. */
    val captionPresentationId: Long = 0,
    val translationPrompt: VoiceTranslationPrompt? = null,
    /** Input-audio timestamps belong to this transcript; playback captions keep their own clock. */
    val recognitionTranscript: VoiceRecognitionTranscript? = null,
    /** Bound to the captured words; edited, typed and restored text cannot borrow a previous capture's language. */
    val recognitionLanguage: VoiceRecognitionLanguage? = null,
    /** An observed input condition, independent of chat/provider completion and output focus. */
    val captureFailureCause: VoiceCaptureFailureCause? = null,
    val captureRecovery: VoiceCaptureRecovery? = null
)

internal enum class VoiceMicrophoneAction { LISTEN, FINISH_CAPTURE, STOP }

internal val VoiceState.microphoneAction: VoiceMicrophoneAction
    get() = when {
        awaitingReply || submittedDraftRequestId != null || phase in setOf(VoicePhase.FINALIZING, VoicePhase.THINKING, VoicePhase.PREPARING, VoicePhase.SPEAKING) -> VoiceMicrophoneAction.STOP
        phase == VoicePhase.LISTENING || phase == VoicePhase.STARTING -> VoiceMicrophoneAction.FINISH_CAPTURE
        else -> VoiceMicrophoneAction.LISTEN
    }

/** A state callback may run before Compose delivers the dispatcher's latest admission event. */
internal fun VoiceState.shouldCheckpointDraft(requestId: String?, stage: VoiceAdmissionStage?): Boolean =
    hasDraft && !(submittedDraftRequestId != null && submittedDraftRequestId == requestId && stage in setOf(VoiceAdmissionStage.QUEUED, VoiceAdmissionStage.ACCEPTED))

/** Optional transport. A route can expose controls only after its first output callback. */
interface VoicePlaybackTransport {
    val transportAvailable: Boolean get() = false
    fun setPlaybackPaused(paused: Boolean): Boolean = false
    fun setPlaybackSpeed(speed: Float): Boolean = false
}

internal data class VoiceTransportState(
    val available: Boolean = false,
    val paused: Boolean = false,
    val speed: Float = 1f
)

/** Main-thread, half-duplex session. Generation fencing rejects callbacks from cancelled capture/playback. */
class VoiceSession(
    private val audio: VoiceAudio,
    private val submit: (String) -> Boolean,
    private val changed: (VoiceState) -> Unit,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val awaitsAdmission: Boolean = false,
    private val diagnosticTrace: VoiceDiagnosticTrace = VoiceDiagnosticTrace(now),
    private val submittedRequestId: () -> String? = { null }
) {
    companion object {
        const val API_VERSION = 2
        private val captionPresentationSequence = java.util.concurrent.atomic.AtomicLong()
    }
    private val mutableState = kotlinx.coroutines.flow.MutableStateFlow(VoiceState())
    val states: kotlinx.coroutines.flow.StateFlow<VoiceState> = mutableState
    private val presentation = kotlinx.coroutines.flow.MutableStateFlow(VoiceState())
    val presentationStates: kotlinx.coroutines.flow.StateFlow<VoiceState> = presentation
    private val inputLevel = kotlinx.coroutines.flow.MutableStateFlow(VoiceInputLevel())
    val inputLevels: kotlinx.coroutines.flow.StateFlow<VoiceInputLevel> = inputLevel
    private val captionCursor = kotlinx.coroutines.flow.MutableStateFlow(VoiceCaptionCursor())
    private var captionTiming: VoiceCaptionTiming? = null
    private val transport = audio as? VoicePlaybackTransport
    private val mutableTransport = kotlinx.coroutines.flow.MutableStateFlow(VoiceTransportState())
    internal val playbackTransport: kotlinx.coroutines.flow.StateFlow<VoiceTransportState> = mutableTransport
    private var playbackSpeed = 1f
    private var playbackReceiptOwner: VoicePlaybackOwner? = null
    private var playbackProgress: VoicePlaybackProgress? = null
    internal var playbackObserver: ((VoicePlaybackObservation) -> Unit)? = null
    val captionCursors: kotlinx.coroutines.flow.StateFlow<VoiceCaptionCursor> = captionCursor
    val performanceHistory: VoicePerformanceHistory get() = diagnosticTrace.performance
    var state = VoiceState()
        private set
    private var enabled = false
    private var permission = false
    private var foreground = false
    private var readyForNewWork = true
    private var audioHeld = false
    private var generation = 0L
    private var preparingPlaybackOwner: Long? = null

    /** A suspended replay preparation cannot survive any capture/playback cancellation. */
    internal fun playbackPreparationOwner(): Long? = generation.takeIf { accessAllowed() && state.phase == VoicePhase.PAUSED }?.also { preparingPlaybackOwner = it }
    internal fun ownsPlaybackPreparation(owner: Long?): Boolean = owner != null && preparingPlaybackOwner == owner && generation == owner && accessAllowed() && state.phase == VoicePhase.PAUSED

    /** Automatic preparation may not outlive access changes or take a newer microphone/draft owner. */
    internal fun automaticPlaybackPreparationOwner(): Long? = generation.takeIf {
        accessAllowed() && automaticAudioAvailable() && state.phase !in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.REVIEWING)
    }
    internal fun ownsAutomaticPlaybackPreparation(owner: Long?): Boolean = owner != null && automaticPlaybackPreparationOwner() == owner
    private var diagnosticProbe = diagnosticTrace.advance(generation)
    init {
        audio.bindDiagnostics(diagnosticProbe)
    }
    internal var submissionRejection: () -> String? = { null }

    /** A foreground visual request switches to review before creating a text admission. */
    internal var reviewStudio: ((String) -> Boolean)? = null

    /** Invoke completion on the session's main thread. An unavailable detector should reject, never queue a later send. */
    internal var prepareDraft: ((String, (VoiceDraftPreparation) -> Unit) -> Unit)? = null
    private var waiting = false
    private var draftPending = false
    private var draftGeneration = 0L
    private class PreparingDraft(val generation: Long, val draftGeneration: Long, val text: String, val fromCapture: Boolean) {
        var completed = false
    }
    private var preparingDraft: PreparingDraft? = null
    private data class SubmittedDraft(
        val requestId: String?,
        val draftGeneration: Long,
        val probe: VoiceDiagnosticTrace.Probe?,
        var queued: Boolean = false
    )
    private var submittedDraft: SubmittedDraft? = null
    private var engaged = false
    private var automaticRetry = false
    private var listenAfterSpokenReply = false
    private var replyAudioCompleted = false
    private var activeCaptureFeedback: VoiceCaptureFeedback? = null
    internal var microphoneFeedback: (() -> Boolean)? = null
    internal var automaticListeningAvailable: () -> Boolean = { true }
    private var recognitionFailures = 0
    private var lastReply: String? = null
    private var streamId: String? = null
    private var streamDiagnosticId: String? = null
    private var skipPreamble = false
    internal var pronunciationDictionary = VoicePronunciationDictionary.EMPTY
    private var speechBuffer = VoiceSpeechBuffer(now, dictionary = pronunciationDictionary, preserveLiteralTerms = true)
    private val queuedSpeech = ArrayDeque<String>()
    private var chunkPlaying = false
    private enum class OpeningSpeech { AVAILABLE, PREPARING, AUDIBLE, FINISHED }
    private var openingSpeech = OpeningSpeech.AVAILABLE
    private var streamComplete = false
    private var streamAudio = true
    private var playbackSequence = 0L
    private var replyPlayback: VoiceReplyPlayback? = null
    private val enqueuedCaptionSegments = mutableListOf<Pair<String, Int>>()
    private var captionSearchFrom = 0
    private var playbackFinished = false
    private var manualPlayback = false
    private var includeSpeechDetails = false
    private data class TextOnlyContinuation(val messageId: String, val generation: Long)
    private var textOnlyContinuation: TextOnlyContinuation? = null
    private fun resetStream(prompt: String = "") {
        finishPlaybackObservation(VoicePlaybackOutcome.INTERRUPTED, "session_stopped")
        playbackReceiptOwner = null
        skipPreamble = !translationOnly && VoiceSpokenLead.forQuestion(prompt)
        streamId = null
        streamDiagnosticId = null
        openingSpeech = OpeningSpeech.AVAILABLE
        speechBuffer = VoiceSpeechBuffer(now, dictionary = pronunciationDictionary, preserveLiteralTerms = true, skipPreamble = skipPreamble)
        includeSpeechDetails = false
        queuedSpeech.clear()
        chunkPlaying = false
        streamComplete = false
        streamAudio = true
        replyPlayback = null
        playbackFinished = false
        manualPlayback = false
        replyAudioCompleted = false
        textOnlyContinuation = null
    }
    internal var translationOnly = false
        set(value) {
            field = value
            if (!value && state.translationPrompt != null) update(state.copy(translationPrompt = null))
        }

    private fun translationPrompt(text: String, captureId: Long = state.translationPrompt?.captureId ?: generation): VoiceTranslationPrompt? =
        if (translationOnly && text.isNotBlank()) VoiceTranslationPrompt(captureId, text) else null

    internal fun recognizedLanguageFor(text: String, allowedTags: List<String>): String? =
        state.recognitionLanguage?.forSource(text, allowedTags)

    /** Submission trims an untouched captured draft; actual edits already revoked this observation. */
    private fun languageForSubmittedDraft(prompt: String): VoiceRecognitionLanguage? =
        state.recognitionLanguage?.takeIf { it.text == state.transcript && it.text.trim() == prompt }?.copy(text = prompt)

    var editBeforeSend = false
    var autoContinue = false

    /** User or new-room listening intent does not enable retries after recognition failures. */
    fun listenForConversation() {
        if (!accessAllowed()) return
        listenAfterSpokenReply = true
        if (state.muted) mute() else resume()
    }

    fun stopAutomaticListening() {
        listenAfterSpokenReply = false
        textOnlyContinuation = null
    }

    /** The user's speech opt-out may revoke text-only continuation even when output was already silent. */
    fun revokeTextOnlyContinuation() {
        textOnlyContinuation = null
    }

    fun finishListening() {
        if (state.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING) && accessAllowed()) audio.finishListening()
    }
    private var interruptionEnabled: Boolean? = null
    fun configureInterruption(enabled: Boolean) {
        if (interruptionEnabled == enabled) return
        interruptionEnabled = enabled
        syncInterruption()
    }
    private fun interruptionAllowed() = interruptionEnabled == true && accessAllowed() && permission && !state.muted
    private fun syncInterruption() {
        audio.configureInterruption(interruptionAllowed()) { if (interruptionAllowed() && state.phase == VoicePhase.SPEAKING) interrupt() }
    }
    var speakWhileGenerating = true

    /** Some non-incremental models need stable sentences for natural prosody. */
    internal var preferNaturalSpeechPhrases = false
    internal var performanceMode = VoicePerformanceMode.BALANCED
    internal var synthesisFeedback: () -> VoiceSynthesisFeedback? = { null }
    private fun replaceDraft() {
        cancelDraftPreparation()
        draftGeneration++
        submittedDraft = null
    }

    /** Typed translations share the same language preparation and admission as captured words. */
    internal fun stageTranslation(text: String): Boolean {
        if (!translationOnly || prepareDraft == null || !accessAllowed() || waiting || submittedDraft != null || preparingDraft != null) return false
        if (state.phase !in setOf(VoicePhase.PAUSED, VoicePhase.REVIEWING, VoicePhase.ERROR) || text.isBlank() || text.length > 8000) return false
        val review = draftPending && state.phase == VoicePhase.REVIEWING
        val observed = review && state.transcript == text
        if (!review) {
            stopAutomaticListening()
            stopAudio("typed_translation")
        }
        replaceDraft()
        automaticRetry = false
        draftPending = true
        update(
            state.copy(
                phase = VoicePhase.REVIEWING,
                transcript = text,
                translationPrompt = translationPrompt(text, if (review) state.translationPrompt?.captureId ?: generation else generation),
                recognitionTranscript = state.recognitionTranscript?.takeIf { observed },
                recognitionLanguage = state.recognitionLanguage?.takeIf { observed },
                level = 0f,
                notice = null,
                recoveryAction = null,
                captureFailureCause = null,
                captureRecovery = null
            )
        )
        return true
    }

    // One session belongs to one room. An unsubmitted utterance may only reappear
    // on the surface where it originated, even if the user switches during a partial.
    private var parkedReview: String? = null

    internal fun switchTranslationDraft(translate: Boolean) {
        if (state.phase == VoicePhase.CLOSED || translationOnly == translate) return
        pause("translation_mode_changed")
        if (waiting || submittedDraft != null) {
            translationOnly = translate
            return
        }
        val restore = parkedReview
        parkedReview = state.transcript.takeIf { draftPending && it.isNotBlank() }
        replaceDraft()
        draftPending = restore != null
        translationOnly = translate
        update(
            state.copy(
                phase = if (restore != null) VoicePhase.REVIEWING else VoicePhase.PAUSED,
                transcript = restore.orEmpty(),
                translationPrompt = restore?.let { translationPrompt(it, generation) },
                recognitionLanguage = null,
                recognitionTranscript = null,
                notice = null
            )
        )
    }

    fun editDraft(text: String) {
        if ((state.phase != VoicePhase.REVIEWING && !(state.phase == VoicePhase.FINALIZING && preparingDraft != null)) || waiting) return
        replaceDraft()
        draftPending = true
        val edited = text.take(8000)
        update(state.copy(phase = VoicePhase.REVIEWING, transcript = edited, translationPrompt = translationPrompt(edited), recognitionTranscript = state.recognitionTranscript?.withText(edited), recognitionLanguage = state.recognitionLanguage?.takeIf { it.text == edited }, notice = null))
    }
    private fun continueTurn(completedSpokenReply: Boolean = false, completedTextOnlyReply: Boolean = false) {
        if (completedSpokenReply) finishPlaybackObservation(VoicePlaybackOutcome.COMPLETED, "completed")
        diagnosticTrace.retain()
        if (state.phase in setOf(VoicePhase.PREPARING, VoicePhase.SPEAKING)) update(state.copy(phase = VoicePhase.PAUSED))
        if (foreground && (autoContinue || (completedSpokenReply || completedTextOnlyReply) && listenAfterSpokenReply && automaticListeningAvailable())) {
            resume()
        } else {
            val completedCaption = captionTiming?.takeIf { completedSpokenReply && it.captionSyncCompleted }
            val completedProjection = state.playbackCaption
            val presentationId = state.captionPresentationId
            pause()
            // Natural completion retires every audio callback, then restores only
            // the explicit visual receipt for the same presentation. User stops,
            // new captures and new playback still clear caption ownership.
            if (completedCaption != null && state.phase == VoicePhase.PAUSED && state.captionPresentationId == presentationId) {
                captionTiming = completedCaption
                update(state.copy(playbackCaption = completedProjection))
            }
        }
        // A text-only fallback must own the same terminal turn. A mute, stop or late callback is insufficient.
        if ((completedSpokenReply || completedTextOnlyReply) && state.replyComplete && state.reply.isNotBlank()) {
            update(state.copy(followUpsReady = true))
        }
    }
    fun tick() {
        if (state.phase != VoicePhase.CLOSED && state.retryAtMillis > 0 && now() >= state.retryAtMillis) {
            val retry = automaticRetry && autoContinue && !state.muted && accessAllowed()
            automaticRetry = false
            update(state.copy(retryAtMillis = 0))
            if (retry) resume()
        }
    }
    fun discardDraft() {
        if (state.phase == VoicePhase.CLOSED || waiting) return
        replaceDraft()
        draftPending = false
        update(state.copy(phase = VoicePhase.PAUSED, recognitionLanguage = null, notice = null))
    }

    private fun canFollowUp(expectedReply: String): Boolean =
        state.followUpsReady &&
            state.replyComplete &&
            state.reply == expectedReply &&
            !waiting &&
            !draftPending &&
            (state.phase == VoicePhase.PAUSED || state.transcript.isBlank()) &&
            state.phase in setOf(VoicePhase.PAUSED, VoicePhase.STARTING, VoicePhase.LISTENING) &&
            accessAllowed()

    // Editing or sending a choice suspends capture without opting out of the next spoken turn.
    private fun pauseForFollowUp(reason: String) {
        val continueListening = listenAfterSpokenReply
        pause(reason)
        listenAfterSpokenReply = continueListening
    }

    internal fun pauseToEditFollowUp(expectedReply: String) {
        if (state.phase != VoicePhase.PAUSED && canFollowUp(expectedReply)) pauseForFollowUp("editing_clarification")
    }

    /** Submit only against the completed answer currently shown. A captured draft takes priority. */
    fun sendFollowUp(expectedReply: String, prompt: String) {
        if (prompt.isBlank() || !canFollowUp(expectedReply)) return
        pauseForFollowUp("quick_reply")
        draftPending = true
        update(state.copy(phase = VoicePhase.REVIEWING, transcript = prompt.take(8000), followUpsReady = false))
        sendDraft(prompt)
    }

    fun sendDraft(text: String = state.transcript) = prepareAndSendDraft(text, fromCapture = false)

    private fun prepareAndSendDraft(text: String, fromCapture: Boolean) {
        if (fromCapture && !permission) return
        if (state.phase != VoicePhase.REVIEWING || !accessAllowed() || submittedDraft != null) return
        val prompt = text.trim().take(8000)
        if (prompt.isEmpty()) return
        if (!translationOnly && reviewStudio?.invoke(prompt) == true) {
            discardDraft()
            return
        }
        val prepare = prepareDraft
        if (prepare == null) {
            submitPreparedDraft(prompt)
            return
        }
        val pending = PreparingDraft(generation, draftGeneration, prompt, fromCapture)
        preparingDraft = pending
        draftPending = true
        update(state.copy(phase = VoicePhase.FINALIZING, transcript = prompt, translationPrompt = translationPrompt(prompt), recognitionTranscript = state.recognitionTranscript?.withText(prompt), recognitionLanguage = languageForSubmittedDraft(prompt), level = 0f, notice = null))
        if (!ownsPreparation(pending)) return
        try {
            prepare(prompt) { result ->
                if (pending.completed || !ownsPreparation(pending)) return@prepare
                pending.completed = true
                if (result.rejection != null) {
                    rejectPreparation(pending, result.rejection)
                    return@prepare
                }
                try {
                    result.commit()
                } catch (_: Exception) {
                    rejectPreparation(pending)
                    return@prepare
                }
                if (ownsPreparation(pending)) submitPreparedDraft(prompt, pending)
            }
        } catch (failure: Exception) {
            if (pending.completed) throw failure
            pending.completed = true
            rejectPreparation(pending)
        }
    }

    private fun ownsPreparation(pending: PreparingDraft, submitting: Boolean = false): Boolean =
        preparingDraft === pending &&
            (!pending.fromCapture || permission) &&
            generation == pending.generation &&
            draftGeneration == pending.draftGeneration &&
            state.transcript == pending.text &&
            submittedDraft == null &&
            accessAllowed() &&
            state.phase == (if (submitting) VoicePhase.THINKING else VoicePhase.FINALIZING) &&
            waiting == submitting

    private fun rejectPreparation(pending: PreparingDraft, message: String? = null) {
        if (!ownsPreparation(pending)) return
        preparingDraft = null
        draftPending = true
        automaticRetry = false
        update(state.copy(phase = VoicePhase.REVIEWING, notice = message?.takeIf(String::isNotBlank) ?: "Could not prepare your message. Review the language settings, then send again.", level = 0f))
    }

    private fun cancelDraftPreparation() {
        if (preparingDraft == null) return
        preparingDraft = null
        waiting = false
        draftPending = true
    }

    private fun submitPreparedDraft(prompt: String, pending: PreparingDraft? = null) {
        // Sending a reviewed draft resumes its reply playback without restarting capture.
        engaged = true
        submittedDraft = null
        resetStream(prompt)
        diagnosticProbe = diagnosticTrace.beginReply(generation, fromCapture = true)
        audio.bindDiagnostics(diagnosticProbe)
        waiting = true
        draftPending = awaitsAdmission
        update(state.copy(phase = VoicePhase.THINKING, transcript = prompt, translationPrompt = translationPrompt(prompt), recognitionTranscript = state.recognitionTranscript?.withText(prompt), recognitionLanguage = languageForSubmittedDraft(prompt), reply = "", level = 0f, readingDetails = false, replyComplete = false, followUpsReady = false, captionPresentationId = captionPresentationSequence.incrementAndGet()))
        if (pending != null) {
            if (!ownsPreparation(pending, submitting = true)) return
            preparingDraft = null
        }
        if (submit(prompt)) {
            if (awaitsAdmission) {
                // The dispatcher publishes its request identity synchronously before returning.
                // This ownership survives a manual replay, which has a separate audio generation.
                submittedDraft = SubmittedDraft(submittedRequestId(), draftGeneration, diagnosticProbe)
                update(state)
            } else {
                diagnosticProbe.requestAccepted()
            }
        } else {
            draftPending = true
            val reason = submissionRejection()
            val notice = VoiceAdmissionFailureDiagnostics.notice(reason)
            fail(notice, failureFields = reason?.let(VoiceAdmissionFailureDiagnostics::rejected) ?: VoiceAdmissionFailureDiagnostics.submission())
        }
    }
    fun admission(stage: VoiceAdmissionStage, reason: String? = null, requestId: String? = null) {
        val submitted = submittedDraft ?: return
        if (state.phase == VoicePhase.CLOSED || requestId != submitted.requestId || draftGeneration != submitted.draftGeneration) return
        when (stage) {
            VoiceAdmissionStage.CHECKING -> {
                if (submitted.queued) return
                draftPending = true
            }
            VoiceAdmissionStage.QUEUED, VoiceAdmissionStage.ACCEPTED -> {
                draftPending = false
                if (stage == VoiceAdmissionStage.ACCEPTED) {
                    submittedDraft = null
                    // A replay invalidates this old probe; never borrow its diagnostic scope.
                    submitted.probe?.requestAccepted()
                } else {
                    submitted.queued = true
                }
            }
            VoiceAdmissionStage.FAILED -> {
                submittedDraft = null
                draftPending = true
                val message = VoiceAdmissionFailureDiagnostics.notice(reason, asynchronous = true)
                val ownsCaptureWait = waiting && streamId == null
                if (submitted.probe === diagnosticProbe && ownsCaptureWait) {
                    fail(message, failureFields = VoiceAdmissionFailureDiagnostics.rejected(reason))
                } else {
                    // The owning chat request already retains the rejection. Preserve its draft
                    // without cancelling unrelated audio or attributing a failure to that replay.
                    if (ownsCaptureWait) waiting = false
                    val phase = if (!waiting && state.phase in setOf(VoicePhase.THINKING, VoicePhase.PAUSED)) VoicePhase.REVIEWING else state.phase
                    update(state.copy(phase = phase, notice = message))
                }
                return
            }
        }
        val settled = !draftPending && (state.phase == VoicePhase.REVIEWING || submittedDraft == null && !waiting && state.phase == VoicePhase.THINKING)
        update(state.copy(phase = if (settled) VoicePhase.PAUSED else state.phase))
    }

    fun permissionDenied() {
        diagnosticProbe.permission(false)
        fail("Microphone access is off. Allow it in Android app permissions to use voice chat.", "VOICE_MICROPHONE_PERMISSION_REQUIRED", failureFields = mapOf("failed_stage" to "voice_capture", "operation" to "voice_capture", "recovery_action" to "MICROPHONE_PERMISSION", "dispatched" to false))
        update(state.copy(recoveryAction = VoiceRecoveryAction.MICROPHONE_PERMISSION))
    }

    fun restore(transcript: String, reply: String, review: Boolean, pending: Boolean, pendingRequestId: String? = null, translationSource: String? = null) {
        if (state.phase != VoicePhase.PAUSED || engaged) return
        replaceDraft()
        // Only an identity retained with this exact submitted draft can own a late admission.
        // Restored requests have no live diagnostic probe and never resume old output.
        submittedDraft = pendingRequestId?.let { SubmittedDraft(it, draftGeneration, probe = null, queued = !review) }
        waiting = pending
        draftPending = review
        val phase = when {
            pendingRequestId != null -> VoicePhase.THINKING
            review -> VoicePhase.REVIEWING
            else -> VoicePhase.PAUSED
        }
        update(state.copy(transcript = transcript, reply = reply, phase = phase, recognitionTranscript = null, recognitionLanguage = null, captionPresentationId = captionPresentationSequence.incrementAndGet(), translationPrompt = translationSource?.takeIf(String::isNotBlank)?.let { VoiceTranslationPrompt(generation, it) }))
    }
    fun replay() {
        val text = state.reply
        if (text.isBlank() || !accessAllowed()) return
        val id = "replay:${generation + 1}"
        if (beginMessage(id, manual = true)) reply(id, text)
    }

    /** Adopt a typed or explicitly selected reply without acquiring microphone permission. */
    fun beginMessage(id: String, manual: Boolean = false, diagnosticRunId: String = id, readAloud: Boolean = true, includeDetails: Boolean = false, translationSource: String? = null, continueListeningAfterTextOnly: Boolean = false, playbackOwner: VoicePlaybackOwner? = null): Boolean {
        if (!accessAllowed()) return false
        if (!manual && waiting && streamId == id) return true
        if (!manual && waiting && streamId == null) {
            // A captured prompt already owns its diagnostics and draft/admission state.
            // Bind its first response without resetting capture-to-playback measurements.
            streamId = id
            streamDiagnosticId = diagnosticRunId
            playbackReceiptOwner = playbackOwner?.takeIf { it.valid() && it.messageKey == id }
            streamAudio = playbackAllowed() && state.speaker && readAloud
            if (continueListeningAfterTextOnly && !readAloud && listenAfterSpokenReply && engaged) textOnlyContinuation = TextOnlyContinuation(id, generation)
            audio.bindReply(diagnosticRunId)
            return true
        }
        if (state.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING) && state.transcript.isNotBlank()) draftPending = true
        stopAudio(if (manual) "message_replay_selected" else "message_playback_started")
        resetStream()
        manualPlayback = manual
        includeSpeechDetails = manual && includeDetails
        speechBuffer = VoiceSpeechBuffer(now, dictionary = pronunciationDictionary, includeDetails = includeSpeechDetails, preserveLiteralTerms = true)
        waiting = true
        lastReply = null
        engaged = true
        diagnosticProbe = diagnosticTrace.beginReply(generation)
        audio.bindDiagnostics(diagnosticProbe)
        streamId = id
        streamDiagnosticId = diagnosticRunId
        playbackReceiptOwner = playbackOwner?.takeIf { it.valid() && it.messageKey == id }
        streamAudio = playbackAllowed() && (state.speaker || manualPlayback) && (readAloud || manualPlayback)
        if (continueListeningAfterTextOnly && !readAloud && !manual && listenAfterSpokenReply) textOnlyContinuation = TextOnlyContinuation(id, generation)
        audio.bindReply(diagnosticRunId)
        val source = if (!manual && state.phase == VoicePhase.PAUSED && !draftPending && translationSource != null) {
            translationPrompt(translationSource.take(8000), generation)
        } else {
            state.translationPrompt
        }
        update(state.copy(phase = VoicePhase.THINKING, translationPrompt = source, reply = "", notice = null, spokenRange = null, level = 0f, readingDetails = includeSpeechDetails, replyComplete = false, followUpsReady = false, captionPresentationId = captionPresentationSequence.incrementAndGet()))
        return true
    }
    private fun update(next: VoiceState, errorCode: String = "VOICE_SESSION_FAILED", error: Throwable? = null, reportFailure: Boolean = true, failureFields: Map<String, Any?> = emptyMap()) {
        // Silence is a normal listening outcome. Preserve its cooldown and retry
        // guidance without prompting for a bug report after every quiet turn.
        // A lost partial transcript or a real underlying exception still reports.
        val expectedSilence = errorCode == "VOICE_NO_SPEECH" && error == null && next.transcript.isBlank()
        if (reportFailure && !expectedSilence && next.phase == VoicePhase.ERROR && state.phase != VoicePhase.ERROR) {
            diagnosticProbe.reportFailure(errorCode, error, voiceFailureFields() + failureFields)
        }
        val retainCompletedCaption = captionTiming?.captionSyncCompleted == true &&
            next.phase == VoicePhase.PAUSED &&
            next.captionPresentationId == state.captionPresentationId &&
            next.reply == state.reply
        state = next.copy(
            followUpsReady = next.followUpsReady &&
                next.reply == state.reply &&
                !(next.phase in setOf(VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.REVIEWING) && next.transcript.isNotBlank()),
            awaitingReply = waiting,
            hasDraft = draftPending,
            submittedDraftRequestId = submittedDraft?.requestId,
            playbackCaption = if (retainCompletedCaption) next.playbackCaption ?: state.playbackCaption else next.playbackCaption?.takeIf { next.phase == VoicePhase.SPEAKING },
            spokenRange = next.spokenRange?.takeIf { next.phase == VoicePhase.SPEAKING && next.reply.startsWith(state.reply) }
        )
        if (state.phase != VoicePhase.SPEAKING && mutableTransport.value.available) mutableTransport.value = VoiceTransportState()
        val visible = state.presentationState()
        inputLevel.value = VoiceInputLevel(state.level, state.hasAudioLevel)
        if (state.phase != VoicePhase.SPEAKING && !retainCompletedCaption) captionTiming = null
        captionCursor.value = VoiceCaptionCursor(state.spokenRange, state.playbackCaption, captionTiming, state.captionPresentationId)
        mutableState.value = state
        if (presentation.value != visible) {
            diagnosticProbe.phase(state.phase)
            presentation.value = visible
            changed(state)
        }
    }
    private fun voiceFailureFields(): Map<String, Any?> {
        val operation = when (state.phase) {
            VoicePhase.STARTING -> "voice_capture"
            VoicePhase.LISTENING, VoicePhase.FINALIZING -> "voice_recognition"
            VoicePhase.PREPARING, VoicePhase.SPEAKING -> "voice_playback"
            else -> null
        }
        return diagnosticTrace.incidentFields() + mapOf("failed_stage" to operation, "operation" to operation)
    }
    private fun stopAudio(reason: String = "session_reset") {
        mutableTransport.value = VoiceTransportState()
        playbackSpeed = 1f
        cancelDraftPreparation()
        textOnlyContinuation = null
        preparingPlaybackOwner = null
        activeCaptureFeedback?.cancel()
        activeCaptureFeedback = null
        replyAudioCompleted = false
        generation++
        if (openingSpeech == OpeningSpeech.PREPARING || openingSpeech == OpeningSpeech.AUDIBLE) {
            openingSpeech = OpeningSpeech.FINISHED
            update(state.copy(notice = null))
        }
        diagnosticProbe = diagnosticTrace.advance(generation)
        queuedSpeech.clear()
        chunkPlaying = false
        replyPlayback = null
        playbackFinished = false
        if (streamId != null) streamAudio = false
        audio.stop(reason)
        audio.bindPlaybackStarted(null)
        audio.bindSpokenRange(null)
        audio.bindTimedSpokenRange(null)
        audio.bindCaptionSourceReset(null)
        captionTiming = null
        enqueuedCaptionSegments.clear()
        captionSearchFrom = 0
        audio.bindDiagnostics(diagnosticProbe)
        finishPlaybackObservation(VoicePlaybackOutcome.INTERRUPTED, reason)
    }
    private fun finishPlaybackObservation(outcome: VoicePlaybackOutcome, reason: String) {
        val observation = playbackProgress?.finish(outcome, reason)
        playbackProgress = null
        observation?.let { playbackObserver?.invoke(it) }
    }
    private fun accessAllowed() = enabled && readyForNewWork && foreground && !audioHeld && state.phase != VoicePhase.CLOSED

    // Only an already admitted utterance can outlive the visible screen.
    internal var backgroundPlayback = false
    internal var automaticAudioAvailable: () -> Boolean = { true }
    internal val canStartPlaybackService: Boolean get() = foreground && engaged && streamAudio && !audioHeld
    internal val activeSpeechKey: String? get() = streamId

    // A terminal row becomes visible before its final words are enqueued. The audio queue owns
    // the transition until pumpSpeech clears waiting after the last word or silent completion.
    internal val retainsReply: Boolean get() = engaged && streamAudio && waiting && state.phase == VoicePhase.THINKING

    private fun playbackAllowed() = engaged &&
        enabled &&
        !audioHeld &&
        state.phase != VoicePhase.CLOSED &&
        (foreground || backgroundPlayback) &&
        (manualPlayback || automaticAudioAvailable())
    private fun captureAllowed() = foreground && playbackAllowed() && permission && !state.muted

    /** Release only when the external worker has finished, never when cancellation is requested. */
    internal fun holdAudio(held: Boolean) {
        if (audioHeld == held) return
        audioHeld = held
        if (interruptionEnabled == true) syncInterruption()
        if (held) pause("speech_benchmark_running")
        // The screen still owns listening intent. Releasing a worker must not replay
        // a saved answer, submit a draft, or resume a muted/paused session by itself.
    }

    /** Screen hydration gates new work; it does not revoke a reply already owned by playback. */
    fun access(enabled: Boolean, permission: Boolean, foreground: Boolean, readyForNewWork: Boolean = this.readyForNewWork) {
        val interruptionWasAllowed = interruptionAllowed()
        this.enabled = enabled
        this.permission = permission
        this.readyForNewWork = readyForNewWork
        this.foreground = foreground
        if (interruptionWasAllowed != interruptionAllowed()) syncInterruption()
        diagnosticProbe.access(permission, foreground, state.muted)
        val retainedPlayback = backgroundPlayback &&
            !playbackTransport.value.paused &&
            preparingDraft == null &&
            preparingPlaybackOwner == null &&
            streamId != null &&
            streamAudio &&
            waiting &&
            state.phase in setOf(VoicePhase.THINKING, VoicePhase.PREPARING, VoicePhase.SPEAKING) &&
            playbackAllowed()
        if ((!foreground || !readyForNewWork) && retainedPlayback) return
        // Only automatic speech still depends on the microphone while preparing a draft.
        val needsMicrophone = preparingDraft?.fromCapture
            ?: (state.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING))
        val capturePermissionMissing = !permission && needsMicrophone
        if ((!accessAllowed() || capturePermissionMissing) && state.phase != VoicePhase.CLOSED) {
            pause(
                if (!foreground) {
                    "lifecycle_background"
                } else if (!enabled) {
                    "voice_disabled"
                } else if (audioHeld) {
                    "speech_benchmark_running"
                } else if (capturePermissionMissing) {
                    "permission_changed"
                } else {
                    "screen_not_ready"
                }
            )
        }
    }

    fun resume() {
        if (!accessAllowed() || state.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.REVIEWING, VoicePhase.PREPARING, VoicePhase.SPEAKING)) return
        if (waiting) {
            engaged = true
            update(state.copy(phase = VoicePhase.THINKING, level = 0f))
            return
        }
        if (submittedDraft != null) {
            update(state.copy(phase = VoicePhase.THINKING, level = 0f))
            return
        }
        // Reviewing preserved text never touches the recognizer and must stay usable
        // during its cooldown, including after an error or session recreation.
        if (draftPending) {
            engaged = true
            automaticRetry = false
            update(state.copy(phase = VoicePhase.REVIEWING))
            return
        }
        // Playback and typed turns remain available when recording permission is denied.
        // Only an explicit microphone action requests permission in the presentation layer.
        if (!permission || !automaticAudioAvailable()) {
            update(state.copy(phase = VoicePhase.PAUSED, level = 0f))
            return
        }
        val remaining = maxOf(audio.retryAfterMillis(), (state.retryAtMillis - now()).coerceAtLeast(0))
        if (remaining > 0) {
            // A blocked retry did not start another recognition attempt. Keep the
            // original repair guidance without inventing a generic failure report.
            update(
                state.copy(phase = VoicePhase.ERROR, retryAtMillis = now() + remaining, notice = state.notice ?: "Speech service is busy. Your chat is still available."),
                reportFailure = false
            )
            return
        }
        engaged = true
        stopAudio()
        if (waiting) {
            update(state.copy(phase = VoicePhase.THINKING, level = 0f))
            return
        }
        if (state.muted) {
            update(state.copy(phase = VoicePhase.PAUSED, level = 0f))
            return
        }
        val ticket = generation
        diagnosticTrace.retain()
        diagnosticProbe = diagnosticTrace.advance(generation, reset = true)
        diagnosticProbe.access(permission, foreground, state.muted)
        audio.bindDiagnostics(diagnosticProbe)
        replaceDraft()
        update(state.copy(phase = VoicePhase.STARTING, transcript = "", recognitionTranscript = null, recognitionLanguage = null, level = 0f, hasAudioLevel = false, notice = null, retryAtMillis = 0, recoveryAction = null, captureFailureCause = null, captureRecovery = null, captionPresentationId = captionPresentationSequence.incrementAndGet()))
        fun valid() = ticket == generation && captureAllowed() && state.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING)
        fun recognitionFailed(
            message: String,
            retryMillis: Long,
            retryable: Boolean = false,
            recoveryAction: VoiceRecoveryAction? = null,
            code: String = "VOICE_SESSION_FAILED",
            cause: Throwable? = null
        ) {
            if (!valid()) return
            val captureFailure = cause as? LocalVoiceCaptureException
            val captureCause = observedVoiceCaptureCause(code, cause)
            // Same-recorder input-route grace is bounded. No reopen loop can change Android policy.
            val retry = retryable && captureFailure?.code != "MICROPHONE_CAPTURE_SILENCED" && recoveryAction == null && autoContinue && !state.muted && ++recognitionFailures <= 3
            fail(
                captureCause?.recoveryMessage() ?: message,
                if (code == "VOICE_SESSION_FAILED" && captureFailure != null) "VOICE_${captureFailure.code}" else code,
                cause,
                mapOf(
                    "failed_stage" to (captureFailure?.phase ?: "voice_recognition"),
                    "operation" to if (captureFailure != null) "voice_capture" else "voice_recognition",
                    "retry_after_ms" to retryMillis,
                    "retryable" to retryable,
                    "recovery_action" to recoveryAction?.name
                ) + captureFailure?.reportFields().orEmpty() + (cause as? AndroidRecognitionFailure)?.reportFields(retry && !draftPending && state.transcript.isBlank()).orEmpty()
            )
            // Partial speech is user input, not a disposable failed attempt.
            automaticRetry = retry && !draftPending
            val review = draftPending && captureFailure?.code == "MICROPHONE_CAPTURE_SILENCED"
            update(
                state.copy(
                    phase = if (review) VoicePhase.REVIEWING else state.phase,
                    notice = if (review) "Microphone input was interrupted. Review your captured words before sending." else state.notice,
                    retryAtMillis = now() + if (retryable) maxOf(500, retryMillis) else retryMillis,
                    recoveryAction = recoveryAction,
                    captureFailureCause = captureCause,
                    captureRecovery = captureCause?.recovery()
                )
            )
        }
        if (!valid()) return
        val feedback = microphoneFeedback?.let(::VoiceCaptureFeedback)
        activeCaptureFeedback = feedback
        audio.listenWithFeedback(
            object : VoiceAudio.Listener {
                private var revisions: VoiceRecognitionRevisions? = null
                private var terminalTiming: VoiceRecognitionTranscript? = null
                private var detectedLanguage: String? = null

                private fun capturedLanguage(text: String): VoiceRecognitionLanguage? =
                    detectedLanguage?.takeIf { text.isNotBlank() }?.let { VoiceRecognitionLanguage(it, text) }

                private fun accept(transcript: VoiceRecognitionTranscript): VoiceRecognitionTranscript? {
                    if (!valid()) return null
                    val ledger = revisions ?: VoiceRecognitionRevisions(transcript.streamId).also { revisions = it }
                    return ledger.accept(transcript.trimmed())
                }
                override fun ready() {
                    if (valid()) {
                        // Starting the recognizer can fail. Retire the previous prompt only once capture is live.
                        update(state.copy(phase = VoicePhase.LISTENING, translationPrompt = state.translationPrompt?.takeIf { it.captureId == ticket }))
                    }
                }
                override fun ending() {
                    if (valid()) {
                        diagnosticProbe.speechEnded()
                        update(state.copy(phase = VoicePhase.FINALIZING, level = 0f))
                    }
                }
                override fun failure(message: String, retryMillis: Long) {
                    recognitionFailed(message, retryMillis)
                }
                override fun repairRequired(message: String, retryMillis: Long, action: VoiceRecoveryAction) {
                    recognitionFailed(message, retryMillis, recoveryAction = action)
                }
                override fun retryableFailure(message: String, retryMillis: Long) {
                    recognitionFailed(message, retryMillis, retryable = true)
                }
                override fun failure(message: String, code: String, retryMillis: Long, retryable: Boolean, recoveryAction: VoiceRecoveryAction?, cause: Throwable?) {
                    recognitionFailed(message, retryMillis, retryable, recoveryAction, code, cause)
                }
                override fun level(value: Float) {
                    if (valid()) update(state.copy(level = value.coerceIn(0f, 1f), hasAudioLevel = true))
                }
                override fun detectedLanguage(languageTag: String?) {
                    if (!valid()) return
                    detectedLanguage = languageTag
                    update(state.copy(recognitionLanguage = capturedLanguage(state.transcript)))
                }
                override fun partial(text: String) {
                    if (valid()) {
                        diagnosticProbe.recognized(text.length)
                        val partial = text.take(8000)
                        val source = translationPrompt(partial, ticket) ?: state.translationPrompt?.takeIf { it.captureId == ticket }
                        update(state.copy(transcript = partial, translationPrompt = source, recognitionTranscript = null, recognitionLanguage = capturedLanguage(partial)))
                    }
                }
                override fun partialTranscript(transcript: VoiceRecognitionTranscript) {
                    if (transcript.isFinal) return
                    val observed = accept(transcript) ?: return
                    diagnosticProbe.recognized(observed.text.length)
                    val source = translationPrompt(observed.text, ticket) ?: state.translationPrompt?.takeIf { it.captureId == ticket }
                    update(state.copy(transcript = observed.text, translationPrompt = source, recognitionTranscript = observed, recognitionLanguage = capturedLanguage(observed.text)))
                }
                override fun finalTranscript(transcript: VoiceRecognitionTranscript) {
                    if (!transcript.isFinal) return
                    val observed = accept(transcript) ?: return
                    terminalTiming = observed
                    final(observed.text)
                }
                override fun final(text: String) {
                    if (!valid()) return
                    diagnosticProbe.recognized(text.length)
                    diagnosticProbe.finalTranscript()
                    stopAudio()
                    val prompt = text.trim().take(8000)
                    if (prompt.isEmpty()) {
                        if (state.transcript.isNotBlank()) {
                            fail("Speech recognition ended without a final transcript. Review the captured text before sending.")
                            return
                        }
                        if (autoContinue && !state.muted && ++recognitionFailures <= 3) {
                            automaticRetry = true
                            update(state.copy(phase = VoicePhase.PAUSED, retryAtMillis = now() + maxOf(500, audio.retryAfterMillis())))
                        } else {
                            if (autoContinue && !state.muted) fail("No speech was detected after several attempts. Tap to try again.", "VOICE_NO_SPEECH") else pause()
                        }
                        return
                    }
                    recognitionFailures = 0
                    draftPending = true
                    update(state.copy(phase = VoicePhase.REVIEWING, transcript = prompt, translationPrompt = translationPrompt(prompt, ticket), recognitionTranscript = terminalTiming?.withText(prompt), recognitionLanguage = capturedLanguage(prompt), level = 0f))
                    terminalTiming = null
                    if (!editBeforeSend) prepareAndSendDraft(prompt, fromCapture = true)
                }
                override fun error(message: String) {
                    if (valid()) fail(message)
                }
            },
            feedback?.let { it::ready }
        )
    }

    /** At most one acknowledgment may speak for this reply. The answer owns its own audio measurements. */
    internal fun offerOpening(id: String, cue: VoiceThinkingCue) {
        if (translationOnly ||
            openingSpeech != OpeningSpeech.AVAILABLE ||
            streamId != id ||
            !waiting ||
            state.phase != VoicePhase.THINKING ||
            state.reply.isNotBlank() ||
            !speakWhileGenerating ||
            !streamAudio ||
            !state.speaker ||
            !foreground ||
            !playbackAllowed() ||
            manualPlayback
        ) {
            return
        }
        openingSpeech = if (audio.reportsPlaybackStart) OpeningSpeech.PREPARING else OpeningSpeech.AUDIBLE
        val ticket = generation
        fun current() = ticket == generation && openingSpeech != OpeningSpeech.FINISHED && streamId == id
        fun finished() {
            if (!current()) return
            openingSpeech = OpeningSpeech.FINISHED
            audio.bindPlaybackStarted(null)
            audio.bindDiagnostics(diagnosticProbe)
            update(state.copy(phase = VoicePhase.THINKING, notice = null))
            pumpSpeech()
        }
        fun heard() {
            speechBuffer.heardOpening = cue.text
            diagnosticProbe.openingAudioStarted(cue.lookup)
        }
        if (!audio.reportsPlaybackStart) speechBuffer.heardOpening = cue.text
        audio.bindDiagnostics(null)
        audio.bindPlaybackStarted {
            if (current() && openingSpeech == OpeningSpeech.PREPARING) {
                openingSpeech = OpeningSpeech.AUDIBLE
                heard()
                update(state.copy(phase = VoicePhase.SPEAKING))
            }
        }
        update(state.copy(phase = if (openingSpeech == OpeningSpeech.AUDIBLE) VoicePhase.SPEAKING else VoicePhase.PREPARING, notice = cue.text))
        audio.speakWithFailure(cue.text, complete = ::finished, error = { finished() })
    }

    /** Stable words may meet the adaptive time budget while the provider pauses between chunks. */
    internal fun nextSpeechFlushDelayMs(): Long? {
        if (preferNaturalSpeechPhrases || !speakWhileGenerating || !waiting || streamComplete || !streamAudio || !playbackAllowed()) return null
        return speechBuffer.nextFlushDelayMs(synthesisFeedback())
    }

    internal suspend fun awaitSpeechFlush() {
        while (true) {
            val remaining = nextSpeechFlushDelayMs() ?: return
            kotlinx.coroutines.delay(remaining)
            flushSpeech()
            if (nextSpeechFlushDelayMs() == 0L) return
        }
    }

    fun flushSpeech() {
        if (!speakWhileGenerating || !waiting || streamComplete || !streamAudio || !playbackAllowed()) return
        streamId?.let { streamReply(it, state.reply) }
    }

    fun streamReply(id: String, text: String, complete: Boolean = false) {
        if (!waiting || streamComplete && !complete || state.phase == VoicePhase.CLOSED || (streamId != null && streamId != id)) return
        if (text.isNotBlank()) diagnosticProbe.responseText()
        if (streamId == null) {
            streamId = id
            streamDiagnosticId = id
            audio.bindDiagnostics(diagnosticProbe)
            audio.bindReply(id)
            streamAudio = playbackAllowed() && (state.speaker || manualPlayback)
        }
        streamComplete = complete
        update(state.copy(reply = text, readingDetails = includeSpeechDetails, replyComplete = complete))
        // While generating, start after a stable phrase. A completed response or explicit
        // replay already has its full text and can retain natural sentence boundaries.
        val chunks = if (complete || speakWhileGenerating) {
            speechBuffer.append(text, complete, earlyStart = !complete && !preferNaturalSpeechPhrases, followUpWords = performanceMode.followUpWords, feedback = synthesisFeedback(), adaptive = performanceMode.usesMeasuredPhraseLength && !preferNaturalSpeechPhrases)
        } else {
            emptyList()
        }
        if (chunks == null) {
            stopAudio("response_revised")
            update(state.copy(phase = VoicePhase.THINKING, notice = "The response was revised. The current answer is available in chat."))
        } else {
            playbackProgress?.source(text, complete)
            if (streamAudio) {
                if (chunks.isNotEmpty()) {
                    diagnosticProbe.publishableSpeech()
                    diagnosticProbe.queued()
                }
                queuedSpeech.addAll(chunks)
            }
        }
        pumpSpeech()
    }
    private fun pumpSpeech() {
        if (chunkPlaying || state.phase == VoicePhase.CLOSED) return
        if (openingSpeech == OpeningSpeech.AUDIBLE) return
        if (openingSpeech == OpeningSpeech.PREPARING) {
            if (queuedSpeech.isEmpty() && !streamComplete) return
            // The answer beat the acknowledgement to the speaker. Retire only the optional audio.
            openingSpeech = OpeningSpeech.FINISHED
            audio.stop(if (queuedSpeech.isEmpty()) "answer_complete" else "answer_ready")
            audio.bindPlaybackStarted(null)
            audio.bindDiagnostics(diagnosticProbe)
            update(state.copy(phase = VoicePhase.THINKING, notice = null))
        }
        if (!streamAudio || !playbackAllowed() || !state.speaker && !manualPlayback) {
            queuedSpeech.clear()
            if (streamComplete) {
                val continueText = textOnlyContinuation?.let { it.messageId == streamId && it.generation == generation } == true && !streamAudio && !manualPlayback
                textOnlyContinuation = null
                waiting = false
                if (engaged) continueTurn(completedTextOnlyReply = continueText) else pause()
            }
            return
        }
        if (replyPlayback == null && queuedSpeech.isNotEmpty() && audio.streamsReplies) {
            val ticket = generation
            preparePlayback(ticket)
            val origin = diagnosticProbe
            val opened = audio.openReplyWithFailure(
                complete = {
                    if (ticket == generation && replyPlayback != null) {
                        replyPlayback = null
                        waiting = false
                        continueTurn(completedSpokenReply = streamComplete && playbackFinished)
                    }
                },
                error = { message -> if (ticket == generation) playbackFailed(message, origin) }
            )
            if (ticket != generation) return
            replyPlayback = opened
        }
        replyPlayback?.let { playback ->
            while (replyPlayback === playback) {
                val text = queuedSpeech.removeFirstOrNull() ?: break
                val previous = enqueuedCaptionSegments.lastOrNull()
                val from = previous?.let { (segment, offset) -> if (offset < 0) -1 else offset + segment.length } ?: captionSearchFrom
                enqueuedCaptionSegments += text to speechBuffer.segmentStart(text, from)
                playback.enqueue(text)
            }
            if (replyPlayback === playback && streamComplete && !playbackFinished) {
                playbackFinished = true
                playback.finish()
            }
            return
        }
        val chunk = queuedSpeech.removeFirstOrNull()
        if (chunk == null) {
            if (streamComplete) {
                waiting = false
                continueTurn(completedSpokenReply = replyAudioCompleted)
            } else {
                update(state.copy(phase = VoicePhase.THINKING))
            }
            return
        }
        chunkPlaying = true
        val ticket = generation
        val sequence = preparePlayback(ticket)
        val origin = diagnosticProbe
        audio.speakWithFailure(chunk, complete = {
            if (generation == ticket && sequence == playbackSequence && chunkPlaying) {
                chunkPlaying = false
                replyAudioCompleted = true
                pumpSpeech()
            }
        }, error = { message -> if (generation == ticket && sequence == playbackSequence) playbackFailed(message, origin) })
    }

    private fun preparePlayback(ticket: Long): Long {
        if (playbackProgress == null) {
            playbackReceiptOwner?.takeIf { it.messageKey == streamId }?.let {
                playbackProgress = VoicePlaybackProgress(it, state.reply, state.replyComplete)
            }
        }
        enqueuedCaptionSegments.clear()
        val sequence = ++playbackSequence
        var utteranceStart = -1
        var playbackCaption: String? = null
        var activeUtterance = -1
        var lastRangeStart = -1
        var lastTiming: VoiceCaptionTiming? = null
        var lastWordTiming: VoiceCaptionTiming? = null
        val mappedUtterances = mutableMapOf<Int, Pair<String, Int>>()
        val sourceStart = captionSearchFrom
        captionTiming = null
        update(state.copy(phase = if (audio.reportsPlaybackStart) VoicePhase.PREPARING else VoicePhase.SPEAKING, level = 0f, notice = null, spokenRange = null, playbackCaption = null))
        audio.bindPlaybackStarted {
            if (ticket == generation && sequence == playbackSequence && state.phase in setOf(VoicePhase.PREPARING, VoicePhase.SPEAKING)) {
                val route = transport
                if (route != null && route.transportAvailable && !mutableTransport.value.available) {
                    if (playbackSpeed != 1f && !route.setPlaybackSpeed(playbackSpeed)) playbackSpeed = 1f
                    if (ticket != generation || sequence != playbackSequence) return@bindPlaybackStarted
                    mutableTransport.value = VoiceTransportState(available = true, speed = playbackSpeed)
                }
                if (state.phase == VoicePhase.PREPARING) update(state.copy(phase = VoicePhase.SPEAKING))
            }
        }
        audio.bindCaptionSourceReset {
            if (ticket == generation && sequence == playbackSequence && state.phase in setOf(VoicePhase.PREPARING, VoicePhase.SPEAKING)) {
                mutableTransport.value = VoiceTransportState()
                enqueuedCaptionSegments.clear()
                mappedUtterances.clear()
                utteranceStart = -1
                activeUtterance = -1
                lastRangeStart = -1
                lastTiming = null
                lastWordTiming = null
                playbackCaption = null
                captionSearchFrom = sourceStart
                captionTiming = null
                playbackProgress?.resetMapping()
                update(state.copy(spokenRange = null, playbackCaption = null))
            }
        }
        fun publishCaptionCompletion(projected: String?) {
            if (state.spokenRange == null && state.playbackCaption == projected) {
                // A retained completion can refresh every 50 ms. Avoid copying the
                // whole conversation or emitting a durable state update each time.
                captionCursor.value = VoiceCaptionCursor(null, projected, captionTiming, state.captionPresentationId)
            } else {
                update(state.copy(spokenRange = null, playbackCaption = projected))
            }
        }
        fun spoken(index: Int, utterance: String, range: IntRange, timing: VoiceCaptionTiming?) {
            if (ticket == generation && sequence == playbackSequence && state.phase == VoicePhase.SPEAKING) {
                if (index < 0 || mutableTransport.value.paused) return
                val segment = enqueuedCaptionSegments.getOrNull(index)
                if (enqueuedCaptionSegments.isNotEmpty() && segment?.first != utterance) return
                val expected = mappedUtterances[index]?.first
                if (expected != null && expected != utterance) return
                val previousTiming = lastTiming
                // Every timed callback, including a silence marker, belongs to
                // this playback's monotonic audio observation sequence. A stale
                // callback must not move the highlight forward or clear it.
                // preparePlayback and the explicit source reset release ownership.
                if (timing != null && previousTiming != null && !timing.isCurrentAfter(previousTiming)) return
                if (timing?.captionSyncPrecision != null) {
                    // Precision downgrades carry no word range but must still withdraw
                    // an earlier highlight. Exact source ownership is checked for every
                    // state, including static text, phrase tint and terminal retention.
                    if (projectCaptionSync(utterance, 0, range, timing) == null) return
                    val observed = (range.takeUnless(IntRange::isEmpty) ?: timing.completedWordRange)
                        .takeIf { timing.captionSyncPrecision == CaptionPrecision.WORD_ALIGNED || timing.captionSyncPrecision == CaptionPrecision.ESTIMATED_WORD && timing.showsSpokenWord() }
                    val backward = observed != null && (index < activeUtterance || index == activeUtterance && observed.first < lastRangeStart)
                    val wordReference = lastWordTiming ?: previousTiming
                    val correction = wordReference != null &&
                        (timing.allowsClockRecoveryAfter(wordReference) || timing.captionSyncLateReacquisition && timing.showsSpokenWord())
                    val enqueued = segment?.takeIf { it.second >= 0 }
                    if (backward && (!correction || (mappedUtterances[index] ?: enqueued)?.first != utterance)) return
                    if (index != activeUtterance || utteranceStart < 0) {
                        val final = streamComplete || !waiting
                        val original = VoiceSpeechText.forPlayback(state.reply, final = final, includeDetails = includeSpeechDetails)
                        val projected = speechBuffer.spokenLead(original, final)
                        val prior = (enqueued ?: mappedUtterances[index])?.takeIf {
                            it.first == utterance && projected.regionMatches(it.second, utterance, 0, utterance.length)
                        }
                        val start = prior?.second ?: projected.indexOf(utterance, startIndex = captionSearchFrom).takeIf {
                            it >= captionSearchFrom && projected.substring(captionSearchFrom, it).all(Char::isWhitespace)
                        } ?: -1
                        if (start < 0) return
                        playbackCaption = projected.takeIf { it != state.reply }
                        utteranceStart = start
                        mappedUtterances[index] = utterance to start
                        activeUtterance = index
                        lastRangeStart = -1
                    }
                    val mapped = projectCaptionSync(utterance, utteranceStart, range, timing) ?: return
                    captionTiming = mapped.timing
                    lastTiming = timing
                    if (mapped.spokenRange != null && timing.showsSpokenWord()) lastWordTiming = timing
                    if (observed != null) {
                        lastRangeStart = observed.first
                        captionSearchFrom = maxOf(captionSearchFrom, utteranceStart + utterance.length)
                    }
                    if (mapped.spokenRange == null) {
                        publishCaptionCompletion(playbackCaption)
                    } else {
                        if (timing.captionSyncPrecision == CaptionPrecision.WORD_ALIGNED && timing.showsSpokenWord()) {
                            playbackProgress?.observed(playbackCaption ?: state.reply, mapped.spokenRange, timing)
                        }
                        if (mapped.spokenRange == state.spokenRange && playbackCaption == state.playbackCaption) {
                            captionCursor.value = VoiceCaptionCursor(mapped.spokenRange, playbackCaption, captionTiming, state.captionPresentationId)
                        } else {
                            if (timing.captionSyncPrecision == CaptionPrecision.WORD_ALIGNED) diagnosticProbe.captionAlignment("EXACT_RANGE")
                            update(state.copy(spokenRange = mapped.spokenRange, playbackCaption = playbackCaption))
                        }
                    }
                    return
                }
                val completed = range.isEmpty()
                val observedRange = if (completed) timing?.completedWordRange else range
                if (observedRange == null || observedRange.isEmpty()) {
                    if (completed && index == activeUtterance) {
                        captionTiming = timing
                        lastTiming = timing
                        publishCaptionCompletion(state.playbackCaption)
                    }
                    return
                }
                // Reject malformed callbacks before they can clear the current word or advance its cursor.
                if (observedRange.first < 0 || observedRange.last >= utterance.length) return
                if (observedRange.first > 0 && utterance[observedRange.first].isLowSurrogate() && utterance[observedRange.first - 1].isHighSurrogate()) return
                if (observedRange.last < utterance.lastIndex && utterance[observedRange.last].isHighSurrogate() && utterance[observedRange.last + 1].isLowSurrogate()) return
                val backward = index < activeUtterance || index == activeUtterance && observedRange.first < lastRangeStart
                // The delivery mailbox can coalesce an entire short acoustic word.
                // Its completed marker has a zero-length frame interval; it may
                // repair a held estimated highlight, but never count as live speech.
                val completedCorrection = completed &&
                    timing != null &&
                    timing.reconcilesEstimate &&
                    !timing.retractsWord &&
                    timing.cueProvenance in setOf(VoiceWordCueProvenance.FORCED_ALIGNMENT, VoiceWordCueProvenance.ASR_ALIGNMENT) &&
                    timing.wordStartFrame == timing.wordEndFrame &&
                    timing.presentedFrame >= timing.wordEndFrame
                val reconciled = timing != null &&
                    (timing.authorizesSourceCorrection() || completedCorrection) &&
                    previousTiming != null &&
                    previousTiming.playbackId == timing.playbackId &&
                    timing.routeEpoch >= previousTiming.routeEpoch &&
                    timing.observedAtNanos >= previousTiming.observedAtNanos &&
                    timing.presentedFrame >= previousTiming.presentedFrame
                val enqueued = segment?.takeIf { it.second >= 0 }
                if (backward && (!reconciled || (mappedUtterances[index] ?: enqueued)?.first != utterance)) return
                // Require an exact visible-text match. Pronunciation and Markdown transforms can change the source.
                if (index != activeUtterance || utteranceStart < 0) {
                    val final = streamComplete || !waiting
                    val original = VoiceSpeechText.forPlayback(state.reply, final = final, includeDetails = includeSpeechDetails)
                    val projected = speechBuffer.spokenLead(original, final)
                    val prior = (enqueued ?: mappedUtterances[index])?.takeIf { it.first == utterance && projected.regionMatches(it.second, utterance, 0, utterance.length) }
                    val start = prior?.second ?: projected.indexOf(utterance, startIndex = captionSearchFrom).takeIf {
                        it >= captionSearchFrom && projected.substring(captionSearchFrom, it).all(Char::isWhitespace)
                    } ?: -1
                    if (start < 0) return
                    playbackCaption = projected.takeIf { it != state.reply }
                    utteranceStart = start
                    mappedUtterances[index] = utterance to start
                    activeUtterance = index
                }
                lastRangeStart = observedRange.first
                val mapped = (utteranceStart + observedRange.first)..(utteranceStart + observedRange.last)
                captionSearchFrom = maxOf(captionSearchFrom, utteranceStart + utterance.length)
                if (completed) {
                    // Even if the UI mailbox coalesced a short word's onset and end,
                    // deliver its final visual identity without inventing a spoken range.
                    captionTiming = timing?.copy(completedWordRange = mapped)
                    lastTiming = timing
                    publishCaptionCompletion(playbackCaption)
                    return
                }
                captionTiming = timing
                lastTiming = timing
                playbackProgress?.observed(playbackCaption ?: state.reply, mapped, timing)
                if (mapped == state.spokenRange && playbackCaption == state.playbackCaption) {
                    // Only the light presentation stream sees clock refreshes. No transcript
                    // projection, durable draft write or diagnostic event runs per refresh.
                    captionCursor.value = VoiceCaptionCursor(mapped, playbackCaption, captionTiming, state.captionPresentationId)
                } else {
                    diagnosticProbe.captionAlignment("EXACT_RANGE")
                    update(state.copy(spokenRange = mapped, playbackCaption = playbackCaption))
                }
            }
        }
        audio.bindSpokenRange { index, utterance, range -> spoken(index, utterance, range, null) }
        audio.bindTimedSpokenRange(::spoken)
        diagnosticProbe.captionAlignment("NO_TIMING")
        return sequence
    }

    private fun playbackFailed(failure: VoicePlaybackFailure, origin: VoiceDiagnosticTrace.Probe) {
        // Audio can fail while the model is still streaming. Keep its turn and captions alive.
        origin.playbackFailure(failure)
        val diagnosticFields = diagnosticTrace.incidentFields() + streamDiagnosticId?.let { mapOf("run_id" to it) }.orEmpty()
        origin.reportFailure("VOICE_PLAYBACK_FAILED", failure.cause, diagnosticFields + mapOf("failed_stage" to "voice_playback", "operation" to "voice_playback"))
        stopAudio()
        streamAudio = false
        engaged = false
        listenAfterSpokenReply = false
        automaticRetry = false
        if (streamComplete) waiting = false
        update(state.copy(phase = if (waiting) VoicePhase.THINKING else VoicePhase.ERROR, notice = failure.message, level = 0f), reportFailure = false)
    }

    /** Capture the current message's authority before a suspending durable read. */
    internal fun terminalReadFailureReporter(id: String): (Throwable) -> Unit {
        val origin = diagnosticProbe.takeIf { streamId == id && state.phase != VoicePhase.CLOSED }
        val runId = streamDiagnosticId
        return { error ->
            if (streamId == id && state.phase != VoicePhase.CLOSED) {
                origin?.reportFailure(
                    "VOICE_SESSION_FAILED",
                    error,
                    mapOf("diagnostic_area" to "VOICE", "failed_stage" to "voice_reply", "run_id" to runId, "voice_phase" to state.phase.name)
                )
            }
        }
    }

    /** End the capture/reply owner before late recognizer, admission or audio callbacks can run. */
    fun stopTurn() {
        if (state.phase == VoicePhase.CLOSED) return
        autoContinue = false
        listenAfterSpokenReply = false
        automaticRetry = false
        engaged = false
        waiting = false
        draftPending = false
        replaceDraft()
        stopAudio("user_stop_turn")
        resetStream()
        update(state.copy(phase = VoicePhase.PAUSED, level = 0f, spokenRange = null, notice = null, retryAtMillis = 0))
    }

    /** A transport pause holds this owner, including its queue, source mapping and cursor. */
    internal fun togglePlaybackPause(): Boolean {
        val current = mutableTransport.value
        if (!current.available || state.phase != VoicePhase.SPEAKING || !accessAllowed()) return false
        val ticket = generation
        if (transport?.setPlaybackPaused(!current.paused) != true || ticket != generation) return false
        mutableTransport.value = current.copy(paused = !current.paused)
        return true
    }

    internal fun changePlaybackSpeed(value: Float): Boolean {
        val current = mutableTransport.value
        if (!current.available || current.paused || state.phase != VoicePhase.SPEAKING || !accessAllowed() || value !in .75f..1.5f) return false
        val ticket = generation
        if (transport?.setPlaybackSpeed(value) != true || ticket != generation) return false
        playbackSpeed = value
        mutableTransport.value = current.copy(speed = value)
        return true
    }

    fun stopSpeaking() {
        if (state.phase !in setOf(VoicePhase.PREPARING, VoicePhase.SPEAKING) && !waiting) return
        listenAfterSpokenReply = false
        stopAudio("user_stop_speaking")
        streamAudio = false
        if (waiting && !streamComplete) {
            update(state.copy(phase = VoicePhase.THINKING, level = 0f))
        } else {
            waiting = false
            update(state.copy(phase = VoicePhase.PAUSED, level = 0f))
            continueTurn()
        }
    }

    /** Retire an old generation before its replacement, without resuming capture or reporting failure. */
    fun supersedeMessage(id: String) {
        if (state.phase == VoicePhase.CLOSED || streamId != id) return
        engaged = false
        listenAfterSpokenReply = false
        automaticRetry = false
        waiting = false
        stopAudio("message_superseded")
        resetStream()
        update(state.copy(phase = VoicePhase.PAUSED, level = 0f, spokenRange = null))
    }

    fun interrupt() {
        if (state.phase == VoicePhase.CLOSED) return
        waiting = false
        stopAudio("user_barge_in")
        resetStream()
        update(state.copy(phase = VoicePhase.PAUSED))
        resume()
    }
    fun reply(id: String, text: String, failed: Boolean = false, failure: ProfileFailureRecord? = null, terminalStatus: String? = null) {
        if (!waiting || id == lastReply || state.phase == VoicePhase.CLOSED || (streamId != null && streamId != id)) return
        if (streamId == id && !failed && text.isNotBlank()) {
            lastReply = id
            streamReply(id, text, complete = true)
            return
        }
        if (streamId == null && !failed && text.isNotBlank() && audio.streamsReplies) {
            lastReply = id
            streamReply(id, text, complete = true)
            return
        }
        waiting = false
        lastReply = id
        if (failed || text.isBlank()) {
            val replyEvidence = VoiceReplyFailureDiagnostics.fields(streamDiagnosticId ?: id, state.phase, failed, failure, terminalStatus) + buildMap {
                put("voice_reply_characters", text.length)
                if (failure == null) put("voice_reply_state", if (failed) "FAILED_WITHOUT_DETAILS" else "EMPTY_REPLY")
            }
            diagnosticProbe.replyFailure(replyEvidence)
            diagnosticTrace.retain()
            draftPending = state.transcript.isNotBlank()
            if (text.isNotBlank()) update(state.copy(reply = text))
            if (failed && failure != null) {
                // The owning chat run already retains/reports the typed failure.
                // Keep recognized words for explicit review without inventing a
                // second microphone/session incident or automatically resending.
                fail(
                    when {
                        failure.category == "PRIVACY_CONFIGURATION" -> "This AI profile does not satisfy the selected privacy settings. Your words are kept. Choose a compatible profile in Voice settings or review it in chat."
                        !failure.retryAllowed || failure.requestReplayAllowed == false -> "This AI turn needs review before it can continue. Your words are kept. Open chat to inspect the original failure and saved outcome before sending again."
                        else -> "This AI turn did not finish. Your words are kept. Open chat to review the original failure and recovery options."
                    },
                    code = failure.category,
                    reportFailure = false
                )
                return
            }
            fail(
                "This turn did not finish. Your words are kept. Open chat to review it or try again.",
                failureFields = replyEvidence
            )
            return
        }
        diagnosticProbe.responseText()
        update(state.copy(reply = text, readingDetails = includeSpeechDetails, replyComplete = true))
        if (!playbackAllowed()) {
            pause()
            return
        }
        if (!state.speaker && !manualPlayback) {
            continueTurn()
            return
        }
        val spoken = VoiceSpeechBuffer(dictionary = pronunciationDictionary, includeDetails = includeSpeechDetails, preserveLiteralTerms = true, skipPreamble = skipPreamble).append(text, final = true).orEmpty().joinToString(" ").trim()
        if (spoken.isEmpty()) {
            continueTurn()
            return
        }
        stopAudio()
        val ticket = generation
        preparePlayback(ticket)
        diagnosticProbe.publishableSpeech()
        diagnosticProbe.queued()
        audio.bindReply(streamDiagnosticId ?: id)
        val origin = diagnosticProbe
        audio.speakWithFailure(spoken, complete = {
            if (ticket == generation && playbackAllowed()) continueTurn(completedSpokenReply = true)
        }, error = { message -> if (ticket == generation) playbackFailed(message, origin) })
    }

    fun mute() {
        if (state.phase == VoicePhase.CLOSED) return
        automaticRetry = false
        recognitionFailures = 0
        update(state.copy(muted = !state.muted))
        diagnosticProbe.muted(state.muted)
        if (interruptionEnabled == true) syncInterruption()
        if (state.phase in setOf(VoicePhase.PREPARING, VoicePhase.SPEAKING, VoicePhase.THINKING, VoicePhase.REVIEWING)) return
        if (state.muted) {
            pause()
        } else {
            resume()
        }
    }
    fun speaker() {
        if (state.phase == VoicePhase.CLOSED) return
        update(state.copy(speaker = !state.speaker))
        if (!state.speaker && !manualPlayback) stopSpeaking()
    }
    fun pause(reason: String = "user_pause") {
        if (state.phase == VoicePhase.CLOSED) return
        listenAfterSpokenReply = false
        if (state.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING) && state.transcript.isNotBlank()) draftPending = true
        // A completed model response may still be draining audio. Once that playback is
        // cancelled, there is no later model event left to release its waiting ownership.
        if (streamComplete) waiting = false
        engaged = false
        automaticRetry = false
        stopAudio(reason.takeIf { it.matches(Regex("[a-z_]{1,64}")) } ?: "session_paused")
        update(state.copy(phase = VoicePhase.PAUSED, level = 0f))
    }

    /** A deliberate engine change invalidates old recovery UI; each engine retains its own gate. */
    fun recognitionConfigurationChanged() {
        if (state.phase == VoicePhase.CLOSED) return
        pause("recognition_engine_changed")
        recognitionFailures = 0
        update(state.copy(retryAtMillis = 0, notice = null, recoveryAction = null, captureFailureCause = null, captureRecovery = null))
    }
    fun fail(message: String, code: String = "VOICE_SESSION_FAILED", cause: Throwable? = null, failureFields: Map<String, Any?> = emptyMap(), reportFailure: Boolean = true) {
        if (state.phase == VoicePhase.CLOSED) return
        listenAfterSpokenReply = false
        val diagnosticFields = diagnosticTrace.incidentFields()
        if (state.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING) && state.transcript.isNotBlank()) draftPending = true
        engaged = false
        automaticRetry = false
        stopAudio()
        waiting = false
        update(state.copy(phase = VoicePhase.ERROR, level = 0f, notice = message, recoveryAction = null, captureFailureCause = null, captureRecovery = null), code, cause, reportFailure = reportFailure, failureFields = diagnosticFields + failureFields)
    }
    fun close() {
        parkedReview = null
        if (state.phase == VoicePhase.CLOSED) return
        listenAfterSpokenReply = false
        submittedDraft = null
        stopAudio("session_closed")
        waiting = false
        draftPending = false
        audio.close()
        update(state.copy(phase = VoicePhase.CLOSED, level = 0f))
        diagnosticTrace.close()
    }
}

/** Keep speech queues below Android engine limits without splitting surrogate pairs. */
internal fun speechChunks(text: String, limit: Int = 3000): List<String> = speechChunks(text, limit, VoicePronunciationDictionary.EMPTY)

internal fun speechChunks(text: String, limit: Int = 3000, dictionary: VoicePronunciationDictionary): List<String> {
    require(limit >= 2)
    val chunks = mutableListOf<String>()
    val boundaries = if (text.length > limit) VoicePhraseBoundaries(text) else null
    var start = 0
    while (start < text.length) {
        var end = start + minOf(limit, text.length - start)
        if (end < text.length) {
            // Prefer a nearby word break while keeping long unbroken tokens bounded.
            val boundary = (end - 1 downTo start + limit / 2).firstOrNull { text[it].isWhitespace() && boundaries?.permits(it + 1) == true && dictionary.permitsSplit(text, it + 1, final = true) }
            if (boundary != null) end = boundary + 1
            if (text[end - 1].isHighSurrogate()) end--
        }
        chunks += text.substring(start, end)
        start = end
    }
    return chunks
}
