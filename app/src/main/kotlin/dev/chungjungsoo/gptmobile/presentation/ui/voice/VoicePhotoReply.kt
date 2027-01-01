package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.privacy.effectivePrivacyProtectedValues
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.presentation.ui.chat.answerPhotos
import dev.chungjungsoo.gptmobile.presentation.ui.chat.displayPhotoGroups

/** A previous utterance may still be visible while another capture or revision takes ownership. */
internal fun voicePhotoGroups(
    identity: VoiceMessageIdentity,
    chatId: Int,
    profile: String,
    fence: Long?,
    reply: String,
    messages: List<List<MessageV2>>,
    run: AgentRun?,
    stoppedRuns: Set<String>
): List<PhotoGroup> {
    if (run == null || reply.isBlank() || run.profileUid != profile) return emptyList()
    val message = messages.asSequence().flatten().firstOrNull { it.id == identity.messageId } ?: return emptyList()
    if (message.platformType != profile || message.linkedMessageId != run.userMessageId || message.hasHistoricalRevisionSelected()) return emptyList()
    if (!ownsVoiceReply(identity, fence, chatId, message, run, stoppedRuns)) return emptyList()
    val groups = message.timeline.displayPhotoGroups().ifEmpty { message.timeline.answerPhotos().map { it.group } }
    if (groups.isEmpty() || message.effectivePrivacyProtectedValues().isNotEmpty()) return emptyList()
    return groups.takeIf { ConversationSubject.withoutMetadata(message.content) == reply }.orEmpty()
}

@Composable
internal fun rememberVoicePhotoGroups(observations: VoiceChatSessionObservations, saved: VoiceChatSessionSavedState, reply: String): List<PhotoGroup> {
    val room = observations.room.value
    if (room.privacyModeEnabled || room.privacyModeLocked || reply.isBlank()) return emptyList()
    val identity = VoiceMessageIdentity(saved.retainedMessageId.intValue, saved.retainedRunId.value, saved.retainedRevision.intValue)
    val fence = saved.retainedFence.value ?: return emptyList()
    val profile = observations.activeProfiles.value.singleOrNull() ?: return emptyList()
    val messages = observations.messages.value.assistantMessages
    val run = observations.runs.value[identity.runId]
    val stopped = observations.stoppedRuns.value
    return remember(room.id, identity, fence, profile, messages, run, stopped, reply) {
        voicePhotoGroups(identity, room.id, profile, fence, reply, messages, run, stopped)
    }
}
