package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceTurnAdmission

internal const val ASSISTANT_SPEECH_PREFIX = "virtual-assist:"
private const val GREETING_KEY = "${ASSISTANT_SPEECH_PREFIX}greeting"

internal val VoiceSession.playingAssistant: Boolean
    get() = activeSpeechKey?.startsWith(ASSISTANT_SPEECH_PREFIX) == true && state.awaitingReply

/** Stopping a local prompt must invalidate its suggestion without cancelling an older model run. */
internal fun VoiceSession.stopVoiceOwner(
    manualMessage: Boolean,
    playingRun: String?,
    discardProposal: () -> Unit,
    stopModel: (String?) -> Unit
) {
    if (playingAssistant || manualMessage || state.phase == VoicePhase.FINALIZING) {
        discardProposal()
    } else {
        stopModel(playingRun)
    }
}

/** A new room may request its first capture once; readiness changes cannot undo a user action. */
internal class VoiceListeningEntry(var consumed: Boolean = false) {
    // A rotation retains the consumed flag but never a pending microphone request.
    private var greetingPresentation: Long? = null

    fun take(ready: Boolean, newConversation: Boolean, state: VoiceState): Boolean {
        if (consumed || !ready) return false
        consumed = true
        return newConversation &&
            state.phase == VoicePhase.PAUSED &&
            !state.muted &&
            !state.hasDraft &&
            !state.awaitingReply &&
            state.submittedDraftRequestId == null &&
            state.transcript.isBlank() &&
            state.reply.isBlank() &&
            state.notice == null &&
            state.retryAtMillis == 0L
    }

    /** Return true only when the normal permission-aware capture path should start now. */
    fun open(session: VoiceSession, newConversation: Boolean, greeting: String?, readAloud: Boolean): Boolean {
        val text = greeting?.takeIf { it.isNotBlank() && !session.translationOnly }
        if (!take(true, newConversation || text != null, session.state)) return false
        if (text == null) return newConversation
        val speak = readAloud && session.state.speaker
        if (!session.beginMessage(GREETING_KEY, readAloud = speak)) return false
        if (newConversation && speak) greetingPresentation = session.state.captionPresentationId
        session.reply(GREETING_KEY, text)
        return newConversation && !speak
    }

    /** Natural speech completion releases the microphone. Stop, replay and stale callbacks never do. */
    fun takeAfterGreeting(session: VoiceSession): Boolean {
        val expected = greetingPresentation ?: return false
        val state = session.state
        if (state.awaitingReply) return false
        greetingPresentation = null
        return session.activeSpeechKey == GREETING_KEY &&
            state.captionPresentationId == expected &&
            state.phase == VoicePhase.PAUSED &&
            state.followUpsReady &&
            !state.muted &&
            !state.hasDraft &&
            state.notice == null
    }

    fun cancel() {
        consumed = true
        greetingPresentation = null
    }
}

internal val VoiceTurnAdmission.isLocalAssistantAnswer: Boolean
    get() = stage == VoiceAdmissionStage.ACCEPTED && userMessageId == null && runIds.isEmpty()

/** A finished local command must release its own draft, never a new recording or an unrelated replay. */
internal fun VoiceSession.deliverAssistantAnswer(
    admission: VoiceTurnAdmission,
    requestId: String,
    text: String,
    allowed: Boolean,
    readAloud: Boolean,
    continueListeningAfterTextOnly: Boolean = false
): Boolean {
    if (!admission.isLocalAssistantAnswer || admission.requestId != requestId || state.submittedDraftRequestId != requestId) return false
    this.admission(admission.stage, admission.reason, requestId)
    if (!state.awaitingReply || activeSpeechKey != null) return false
    if (!allowed || translationOnly || text.isBlank()) {
        stopTurn()
        return false
    }
    val key = ASSISTANT_SPEECH_PREFIX + requestId
    val active = state.phase == VoicePhase.THINKING
    val resume = active && !readAloud && state.speaker && continueListeningAfterTextOnly
    if (!beginMessage(key, readAloud = readAloud && active, continueListeningAfterTextOnly = resume)) {
        stopTurn()
        return false
    }
    reply(key, text)
    return true
}
