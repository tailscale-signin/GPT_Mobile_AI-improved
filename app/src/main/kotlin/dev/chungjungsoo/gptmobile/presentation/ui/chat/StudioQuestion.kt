package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioChatDraft
import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioPanel
import dev.chungjungsoo.gptmobile.studio.StudioBrief
import dev.chungjungsoo.gptmobile.studio.StudioConversation

/** No provider access, tool permission, approval, photo or model output is stored in this continuation. */
internal data class StudioQuestion(
    val brief: StudioBrief,
    val original: String,
    val previousTurn: Int,
    val room: Int,
    val created: Long,
    val illustration: StudioChatDraft? = null
) {
    val waiting: Boolean get() = illustration != null

    /** Empty drafts acquire their database ID once. Never treat zero as a wildcard across chats. */
    fun forRoom(id: Int, at: Long): StudioQuestion? = when {
        created != at -> null
        room == id -> this
        room == 0 && id > 0 -> copy(room = id)
        else -> null
    }

    fun answered(turn: Int, text: String, answer: String): Boolean =
        waiting && turn > 0 && turn != previousTurn && text.trim() == brief.answerRequest() && answer.isNotBlank()
}

@Composable
internal fun StudioQuestionReview(
    plan: StudioQuestion,
    answer: String?,
    privateMode: Boolean,
    canAsk: Boolean,
    hasFiles: Boolean,
    onDismiss: () -> Unit,
    onAsk: (String, Boolean) -> Unit,
    onImage: (String, String) -> Unit
) {
    val brief = plan.brief
    if (plan.waiting && answer == null) return
    StudioPanel(if (brief.ambiguous && answer == null) "Which image?" else "Answer and image", onDismiss, privateMode) {
        Text(brief.question, style = MaterialTheme.typography.titleMedium)
        if (answer != null) {
            Text("The answer stays in this chat. Check the wording before adding it as a local caption.", Modifier.padding(vertical = 12.dp))
        } else {
            Text(
                if (hasFiles) {
                    "Keep the references for image review. Remove them to check the question separately."
                } else {
                    "Answer the question first, then review an illustration. You approve the renderer and any cost separately."
                },
                Modifier.padding(vertical = 12.dp)
            )
            if (!hasFiles) {
                Button(
                    onClick = { onAsk(brief.answerRequest(), true) },
                    enabled = canAsk,
                    modifier = Modifier.fillMaxWidth().testTag("studio.checkQuestion")
                ) { Text("Answer first") }
                if (brief.ambiguous) {
                    TextButton(
                        onClick = { onAsk(brief.question + "\nFind an existing, sourced photograph. Include its source link.", false) },
                        enabled = canAsk,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Find an existing photo") }
                }
            }
        }
        var caption by remember(plan, answer) {
            mutableStateOf(answer?.takeIf { it.contains("https://", true) }?.let(StudioConversation::caption).orEmpty())
        }
        if (answer != null) {
            OutlinedTextField(
                caption,
                { caption = it.take(240) },
                Modifier.fillMaxWidth().testTag("studio.posterCaption"),
                label = { Text("Optional caption · added on device") },
                maxLines = 5
            )
        }
        TextButton(
            onClick = { onImage(brief.prompt(), caption) },
            modifier = Modifier.fillMaxWidth().testTag("studio.reviewIllustration")
        ) { Text(if (answer == null) "Review illustration only" else "Review illustration") }
    }
}
