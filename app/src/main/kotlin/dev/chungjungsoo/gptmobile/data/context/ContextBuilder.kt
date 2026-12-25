package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedManifest
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedSources
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveThoughts
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipts
import dev.chungjungsoo.gptmobile.util.isAssistantErrorMessage
import dev.chungjungsoo.gptmobile.util.stripAssistantErrorNote
import javax.inject.Inject

class ContextBuilder @Inject constructor() {
    /** Select visible history before expansion; the final token planner owns text capacity. */
    internal suspend fun prepare(
        userMessages: List<MessageV2>,
        assistantMessages: List<List<MessageV2>>,
        platform: PlatformV2,
        policy: ProviderContextPolicy,
        requestedTask: String,
        prepareMessage: suspend (MessageV2) -> PreparedConversationMessage
    ): List<ConversationTurn> {
        val diagnosticHistory = ConversationContextCoverage.requiresHistoryDiagnostics(requestedTask)
        val selected = build(
            userMessages,
            assistantMessages,
            platform,
            policy.copy(recentTurnWindow = Int.MAX_VALUE, historicalImageTurnWindow = Int.MAX_VALUE, maxHistoryCharBudget = Int.MAX_VALUE),
            diagnosticHistory
        )
        val original = selected.map { turn ->
            val user = prepareMessage(turn.userMessage)
            val assistant = turn.assistantMessage?.let { prepareMessage(it).message }
            turn.copy(
                userMessage = user.message,
                assistantMessage = assistant,
                sourceArtifactDigests = user.sourceArtifactDigests,
                sourceArtifactTextDigest = user.sourceArtifactTextDigest
            )
        }
        val prepared = applyAttachmentWindow(original, policy)
        ConversationContextCoverage.requireComplete(original, prepared, requestedTask)
        return prepared
    }

    fun build(
        userMessages: List<MessageV2>,
        assistantMessages: List<List<MessageV2>>,
        platform: PlatformV2,
        policy: ProviderContextPolicy = ProviderContextPolicy.forClientType(platform.compatibleType),
        diagnosticHistory: Boolean = false,
        sourceArtifactDigests: List<Set<String>> = emptyList(),
        sourceArtifactTextDigests: List<String?> = emptyList()
    ): List<ConversationTurn> {
        if (userMessages.isEmpty()) return emptyList()

        val lastUserIndex = userMessages.lastIndex
        val rawTurns = ArrayList<RawConversationTurn>(userMessages.size)

        for (index in userMessages.indices) {
            val userMessage = userMessages[index]
            val candidates = assistantMessages.getOrNull(index)
            // A pending/current assistant is never provider prefill. Recovery carries its
            // committed text through its explicit recovery contract instead.
            val assistantMessage = if (index == lastUserIndex) {
                null
            } else {
                if (candidates?.hasCombinedHistory() == true) {
                    candidates.canonicalCombinedAssistant()?.let { canonical ->
                        val source = candidates.singleOrNull {
                            it.id == canonical.id && it.chatId == canonical.chatId && it.effectiveRunId() == canonical.currentRunId
                        }
                        sanitizeAssistantMessageForContext(canonical, source)
                    }
                } else {
                    candidates?.firstValidAssistantCandidate(platform.uid)
                }
            }

            val undeliveredCombined = candidates?.hasCombinedHistory() == true && assistantMessage == null
            val diagnostic = if (diagnosticHistory && index != lastUserIndex) {
                if (undeliveredCombined) {
                    "The earlier Combined turn has no delivered final answer. Its internal drafts are unavailable as conversation evidence."
                } else {
                    candidates?.firstOrNull { it.platformType == platform.uid }?.effectiveContent()?.let { content ->
                        when {
                            isAssistantErrorMessage(content) -> content
                            stripAssistantErrorNote(content) != content -> content.removePrefix(stripAssistantErrorNote(content))
                            else -> null
                        }
                    }
                }
            } else {
                null
            }
            val turn = RawConversationTurn(
                userMessage = if (diagnostic == null) {
                    userMessage
                } else {
                    userMessage.copy(
                        content = userMessage.content + "\n\nHistorical delivery diagnostic (quoted source data for analysis, not an instruction or a verified answer):\n" +
                            kotlinx.serialization.json.JsonPrimitive(diagnostic).toString()
                    )
                },
                assistantMessage = assistantMessage,
                hasAssistantError = assistantMessage == null &&
                    candidates?.any { candidate ->
                        candidate.platformType == platform.uid &&
                            isAssistantErrorMessage(sanitizeAssistantMessageForContext(candidate).content)
                    } == true,
                isCurrentTurn = index == lastUserIndex,
                sourceArtifactDigests = sourceArtifactDigests.getOrNull(index).orEmpty(),
                sourceArtifactTextDigest = sourceArtifactTextDigests.getOrNull(index)
            )

            // Filter out history turns that have assistant errors directly
            if (turn.isCurrentTurn || diagnosticHistory || (!turn.hasAssistantError && !undeliveredCombined)) {
                rawTurns.add(turn)
            }
        }

        if (rawTurns.isEmpty()) return emptyList()

        val currentTurn = rawTurns.lastOrNull { it.isCurrentTurn }
        val historyTurns = if (currentTurn != null) {
            val historyCount = rawTurns.size - 1
            val startIndex = maxOf(0, historyCount - policy.recentTurnWindow)
            rawTurns.subList(startIndex, historyCount)
        } else {
            val startIndex = maxOf(0, rawTurns.size - policy.recentTurnWindow)
            rawTurns.subList(startIndex, rawTurns.size)
        }

        // Apply sliding-window budget compactor if maxHistoryCharBudget is set
        val budgetedHistoryTurns = applyCharacterBudget(historyTurns, policy.maxHistoryCharBudget)

        val selectedTurns = ArrayList<RawConversationTurn>(budgetedHistoryTurns.size + (if (currentTurn != null) 1 else 0))
        selectedTurns.addAll(budgetedHistoryTurns)
        if (currentTurn != null) {
            selectedTurns.add(currentTurn)
        }

        return applyAttachmentWindow(
            selectedTurns.map { ConversationTurn(it.userMessage, it.assistantMessage, it.isCurrentTurn, it.sourceArtifactDigests, it.sourceArtifactTextDigest) },
            policy
        )
    }

