package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface ComposerPrompt

internal class DesignPrompt(
    val chatId: Int,
    val draft: String,
    val prompt: ChatClarification,
    val stillCurrent: () -> Boolean
) : ComposerPrompt

internal class ReplyQuestion(
    val user: MessageV2,
    val answer: MessageV2,
    val prompt: ChatClarification,
    private val expanded: MutableState<Boolean>
) : ComposerPrompt {
    var open by expanded
}

internal fun ChatClarification.selectedOptions(indices: List<Int>): List<ClarificationOption>? {
    if (indices.isEmpty() || indices.size > options.size || !multiple && indices.size != 1) return null
    if (indices.distinct().size != indices.size || indices.any { it !in options.indices }) return null
    return indices.sorted().map(options::get)
}

internal fun ChatClarification.answerText(indices: List<Int>): String? {
    val chosen = selectedOptions(indices) ?: return null
    if (chosen.any { ChatResponseActionParser.answerRequest(it.label) != it.label }) return null
    // Keep the previous request in scope, even for a short label such as "Android only".
    return chosen.joinToString(", ", prefix = "For the previous question, I choose ") { it.label }
}

internal fun clarificationSource(
    user: MessageV2?,
    replies: List<MessageV2>,
    tab: Int,
    combined: Boolean,
    runs: Map<String, AgentRun>
): MessageV2? {
    user ?: return null
    val answer = (if (combined) replies.singleOrNull { it.isCombinedSynthesis() } else replies.getOrNull(tab)) ?: return null
    if (user.platformType != null ||
        answer.chatId != user.chatId ||
        answer.platformType == null ||
        answer.hasHistoricalRevisionSelected() ||
        answer.content.length !in 10..4300 ||
        answer.attachments.isNotEmpty() ||
        answer.combinedManifest != null ||
        answer.linkedMessageId != 0 &&
        answer.linkedMessageId != user.id
    ) {
        return null
    }
    val runId = answer.currentRunId
    if (runId != null) {
        val run = runs[runId] ?: return null
        if (!combined && run.profileUid != answer.platformType) return null
        if (run.chatId != user.chatId || run.userMessageId != user.id || run.assistantMessageId != answer.id || run.status != AgentRunStatus.COMPLETED) return null
    }
    return answer
}

@Composable
internal fun rememberReplyQuestion(user: MessageV2?, answer: MessageV2?, visible: Boolean): ReplyQuestion? {
    if (answer == null || user == null) return null
    return key(user.chatId, user.id, answer.id, answer.currentRunId, answer.platformType, answer.content.hashCode()) {
        var parsed by remember(answer.content) { mutableStateOf<ChatClarification?>(null) }
        LaunchedEffect(answer.content) {
            parsed = withContext(Dispatchers.Default) {
                parseChatClarification(ConversationSubject.withoutMetadata(answer.content))?.takeIf { prompt ->
                    prompt.options.all { ChatResponseActionParser.answerRequest(it.label) == it.label }
                }
            }
        }
        val expanded = rememberSaveable { mutableStateOf(true) }
        val offer = remember(user, answer, parsed) { parsed?.let { ReplyQuestion(user, answer, it, expanded) } }
        offer.takeIf { visible }
    }
}
