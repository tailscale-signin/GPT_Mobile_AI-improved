package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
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
    val voice: Boolean = false,
    val beforeResearchReview: Boolean = false,
    val stillCurrent: () -> Boolean
) : ComposerPrompt {
    // Owned only by this draft. A private response is never serialized into the activity state.
    val input = ClarificationInput()
}

internal class ReplyQuestion(
    val user: MessageV2,
    val answer: MessageV2,
    val prompt: ChatClarification,
    private val expanded: MutableState<Boolean>,
    val input: ClarificationInput = ClarificationInput(),
    val voice: Boolean = false
) : ComposerPrompt {
    var open by expanded
}

internal fun ChatClarification.selectedOptions(indices: List<Int>): List<ClarificationOption>? {
    if (indices.size !in allowedCounts || indices.size > options.size) return null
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

/** Keep the user’s research topic in scope. Only the selected labels and typed details are added. */
internal fun ReplyQuestion.researchBrief(indices: List<Int>, custom: String): String? {
    val selection = prompt.choiceText(indices, custom) ?: return null
    val topic = user.content.trim()
    return if (topic.isEmpty()) selection else "$topic\n\n${ClarificationAnswer.RESEARCH}: $selection"
}

internal fun ChatRoomV2.ephemeralQuestions(): Boolean = isTemporary || privacyModeLocked || privacyModeEnabled

/** Re-evaluate the route at display and at dispatch. Only the synthesis can address the whole team. */
internal fun ChatRoomV2.acceptsClarification(
    answer: MessageV2?,
    active: Collection<String>,
    disabled: Set<String>,
    next: String?
): Boolean {
    val profile = answer?.platformType ?: return false
    if (answer.chatId != id || active.none { it !in disabled }) return false
    if (conversationMode == ConversationMode.COMBINED) return answer.isCombinedSynthesis()
    return !answer.isCombinedSynthesis() && profile in active && profile !in disabled && (next == null || next == profile)
}

internal fun clarificationSource(
    user: MessageV2?,
    replies: List<MessageV2>,
    tab: Int,
    combined: Boolean,
    runs: Map<String, AgentRun>,
    forPrediction: Boolean = false
): MessageV2? {
    user ?: return null
    val answer = (if (combined) replies.singleOrNull { it.isCombinedSynthesis() } else replies.getOrNull(tab)) ?: return null
    if (user.platformType != null ||
        user.id <= 0 ||
        user.timeline.any { it.voiceResponsePolicy?.translationOnly == true } ||
        answer.id <= 0 ||
        answer.chatId != user.chatId ||
        answer.platformType == null ||
        answer.hasHistoricalRevisionSelected() ||
        !forPrediction &&
        (answer.content.length !in 10..4300 || answer.combinedManifest != null) ||
        forPrediction &&
        answer.combinedManifest == null &&
        answer.content.isBlank() ||
        answer.attachments.isNotEmpty() ||
        answer.timeline.any {
            it.runError != null ||
                it.profileFailure != null ||
                it.taskVerificationFailure != null ||
                it.privacyProtection != null ||
                it.voiceResponsePolicy?.translationOnly == true
        } ||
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

/** Use only visible, complete answer text. Combined recovery excerpts must never supply choices. */
internal fun actionableClarification(text: String, combined: Boolean = false): ChatClarification? {
    val visible = if (combined) combinedVisibleAnswer(text, debugMode = false) else text
    return parseChatClarification(ConversationSubject.withoutMetadata(visible))?.takeIf { prompt ->
        prompt.hasVisibleChoices() && prompt.options.all { ChatResponseActionParser.answerRequest(it.label) == it.label }
    }
}

// Only the latest question per profile on this user turn may retain an unsent edit.
internal data class QuestionOwner(val id: Int, val run: String?, val fence: Long, val text: String)
internal class QuestionEdit(val owner: QuestionOwner, val expanded: MutableState<Boolean>, val input: ClarificationInput)

// Held above the Voice surface switch so an edit can follow its question into the transcript.
// Deliberately memory-only, including for temporary and private conversations.
internal class ReplyQuestionEdits {
    internal val byProfile = mutableMapOf<String, QuestionEdit>()
}

@Composable
internal fun rememberReplyQuestionEdits(user: MessageV2?, voice: Boolean, ephemeral: Boolean): ReplyQuestionEdits =
    remember(user?.chatId, user?.id, user?.content, voice, ephemeral) { ReplyQuestionEdits() }

@Composable
internal fun rememberReplyQuestion(
    user: MessageV2?,
    answer: MessageV2?,
    visible: Boolean,
    voice: Boolean = false,
    ephemeral: Boolean = false,
    edits: ReplyQuestionEdits = rememberReplyQuestionEdits(user, voice, ephemeral)
): ReplyQuestion? {
    user ?: return null
    val profile = answer?.platformType ?: return null
    val owner = QuestionOwner(answer.id, answer.currentRunId, answer.ownershipFence, answer.content)
    return key(user.chatId, user.id, user.content, profile, owner, voice, ephemeral) {
        val previous = remember(edits) { edits.byProfile[profile]?.takeIf { it.owner == owner } }
        var parsed by remember(answer.content) { mutableStateOf<ChatClarification?>(null) }
        LaunchedEffect(answer.content) {
            parsed = withContext(Dispatchers.Default) {
                actionableClarification(answer.content, answer.isCombinedSynthesis())
            }
        }
        val expanded = if (ephemeral) {
            remember { previous?.expanded ?: mutableStateOf(true) }
        } else {
            rememberSaveable { previous?.expanded ?: mutableStateOf(true) }
        }
        val input = if (ephemeral) {
            remember { previous?.input ?: ClarificationInput() }
        } else {
            rememberClarificationInput(owner, previous?.input)
        }
        val edit = remember(expanded, input) { QuestionEdit(owner, expanded, input) }
        SideEffect { edits.byProfile[profile] = edit }
        val offer = remember(user, answer, parsed) { parsed?.let { ReplyQuestion(user, answer, it, expanded, input, voice) } }
        offer.takeIf { visible }
    }
}
