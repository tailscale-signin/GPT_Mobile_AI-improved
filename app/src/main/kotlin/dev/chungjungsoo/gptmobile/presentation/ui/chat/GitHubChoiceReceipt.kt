package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision
import dev.chungjungsoo.gptmobile.data.preview.PreviewPrivacy

@Composable
internal fun QuestionPreviewLine(text: String, answered: Boolean, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    if (text.isBlank()) return
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.4f
    val ink = LocalReplyTint.current?.let { colors.questionColors(it).onSurface }
    val tint = ink ?: when {
        answered -> if (dark) Color(0xFF64E39D) else Color(0xFF08783A)
        else -> if (dark) Color(0xFFFFD64D) else Color(0xFF8A6300)
    }
    val state = if (answered) "Answered" else "Awaiting answer"
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = if (answered) "Review answer" else "Open question", onClick = onOpen)
            .semantics { stateDescription = state },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = tint)
        Text(
            PreviewPrivacy.text(text, emptyList(), LocalPrivateChat.current) ?: state,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = ink ?: colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** The saved panel has no path back to the execution or permission handlers. */
@Composable
internal fun GitHubChoiceReceipt(decision: GitHubChatDecision, modifier: Modifier = Modifier, onPending: (String) -> Unit = {}) {
    var showDetails by rememberSaveable(decision.id, decision.expectedHeadSha, decision.conversationIdentity) { mutableStateOf(false) }
    val saved = decision.answer
    val text = when {
        saved == null -> decision.question
        decision.cancelled -> "Task stopped"
        else -> "Choice: $saved"
    }
    QuestionPreviewLine(text, saved != null, modifier.testTag("github_choice_receipt_${decision.id}")) {
        if (saved == null) onPending(decision.id) else showDetails = true
    }
    if (saved != null && showDetails) {
        Dialog(onDismissRequest = { showDetails = false }) {
            Box(Modifier.testTag("github_choice_details_${decision.id}")) {
                GitHubDecisionCard(
                    decision,
                    waiting = false,
                    onAnswer = { _, _ -> },
                    onResume = {},
                    onStop = {},
                    reviewClose = { showDetails = false }
                )
            }
        }
    }
}

@Composable
internal fun RunQuestionPreview(question: RunQuestion, onPending: (String) -> Unit) {
    var review by rememberSaveable(question.runId, question.key) { mutableStateOf(false) }
    val answer = question.answer
    QuestionPreviewLine(
        answer?.let { "Choice: $it" } ?: question.question,
        answer != null,
        Modifier.testTag("run_question_${question.key}")
    ) {
        if (answer == null) onPending(question.key) else review = true
    }
    if (review && answer != null) {
        ChatInteractionSurface(
            inline = false,
            onDismissRequest = { review = false },
            title = { Text("Choice saved") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(question.question)
                    (question.options + answer).distinct().forEach { option ->
                        Text(option, color = if (option == answer) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("Your answer · $answer", fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { review = false }) { Text("Close") } },
            dismissButton = {}
        )
    }
}

@Composable
internal fun FocusableQuestion(id: String, request: Pair<String, Int>?, content: @Composable () -> Unit) {
    val focus = androidx.compose.runtime.remember(id) { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    androidx.compose.runtime.LaunchedEffect(request) {
        if (request?.first == id) focus.bringIntoView()
    }
    Box(Modifier.bringIntoViewRequester(focus)) { GitHubPendingPrompt(content) }
}
