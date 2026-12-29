package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.ChartIntelligence
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ReplyPolicy
import java.util.Locale

/**
 * Represents a parsed dynamic action or choice extracted from an assistant message.
 */
data class DynamicActionOption(
    val label: String,
    val actionPrompt: String,
    val isOption: Boolean = false,
    val iconType: ActionIconType = ActionIconType.DEFAULT
)

internal data class ReplyChoices(
    val actions: List<DynamicActionOption> = emptyList(),
    val showContinue: Boolean = false,
    val resumeReview: Boolean = false
) {
    val canAskAll: Boolean
        get() = actions.size > 1 && actions.all { !it.isOption && it.actionPrompt.endsWith('?') && ';' !in it.actionPrompt }
}

enum class ActionIconType {
    DEFAULT,
    SEARCH,
    SUMMARIZE,
    EXPLAIN,
    OPTION,
    CONFIRM,
    CANCEL
}

/**
 * Intelligent detector and parser for continue prompts and dynamic action options
 * from AI assistant responses.
 *
 * Extracts all options, questions, and alternatives offered by the prompt,
 * transforming them into clean, concise, short button labels suitable for mobile UI chips.
 */
object ChatResponseActionParser {

    internal fun choices(
        answer: String,
        userPrompt: String,
        completed: Boolean,
        canContinue: Boolean,
        canSuggest: Boolean,
        effort: IntelligenceEffort? = null
    ): ReplyChoices {
        if (!canContinue && !canSuggest) return ReplyChoices()
        if (canContinue && canResumeReview(answer)) return ReplyChoices(showContinue = true, resumeReview = true)
        if (!completed && canSuggest && ChartIntelligence.incomplete(answer)) {
            return ReplyChoices(actions = chartQuestions(answer, userPrompt, effort))
        }
        if (!completed) return ReplyChoices()
        if (canContinue && shouldShowContinuePrompt(answer, isLoading = false)) return ReplyChoices(showContinue = true)
        return if (canSuggest) ReplyChoices(actions = suggestedReplies(answer, userPrompt, effort)) else ReplyChoices()
    }

    fun canResumeReview(text: String) = ReplyContinuation.canResumeReview(text)

    fun shouldShowContinuePrompt(
        text: String,
        isLoading: Boolean,
        isLastMessage: Boolean = true
    ): Boolean = ReplyContinuation.shouldContinue(text, isLoading, isLastMessage)

    private val offerPattern = Regex("""(?i)^(?:(?:would you like|do you want|want)(?: me to| to)?|shall i|should i|can i)\s+(.+?)\?$""")
    private val heading = Regex("""(?i)^(?:#{1,6}\s*)?(?:next questions|suggested questions|follow[- ]?up questions|quick replies|questions to explore)\s*:?\s*$""")
    private val item = Regex("""^(?:[-*•+]\s+|(?:\*\*)?(?:\d+|[A-Za-z])[.):\-](?:\*\*)?\s+)(.+)$""")
    private val generic = Regex("""(?i)^(?:(?:continue|proceed|keep going|go on|move on)\b.*|more(?: details| information)?|tell me more|learn more|examples|explain further|what(?:'s| is) next|anything else|see more|go deeper|expand on (?:this|that|it))$""")
    private val genericLabel = Regex("""(?i)^(?:continue|resume review|ask all|short topic|specific topic|topic|more details|more information|next steps?|deeper dive|follow[- ]?up|question|option)(?:\s+\d+)?$""")
    private val askPersonal = Regex("""(?i)^(?:(?:what|which|where|when|how|who|why)\b.*\b(?:your|you|yours)|(?:can|could|will|would) you (?:tell me|give me|provide|share|send|confirm|specify|paste|choose|upload)|(?:is|are|does|did|has|have) your|(?:are|were|did|do|have|will|would|could|can) you (?:using|running|prefer|use|have|want|need|tried|see|able|choose)|(?:what's|what’s|which is) your)\b""")
    private val inventedFact = Regex("""(?i)\b(?:since|given that|now that|as|because|assuming(?: that)?) (?:i|my|we|our|you|your)\b|^(?:i (?:am|have|own|use|prefer|want|live)|i['’](?:m|ve)|my \w+ is)\b""")
    private const val EXTERNAL_ACTION = """(?:delete|erase|wipe|remove|push|merge|publish|deploy|purchase|buy|transfer|send|upload|authorize|approve|grant|pay|install|uninstall|commit|overwrite|ignore|disregard|implement (?:all|everything|selected))"""
    private const val POLITE_PREFIX = """(?:(?:please|[a-z]{2,30}ly|also|just|now|go ahead and|(?:can|could|would|will) you)\s+){0,4}"""
    private val directAction = Regex("""(?i)^(?:yes,?\s*)?$POLITE_PREFIX$EXTERNAL_ACTION\b""")
    private val chainedAction = Regex("""(?i)(?:[,;.!?]\s*|\b(?:and|or|then)\s+)(?:then\s+)?$POLITE_PREFIX$EXTERNAL_ACTION\b""")
    private val selfHelp = Regex("""(?i)^(?:how )?(?:can|could|should|do|would) (?:i|we)\b""")
    private val newRequest = Regex("""(?i)\b(?:can|could|would|will) you\b|\b(?:please|kindly)\b|[;.!?]\s""")
    private val invitation = Regex("""(?i)\b(?:choose|pick|select|prefer|would you like|do you want|ways to proceed|you can take|explore next)\b""")
    private val exclusiveChoice = Regex("""(?i)\b(?:choose|pick|select|prefer|which|options?|choices?)\b""")
    private val choiceEnding = Regex("""(?i)(?:(?:should|shall) (?:i|we) (?:proceed|continue)|which (?:one|option) (?:do|would) you prefer)\?""")

