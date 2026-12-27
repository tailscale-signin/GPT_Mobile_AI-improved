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
    private val format = Regex(
        """(?i)\b(?:verbatim|exact format|just the answer|translate|(?:json|csv|xml|tsv|yaml|code|translation)(?: output)? only|""" +
            """(?:only|just) (?:valid |raw |plain )?(?:json|csv|xml|tsv|yaml|code)|""" +
            """(?:exactly|at most|no more than|in|under) (?:\d+|one|two|three) (?:words?|characters?|sentences?|lines?|bullet points?))\b"""
    )
    private val optOut = Regex(
        """(?i)\b(?:no|without|skip|avoid|omit|do(?: not|n['’]t) (?:add|include|ask|offer|suggest|show)) """ +
            """(?:(?:any|extra|more|further|suggested) ){0,2}(?:follow[- ]?ups?|suggestions?|questions?|replies|reply buttons)\b"""
    )
    private val personal = Regex("""(?i)\b(?:my|our) (?:[\p{L}\d.-]+\s+){0,2}(?:account|budget|salary|address|phone|tablet|laptop|computer|desktop|device|location|subscription|plan|version|company|branch|repository|repo|team|children|family|diagnosis)\b""")
    private val numbers = Regex("""\b\d+(?:[.,]\d+)*\b""")
    private val deviceClaim = Regex("""\b(?i:(?:my|our)\s+(?:(?:new|old|current|existing|previous|work|personal) )?)[\p{L}\d-]*[\p{Lu}\d][\p{L}\d-]*\b""")
    private val noAnswer = Regex("""(?i)\b(?:i (?:need more|couldn['’]t|cannot|can['’]t|was unable to)|unable to (?:complete|verify|access)|tool (?:failed|unavailable)|waiting for (?:approval|permission))\b""")
    private val decision = Regex("""(?i)\b(?:compare|versus|vs\.?|difference between|choose between|trade-offs?|instead of|whereas|compared (?:with|to))\b""")
    private val comparisonLink = Regex("""(?i)\s+(?:vs\.?|versus|and|or|with|to|against)\s+""")
    private val explaining = Regex("""(?i)\b(?:(?:what|how) (?:is|are|does)|explain|describe|why does)\b""")
    private val properWord = Regex("""\b(?:[A-Z][a-zA-Z\d]{2,}|[a-z][A-Z][a-zA-Z\d]+)\b""")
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

    private fun focusOf(prompt: String) = focusPatterns.firstOrNull { it.second.containsMatchIn(prompt) }?.first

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
        policy: ReplyPolicy,
        supplementSingle: Boolean = false
    ): List<DynamicActionOption> {
        if (offers.isEmpty() && (!allowFallback || request.isBlank() || body.length < 96)) return emptyList()
        if (format.containsMatchIn(request) || optOut.containsMatchIn(request) || noAnswer.containsMatchIn(body.takeLast(480))) return emptyList()
        val knownNumbers = numbers.findAll("$request $body").map { it.value }.toSet()
        val statedClaims = (personal.findAll(request) + deviceClaim.findAll(request)).map { it.value.lowercase() }.toSet()
        fun unsupported(prompt: String) = (personal.findAll(prompt) + deviceClaim.findAll(prompt)).any { it.value.lowercase() !in statedClaims } ||
            numbers.findAll(prompt).any { it.value !in knownNumbers }

        // Explicit alternatives are one decision. Keep the original order and never offer "Ask all".
        if (offers.any { it.isOption }) {
            val options = offers.filter { it.isOption }
            return if (options.size in 2..4 && options.none { unsupported(it.actionPrompt) }) options else emptyList()
        }
        val goal = terms(request)
        val facts = terms(body)
        val known = facts + goal
        // A shared platform name alone is weak support for a different subject.
        // Require a second anchor when a question introduces several new concepts.
        val namedContext = if (offers.isNotEmpty() && goal.count { it in facts && it !in genericOverlap } > 1) {
            val names = properWord.findAll("$request $body").take(96).joinToString(" ") { it.value }
            terms(names).intersect(goal).intersect(facts)
        } else {
            emptySet()
        }
        val candidates = offers.mapNotNull { action ->
            val prompt = action.actionPrompt
            val tokens = terms(prompt)
            val shared = tokens.intersect(known)
            if (unsupported(prompt) || (known.isNotEmpty() && shared.isEmpty())) return@mapNotNull null
            val anchors = shared - genericOverlap
            if (prompt.endsWith('?') && anchors.isEmpty()) return@mapNotNull null
            if (anchors.size == 1 && anchors.first() in namedContext && tokens.count { it !in known && it !in genericOverlap } >= 2) return@mapNotNull null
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
            val focus = focusOf(prompt)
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
        // An Instant answer may contain just one question. A higher setting can add
        // one distinct angle without asking the provider to rewrite the answer.
        val single = selected.singleOrNull()
        if (supplementSingle && policy.limit > 1 && single != null && single.focus != policy.focus.first()) {
            val extra = localQuestion(request, body, goal, policy)
            if (extra != null &&
                (single.focus == null || focusOf(extra.actionPrompt) != single.focus) &&
                !extra.label.equals(single.action.label, ignoreCase = true) &&
                !similar(single.terms, terms(extra.actionPrompt)) &&
                !body.contains(extra.actionPrompt, ignoreCase = true) &&
                !request.contains(extra.actionPrompt, ignoreCase = true) &&
                !unsupported(extra.actionPrompt) &&
                ChatResponseActionParser.answerRequest(extra.actionPrompt) != null
            ) {
                return listOf(extra, single.action)
            }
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

    /** Bind the alternatives on either side of the user's connector. Other names can describe the platform or use case. */
    private fun comparison(request: String, subjects: List<String>, focus: ReplyFocus): DynamicActionOption? {
        val text = request.replace("**", "").replace("`", "")
        val links = comparisonLink.findAll(text).take(48).sortedByDescending { it.value.trim().startsWith("v", ignoreCase = true) }
        for (link in links) {
            val before = text.substring(0, link.range.first)
            val after = text.substring(link.range.last + 1)
            val left = subjects.firstOrNull {
                before.endsWith(it, ignoreCase = true) && before.getOrNull(before.length - it.length - 1)?.isLetterOrDigit() != true
            } ?: continue
            val right = subjects.firstOrNull {
                after.startsWith(it, ignoreCase = true) && after.getOrNull(it.length)?.isLetterOrDigit() != true
            } ?: continue
            if (left.equals(right, ignoreCase = true)) continue
            val (angle, question) = when (focus) {
                ReplyFocus.PRACTICAL -> "Example" to "What is a simple example of the same task using $left and $right?"
                ReplyFocus.VERIFY -> "Quick test" to "What quick test would help me choose between $left and $right?"
                ReplyFocus.EXPLAIN -> "Key difference" to "Which difference between $left and $right matters most for this use case, and why?"
                ReplyFocus.COMPARE -> "Trade-offs" to "When would $left be a better fit than $right, and when would the trade-off reverse?"
                ReplyFocus.EVIDENCE -> "Evidence" to "What evidence would support choosing $left over $right, and what are its limits?"
                ReplyFocus.CHALLENGE -> "Assumptions" to "Which constraint would change the choice between $left and $right, and how could I test it?"
            }
            val label = "$angle · $left vs $right"
            return DynamicActionOption(label, question, iconType = ActionIconType.EXPLAIN)
        }
        return null
    }

    /** Only form a question around an actual named or emphasized subject. Never copy free-form user text. */
    private fun localQuestion(request: String, body: String, goal: Set<String>, policy: ReplyPolicy): DynamicActionOption? {
        if (body.length < 96 || body.last() !in ".!" || goal.isEmpty()) return null
        if (sentence.findAll(body).take(3).count() < 3) return null
        val subjects = marked.findAll(body).map { it.groupValues[1] } + named.findAll(body).map { it.value } + properWord.findAll(body).map { it.value }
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
                !explaining.matches(phrase) &&
                request.contains(phrase, ignoreCase = true)
        }.distinctBy { it.lowercase() }.sortedByDescending { it.length }.toList()
        val subject = matched.firstOrNull() ?: return null
        val troubleshooting = problem.containsMatchIn(request)
        val comparing = decision.containsMatchIn(request)
        val setup = howTo.containsMatchIn(request)
        val researching = evidence.containsMatchIn(request)
        val primary = policy.focus.first()
        if (comparing) return comparison(request, matched, primary)
        if (!troubleshooting && !setup && !researching && !explaining.containsMatchIn(request)) return null
        val (label, question) = when {
            primary == ReplyFocus.CHALLENGE && troubleshooting ->
                "Rule out causes" to "Which test would rule out the most likely explanation for the problem with $subject?"
            primary == ReplyFocus.CHALLENGE ->
                "$subject assumptions" to "Under what conditions would the advice about $subject change, and how could I check for them?"
            primary == ReplyFocus.EVIDENCE && troubleshooting ->
                "$subject evidence" to "What evidence would distinguish the likely causes of the problem with $subject?"
            primary == ReplyFocus.EVIDENCE ->
                "$subject evidence" to "Which claims about $subject are best supported, and which still need verification?"
            primary == ReplyFocus.COMPARE ->
                "$subject alternatives" to "What alternatives fit the same goal as $subject, and what trade-offs matter most?"
            primary == ReplyFocus.PRACTICAL && troubleshooting ->
                "First check" to "What should I check first to diagnose the problem with $subject?"
            primary == ReplyFocus.PRACTICAL && setup ->
                "$subject example" to "What is the simplest working example for $subject?"
            primary == ReplyFocus.PRACTICAL ->
                "$subject example" to "What is one practical example of $subject?"
            primary == ReplyFocus.VERIFY ->
                "Check $subject" to "What quick check would confirm the result for $subject?"
            troubleshooting -> "Test $subject" to "What test would narrow down the cause of the issue with $subject?"
            setup -> "Verify $subject" to "How can I verify that $subject is working as intended, and what result should I expect?"
            researching -> "$subject findings" to "How do the findings about $subject support the conclusion, step by step?"
            else -> "Explain $subject" to "How does $subject work in a concrete example, step by step?"
        }
        return DynamicActionOption(ChatResponseActionParser.generateShortLabel(label, null), question, iconType = ActionIconType.EXPLAIN)
    }
}
