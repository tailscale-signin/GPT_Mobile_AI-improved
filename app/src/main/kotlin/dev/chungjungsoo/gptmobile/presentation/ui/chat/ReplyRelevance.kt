package dev.chungjungsoo.gptmobile.presentation.ui.chat

import java.text.Normalizer

/** Rank the actual tap payload. A model-supplied label is never evidence that its question is relevant. */
internal object ReplyRelevance {
    private val words = Regex("""[\p{L}\p{N}]+(?:[.+#-][\p{L}\p{N}]+)*""")
    private val noise = (
        "the this that these those there here about from into with which what where when why how could would should " +
            "can does did are was were have has been will for and but you your our their more details information " +
            "want please show give tell explain answer question follow direct directly next previous examples example " +
            "work works using use best good better also other practical ways just some any help"
        ).split(' ').toSet()
    private val abbreviations = setOf("ai", "ui", "vr", "3d", "ar", "ip", "os", "ci", "pr")
    private val format = Regex("""(?i)\b(?:json only|only json|verbatim|exact format|no (?:follow[- ]?ups?|suggestions|questions)|just the answer|translate|translation only|code only)\b""")
    private val personal = Regex("""(?i)\b(?:my|our) (?:[\p{L}\d.-]+\s+){0,2}(?:account|budget|salary|address|phone|laptop|device|location|subscription|plan|version|company|branch|repository|repo|team|children|family|diagnosis)\b""")
    private val numbers = Regex("""\b\d+(?:[.,]\d+)*\b""")
    private val deviceClaim = Regex("""\b(?:my|our)\s+(?:[A-Z][\p{L}\d-]*|[\p{L}]+\d+)\b""")
    private val noAnswer = Regex("""(?i)\b(?:i (?:need more|couldn['’]t|cannot|can['’]t|was unable to)|unable to (?:complete|verify|access)|tool (?:failed|unavailable)|waiting for (?:approval|permission))\b""")
    private val decision = Regex("""(?i)\b(?:compare|versus|vs\.?|trade-offs?|instead of|whereas|compared (?:with|to))\b""")
    private val problem = Regex("""(?i)\b(?:hangs?|stalls?|error|crash(?:es)?|fail(?:s|ed|ure)?|timeout|fix|debug|troubleshoot)\b""")
    private val howTo = Regex("""(?i)\b(?:steps?|how (?:do|can|to)|setup|configure|install|implement|enable|set up)\b""")
    private val evidence = Regex("""(?i)\b(?:evidence|research|studies|study|trial|survey|estimates?)\b""")
    private val marked = Regex("""\*\*([\p{L}][\p{L} .+#-]{2,30})\*\*""")
    private val named = Regex("""\b(?:[A-Z][a-z]+[A-Z][a-zA-Z]+|[A-Z]{2,8}|[A-Z][a-z]{2,})(?: [A-Z][a-zA-Z]{1,12}){0,2}\b""")
    private val sentence = Regex("""(?i)\b(?:the|with|and|from|because|when|than|instead|your|before|after|will|can|are)\b""")

    private fun terms(text: String): Set<String> = words.findAll(Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase())
        .map { it.value }
        .filter { it.length >= 3 && it !in noise || it in abbreviations }
        .map { if (it.length > 4 && it.endsWith("s") && !it.endsWith("ss")) it.dropLast(1) else it }
        .toSet()

    private data class Candidate(val action: DynamicActionOption, val terms: Set<String>, val score: Int)

