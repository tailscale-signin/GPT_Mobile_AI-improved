package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionSettings
import dev.chungjungsoo.gptmobile.data.workspace.ReplyWording
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun ReplyPredictionPanel(
    model: AssistPersonalizationViewModel,
    snapshot: FactVaultSnapshot,
    settings: ReplyPredictionSettings,
    available: Boolean
) {
    AssistToggle(
        "Predict my next reply",
        "Show one faint reply after a complete answer. Space fills the message field. Send stays separate.",
        settings.enabled,
        !model.busy && (available || settings.enabled),
        model::setPrediction
    )
    AssistToggle(
        "Learn my wording",
        "Use your sent follow-ups on this device. Pause to hide suggestions and stop learning.",
        settings.learning,
        !model.busy && (available && settings.enabled || settings.learning),
        model::setWordingLearning
    )
    if (!available) {
        AssistNote("Allow Virtual Assistant in Memory. Turn on recall, learning, preferences, recurring topics and Learn from my questions.")
        AssistMemoryLink()
    }
    AssistGroup("How it learns") {
        Text(
            "Nexus looks for repeated wording in similar conversations. Start typing to dismiss a suggestion. Accepting it unchanged never reinforces it.",
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium
        )
        val rule = when {
            snapshot.settings.sameChatOnly && !snapshot.settings.reviewBeforeRecall -> "Only this chat is used. Automatic wording needs three similar replies here."
            snapshot.settings.reviewBeforeRecall -> "Review before recall is on. Only wording you explicitly remember can appear."
            else -> "Eligible English chats can show a starter suggestion while Nexus learns. Personalized wording needs three similar replies across at least two chats."
        }
        Text(
            "$rule Private and temporary chats are always excluded.",
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
    }
    if (available && !snapshot.settings.sameChatOnly) {
        var words by remember(settings.revision) { mutableStateOf<List<ReplyWording>?>(null) }
        LaunchedEffect(model, settings.revision) {
            try {
                model.predictions.invalidations.collectLatest {
                    words = null
                    words = model.predictions.review()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                words = emptyList()
            }
        }
        AssistGroup("Learned expressions") {
            if (words.isNullOrEmpty()) {
                Text(
                    if (words == null) "Checking access…" else "No eligible expressions yet.",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            words.orEmpty().forEach { phrase ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text(phrase.text, style = MaterialTheme.typography.bodyLarge)
                    AssistNote(if (phrase.remembered) "Remembered for similar chats" else "Used in ${phrase.count} follow-up${if (phrase.count == 1) "" else "s"}")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (!phrase.remembered && settings.enabled && settings.learning) {
                            TextButton(onClick = { model.rememberWording(phrase.id) }, enabled = !model.busy) { Text("Remember wording") }
                        }
                        TextButton(onClick = { model.forgetWording(phrase.id) }, enabled = !model.busy) { Text("Forget") }
                    }
                }
            }
        }
    }
    var clearing by remember { mutableStateOf(false) }
    TextButton(onClick = { clearing = true }, enabled = !model.busy, modifier = Modifier.testTag("predict_clear")) {
        Text("Clear reply patterns")
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Clear reply patterns?") },
            text = { Text("Remove remembered phrases, learned wording and dismissals on this device. Your chats and drafts will stay intact.") },
            confirmButton = {
                TextButton(onClick = {
                    clearing = false
                    model.clearWording()
                }) { Text("Clear patterns") }
            },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("Cancel") } }
        )
    }
}
