package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ReplyFocus
import dev.chungjungsoo.gptmobile.data.agent.ReplyPolicy
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatResponseActionParser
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
    val questions = if (answer.length < 64) {
        emptyList()
    } else {
        ChatResponseActionParser.suggestedReplies(answer, userPrompt = "", effort = effort)
            .mapNotNull { action ->
                val question = action.actionPrompt
                if (action.isOption || !question.endsWith('?') || !questionStart.containsMatchIn(question)) return@mapNotNull null
                if (question.indexOf('?') != question.lastIndex || ';' in question) return@mapNotNull null
                if (voiceControls.any { it.first.equals(action.label, ignoreCase = true) }) return@mapNotNull null
                val request = ChatResponseActionParser.answerRequest(question) ?: return@mapNotNull null
                action.label to request
            }
            .take(2)
    }
    val replies = if (questions.isEmpty()) {
        // Spoken answers normally omit a question section. Keep playback controls
        // and adapt the explanatory follow-up without passing in live speech.
        val policy = ReplyPolicy.forEffort(effort)
        val topics = fallbackTopics(answer)
        val special = when (policy.focus.first()) {
            ReplyFocus.CHALLENGE -> "What could change?" to "Which assumption matters most to the conclusion in your previous answer? Explain what would change it."
            ReplyFocus.EVIDENCE -> "Check evidence" to "Which point in your previous answer has the most uncertainty? Explain what evidence would resolve it."
            ReplyFocus.COMPARE -> "Compare approaches" to "Contrast the main approach in your previous answer with a realistic alternative and explain the trade-off."
            ReplyFocus.VERIFY -> "Quick check" to "How can I quickly check the key point from your previous answer?"
            else -> null
        }
        voiceControls + if (special != null && answer.length >= 96) listOf(special, topics.first()) else topics.take(policy.limit)
    } else {
        questions + voiceControls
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
        else -> listOf("Why?" to "Explain why the points in your previous answer are true.", "Examples" to "Give relevant examples of what you just described.")
    }
}

@Composable
internal fun VoiceQuickReplyBar(answer: String, send: (String, String) -> Unit, effort: IntelligenceEffort? = null) {
    val replies by key(answer, effort) {
        produceState(emptyList<VoiceQuickReply>()) {
            value = withContext(Dispatchers.Default) { voiceQuickReplies(answer, effort) }
        }
    }
    if (replies.isEmpty()) return
    val current = rememberReplyValidity(answer, effort, replies)
    Column(Modifier.fillMaxWidth().testTag("voice_quick_replies")) {
        Text("Continue the conversation", style = MaterialTheme.typography.labelMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            replies.forEach { reply ->
                AssistChip(onClick = { if (current()) send(answer, reply.prompt) }, label = { Text(reply.label) })
            }
        }
    }
}
