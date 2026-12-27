package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.ReplyFocus
import dev.chungjungsoo.gptmobile.data.agent.ReplyPolicy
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

    // Verbs such as "verify" describe how to follow up, not which topic the user asked about.
    private val genericOverlap = setOf(
        "example", "check", "test", "verify", "compare", "step", "choose", "find", "evidence", "source",
        "detail", "problem", "change", "result", "first", "method", "solution", "start", "cause", "option",
        "assumption", "different", "trade-off", "alternative", "recommendation", "approach", "advice"
    )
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

    private val focusPatterns = listOf(
        ReplyFocus.CHALLENGE to Regex("""(?i)\b(?:assumptions?|disprove|falsify|rule out|counterexamples?|what if|what would change|under what conditions|break down|failure modes?|edge cases?)\b"""),
        ReplyFocus.EVIDENCE to Regex("""(?i)\b(?:evidence|studies|sources?|reliable|confidence|benchmarks?|limitations?|conflicting|uncertaint(?:y|ies))\b"""),
        ReplyFocus.COMPARE to Regex("""(?i)\b(?:compare|versus|vs|difference|trade[- ]?offs?|alternatives?|choose|instead|better|pros and cons)\b"""),
        ReplyFocus.VERIFY to Regex("""(?i)\b(?:test|measure|time|verify|check|confirm|validate|diagnose|expected result|how (?:can|do) i tell)\b"""),
        ReplyFocus.EXPLAIN to Regex("""(?i)\b(?:why|explain|causes?|how does|how do (?!i\b)|what makes|what does)\b"""),
        ReplyFocus.PRACTICAL to Regex("""(?i)\b(?:example|steps?|how to|how (?:do|can|should) i|set up|configure|start|apply|first)\b""")
    )

    private data class Candidate(
        val action: DynamicActionOption,
        val terms: Set<String>,
        val score: Int,
        val focus: ReplyFocus?
    )

    fun select(
        request: String,
        body: String,
        offers: List<DynamicActionOption>,
        allowFallback: Boolean,
        policy: ReplyPolicy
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
            if (prompt.endsWith('?') && shared.none { it !in genericOverlap }) return@mapNotNull null
            if (tokens.size >= 2 && tokens == goal && prompt.substringBefore(' ').equals(request.substringBefore(' '), true)) return@mapNotNull null
            if (body.contains(prompt, ignoreCase = true) || request.contains(prompt, ignoreCase = true)) return@mapNotNull null
            // Prefer questions supported on both sides, then ones tied to a new detail in the answer.
            val score = shared.count { it in goal }.coerceAtMost(3) * 3 + shared.count { it in facts }.coerceAtMost(3) * 2 +
                (if (prompt.endsWith('?')) 1 else 0)
            val label = terms(action.label)
            val display = if (unsupported(action.label) || (label.isNotEmpty() && label.none { it in tokens || it in known })) {
                action.copy(label = ChatResponseActionParser.generateShortLabel(prompt, null))
            } else {
                action
            }
            val focus = focusPatterns.firstOrNull { it.second.containsMatchIn(prompt) }?.first
            val priority = policy.focus.indexOf(focus)
            val bonus = when (priority) {
                0 -> 6
                1 -> 3
                2 -> 1
                else -> 0
            }
            Candidate(display, tokens, score + bonus, focus)
        }.toMutableList()
        val selected = mutableListOf<Candidate>()
        // Re-evaluate after each pick. A different useful angle beats another
        // equally relevant rewording, but never brings back a rejected question.
        while (candidates.isNotEmpty() && selected.size < policy.limit) {
            val candidate = candidates.maxBy { item ->
                item.score - if (item.focus != null && selected.any { it.focus == item.focus }) 5 else 0
            }
            candidates.remove(candidate)
            if (selected.none { it.action.label.equals(candidate.action.label, true) || similar(it.terms, candidate.terms) }) selected.add(candidate)
        }
        if (selected.isNotEmpty() || !allowFallback || offers.isNotEmpty()) return selected.map { it.action }
        return localQuestion(request, body, goal, policy)?.let(::listOf).orEmpty()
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
    private fun localQuestion(request: String, body: String, goal: Set<String>, policy: ReplyPolicy): DynamicActionOption? {
        if (body.length < 96 || body.last() !in ".!" || goal.isEmpty()) return null
        if (sentence.findAll(body).take(3).count() < 3) return null
        val subjects = marked.findAll(body).map { it.groupValues[1] } + named.findAll(body).map { it.value }
        val matched = subjects.take(48).filter { phrase ->
            val tokens = terms(phrase)
            phrase.length in 3..30 &&
                tokens.isNotEmpty() &&
                tokens.all { it in goal } &&
                phrase.split(' ').size <= 4 &&
                !phrase.startsWith("My ", true) &&
                !phrase.startsWith("Our ", true) &&
                tokens.any { it !in genericOverlap } &&
                !howTo.matches(phrase) &&
                !decision.matches(phrase) &&
                !problem.matches(phrase) &&
                request.contains(phrase, ignoreCase = true)
        }.distinctBy { it.lowercase() }.sortedByDescending { it.length }.toList()
        val subject = matched.firstOrNull() ?: return null
        val troubleshooting = problem.containsMatchIn(request)
        val comparing = decision.containsMatchIn(request)
        val setup = howTo.containsMatchIn(request)
        val researching = evidence.containsMatchIn(request)
        if (!troubleshooting && !comparing && !setup && !researching) return null
        val primary = policy.focus.first()
        val alternative = matched.firstOrNull { !subject.contains(it, ignoreCase = true) }
        val (label, question) = when {
            comparing && alternative != null && primary == ReplyFocus.CHALLENGE ->
                "Decision criteria" to "Which constraint would change the choice between $subject and $alternative, and how could I test it?"
            comparing && alternative != null && primary == ReplyFocus.COMPARE ->
                "$subject vs $alternative" to "Where does $subject have an advantage over $alternative, and when does the trade-off reverse?"
            primary == ReplyFocus.CHALLENGE && troubleshooting ->
                "Rule out causes" to "Which test would rule out the most likely explanation for the problem with $subject?"
            primary == ReplyFocus.CHALLENGE ->
                "$subject assumptions" to "Under what conditions would the advice about $subject change, and how could I check for them?"
            primary == ReplyFocus.EVIDENCE && troubleshooting ->
                "$subject evidence" to "What evidence would distinguish the likely causes of the problem with $subject?"
            primary == ReplyFocus.EVIDENCE ->
                "$subject evidence" to "Which claims about $subject are best supported, and which still need verification?"
            primary == ReplyFocus.COMPARE && !comparing ->
                "$subject alternatives" to "What alternatives fit the same goal as $subject, and what trade-offs matter most?"
            primary == ReplyFocus.PRACTICAL && troubleshooting ->
                "First check" to "What should I check first to diagnose the problem with $subject?"
            primary == ReplyFocus.PRACTICAL && setup ->
                "$subject example" to "What is the simplest working example for $subject?"
            primary == ReplyFocus.VERIFY ->
                "Check $subject" to "What quick check would confirm the result for $subject?"
            troubleshooting -> "Test $subject" to "What test would narrow down the cause of the issue with $subject?"
            comparing -> "$subject trade-offs" to "When would $subject be the better choice, and what would change that decision?"
            setup -> "Verify $subject" to "How can I verify that $subject is working as intended, and what result should I expect?"
            researching -> "$subject evidence" to "Which findings about $subject have the strongest evidence, and where is it still limited?"
            else -> return null
        }
        return DynamicActionOption(ChatResponseActionParser.generateShortLabel(label, null), question, iconType = ActionIconType.EXPLAIN)
    }
}
