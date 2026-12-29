package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType

/** Exists only in the active conversation. Drafts and permissions are rechecked on selection. */
internal class PromptDelivery(
    val chatId: Int,
    val voice: Boolean,
    val followUpRunId: String?,
    val restriction: Restriction?,
    val draft: String,
    val stillCurrent: () -> Boolean
) : ComposerPrompt {
    enum class Restriction { PRIVATE, ATTACHMENTS, DISABLED, SEPARATE_TURN }
    val canQueue get() = restriction != Restriction.PRIVATE
    val canFollowUp get() = restriction == null && !followUpRunId.isNullOrBlank()
}

/** A live answer keeps the profile, model and effort it accepted. Room rechecks ownership at transfer. */
internal fun liveFollowUpTarget(
    room: ChatRoomV2,
    voice: Boolean,
    profile: PlatformV2,
    effort: IntelligenceEffort?,
    activeRuns: Collection<ActiveAgentRun>,
    savedRuns: Map<String, AgentRun>
): String? {
    if (room.id <= 0 || room.privacyModeEnabled || room.privacyModeLocked || room.conversationMode != ConversationMode.STANDARD || voice) return null
    if (!profile.enabled || profile.batchMode || profile.compatibleType == ClientType.LITERT_LM || profile.compatibleType == ClientType.FREE) return null
    val active = activeRuns.singleOrNull { it.chatId == room.id } ?: return null
    if (active.runId.isBlank() || active.profileUid != profile.uid || active.combinedStage != null || active.acceptedIntelligenceEffort != effort) return null
    // Room can finish a turn before the coordinator removes its live progress entry.
    val saved = savedRuns[active.runId] ?: return active.runId
    if (saved.status != AgentRunStatus.RUNNING && saved.status != AgentRunStatus.QUEUED) return null
    if (saved.gatewayJobId != null || saved.chatId != room.id || saved.profileUid != profile.uid) return null
    if (active.assistantMessageId != null && active.assistantMessageId != saved.assistantMessageId) return null
    if (saved.providerSnapshot != profile.compatibleType.name || saved.modelSnapshot != profile.model) return null
    return active.runId
}
