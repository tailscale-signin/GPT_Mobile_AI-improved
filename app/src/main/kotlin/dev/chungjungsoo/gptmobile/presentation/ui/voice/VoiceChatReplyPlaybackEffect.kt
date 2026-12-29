package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.VoiceAdmissionStage
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngineFactory
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackOwner
import dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPlaybackSelection
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationTarget
import dev.chungjungsoo.gptmobile.data.voice.selectTranslationPlayback
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Retain the original playback effect keys and read live ownership through the shared State handles. */
@Composable
internal fun VoiceChatReplyPlaybackEffect(
    model: ChatViewModel,
    runtimeOwner: VoiceRuntimeViewModel,
    backendOwner: VoiceBackendViewModel,
    runtime: VoiceRuntime,
    observations: VoiceChatSessionObservations,
    runtimeObservations: VoiceChatRuntimeObservations,
    savedState: VoiceChatSessionSavedState,
    transientState: VoiceChatSessionTransientState,
    lifecycle: Lifecycle,
    lifecycleObservation: State<Lifecycle.State>,
    selectedProfile: PlatformV2?,
    foregroundVoice: Boolean,
    voiceReady: Boolean,
    enabledForCallbacks: State<Boolean>,
    benchmarkRunning: Boolean,
    ordinaryCanSpeak: () -> Boolean,
    outputSelection: () -> VoicePlaybackSelection,
    applyAudioConfiguration: () -> Unit,
    applyTranslationOutput: (VoiceTranslationTarget, VoicePhraseEngineFactory?) -> Unit,
    applyPortugueseOutput: (VoicePortuguesePlayback?, VoicePhraseEngineFactory?) -> Unit,
    acceptedVoicePolicy: (VoiceMessageIdentity) -> VoiceResponsePolicy?,
    acceptedPortuguesePlayback: (VoiceMessageIdentity) -> VoicePortuguesePlayback?,
    playbackReceiptOwner: (VoiceMessageIdentity) -> VoicePlaybackOwner?,
    retainMessage: (VoiceMessageIdentity) -> Unit
) {
    val lifecycleState by lifecycleObservation
    val currentEnabled by enabledForCallbacks
    val benchmarkOwnership = VoiceSpeechBenchmarkViewModel.audioOwnership
    val backend by observations.backend
    val loaded by observations.loaded
    val roomReady by observations.roomReady
    val admission by observations.admission
    val features by observations.features
    val messages by observations.messages
    val runs by observations.runs
    val stoppedRuns by observations.stoppedRuns
    val toolEvents by observations.toolEvents
    val room by observations.room
    val speakingNotification by observations.speakingNotification
    val approvals by observations.approvals
    val inputs by observations.inputs
    val consent by observations.consent
    val state by runtimeObservations.state
    val chatView by savedState.chatView
    val settingsOpen by savedState.settingsOpen
    val spokenReplies by savedState.spokenReplies
    val speakWhileGenerating by savedState.speakWhileGenerating
    val preferencesApplied by transientState.preferencesApplied
    val translationMode by transientState.translationMode
    val translationPair by transientState.translationPair
    var translationSetupNotice by transientState.translationSetupNotice
    val translationFactories by transientState.translationFactories
    val replyLanguage by transientState.replyLanguage
    val replyOutput by transientState.replyOutput
    val routeOpen by transientState.routeOpen
    var playbackTick by transientState.playbackTick
    val translationReplayGeneration by transientState.translationReplayGeneration
    var playbackPrimed by transientState.playbackPrimed
    val tuning by transientState.tuning
    var activeMessage by runtime.activeMessage
    var manualMessage by runtime.manualMessage
    var refreshMutedBaseline by runtime.refreshMutedBaseline
    var translationOutput by runtime.translationOutput
    var portugueseOutput by runtime.portugueseOutput
    val session = runtime.session
    val playback = runtime.playback
    val replyProjection = runtime.replyProjection
    val kokoroOutput = runtime.kokoro
    val enabled = features.isToolPluginEnabled(ToolPluginId.VOICE_CHAT)
    val portugueseModelStatuses = backend.portugueseModels.mapValues { it.value.status }
    val translationModel = backend.streamingModels[MediaPipeSpeechEngine.POCKET_MULTILINGUAL]
    fun translationVoiceKey(target: VoiceTranslationTarget) = voiceTranslationFactoryKey(target)
    fun outputSpeechProfile() = outputSelection().profile
    val canOfferOpening = foregroundVoice &&
        voiceReady &&
        preferencesApplied &&
        spokenReplies &&
        ordinaryCanSpeak() &&
        speakWhileGenerating &&
        !translationMode &&
        tuning.spokenAcknowledgments &&
        state.speaker &&
        !manualMessage &&
        !room.privacyModeLocked &&
        !room.privacyModeEnabled &&
        approvals.isEmpty() &&
        inputs.isEmpty() &&
        consent == null &&
        !runtimeOwner.background.playingElsewhere(runtime) &&
        (state.phase == VoicePhase.THINKING && state.awaitingReply || chatView && state.phase == VoicePhase.PAUSED)
    val openingPlan = remember(canOfferOpening, room.id, selectedProfile?.uid, admission, state.transcript, chatView, messages, runs, toolEvents, replyLanguage) {
        if (canOfferOpening) voiceOpeningPlan(admission, state.transcript, chatView, room.id, selectedProfile?.uid, messages, runs, toolEvents, replyLanguage) else null
    }
    val dueOpening = rememberDueVoiceOpening(openingPlan)
    LaunchedEffect(loaded, roomReady, messages, runs, stoppedRuns, admission, dueOpening, speakingNotification?.token, enabled, backend.loaded, spokenReplies, speakWhileGenerating, preferencesApplied, lifecycleState, state.phase, state.awaitingReply, settingsOpen, routeOpen, refreshMutedBaseline, playbackTick, benchmarkRunning, approvals.isEmpty(), inputs.isEmpty(), consent, chatView, translationFactories, translationMode, translationPair, replyLanguage, replyOutput, backend.portugueseModel?.status, portugueseModelStatuses, backend.pocketPortugalModel?.status, translationModel?.status) {
        if (!loaded || !roomReady || benchmarkOwnership.value != null) return@LaunchedEffect
        // Restoration publishes messages before loaded=true. Read the current flow snapshot so
        // separate Compose collectors cannot accidentally prime from an empty history.
        val messageSnapshot = model.groupedMessages.value
        val runSnapshot = model.agentRunsById.value
        val active = playback.active?.identity
        val capturedFence = active?.let(replyProjection::fenceFor)
        val stopped = model.stoppedVoiceRuns.value
        if (active != null && !manualMessage) {
            val current = runSnapshot[active.runId]
            // Separate message and run collectors may briefly disagree. Only retire
            // on positive evidence of Stop or replacement, never on a missing row.
            val message = messageSnapshot.assistantMessages.asSequence().flatten().firstOrNull { it.id == active.messageId }
            val changedFence = capturedFence != null &&
                (
                    current != null &&
                        current.ownershipFence != capturedFence ||
                        message != null &&
                        message.currentRunId == active.runId &&
                        message.ownershipFence != capturedFence
                    )
            if (active.runId in stopped || changedFence) {
                session.supersedeMessage(active.key)
                playback.finish()
                activeMessage = null
            }
        }
        val replies = replyProjection.update(messageSnapshot.assistantMessages, runSnapshot) { runSnapshot[it]?.status }
        fun stillOwns(identity: VoiceMessageIdentity, fence: Long?): Boolean {
            val current = model.groupedMessages.value.assistantMessages.asSequence().flatten().firstOrNull { it.id == identity.messageId }
            return model.chatRoom.value.id == room.id &&
                ownsVoiceReply(
                    identity,
                    fence,
                    room.id,
                    current,
                    model.agentRunsById.value[identity.runId],
                    model.stoppedVoiceRuns.value
                )
        }
        val outputAdmission = VoicePlaybackAdmission(
            foreground = enabled && preferencesApplied && lifecycleState == Lifecycle.State.RESUMED && !settingsOpen && !routeOpen,
            backendLoaded = backend.loaded,
            autoplayAllowed = spokenReplies && !refreshMutedBaseline && session.automaticAudioAvailable()
        )
        playback.stopRuns(stopped)
        playback.observe(replies.filterNot { it.identity.runId in stopped }, autoplay = outputAdmission.observeAutoplay)
        playbackPrimed = playback.initialized
        if (!outputAdmission.canDeliver) return@LaunchedEffect
        refreshMutedBaseline = false
        playback.retireSuperseded()?.let { identity ->
            session.supersedeMessage(identity.key)
            activeMessage = null
            manualMessage = false
        }
        val currentSession = session.states.value
        // A delayed provider row cannot claim the draft while its destination is being decided,
        // or replace speech owned by Virtual Assist. Keep queued rows for the next idle phase.
        val pendingRequest = model.voiceAdmission.value
        if (session.playingAssistant ||
            pendingRequest != null &&
            currentSession.submittedDraftRequestId == pendingRequest.requestId &&
            (pendingRequest.stage == VoiceAdmissionStage.CHECKING || pendingRequest.isLocalAssistantAnswer)
        ) {
            return@LaunchedEffect
        }
        if (manualMessage) {
            if (currentSession.awaitingReply || currentSession.phase in setOf(VoicePhase.PREPARING, VoicePhase.SPEAKING)) return@LaunchedEffect
            manualMessage = false
            activeMessage = null
            playback.finish()
        }
        if (playback.active != null && !currentSession.awaitingReply && currentSession.phase !in setOf(VoicePhase.PREPARING, VoicePhase.SPEAKING)) {
            playback.finish()
            activeMessage = null
        }
        if (playback.active == null) {
            // Recheck live ownership after the grace period. A filled reply always wins admission.
            val opening = dueOpening?.takeIf {
                voiceOpeningPlan(model.voiceAdmission.value, currentSession.transcript, chatView, room.id, selectedProfile?.uid, messageSnapshot, runSnapshot, model.toolEventsByRun.value, replyLanguage) == it
            }
            val candidate = playback.peek(opening?.identity) ?: return@LaunchedEffect
            val candidateFence = replyProjection.fenceFor(candidate.identity)
            if (!stillOwns(candidate.identity, candidateFence)) return@LaunchedEffect
            val preparationOwner = session.automaticPlaybackPreparationOwner() ?: return@LaunchedEffect
            fun ownsAutomaticPreparation(): Boolean = session.ownsAutomaticPlaybackPreparation(preparationOwner) &&
                currentEnabled &&
                preferencesApplied &&
                backendOwner.state.value.loaded &&
                lifecycle.currentState == Lifecycle.State.RESUMED &&
                !settingsOpen &&
                !routeOpen &&
                benchmarkOwnership.value == null &&
                stillOwns(candidate.identity, candidateFence)
            var allowCandidateSpeech = candidate.readAloud
            if (candidate.readAloud) {
                // Message and run flows can publish separately. Missing source metadata is
                // not evidence that this is ordinary speech in the previous output language.
                when (val selection = selectTranslationPlayback(acceptedVoicePolicy(candidate.identity), translationPair, translationOutput?.target, acceptedPortuguesePlayback(candidate.identity))) {
                    VoiceTranslationPlaybackSelection.MissingPolicy -> return@LaunchedEffect
                    VoiceTranslationPlaybackSelection.IncompatiblePair -> {
                        // Settings may have changed since admission. Preserve text and release the queue;
                        // do not infer a different language or play it with an unrelated voice.
                        allowCandidateSpeech = false
                        translationSetupNotice = "This translation uses an earlier language pair. Select its original languages to replay it."
                        if (acceptedVoicePolicy(candidate.identity)?.targetLanguageTag == "pt-PT") {
                            applyPortugueseOutput(null, null)
                        }
                    }
                    is VoiceTranslationPlaybackSelection.Translated -> {
                        val target = selection.target
                        val acceptedOutput = translationOutput?.takeIf { it.target == target }
                        val ticket = translationReplayGeneration
                        val cached = acceptedOutput?.factory?.takeIf { it.isReady() }
                            ?: translationFactories[translationVoiceKey(target)]
                        val factory = prepareTranslationVoiceOrText(target, spokenReplies, cached) {
                            backendOwner.translationFactory(target.targetLanguage, target.voiceId, target.portugueseProfile, translationPair.rateFor(target.targetLanguage, savedState.rate.floatValue))
                        }
                        currentCoroutineContext().ensureActive()
                        // A suspended preparation cannot consume a newer reply or replace stopped playback.
                        if (ticket != translationReplayGeneration || !ownsAutomaticPreparation() || playback.peek(opening?.identity)?.identity != candidate.identity) return@LaunchedEffect
                        applyTranslationOutput(target, factory)
                    }
                    VoiceTranslationPlaybackSelection.Ordinary -> {
                        val accepted = acceptedPortuguesePlayback(candidate.identity)
                        if (accepted != null) {
                            val ticket = translationReplayGeneration
                            val factory = portugueseOutput?.takeIf { it.accepted == accepted }?.factory?.takeIf { it.isReady() } ?: if (accepted.canSpeak) {
                                try {
                                    backendOwner.translationFactory("pt-PT", accepted.voiceId, accepted.profile)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    null
                                }
                            } else {
                                null
                            }
                            currentCoroutineContext().ensureActive()
                            if (ticket != translationReplayGeneration || !ownsAutomaticPreparation() || playback.peek(opening?.identity)?.identity != candidate.identity) return@LaunchedEffect
                            applyPortugueseOutput(accepted, factory)
                        } else if (acceptedVoicePolicy(candidate.identity)?.targetLanguageTag == "pt-PT") {
                            applyPortugueseOutput(null, null)
                        } else {
                            translationOutput = null
                            portugueseOutput = null
                            applyAudioConfiguration()
                            kokoroOutput?.configureEngine(outputSelection().factory)
                        }
                    }
                }
            } else {
                // Muted replies still own their actual translated destination and readable text.
                val policy = acceptedVoicePolicy(candidate.identity) ?: return@LaunchedEffect
                val selected = selectTranslationPlayback(policy, translationPair, translationOutput?.target, acceptedPortuguesePlayback(candidate.identity))
                if (selected is VoiceTranslationPlaybackSelection.Translated) {
                    applyTranslationOutput(selected.target, null)
                } else if (selected == VoiceTranslationPlaybackSelection.IncompatiblePair) {
                    translationSetupNotice = "This translation uses an earlier language pair. Select its original languages to replay it."
                } else if (policy.targetLanguageTag == "pt-PT") {
                    applyPortugueseOutput(null, null)
                }
            }
            if (!ownsAutomaticPreparation()) return@LaunchedEffect
            val next = playback.next(opening?.identity) ?: return@LaunchedEffect
            val acceptedPolicy = acceptedVoicePolicy(next.identity)
            val readAloud = allowCandidateSpeech &&
                next.readAloud &&
                (acceptedPolicy?.targetLanguageTag != "pt-PT" || acceptedPortuguesePlayback(next.identity) != null) &&
                outputSelection().canSpeak &&
                (acceptedPolicy?.targetLanguageTag?.let { voiceReplyCanSpeak(it, VoiceLanguageOutput.SPOKEN, outputSpeechProfile()) } ?: true)
            val source = if (acceptedPolicy?.translationOnly == true) {
                val run = runSnapshot[next.identity.runId]
                messageSnapshot.userMessages.firstOrNull { user ->
                    run != null &&
                        run.chatId == room.id &&
                        run.assistantMessageId == next.identity.messageId &&
                        user.chatId == run.chatId &&
                        user.id == run.userMessageId &&
                        user.timeline.any { it.voiceResponsePolicy?.translationOnly == true }
                }?.content
            } else {
                null
            }
            if (!session.beginMessage(next.identity.key, diagnosticRunId = next.identity.runId, readAloud = readAloud, translationSource = source, continueListeningAfterTextOnly = spokenReplies && next.readAloud && !readAloud, playbackOwner = playbackReceiptOwner(next.identity))) {
                playback.finish()
                return@LaunchedEffect
            }
            activeMessage = next.identity.takeIf { readAloud }
            retainMessage(next.identity)
            if (opening != null && next.identity == opening.identity && next.text.isBlank() && !next.complete && readAloud) {
                session.offerOpening(next.identity.key, opening.cue)
            }
        }
        val pending = playback.active
        if (pending?.complete == true) {
            replyProjection.pendingTerminal(pending.identity.messageId)?.let { observation ->
                val observedMessage = observation.source
                val speakerAtRead = session.states.value.speaker
                val reportReadFailure = session.terminalReadFailureReporter(pending.identity.key)
                val terminal = try {
                    model.terminalVoiceReply(pending.identity.messageId, pending.identity.runId, observedMessage.ownershipFence)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (playback.active != pending || manualMessage || !stillOwns(pending.identity, observedMessage.ownershipFence)) return@LaunchedEffect
                    reportReadFailure(error)
                    return@LaunchedEffect
                } ?: return@LaunchedEffect
                currentCoroutineContext().ensureActive()
                if (!currentEnabled ||
                    lifecycle.currentState != Lifecycle.State.RESUMED ||
                    settingsOpen ||
                    routeOpen ||
                    benchmarkOwnership.value != null ||
                    manualMessage ||
                    playback.active != pending ||
                    session.states.value.speaker != speakerAtRead ||
                    !stillOwns(pending.identity, observedMessage.ownershipFence)
                ) {
                    return@LaunchedEffect
                }
                // Separate Room collectors may still expose an old blank/prefix row with a
                // new terminal status. Only the matching durable publication is delivered.
                playback.terminalUpdate(
                    pending,
                    dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.withoutMetadata(terminal.message.content),
                    failed = terminal.run.status != AgentRunStatus.COMPLETED
                )?.let { next ->
                    val failure = terminal.message.timeline.lastOrNull { it.profileFailure != null }?.profileFailure
                        ?: terminal.run.terminalError?.let { dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.classify(it) }
                    session.reply(next.identity.key, next.text, next.failed, failure, terminalStatus = terminal.run.status)
                }
                observation.terminalPublished = true
            }
        } else {
            if (pending != null && stillOwns(pending.identity, replyProjection.fenceFor(pending.identity))) {
                playback.update()?.let { next -> session.streamReply(next.identity.key, next.text) }
            }
        }
        val deliveredState = session.states.value
        if (!deliveredState.awaitingReply && deliveredState.phase !in setOf(VoicePhase.PREPARING, VoicePhase.SPEAKING)) {
            playback.finish()
            activeMessage = null
            // Silent completions may begin and end PAUSED in one main-thread turn. Advance
            // queued responses explicitly instead of relying on a transient Compose phase.
            if (playback.hasPending) playbackTick++
        }
    }
}
