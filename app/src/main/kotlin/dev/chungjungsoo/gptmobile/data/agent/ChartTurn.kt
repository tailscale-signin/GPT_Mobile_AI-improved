package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.context.canonicalCombinedAssistant
import dev.chungjungsoo.gptmobile.data.context.hasCombinedHistory
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.containsLocalOnlyMemory
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline

internal object ChartTurn {
    /** Only the previous visible revision on this chat and profile. Never inspect another candidate's draft. */
    fun localAnswer(users: List<MessageV2>, replies: List<List<MessageV2>>, profile: String): String? {
        val current = users.lastOrNull() ?: return null
        if (!ChartIntelligence.displayRequest(current.content) || current.platformType != null || current.attachments.isNotEmpty()) return null
        val prior = users.getOrNull(users.lastIndex - 1) ?: return null
        if (prior.id <= 0 || current.chatId <= 0 || prior.chatId != current.chatId || prior.platformType != null) return null
        val choices = replies.getOrNull(users.lastIndex - 1) ?: return null
        val assistant = if (choices.hasCombinedHistory()) choices.canonicalCombinedAssistant() else choices.singleOrNull { it.platformType == profile }
        if (assistant == null || assistant.chatId != current.chatId || assistant.linkedMessageId != prior.id) return null
        if (assistant.containsLocalOnlyMemory() || assistant.effectiveTimeline().any { it.privacyProtection?.let { receipt -> !receipt.confirmed || receipt.ranges.isNotEmpty() } == true }) return null
        return ChartIntelligence.display(current.content, assistant.effectiveContent())
    }

    /** Resolve only a newly requested presentation of the selected, delivered Combined final.
     * No contributor reply or saved synthesis snapshot can act as a replacement owner. */
    fun combinedDisplayOwner(current: MessageV2, users: List<MessageV2>, replies: List<List<MessageV2>>, profiles: Set<String>): String? {
        if (!ChartIntelligence.displayRequest(current.content) || users.isEmpty() || users.size != replies.size) return null
        val last = replies.last()
        if (!last.hasCombinedHistory()) return null
        val owner = last.canonicalCombinedAssistant()?.platformType?.takeIf { it in profiles } ?: return null
        return owner.takeIf { localAnswer(users + current, replies, owner) != null }
    }

    /** Use the writer's selected and admitted context. Never rehydrate excluded history. */
    fun ranking(request: String, turns: List<ConversationTurn>): ChartIntelligence.Ranking? {
        val user = turns.lastOrNull()?.takeIf { it.isCurrentTurn }?.userMessage ?: return null
        if (user.attachments.isNotEmpty()) return null
        val prior = turns.getOrNull(turns.lastIndex - 1)?.takeUnless { it.isCurrentTurn } ?: return null
        val answer = prior.assistantMessage ?: return null
        if (answer.platformType == null || answer.chatId != user.chatId || prior.userMessage.chatId != user.chatId) return null
        return ChartIntelligence.ranking(request, prior.userMessage.content, answer.content)
    }

    fun evidence(exchanges: List<AgentToolExchange>): Sequence<String> = sequence {
        for (exchange in exchanges.asReversed()) {
            for (result in exchange.results) {
                if (!result.dispatched || result.isError || result.errorCode != null) continue
                val call = exchange.calls.singleOrNull { it.callId == result.callId } ?: continue
                if (call.name != "read_url" && call.name != "web_search") continue
                when (val body = result.content) {
                    is ToolResultContent.Text -> yield(body.text)
                    is ToolResultContent.Json -> yield(body.value.toString())
                    is ToolResultContent.ResourceLinks -> Unit
                }
            }
        }
    }
}
