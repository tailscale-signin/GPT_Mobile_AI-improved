package dev.chungjungsoo.gptmobile.data.agent

/**
 * Engine 16. The controller sizes an initial wave of optional work. It cannot gain
 * authority, extend a deadline, discharge a criterion or admit a provider call.
 * Keep it deterministic and free of Android dependencies so the same policy can
 * be exercised by the offline benchmark and by the live execution owners.
 */
internal object AdaptiveIntelligenceController {
    data class Task(
        val simple: Boolean,
        val complex: Boolean,
        val fresh: Boolean,
        val highRisk: Boolean,
        val ambiguous: Boolean,
        val research: Boolean,
        val analytical: Boolean,
        val objectives: Int,
        val explicitDepth: Boolean
    )

    data class Allocation(
        val searches: Int,
        val reads: Int,
        val concurrency: Int,
        val reviewTokens: Int,
        val answerTokens: Int,
        val targetMillis: Int
    )

    // Scan the prompt once instead of searching a long alternation for every
    // dimension. No prompt or classification is shared between conversations.
    private const val FRESH = 1
    private const val RISK = 2
    private const val AMBIGUOUS = 4
    private const val EVIDENCE = 8
    private const val ANALYSIS = 16
    private const val DEPTH = 32

    private val flags = buildMap<String, Int> {
        fun group(flag: Int, words: String) = words.split(' ').forEach { put(it, (get(it) ?: 0) or flag) }
        group(FRESH, "current currently latest live now today yesterday tonight recent forecast weather price prices score scores hoje agora atual actuel")
        group(RISK, "medicine medicines prescription dose drugs drug poison children medical mothers mother clinical patient patients symptoms symptom treatment health dosage medication safety safe legal laws law court financial stocks stock tax taxes election dead alive died die risks risk security credentials credential delete publish deploy merge payment emergency emergencies saúde santé")
        group(AMBIGUOUS, "this that there it they he she here my our your his her hers their theirs its ours yours them these those previous same above someone somebody anyone anybody uncertain might ambiguous")
        group(EVIDENCE, "search research investigate source sources cite verify studies evidence papers paper documentation references reference confirm")
        group(ANALYSIS, "context background chronology significance impact consequences causes why compare versus vs contrast difference differences rank evaluate analyse analyze explain implications implication model prove derive solve calculate estimate debug implement fix design plan review decide")
        group(DEPTH, "detail detailed depth deep exhaustive comprehensive thorough all every list multiple several independent citations sources table chart graph export report json exactly")
    }
    private val lookup = Regex("""^(?:please\s+)?(?:who|what|when|where|which|how (?:many|much|old|far|tall|long)|is|are|was|were|find|look up|search(?: for)?|quem|qual|quando|onde|qui|quel(?:le)?|quand|où)\b""")
    private val joins = setOf("and", "then", "also", "plus", "or", "versus")
    private val counts = setOf("words", "word", "examples", "example", "results", "result", "items", "item", "pages", "page")

    fun classify(prompt: String): Task {
        val text = prompt.take(12_000).trim().lowercase(java.util.Locale.ROOT)
        var dimensions = 0
        var objectives = 0
        var previous = ""
        var separated = false
        var i = 0
        while (i < text.length) {
            if (!text[i].isLetterOrDigit()) {
                if (text[i] in "?;\n") separated = true
                i++
                continue
            }
            val start = i++
            while (i < text.length && text[i].isLetterOrDigit()) i++
            val word = text.substring(start, i)
            if (objectives == 0 || separated || previous in joins) objectives = minOf(16, objectives + 1)
            separated = false
            dimensions = dimensions or (flags[word] ?: 0)
            if (word.startsWith("pregnan") ||
                word.startsWith("diagnos") ||
                word.startsWith("vulnerabilit") ||
                word.startsWith("invest") &&
                !word.startsWith("investigat") ||
                previous == "passed" &&
                word == "away"
            ) {
                dimensions = dimensions or RISK
            }
            if (word.startsWith("contradict") ||
                word.startsWith("disput") ||
                word.startsWith("recommend") ||
                previous == "trade" &&
                word.startsWith("off")
            ) {
                dimensions = dimensions or ANALYSIS
            }
            if (previous == "as" && word == "of" || word == "aujourd") dimensions = dimensions or FRESH
            if (previous == "look" && word == "up" || previous == "fact" && word == "check") dimensions = dimensions or EVIDENCE
            if (word in counts && previous.firstOrNull()?.isDigit() == true) dimensions = dimensions or DEPTH
            previous = word
        }
        fun has(flag: Int) = dimensions and flag != 0
        val fresh = has(FRESH) || "this week" in text || "this month" in text || "this year" in text || "up-to-date" in text || "up to date" in text
        val explicitDepth = has(DEPTH) || "step-by-step" in text || "step by step" in text || "```" in text || "://" in text
        val complex = has(RISK) || explicitDepth || objectives > 1 || has(ANALYSIS) || prompt.length > 240
        val simple = !complex &&
            !has(AMBIGUOUS) &&
            text.length in 5..160 &&
            lookup.containsMatchIn(text) &&
            text.none { it in "\r\n:;/" } &&
            text.count { it == '?' } <= 1
        return Task(simple, complex, fresh, has(RISK), has(AMBIGUOUS), fresh || has(EVIDENCE), has(ANALYSIS), objectives, explicitDepth)
    }