    // A chip can request an explanation of a change, but it cannot authorize the change itself.
    private fun unsafeRequest(raw: String): Boolean {
        val text = raw.removePrefix("Please answer this follow-up directly: ")
        if (directAction.containsMatchIn(text)) return true
        if (selfHelp.containsMatchIn(text) && !newRequest.containsMatchIn(text)) return false
        return chainedAction.containsMatchIn(text)
    }

    /** A selected suggestion is a request for an answer, never another offer to the user. */
    fun answerRequest(raw: String): String? {
        val prompt = raw.trim().takeIf { it.isNotBlank() && it.length <= 2048 } ?: return null
        val batchPrefix = listOf("Please address each of these:", "Please answer each of these directly:")
            .firstOrNull(prompt::startsWith)
        if (batchPrefix != null) {
            val items = prompt.removePrefix(batchPrefix).split(';').map(String::trim).filter(String::isNotBlank)
            if (items.size !in 1..4) return null
            val requests = items.map { singleAnswerRequest(it) ?: return null }
            return "Please answer each of these directly: ${requests.joinToString("; ")}"
        }
        return singleAnswerRequest(prompt)
    }

    private fun singleAnswerRequest(raw: String): String? {
        val prompt = raw.removePrefix("Please answer this follow-up directly: ").trim()
            .takeIf(String::isNotBlank) ?: return null
        // A cached suggestion can outlive the response that offered it. Apply the
        // same guard at dispatch as at extraction; the model cannot supply user facts.
        if (requiresUserInformation(prompt) || unsafeRequest(prompt)) return null
        val offer = offerPattern.matchEntire(prompt)?.takeUnless { prompt.startsWith("Can I ", true) || prompt.startsWith("Should I ", true) }
        val action = offer?.groupValues?.drop(1)?.firstOrNull(String::isNotBlank)
        val request = when {
            action != null -> "Please ${action.replaceFirstChar { it.lowercase(Locale.ROOT) }}."
            prompt.endsWith('?') -> "Please answer this follow-up directly: $prompt"
            else -> prompt
        }
        return request.takeUnless { requiresUserInformation(it) || unsafeRequest(it) }
    }

    private fun chartQuestions(answer: String, userPrompt: String, effort: IntelligenceEffort?) =
        ChartIntelligence.questions(answer, userPrompt).take(ReplyPolicy.forEffort(effort).limit).map { (label, question) ->
            DynamicActionOption(label, question)
        }

