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
import dev.chungjungsoo.gptmobile.data.model.ClarificationAnswer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface ComposerPrompt

internal class DraftQuestion(
    val chatId: Int,
    val draft: String,
    val preference: DraftClarification,
    val stillCurrent: () -> Boolean
) : ComposerPrompt

internal class ReplyQuestion(
    val user: MessageV2,
    val answer: MessageV2,
    val prompt: ChatClarification,
    private val expanded: MutableState<Boolean>,
    val input: ClarificationInput = ClarificationInput()
) : ComposerPrompt {
    var open by expanded
}

internal fun ChatClarification.selectedOptions(indices: List<Int>): List<ClarificationOption>? {
    if (indices.isEmpty() || indices.size > options.size || !multiple && indices.size != 1) return null
    if (indices.distinct().size != indices.size || indices.any { it !in options.indices }) return null
    return indices.sorted().map(options::get)
}

internal fun ChatClarification.choiceText(indices: List<Int>, custom: String): String? {
    if (custom.length > MAX_CLARIFICATION_DETAIL) return null
    val detail = custom.trim()
    if (indices.isEmpty()) return detail.ifEmpty { null }
    val chosen = selectedOptions(indices) ?: return null
    if (chosen.any { ChatResponseActionParser.answerRequest(it.label) != it.label }) return null
    val labels = chosen.joinToString(", ") { it.label }
    return if (detail.isEmpty()) labels else "$labels\n$detail"
}

internal fun ChatClarification.answerText(indices: List<Int>, custom: String = ""): String? {
    val selection = choiceText(indices, custom) ?: return null
    // Keep the previous request in scope, even for a short label such as "Android only".
    val lead = if (indices.isEmpty()) ClarificationAnswer.CUSTOM else ClarificationAnswer.CHOICE
    return lead + selection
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
        user.id <= 0 ||
        answer.id <= 0 ||
        answer.chatId != user.chatId ||
        answer.platformType == null ||
        answer.hasHistoricalRevisionSelected() ||
        answer.content.length !in 10..4300 ||
        answer.attachments.isNotEmpty() ||
        answer.combinedManifest != null ||
        answer.timeline.any { it.runError != null || it.profileFailure != null || it.taskVerificationFailure != null || it.privacyProtection != null } ||
        answer.linkedMessageId != user.id &&
        (answer.linkedMessageId != 0 || answer.currentRunId == null)
    ) {
        return null
    }
    val runId = answer.currentRunId
    if (runId != null) {
        val run = runs[runId] ?: return null
        if (run.runId != runId || run.ownershipFence != answer.ownershipFence || run.terminalError != null) return null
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
        val input = rememberClarificationInput(answer.content)
        val offer = remember(user, answer, parsed) { parsed?.let { ReplyQuestion(user, answer, it, expanded, input) } }
        offer.takeIf { visible }
    }
}
