package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ReplyFocus
import dev.chungjungsoo.gptmobile.data.agent.ReplyPolicy
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatResponseActionParser
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ReplyPreviewDialog
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberReplyValidity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class VoiceQuickReply(val label: String, val prompt: String)

private val voiceControls = listOf(
    "Expand" to "Expand your previous answer substantially. Add relevant background, concrete examples, important considerations and supporting evidence where useful. Avoid repeating the same points.",
    "Explain Further" to "Explain the reasoning in your previous answer step by step, using clear language and defining unfamiliar terms.",
    "Summarize" to "Summarize your previous answer concisely. Preserve the main conclusion and important caveats."
)

// Admit explanatory questions only. Voice taps must never select a choice or approve an action.
private val questionStart = Regex(
    """^(?:how|why|what|which|when|where|who|whose|como|por qu[eê]|qual|quais|quando|onde|quem|que|comment|pourquoi|quand|quelles?|quels?|où|qui|combien|qu['’]est)\b""",
    RegexOption.IGNORE_CASE
)

/** Local suggestions never delay playback or dispatch actions on their own. */
internal fun voiceQuickReplies(answer: String, effort: IntelligenceEffort? = null): List<VoiceQuickReply> {
    if (answer.isBlank()) return emptyList()
    // A live transcript can already belong to the next capture, or to a different replay.
    val choices = ChatResponseActionParser.choices(
        answer = answer,
        userPrompt = "",
        completed = true,
        canContinue = true,
        canSuggest = true,
        effort = effort
    )
    // Resuming a checkpoint needs its own verified action. A spoken prompt cannot do that.
    if (choices.resumeReview) return emptyList()
    val questions = choices.actions.mapNotNull { action ->
        val question = action.actionPrompt
        if (action.isOption || !question.endsWith('?') || !questionStart.containsMatchIn(question)) return@mapNotNull null
        if (question.indexOf('?') != question.lastIndex || ';' in question) return@mapNotNull null
        if (voiceControls.any { it.first.equals(action.label, ignoreCase = true) }) return@mapNotNull null
        val request = ChatResponseActionParser.answerRequest(question) ?: return@mapNotNull null
        action.label to request
    }.take(2)
    val replies = when {
        choices.showContinue -> listOf(
            "Continue" to "Continue the explanation from where you stopped. Give the next part without repeating what you already covered."
        ) + voiceControls
        questions.isNotEmpty() -> questions + voiceControls
        choices.actions.any { it.isOption } || answer.trimEnd().endsWith('?') -> voiceControls
        else -> {
            // Spoken answers normally omit a question section. Keep playback controls
            // and adapt the explanatory follow-up without passing in live speech.
            val policy = ReplyPolicy.forEffort(effort)
            val topics = fallbackTopics(answer)
            val special = when (policy.focus.first()) {
                ReplyFocus.CHALLENGE -> "What could change?" to "Which assumption matters most to the conclusion in your previous answer? Explain what would change it."
                ReplyFocus.EVIDENCE -> "Check evidence" to "Which point in your previous answer has the most uncertainty? Explain what evidence would resolve it."
                ReplyFocus.COMPARE -> "Compare approaches" to "Contrast the main approach in your previous answer with a realistic alternative and explain the trade-off."
                ReplyFocus.VERIFY -> "Quick check" to "How can I quickly check the key point from your previous answer?"
                ReplyFocus.EXPLAIN, ReplyFocus.PRACTICAL -> null
            }
            voiceControls + if (special != null) listOf(special, topics.first()) else topics.take(policy.limit)
        }
    }
    return replies.map { (label, prompt) ->
        VoiceQuickReply(label, "$prompt Continue in the language of your previous answer. Do not take external actions.")
    }
}

private fun fallbackTopics(answer: String): List<Pair<String, String>> {
    val text = java.text.Normalizer.normalize(answer.take(8_192), java.text.Normalizer.Form.NFC).lowercase()
    return when {
        Regex("(?<![\\p{L}\\p{M}\\p{N}_])(code|function|programming|implementation|algorithm|código|função|programação|algoritmo|fonction|algorithme)(?![\\p{L}\\p{M}\\p{N}_])").containsMatchIn(text) ->
            listOf("Show code" to "Show a practical code example for your previous answer.", "Explain the code" to "Explain the technical steps in your previous answer.")
        Regex("(?<![\\p{L}\\p{M}\\p{N}_])(health|medical|treatment|benefits|risks|symptoms|saúde|tratamento|sintomas|riscos|santé|traitement|risques|symptômes)(?![\\p{L}\\p{M}\\p{N}_])").containsMatchIn(text) ->
            listOf("Risks" to "Explain the risks and limitations of what you just described.", "Alternatives" to "What alternatives should I consider?")
        Regex("(?<![\\p{L}\\p{M}\\p{N}_])(sources?|research|study|evidence|studies|fontes?|pesquisa|estudos?|evidência|recherche|études?)(?![\\p{L}\\p{M}\\p{N}_])").containsMatchIn(text) ->
            listOf("Sources" to "Provide relevant supporting sources and explain their limitations.", "Background" to "Explain the research background in more detail.")
        Regex("(?<![\\p{L}\\p{M}\\p{N}_])(compare|versus|options|difference|comparar|opções|diferença|comparer|différence)(?![\\p{L}\\p{M}\\p{N}_])").containsMatchIn(text) ->
            listOf("Compare" to "Compare the options in your previous answer in more detail.", "Trade-offs" to "Explain the main trade-offs.")
        else -> listOf("Why?" to "Explain what supports the main point of your previous answer and where the reasoning might fail.", "Examples" to "Give relevant examples of what you just described.")
    }
}

@Composable
internal fun VoiceQuickReplyBar(answer: String, send: (String, String) -> Unit, effort: IntelligenceEffort? = null) {
    // Own the preview and all pending input in the same composition as its response.
    // Continue can have the same text at two different slider settings.
    key(answer, effort) {
        val replies by produceState(emptyList<VoiceQuickReply>()) {
            value = withContext(Dispatchers.Default) { voiceQuickReplies(answer, effort) }
        }
        if (replies.isNotEmpty()) VoiceReplyRow(answer, replies, send)
    }
}

@Composable
private fun VoiceReplyRow(answer: String, replies: List<VoiceQuickReply>, send: (String, String) -> Unit) {
    val current = rememberReplyValidity(answer, replies)
    var preview by remember { mutableStateOf<VoiceQuickReply?>(null) }
    preview?.let { selected ->
        ReplyPreviewDialog(
            fullText = selected.prompt,
            onDismiss = { preview = null },
            onSend = {
                if (current() && preview == selected) {
                    preview = null
                    send(answer, selected.prompt)
                }
            }
        )
    }
    Column(Modifier.fillMaxWidth().testTag("voice_quick_replies")) {
        Text("Continue the conversation", style = MaterialTheme.typography.labelMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            replies.forEach { reply ->
                Surface(
                    modifier = Modifier.minimumInteractiveComponentSize(),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Text(
                        text = reply.label,
                        modifier = Modifier
                            .combinedClickable(
                                role = Role.Button,
                                onLongClickLabel = "Preview reply",
                                onLongClick = { if (current()) preview = reply },
                                onClick = { if (current() && preview == null) send(answer, reply.prompt) }
                            )
                            .heightIn(min = 32.dp)
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}