    fun select(
        request: String,
        body: String,
        offers: List<DynamicActionOption>,
        allowFallback: Boolean
    ): List<DynamicActionOption> {
        if (offers.isEmpty() && (!allowFallback || request.isBlank() || body.length < 96)) return emptyList()
        if (format.containsMatchIn(request) || noAnswer.containsMatchIn(body.takeLast(480))) return emptyList()
        val knownNumbers = numbers.findAll("$request $body").map { it.value }.toSet()
        fun unsupported(prompt: String) = personal.findAll(prompt).any { !request.contains(it.value, ignoreCase = true) } ||
            deviceClaim.findAll(prompt).any { !request.contains(it.value, ignoreCase = true) } ||
            numbers.findAll(prompt).any { it.value !in knownNumbers }

        // Explicit alternatives are one decision. Keep the original order and never offer "Ask all".
        if (offers.any { it.isOption }) {
            val options = offers.filter { it.isOption }
            return if (options.size in 2..4 && options.none { unsupported(it.actionPrompt) }) options else emptyList()
        }
        val goal = terms(request)
        val facts = terms(body)
        val known = facts + goal
        val candidates = offers.mapNotNull { action ->
            val prompt = action.actionPrompt
            val tokens = terms(prompt)
            val shared = tokens.intersect(known)
            if (unsupported(prompt) || (known.isNotEmpty() && shared.isEmpty())) return@mapNotNull null
            if (prompt.endsWith('?') && (tokens.isEmpty() || known.isEmpty())) return@mapNotNull null
            if (tokens.size >= 2 && tokens == goal && prompt.substringBefore(' ').equals(request.substringBefore(' '), true)) return@mapNotNull null
            if (body.contains(prompt, ignoreCase = true) || request.contains(prompt, ignoreCase = true)) return@mapNotNull null
            // Prefer questions supported on both sides, then ones tied to a new detail in the answer.
            val score = shared.count { it in goal }.coerceAtMost(3) * 3 + shared.count { it in facts }.coerceAtMost(3) * 2 +
                (if (prompt.endsWith('?')) 1 else 0)
            val label = terms(action.label)
            val display = if (label.isNotEmpty() && label.none { it in tokens || it in known }) {
                action.copy(label = ChatResponseActionParser.generateShortLabel(prompt, null))
            } else {
                action
            }
            Candidate(display, tokens, score)
        }.sortedByDescending { it.score }
        val selected = mutableListOf<Candidate>()
        for (candidate in candidates) {
            if (selected.any { it.action.label.equals(candidate.action.label, true) || similar(it.terms, candidate.terms) }) continue
            selected.add(candidate)
            if (selected.size == 3) break
        }
        if (selected.isNotEmpty() || !allowFallback || offers.isNotEmpty()) return selected.map { it.action }
        return localQuestion(request, body, goal)?.let(::listOf).orEmpty()
    }

    private fun similar(first: Set<String>, second: Set<String>): Boolean {
        val size = maxOf(first.size, second.size)
        fun stem(word: String) = when {
            word.length > 6 && word.endsWith("ing") -> word.dropLast(3)
            word.length > 5 && word.endsWith("e") -> word.dropLast(1)
            else -> word
        }
        return size > 0 && first.count { a -> second.any { b -> stem(a) == stem(b) } } * 5 >= size * 4
    }

    /** Only form a question around an actual named or emphasized subject. Never copy free-form user text. */
    private fun localQuestion(request: String, body: String, goal: Set<String>): DynamicActionOption? {
        if (body.length < 96 || body.last() !in ".!" || goal.isEmpty()) return null
        if (sentence.findAll(body).take(3).count() < 3) return null
        val subjects = marked.findAll(body).map { it.groupValues[1] } + named.findAll(body).map { it.value }
        val subject = subjects.take(48).filter { phrase ->
            val tokens = terms(phrase)
            phrase.length in 3..30 &&
                tokens.isNotEmpty() &&
                tokens.all { it in goal } &&
                phrase.split(' ').size <= 4 &&
                !phrase.startsWith("My ", true) &&
                request.contains(phrase, ignoreCase = true)
        }.maxByOrNull { it.length } ?: return null
        val (label, question) = when {
            problem.containsMatchIn(request) -> "Test $subject" to "What test would narrow down the cause of the issue with $subject?"
            decision.containsMatchIn(request) -> "$subject trade-offs" to "When would $subject be the better choice, and what would change that decision?"
            howTo.containsMatchIn(request) -> "Verify $subject" to "How can I verify that $subject is working as intended, and what result should I expect?"
            evidence.containsMatchIn(request) -> "$subject evidence" to "Which findings about $subject have the strongest evidence, and where is it still limited?"
            else -> return null
        }
        return DynamicActionOption(ChatResponseActionParser.generateShortLabel(label, null), question, iconType = ActionIconType.EXPLAIN)
    }
}