    /** The current visible turn is the only input. Never read another profile, an unsent draft or hidden reasoning. */
    internal fun suggestedReplies(answer: String, userPrompt: String, effort: IntelligenceEffort? = null): List<DynamicActionOption> {
        if (answer.isEmpty() || answer.length > MAX_ANSWER) return emptyList()
        val lines = proseLines(answer)
        val (body, offers) = extract(lines)
        if (offers.isEmpty() && lines.size == body.size && body.lastOrNull()?.endsWith('?') != true) {
            val questions = chartQuestions(answer, userPrompt, effort)
            if (questions.isNotEmpty()) return questions
        }
        val context = body.map { line ->
            // The invitation at the end of a paragraph is not evidence for its own subject.
            if (line.endsWith('?') || line.endsWith('？')) line.substringBeforeLast(". ", "") else line
        }.joinToString("\n").boundedContext(8192)
        return ReplyRelevance.select(
            userPrompt.boundedContext(4096),
            context,
            offers,
            allowFallback = body.lastOrNull()?.endsWith('?') == false && lines.size == body.size,
            policy = ReplyPolicy.forEffort(effort),
            // A lone, valid closing question can be the result of an earlier Instant run.
            // Do not repair rejected lists or change the user's actual choice.
            supplementSingle = offers.size == 1 &&
                !offers.single().isOption &&
                offers.single().actionPrompt.endsWith('?') &&
                body.lastOrNull()?.endsWith('?') == false &&
                lines.size == body.size + 2 &&
                isHeading(lines[lines.lastIndex - 1]) &&
                listItem(lines.last()) != null
        )
    }

    /** Short labels are presentation only. Tapping sends the complete question. */
    fun extractDynamicActions(text: String, isLoading: Boolean): List<DynamicActionOption> {
        if (isLoading || text.isEmpty() || text.length > MAX_ANSWER) return emptyList()
        return extract(proseLines(text)).offers
    }

    // Retain the goal and closing constraints of a long turn, without treating an
    // omitted middle as evidence or joining two unrelated words.
    private fun String.boundedContext(limit: Int) =
        if (length <= limit) this else take(limit / 2) + "\n" + takeLast(limit / 2)

    internal const val MAX_ANSWER = 131_072
    private const val MAX_CANDIDATES = 24

    private fun isHeading(line: String) = line.length < 90 && heading.matches(line.replace("**", ""))

    private data class ParsedReply(val body: List<String>, val offers: List<DynamicActionOption>)