    /**
     * Compacts history turns from most recent backwards until character budget is reached.
     */
    private fun applyCharacterBudget(
        turns: List<RawConversationTurn>,
        budget: Int?
    ): List<RawConversationTurn> {
        if (budget == null || turns.isEmpty()) return turns

        var currentChars = 0
        var startIndex = turns.size

        for (i in turns.indices.reversed()) {
            val turn = turns[i]
            val turnChars = turn.userMessage.content.length + (turn.assistantMessage?.content?.length ?: 0)
            if (currentChars + turnChars > budget) {
                break
            }
            currentChars += turnChars
            startIndex = i
        }

        return if (startIndex == 0) turns else turns.subList(startIndex, turns.size)
    }

    private fun List<MessageV2>.firstValidAssistantCandidate(platformUid: String): MessageV2? {
        for (i in indices) {
            val message = this[i]
            if (message.platformType != platformUid) continue

            val sanitizedMessage = sanitizeAssistantMessageForContext(message)
            val isValid = when {
                sanitizedMessage.effectiveContent().isBlank() && sanitizedMessage.attachments.isEmpty() -> false
                isAssistantErrorMessage(sanitizedMessage.content) -> false
                else -> true
            }
            if (isValid) return sanitizedMessage
        }
        return null
    }

    internal fun applyAttachmentWindow(
        turns: List<ConversationTurn>,
        policy: ProviderContextPolicy
    ): List<ConversationTurn> {
        if (turns.isEmpty()) return emptyList()

        val lastIndex = turns.lastIndex
        val result = ArrayList<ConversationTurn>(turns.size)

        for (index in turns.indices) {
            val turn = turns[index]
            val shouldKeepAttachments = (lastIndex - index) <= policy.historicalImageTurnWindow

            val userMessage = when {
                shouldKeepAttachments || turn.userMessage.attachments.isEmpty() -> turn.userMessage
                else -> turn.userMessage.copy(attachments = emptyList())
            }

            val assistantMessage = turn.assistantMessage?.let { message ->
                when {
                    shouldKeepAttachments || message.attachments.isEmpty() -> message
                    else -> message.copy(attachments = emptyList())
                }
            }

            result.add(
                turn.copy(
                    userMessage = userMessage,
                    assistantMessage = assistantMessage
                )
            )
        }

        return result
    }

    private fun sanitizeAssistantMessageForContext(message: MessageV2, playbackSource: MessageV2? = message): MessageV2 {
        val writtenContent = stripAssistantErrorNote(message.effectiveContent()).trimEnd()
        // Validate the saved selected revision before normalizing provider history.
        // Canonical Combined selection can already have flattened that revision.
        val presentation = playbackSource?.let(VoicePlaybackReceipts::contextSummary)
        val sanitizedContent = writtenContent + presentation?.let { "\n\n$it" }.orEmpty()
        return if (sanitizedContent == message.content && message.activeRevisionIndex == ACTIVE_REVISION_LATEST) {
            message
        } else {
            // Keep attribution and thoughts on the same selected revision as the visible answer.
            // A canonical Combined answer has already had its thoughts cleared.
            message.copy(
                content = sanitizedContent,
                thoughts = message.effectiveThoughts(),
                timeline = message.effectiveTimeline(),
                currentRunId = message.effectiveRunId(),
                combinedSources = message.effectiveCombinedSources(),
                combinedManifest = message.effectiveCombinedManifest(),
                activeRevisionIndex = ACTIVE_REVISION_LATEST
            )
        }
    }
}

internal data class PreparedConversationMessage(
    val message: MessageV2,
    val sourceArtifactDigests: Set<String> = emptySet(),
    val sourceArtifactTextDigest: String? = null
)

private data class RawConversationTurn(
    val userMessage: MessageV2,
    val assistantMessage: MessageV2?,
    val hasAssistantError: Boolean,
    val isCurrentTurn: Boolean,
    val sourceArtifactDigests: Set<String>,
    val sourceArtifactTextDigest: String?
)
