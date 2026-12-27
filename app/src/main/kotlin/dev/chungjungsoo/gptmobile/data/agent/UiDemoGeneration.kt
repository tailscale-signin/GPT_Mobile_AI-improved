package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection

/**
 * The outer transport stays assistant text, including on stateless and local routes.
 * Only the selected, admitted history may identify a previous design. No interaction
 * values or new message parts are sent to the provider.
 */
internal object UiDemoGeneration {
    fun requested(request: String, turns: List<ConversationTurn>): Boolean =
        UiDemoIntent.requested(request) || revision(request, turns)

    fun instruction(request: String, capacity: Int, turns: List<ConversationTurn>): String {
        val previous = revision(request, turns)
        if (!previous && !UiDemoIntent.requested(request)) return ""
        if (RequestedFinalOutput.fromRequest(request).kind != "FREE_FORM") return ""
        return UiDemoIntent.instruction(request, capacity, previous)
    }

    private fun revision(request: String, turns: List<ConversationTurn>): Boolean {
        if (!UiDemoIntent.revision(request)) return false
        val user = turns.lastOrNull()?.takeIf { it.isCurrentTurn }?.userMessage ?: return false
        val previous = turns.getOrNull(turns.lastIndex - 1)?.takeUnless { it.isCurrentTurn } ?: return false
        val answer = previous.assistantMessage ?: return false
        if (previous.userMessage.chatId != user.chatId || answer.chatId != user.chatId || answer.platformType == null) return false
        return UiDemoProjection.find(answer.content) != null
    }

    fun combinedRevision(request: String, history: List<MessageV2>, replies: List<List<MessageV2>>, writerUid: String): Boolean {
        if (!UiDemoIntent.revision(request) || history.isEmpty() || history.size != replies.size) return false
        // Reuse the writer's history selection, including revision and delivery filtering.
        val previous = combinedWriterHistory(history.takeLast(1), replies.takeLast(1), writerUid).lastOrNull() ?: return false
        return UiDemoProjection.find(previous) != null
    }
}
