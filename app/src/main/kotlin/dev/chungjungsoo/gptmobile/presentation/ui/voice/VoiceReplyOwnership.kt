package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity

/** Automatic speech belongs to a saved generation. A delayed engine or Room callback
 * must recheck the current owner without consuming a newer or explicitly stopped reply.
 */
internal fun ownsVoiceReply(
    identity: VoiceMessageIdentity,
    expectedFence: Long?,
    chatId: Int,
    message: MessageV2?,
    run: AgentRun?,
    stoppedRuns: Set<String>
): Boolean = chatId > 0 &&
    identity.revision == -1 &&
    identity.runId !in stoppedRuns &&
    expectedFence != null &&
    message != null &&
    run != null &&
    message.id == identity.messageId &&
    message.currentRunId == identity.runId &&
    message.chatId == chatId &&
    message.ownershipFence == expectedFence &&
    run.runId == identity.runId &&
    run.chatId == chatId &&
    run.assistantMessageId == message.id &&
    run.ownershipFence == expectedFence