    /** Empirical time goals are scheduling hints. They never cap required verification. */
    fun allocate(task: Task, level: String): Allocation {
        val limits = when (level) {
            "INSTANT" -> Allocation(2, 2, 1, 0, 1_024, 5_000)
            "FAST" -> Allocation(3, 4, 2, 768, 2_048, 15_000)
            "MEDIUM" -> Allocation(5, 5, 3, 896, 3_072, 30_000)
            "BALANCED" -> Allocation(6, 5, 3, 1_024, 4_096, 45_000)
            "DEEP" -> Allocation(12, 12, 4, 2_048, 8_192, 180_000)
            "PRO" -> Allocation(32, 100, 6, 4_096, 16_384, 900_000)
            "ULTRA" -> Allocation(32, 100, 12, 4_096, 16_384, 900_000)
            else -> error("Unknown intelligence level")
        }
        return if (task.simple) simpleAllocation(level) else limits
    }

    fun simpleAllocation(level: String): Allocation = when (level) {
        "INSTANT" -> Allocation(1, 1, 1, 0, 512, 3_000)
        "FAST" -> Allocation(1, 2, 2, 512, 1_024, 6_000)
        "MEDIUM" -> Allocation(2, 3, 2, 576, 1_536, 9_000)
        "BALANCED" -> Allocation(2, 3, 3, 640, 2_048, 12_000)
        "DEEP" -> Allocation(2, 4, 4, 768, 2_048, 20_000)
        "PRO" -> Allocation(3, 5, 4, 1_024, 2_048, 30_000)
        "ULTRA" -> Allocation(6, 10, 10, 1_024, 2_048, 30_000)
        else -> error("Unknown intelligence level")
    }

    /** Optional exploration after the core evidence has been obtained. These
     * targets do not replace the accepted deadline, source requirements or grants. */
    data class LookupWindow(val optionalPages: Int, val answerTargetMillis: Long)

    fun lookupWindow(level: String): LookupWindow = when (level) {
        "INSTANT" -> LookupWindow(2, 3_000L)
        "FAST" -> LookupWindow(3, 5_000L)
        "MEDIUM" -> LookupWindow(4, 6_500L)
        "BALANCED" -> LookupWindow(5, 8_000L)
        "DEEP" -> LookupWindow(8, 12_000L)
        "PRO" -> LookupWindow(12, 18_000L)
        "ULTRA" -> LookupWindow(16, 15_000L)
        else -> error("Unknown intelligence level")
    }

    enum class Action { FINISH, VERIFY_CONFLICT, FILL_GAP, CHANGE_SOURCE, DELIVER_PARTIAL, CONTINUE }

    data class Progress(
        val requirements: Int,
        val supported: Int,
        val conflicts: Int,
        val stale: Int,
        val stagnantWaves: Int,
        val callsLeft: Int,
        val millisLeft: Long,
        val answerReserveMillis: Long,
        val independentCheckPending: Boolean
    )

    /** Only the evidence owner may count supported requirements. Missing proof remains a gap. */
    fun next(progress: Progress): Action = with(progress) {
        require(requirements > 0 && supported in 0..requirements)
        require(conflicts >= 0 && stale >= 0 && stagnantWaves >= 0 && answerReserveMillis >= 0)
        when {
            supported == requirements && conflicts == 0 && stale == 0 && !independentCheckPending -> Action.FINISH
            callsLeft <= 0 || millisLeft <= answerReserveMillis || stagnantWaves >= 3 -> Action.DELIVER_PARTIAL
            stagnantWaves >= 2 -> Action.CHANGE_SOURCE
            conflicts > 0 -> Action.VERIFY_CONFLICT
            supported < requirements || stale > 0 -> Action.FILL_GAP
            else -> Action.CONTINUE
        }
    }

    private val topicTerms = Regex("""[\p{L}\p{N}]+""")
    private val questionWords = setOf("what", "where", "when", "how", "the", "are", "has", "was", "were", "is", "in", "to", "of", "for", "on", "does", "do", "and", "from", "which", "who", "please", "a", "an", "latest", "current", "today")
    private val requestConstraint = Regex("""(?i)\b(?:never|always|avoid|keep|only|use|without|include|exclude|prefer|format|remember|must|should|don't|do not|answer|reply|call|language|example|important|instead|require\w*|constraint\w*|correction|however|actually|wrong)\b""")

    /**
     * Further reduce history only for a self-contained, optional factual check.
     * The primary request and the persisted history never change. Preserve the
     * first and latest exchanges, requests with instructions, ambiguous turns,
     * and every turn matching even one subject term. Unknown formats stay in.
     */
    fun redundantForReview(prompt: String, history: List<Pair<String, String>>): Set<Int> {
        if (history.size !in 4..128 || !classify(prompt).simple) return emptySet()
        fun terms(text: String) = topicTerms.findAll(text.lowercase()).map { it.value }.filterNot { it in questionWords }
        val topics = terms(prompt).toSet()
        if (topics.isEmpty()) return emptySet()
        return (1 until history.lastIndex).filterTo(mutableSetOf()) { i ->
            val (question, answer) = history[i]
            question.endsWith('?') &&
                question.length <= 160 &&
                answer.length in 1..8192 &&
                classify(question).simple &&
                !requestConstraint.containsMatchIn(question) &&
                !requestConstraint.containsMatchIn(answer) &&
                terms(question).none { it in topics } &&
                terms(answer).none { it in topics }
        }
    }

    /** Spend more of the accepted review envelope after a correction or an
     * evidence gap. Short, supported answers leave room for the final writer. */
    fun reviewBudget(ceiling: Int, candidateChars: Int, evidenceChars: Int, unresolved: Boolean): Int {
        require(ceiling > 0 && candidateChars >= 0 && evidenceChars >= 0)
        if (unresolved || evidenceChars == 0 || candidateChars > 1_600 || evidenceChars > 8_000) return ceiling
        val estimate = 512 + candidateChars / 4 + evidenceChars / 32
        return minOf(ceiling, estimate.coerceAtLeast(768))
    }
}
