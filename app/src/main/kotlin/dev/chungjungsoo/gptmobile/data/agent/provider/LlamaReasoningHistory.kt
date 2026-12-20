package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.context.hasCombinedHistory
import dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.containsLocalOnlyMemory
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedManifest
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedSources
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveThoughts
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.database.entity.uniformResponseSource
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyAuthority
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import dev.chungjungsoo.gptmobile.data.repository.sendableAssistantContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Request-local references only. Never serialize, log or infer ownership from the profile label. */
class LlamaReasoningHistory private constructor(
    private val chatId: Int,
    private val model: String,
    private val answers: Map<String, Prior>
) {
    private class Prior(val question: String, val thoughts: String)

    /** Only enrich existing, uniquely matched historical pairs before final token measurement. */
    internal fun applyTo(root: JsonObject): JsonObject {
        if (!publicChat(chatId) || root["model"] != JsonPrimitive(model)) return root
        val options = root["chat_template_kwargs"] as? JsonObject ?: return root
        if (options["preserve_reasoning"] != JsonPrimitive(true)) return root
        val messages = root["messages"] as? JsonArray ?: return root
        val lastUser = messages.indexOfLast { (it as? JsonObject)?.get("role") == JsonPrimitive("user") }
        val candidates = mutableMapOf<String, Int>()
        messages.forEachIndexed { index, row ->
            val assistant = row as? JsonObject ?: return@forEachIndexed
            if (assistant["role"] != JsonPrimitive("assistant")) return@forEachIndexed
            val answer = text(assistant) ?: return@forEachIndexed
            if (answer in answers) candidates[answer] = if (answer in candidates) -1 else index
        }
        val result = messages.toMutableList()
        for ((answer, index) in candidates) {
            if (index <= 0 || index >= lastUser) continue
            val assistant = messages[index] as JsonObject
            if (assistant.keys.any { it !in setOf("role", "content") && assistant[it] != kotlinx.serialization.json.JsonNull }) continue
            val previous = messages[index - 1] as? JsonObject ?: continue
            val prior = answers.getValue(answer)
            if (previous["role"] != JsonPrimitive("user") || text(previous) != prior.question) continue
            result[index] = JsonObject(assistant + ("reasoning_content" to JsonPrimitive(prior.thoughts)))
        }
        return if (messages == result) root else JsonObject(root + ("messages" to JsonArray(result)))
    }

    internal companion object {
        fun capture(turns: List<ConversationTurn>, platform: PlatformV2, constraints: RequestConstraints): LlamaReasoningHistory? {
            val chatId = constraints.publicSavedChatId ?: return null
            if (platform.compatibleType != ClientType.LLAMA ||
                platform.uid.isBlank() ||
                platform.model.isBlank() ||
                constraints.profileReasoningPreference?.llama?.preserve != true ||
                !constraints.reasoningEnabled(platform.reasoning) ||
                constraints.requestRole !in setOf(null, "primary") ||
                constraints.sourceTranslation ||
                constraints.combined != null ||
                constraints.gatewayExclusiveLevel != null ||
                constraints.requireGatewayConversation ||
                constraints.restoredGatewayJob != null ||
                constraints.gatewayNewStageAfterTerminal ||
                constraints.continuationPrefixDigest != null ||
                constraints.freshResponse ||
                !publicChat(chatId) ||
                turns.any { it.userMessage.chatId != chatId }
            ) {
                return null
            }
            val seen = mutableSetOf<String>()
            val answers = mutableMapOf<String, Prior>()
            for (turn in turns) {
                val assistant = turn.assistantMessage ?: continue
                val answer = assistant.sendableAssistantContent()
                if (!seen.add(answer)) {
                    answers.remove(answer)
                    continue
                }
                val user = turn.userMessage
                if (turn.isCurrentTurn ||
                    answer.isBlank() ||
                    user.platformType != null ||
                    user.content.isBlank() ||
                    user.id <= 0 ||
                    assistant.id <= 0 ||
                    assistant.linkedMessageId != user.id ||
                    assistant.chatId != chatId ||
                    user.attachments.isNotEmpty() ||
                    assistant.attachments.isNotEmpty() ||
                    user.containsLocalOnlyMemory() ||
                    assistant.containsLocalOnlyMemory()
                ) {
                    continue
                }
                val thoughts = assistant.attributedThoughts(platform) ?: continue
                answers[answer] = Prior(user.content, thoughts)
            }
            return if (answers.isEmpty()) null else LlamaReasoningHistory(chatId, platform.model, answers)
        }

        private fun publicChat(chatId: Int): Boolean {
            val privacy = ConversationPrivacyContext.currentOrNull() ?: return false
            return chatId > 0 &&
                privacy.chatId == chatId &&
                !privacy.enabled &&
                privacy.authority == ConversationPrivacyAuthority.VERIFIED_UNPROTECTED
        }

        private fun MessageV2.attributedThoughts(platform: PlatformV2): String? {
            if (platformType != platform.uid ||
                activeRevisionIndex != ACTIVE_REVISION_LATEST &&
                activeRevisionIndex !in revisions.indices ||
                listOf(this).hasCombinedHistory() ||
                effectiveCombinedManifest() != null ||
                effectiveCombinedSources().isNotEmpty()
            ) {
                return null
            }
            val timeline = effectiveTimeline()
            val source = timeline.uniformResponseSource() ?: return null
            if (source.profileUid != platform.uid || source.modelId != platform.model) return null
            if (timeline.any {
                    it.responseSource?.let { other -> other != source } == true ||
                        it.generation?.responseSource?.let { other -> other != source } == true ||
                        it.delegationInvocationId != null ||
                        it.privacyProtection != null ||
                        it.personalData.isNotEmpty() ||
                        it.combinedQuality != null ||
                        it.writerIdentity != null ||
                        it.runError != null ||
                        it.profileFailure != null
                }
            ) {
                return null
            }
            val thoughts = effectiveThoughts().takeIf { it.isNotBlank() } ?: return null
            fun fullText(type: AssistantTimelineItemType) = timeline.filter { it.type == type }.joinToString("") { it.content }
            if (fullText(AssistantTimelineItemType.TEXT).trimEnd() != effectiveContent().trimEnd() ||
                fullText(AssistantTimelineItemType.THINKING) != thoughts
            ) {
                return null
            }
            return thoughts
        }

        private fun text(message: JsonObject): String? {
            val content = message["content"]
            if (content is JsonPrimitive && content.isString) return content.content
            val part = (content as? JsonArray)?.singleOrNull() as? JsonObject ?: return null
            if (part["type"] != JsonPrimitive("text")) return null
            return (part["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }
    }
}
