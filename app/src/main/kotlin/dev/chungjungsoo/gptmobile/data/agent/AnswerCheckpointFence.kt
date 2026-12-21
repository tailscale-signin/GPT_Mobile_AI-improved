package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2

/** Allow a terminal publication to overtake a streaming checkpoint from the same owner. */
internal object AnswerCheckpointFence {
    fun compatibleProgress(expected: MessageV2, current: MessageV2, terminal: MessageV2): Boolean {
        if (
            expected.currentRunId == null ||
            current.currentRunId != expected.currentRunId ||
            terminal.currentRunId != expected.currentRunId ||
            current.ownershipFence != expected.ownershipFence ||
            terminal.ownershipFence != expected.ownershipFence ||
            terminal.id != expected.id ||
            terminal.chatId != expected.chatId
        ) {
            return false
        }
        // Externalized documents and changes to other message metadata retain the strict fence.
        if (expected.combinedManifest != null || current.combinedManifest != null || terminal.combinedManifest != null) return false
        if (current.copy(content = expected.content, timeline = expected.timeline) != expected) return false
        if (!current.content.startsWith(expected.content) || !terminal.content.startsWith(current.content)) return false
        return current.timeline.filter { it.type != AssistantTimelineItemType.TEXT }.all { it in terminal.timeline }
    }
}
