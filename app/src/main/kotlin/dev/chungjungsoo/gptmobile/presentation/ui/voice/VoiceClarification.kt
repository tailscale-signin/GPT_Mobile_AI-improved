package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.promptPresentationEffort
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatClarificationCard
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ReplyQuestion
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ReplyQuestionEdits
import dev.chungjungsoo.gptmobile.presentation.ui.chat.acceptsClarification
import dev.chungjungsoo.gptmobile.presentation.ui.chat.answerText
import dev.chungjungsoo.gptmobile.presentation.ui.chat.clarificationSource
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ephemeralQuestions
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberReplyQuestion
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberReplyValidity
import dev.chungjungsoo.gptmobile.presentation.ui.chat.replyTint

/** A paused transcript can still display the previous utterance. Only an unsubmitted capture owns it. */
internal fun VoiceState.canAnswerTranscriptQuestion(): Boolean =
    !hasDraft &&
        submittedDraftRequestId == null &&
        !awaitingReply &&
        when (phase) {
            VoicePhase.STARTING, VoicePhase.LISTENING -> transcript.isBlank()
            VoicePhase.FINALIZING, VoicePhase.REVIEWING, VoicePhase.CLOSED -> false
            else -> true
        }

internal fun VoiceState.canOfferFollowUp(): Boolean =
    followUpsReady &&
        replyComplete &&
        canAnswerTranscriptQuestion() &&
        phase in setOf(VoicePhase.PAUSED, VoicePhase.STARTING, VoicePhase.LISTENING)

/** A replay can be older than the conversation, even when it sounds identical. */
internal fun voiceQuestionSource(
    session: VoiceState,
    identity: VoiceMessageIdentity,
    chatId: Int,
    profile: String,
    fence: Long?,
    user: MessageV2?,
    replies: List<MessageV2>,
    runs: Map<String, AgentRun>,
    stoppedRuns: Set<String>
): MessageV2? {
    if (!session.canOfferFollowUp()) return null
    val tab = replies.indexOfFirst { it.id == identity.messageId && it.platformType == profile }
    val reply = clarificationSource(user, replies, tab, false, runs) ?: return null
    if (!ownsVoiceReply(identity, fence, chatId, reply, runs[identity.runId], stoppedRuns)) return null
    return reply.takeIf { ConversationSubject.withoutMetadata(it.content) == session.reply }
}

internal class VoiceClarification(
    val question: ReplyQuestion,
    val startEditing: () -> Unit,
    val submit: (String) -> Unit
)

@Composable
internal fun rememberVoiceClarification(
    model: ChatViewModel,
    observations: VoiceChatSessionObservations,
    saved: VoiceChatSessionSavedState,
    session: VoiceSession,
    state: VoiceState,
    edits: ReplyQuestionEdits
): VoiceClarification? {
    if (!state.canOfferFollowUp() || state.reply.length !in 10..4096) return null
    val identity = VoiceMessageIdentity(saved.retainedMessageId.intValue, saved.retainedRunId.value, saved.retainedRevision.intValue)
    val fence = saved.retainedFence.value ?: return null
    val room = observations.room.value
    val active = observations.activeProfiles.value
    val profile = active.singleOrNull() ?: return null
    val messages = observations.messages.value
    val user = messages.userMessages.lastOrNull() ?: return null
    val source = voiceQuestionSource(
        state, identity, room.id, profile, fence, user, messages.assistantMessages.lastOrNull().orEmpty(),
        observations.runs.value, observations.stoppedRuns.value
    ) ?: return null
    val disabled by model.disabledPlatformUids.collectAsStateWithLifecycle()
    val next by model.nextMessageProfileUid.collectAsStateWithLifecycle()
    val loading by model.loadingStates.collectAsStateWithLifecycle()
    val activeRuns by model.activeAgentRuns.collectAsStateWithLifecycle()
    if (activeRuns.isNotEmpty() || loading.any { it != ChatViewModel.LoadingState.Idle }) return null
    if (!room.acceptsClarification(source, active, disabled, next) || !model.canAnswerVoiceQuestion(user)) return null

    fun stillCurrent(): Boolean {
        val current = session.states.value
        if (current.captionPresentationId != state.captionPresentationId ||
            current.reply != state.reply ||
            saved.retainedMessageId.intValue != identity.messageId ||
            saved.retainedRunId.value != identity.runId ||
            saved.retainedRevision.intValue != identity.revision ||
            saved.retainedFence.value != fence ||
            model.activePlatformUids.value.singleOrNull() != profile ||
            !model.chatRoom.value.acceptsClarification(source, active, model.disabledPlatformUids.value, model.nextMessageProfileUid.value) ||
            !model.canAnswerVoiceQuestion(user) ||
            observations.approvals.value.isNotEmpty() ||
            observations.inputs.value.isNotEmpty() ||
            observations.consent.value != null
        ) {
            return false
        }
        val replies = model.groupedMessages.value.assistantMessages.lastOrNull().orEmpty()
        return voiceQuestionSource(
            current, identity, room.id, profile, fence, user, replies, model.agentRunsById.value, model.stoppedVoiceRuns.value
        ) == source
    }
    return key(identity, fence, state.captionPresentationId, state.reply) {
        val question = rememberReplyQuestion(user, source, visible = true, voice = true, ephemeral = room.ephemeralQuestions(), edits = edits)
        question?.let {
            VoiceClarification(
                question = it,
                startEditing = {
                    if (stillCurrent()) session.pauseToEditFollowUp(state.reply)
                },
                submit = { answer ->
                    if (stillCurrent()) session.sendFollowUp(state.reply, answer)
                }
            )
        }
    }
}

@Composable
internal fun VoiceClarificationPanel(offer: VoiceClarification, session: VoiceState, height: Dp) {
    val question = offer.question
    key(question, session.captionPresentationId) {
        val current = rememberReplyValidity(question, session.captionPresentationId, question.open)
        val dismiss: () -> Unit = { if (current() && question.open) question.open = false }
        BackHandler(enabled = question.open, onBack = dismiss)
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
            if (question.open) {
                // Allow a hands-free answer until the user starts interacting with the card.
                val editing = question.input.detail != null || question.input.checked != 0
                LaunchedEffect(editing) { if (editing && current() && question.open) offer.startEditing() }
                ChatClarificationCard(
                    prompt = question.prompt,
                    tint = replyTint(question.user.promptPresentationEffort()),
                    maxHeight = height,
                    input = question.input,
                    onSend = { selected, detail ->
                        if (current() && question.open) {
                            question.prompt.answerText(selected, detail)?.let { answer ->
                                offer.submit("$answer\n\nContinue in the language of your previous answer. Do not take external actions.")
                            }
                        }
                    },
                    onDismiss = dismiss
                )
            } else {
                Text(session.reply, Modifier.heightIn(max = height * .6f).verticalScroll(rememberScrollState()).testTag("voice_question_text"))
                TextButton(onClick = { if (current() && !question.open) question.open = true }, modifier = Modifier.testTag("voice_reopen_clarification")) {
                    Text("Show choices")
                }
            }
        }
    }
}
