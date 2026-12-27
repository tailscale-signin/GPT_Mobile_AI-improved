package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.containsLocalOnlyMemory
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent

/** Privacy survives projection even though private helpers never inherit transport artifacts. */
internal data class IntelligenceHelperSource(
    val turns: List<ConversationTurn>,
    val historyLocalOnly: Boolean
)

internal object IntelligenceHelperMessages {
    /** Only replace current messages from the explicitly prepared parallel view.
     * History selection belongs to the admitted writer; source text is never parsed for markers. */
    fun conversation(selected: List<ConversationTurn>, prepared: List<ConversationTurn>?): List<ConversationTurn> {
        val inputs = prepared.orEmpty().filter { it.isCurrentTurn }.groupBy { it.userMessage.chatId to it.userMessage.id }
        return selected.map { turn ->
            val input = inputs[turn.userMessage.chatId to turn.userMessage.id]?.singleOrNull()
            if (turn.isCurrentTurn && input != null) turn.copy(userMessage = input.userMessage) else turn
        }
    }

    /** Reviews and corrections already own their selected evidence in the role packet. */
    fun forRole(turns: List<ConversationTurn>, role: String, task: String, context: String, evidenceCharacterLimit: Int): IntelligenceHelperSource {
        require(role in IntelligenceWorkflowSession.ROLES)
        if (role == IntelligenceWorkflowSession.PLAN_ROLE) {
            val selected = IntelligenceResearchPacket.reviewContext(task, context, "", evidenceCharacterLimit.coerceAtLeast(0), focused = false)
            return capture(turns, selected.takeIf { it.isNotBlank() }, selected.length < context.length)
        }
        // The packet owns the only draft. Group user history with the current input so
        // models requiring alternating roles never receive consecutive user messages.
        // Privacy still covers every original answer and all its revisions.
        if (turns.isEmpty()) return IntelligenceHelperSource(emptyList(), false)
        val index = turns.indexOfLast { it.isCurrentTurn }.takeIf { it >= 0 } ?: turns.lastIndex
        val current = turns[index]
        val prior = turns.filterIndexed { position, _ -> position != index }.map { it.userMessage.effectiveContent() }
        val user = message(current.userMessage, "user", priorUserMessages = prior)
        return IntelligenceHelperSource(listOf(ConversationTurn(user, null, current.isCurrentTurn)), localOnly(turns))
    }

    private fun localOnly(turns: List<ConversationTurn>) = turns.any {
        it.userMessage.containsLocalOnlyMemory() || it.assistantMessage?.containsLocalOnlyMemory() == true
    }

    fun capture(turns: List<ConversationTurn>, evidence: String? = null, evidenceTruncated: Boolean = false): IntelligenceHelperSource {
        val evidenceTurn = turns.indexOfLast { it.isCurrentTurn }
        return IntelligenceHelperSource(
            turns = turns.mapIndexed { index, turn ->
                ConversationTurn(
                    userMessage = message(turn.userMessage, "user", evidence.takeIf { index == evidenceTurn }, evidenceTruncated),
                    assistantMessage = turn.assistantMessage?.let { message(it, "assistant") },
                    isCurrentTurn = turn.isCurrentTurn
                )
            },
            historyLocalOnly = localOnly(turns)
        )
    }

    // A copy(content = ...) can revive the original active revision and retain
    // attachments, tool results, reasoning, or source metadata in provider serializers.
    private fun message(original: MessageV2, role: String, evidence: String? = null, evidenceTruncated: Boolean = false, priorUserMessages: List<String> = emptyList()) = MessageV2(
        id = original.id,
        chatId = original.chatId,
        content = IntelligenceHelperPrompt.sourceMessage(role, original.effectiveContent(), evidence, evidenceTruncated, priorUserMessages),
        platformType = original.platformType,
        createdAt = original.createdAt
    )
}