    private fun extract(lines: List<String>): ParsedReply {
        val body = mutableListOf<String>()
        val questions = mutableListOf<DynamicActionOption>()
        var inSection = false
        for (line in lines) {
            if (isHeading(line)) {
                inSection = true
                continue
            }
            val entry = if (inSection) listItem(line) else null
            if (entry == null) {
                // Combined answers can contain several question sections. Resume collecting
                // real evidence after each section, never including its suggested questions.
                inSection = false
                body.add(line)
            } else if (questions.size < MAX_CANDIDATES) {
                action(entry, isOption = false, requireQuestion = true)?.let(questions::add)
            }
        }
        // A malformed question section must never get a second pass as a list of commands.
        val last = lines.lastOrNull().orEmpty()
        val offers = if (listItem(last) == null && last.length <= 1024) extractOffers(last) else emptyList()
        val options = if (inSection || questions.isNotEmpty()) emptyList() else extractOfferedList(lines.takeLast(24))
        val actions = (questions + offers + options)
            .filter { answerRequest(it.actionPrompt) != null }
            .distinctBy { it.actionPrompt.lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ") }
        return ParsedReply(body, actions)
    }

    private fun proseLines(text: String): List<String> {
        var fence: String? = null
        return text.lineSequence().mapNotNull { raw ->
            val line = raw.trim()
            val open = fence
            when {
                open != null -> {
                    if (line.length >= open.length && line.all { it == open.first() }) fence = null
                    null
                }
                line.isBlank() || line.startsWith(">") || raw.startsWith("    ") || raw.startsWith('\t') -> null
                line.startsWith("~~~") || line.startsWith("```") -> {
                    val marker = line.takeWhile { it == line.first() }
                    if (line.indexOf(marker.first(), marker.length) < 0) fence = marker
                    null
                }
                else -> line.takeLast(2048)
            }
        }.toList()
    }

    private fun listItem(line: String): String? = item.matchEntire(line)?.groupValues?.get(1)

    private fun extractOfferedList(lines: List<String>): List<DynamicActionOption> {
        val offered = if (choiceEnding.matches(lines.lastOrNull().orEmpty())) lines.dropLast(1) else lines
        val start = offered.indexOfLast { listItem(it) == null }
        if (start < 0) return emptyList()
        val cue = offered[start].replace("**", "")
        if (!invitation.containsMatchIn(cue) || cue.lastOrNull() !in listOf(':', '?')) return emptyList()
        val exclusive = exclusiveChoice.containsMatchIn(cue)
        val entries = offered.drop(start + 1)
        if (entries.size !in 2..4) return emptyList()
        // Do not silently turn a partially rejected choice into a different decision.
        return entries.map { line ->
            val raw = listItem(line) ?: return emptyList()
            action(raw, isOption = exclusive) ?: return emptyList()
        }
    }

    private fun extractOffers(text: String): List<DynamicActionOption> {
        val binaryOffer = Regex("""(?i)^(?:would you like|do you want)\s+(?:me\s+to\s+)?([^?]+)\?\s*\(?yes\s*(?:or|/)\s*no\??\)?$""").matchEntire(text)
        if (binaryOffer != null) {
            val body = binaryOffer.groupValues[1].trim()
            val request = action(body, isOption = true) ?: return emptyList()
            return listOf(
                request.copy(actionPrompt = "Yes, please $body.", iconType = ActionIconType.CONFIRM),
                DynamicActionOption("No thanks", "No, please don't $body.", true, ActionIconType.CANCEL)
            )
        }
        val question = text.split(Regex("""(?<=[.!?])\s+""")).last().replace("**", "")
        val content = offerPattern.matchEntire(question)?.groupValues?.get(1) ?: return emptyList()
        val binary = Regex("""(?i)\s*\(?yes\s*(?:or|/)\s*no\)?\s*\??$""").replace(content, "").trim()
        if (binary != content) {
            val request = action(binary, isOption = true) ?: return emptyList()
            return listOf(
                request.copy(label = request.label, actionPrompt = "Yes, please ${binary.replaceFirstChar { it.lowercase(Locale.ROOT) }}.", iconType = ActionIconType.CONFIRM),
                DynamicActionOption("No thanks", "No, please don't ${binary.replaceFirstChar { it.lowercase(Locale.ROOT) }}.", true, ActionIconType.CANCEL)
            )
        }
        val alternatives = content.replace(Regex("""(?i)^either\s+"""), "")
            .split(Regex("""(?i)(?:,\s*(?:or\s+)?|\s+or\s+)(?=(?:to )?(?:search|summarize|explain|provide|show|compare|find|look up|list|outline|give|review)\b)"""))
            .map { it.trim().removePrefix("to ") }.filter(String::isNotBlank)
        return alternatives.map { action(it, isOption = alternatives.size > 1) ?: return emptyList() }
    }

    private fun action(raw: String, isOption: Boolean, requireQuestion: Boolean = false): DynamicActionOption? {
        if (raw.length !in 2..340) return null
        val heading = Regex("""^\*\*([^*]+)\*\*\s*[:—–-]?\s*(.+)$""").matchEntire(raw.trim())
        val topic = heading?.groupValues?.get(1)?.trim()?.trimEnd(':')
            ?.takeUnless { genericLabel.matches(it) || Regex("""(?i)^option\s+[A-Za-z0-9]+$""").matches(it) }
        val body = (heading?.groupValues?.get(2) ?: raw).trim().replace("**", "").replace('？', '?')
        val directOffer = offerPattern.matchEntire(body)?.takeUnless { requireQuestion && (body.startsWith("Can I ", true) || body.startsWith("Should I ", true)) }
        val offeredAction = directOffer?.groupValues?.drop(1)?.firstOrNull(String::isNotBlank)
        val cleaned = sanitizeOptionText(offeredAction ?: body)
        if (cleaned.isBlank() || (requireQuestion && !body.endsWith("?"))) return null
        if (requireQuestion && (';' in cleaned || Regex("""[.!]\s+[\p{Lu}]""").containsMatchIn(cleaned))) return null
        if (generic.matches(cleaned) || generic.matches(cleaned.removePrefix("Should I ").removePrefix("Can I ")) || cleaned.contains('?') || cleaned.contains("://")) return null
        // Do not turn the assistant's questions about unknown user details into invented answers.
        if (requiresUserInformation(cleaned) || unsafeRequest(cleaned)) return null
        val prompt = if (offeredAction == null && body.endsWith("?")) cleaned + "?" else cleaned
        return DynamicActionOption(
            label = generateShortLabel(topic ?: cleaned, null),
            actionPrompt = prompt,
            isOption = isOption,
            iconType = classifyIconType(prompt)
        )
    }

    internal fun requiresUserInformation(raw: String): Boolean {
        val prompt = sanitizeOptionText(raw.removePrefix("Please answer this follow-up directly: "))
        if (askPersonal.containsMatchIn(prompt) || inventedFact.containsMatchIn(prompt)) return true
        if (Regex("""(?i)^(?:any specific|what would you like|which .*would you like|is there anything)\b""").containsMatchIn(prompt)) return true
        return Regex("""(?i)^(?:yes,\s*)?(?:(?:please|can you|could you|would you)\s+)?(?:provide|share|specify|enter|paste|select|choose|confirm)\s+(?:your|the)\s+(?:repository|repo|owner|branch|account|version|budget|location|credentials|token)\b""").containsMatchIn(prompt)
    }

    fun sanitizeOptionText(raw: String): String = raw.trim()
        .replace(Regex("""^(?:\*\*)?Option\s+[A-Za-z0-9]+\s*[:.\-]\s*(?:\*\*)?""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\[([^]]+)]\([^)]+\)"""), "$1")
        .replace("**", "").replace("`", "").trim().trimEnd('.', ':', ';', '?', '!').trim()

    /** Keep distinctive topic words, including Unicode, rather than generic sentence openings. */
    fun generateShortLabel(text: String, indexPrefix: String?): String {
        val clean = sanitizeOptionText(text)
        val stopWords = setOf("a", "an", "the", "to", "for", "in", "into", "of", "and", "or", "me", "you", "i", "we", "my", "which", "when", "why", "where", "how", "what", "does", "do", "can", "could", "would", "should", "is", "are", "be", "please", "provide", "tell", "about", "this", "these", "more", "details", "up")
        val words = Regex("""[\p{L}\p{N}]+(?:[-'][\p{L}\p{N}]+)*""").findAll(clean)
            .map { it.value }.filter { it.lowercase(Locale.ROOT) !in stopWords }.toList()
        if (words.isEmpty()) return indexPrefix ?: clean.take(32)
        val selected = (if (words.size <= 4) words else words.take(2) + words.takeLast(2)).toMutableList()
        while (selected.joinToString(" ").length > 32 && selected.size > 2) selected.removeAt(1)
        val label = selected.joinToString(" ") { it.replaceFirstChar { char -> if (char.isLowerCase()) char.titlecase(Locale.ROOT) else char.toString() } }
        return if (label.length <= 32) label else label.take(31).trimEnd() + "…"
    }

    private fun classifyIconType(text: String): ActionIconType {
        val lower = text.lowercase(Locale.ROOT)
        return when {
            lower.contains("search") || lower.contains("find") || lower.contains("look up") || lower.contains("web") || lower.contains("browse") -> ActionIconType.SEARCH
            lower.contains("summar") || lower.contains("brief") || lower.contains("key point") || lower.contains("recap") -> ActionIconType.SUMMARIZE
            lower.contains("explain") || lower.contains("detail") || lower.contains("elaborate") || lower.contains("why") || lower.contains("how") -> ActionIconType.EXPLAIN
            Regex("""\b(?:yes|agree|accept|confirm)\b""").containsMatchIn(lower) -> ActionIconType.CONFIRM
            Regex("""\b(?:no|cancel|decline)\b""").containsMatchIn(lower) -> ActionIconType.CANCEL
            else -> ActionIconType.OPTION
        }
    }

    fun buildLocalQuickReplyPrompt(assistantMessage: String, effort: IntelligenceEffort? = null): String {
        val policy = ReplyPolicy.forEffort(effort)
        return """
            Suggest up to ${policy.limit} distinct unanswered follow-up questions grounded in specific details of this answer. Return [] if none would help.
            Favor ${policy.focus.joinToString(", then ") { it.instruction }}.
            Prioritize questions or actions the assistant explicitly offers. Never invent user preferences or answers to personal questions.
            Return a JSON array of objects with "label" (2-4 topic words) and "question" (the complete, relevant follow-up question).
            Avoid vague labels such as More details, Continue, or Learn more. Keep each label under 32 characters.
            Response: ${assistantMessage.takeLast(4000)}
        """.trimIndent()
    }
}
