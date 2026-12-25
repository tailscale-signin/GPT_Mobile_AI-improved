package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation
import java.util.Locale

/**
 * Turns the findings a run already published into one short paragraph.
 *
 * It never calls a model and never adds a claim: every sentence is a recorded finding, or a count of
 * steps that did not finish. The length is chosen for two to five lines on a phone.
 */
internal object PreviewSummaryEngine {
    const val MINIMUM_SENTENCES = 2
    const val MAXIMUM_SENTENCES = 5

    /** About five lines of body text on a phone. */
    const val MAXIMUM_CHARACTERS = 210

    /** Shorter text would fill one line. Two short sentences then get a line each. */
    private const val ONE_LINE = 50

    /** @param communicated normalized sentences of earlier summaries and of the visible answer */
    fun summarize(groupId: String, activities: List<MiniPreviewActivity>, state: PreviewTaskState, communicated: CommunicatedText): PreviewSummary? {
        if (!state.settled || state == PreviewTaskState.CANCELLED) return null
        val seen = LinkedHashSet<String>()
        val candidates = ArrayList<Pair<String, String>>()
        activities.asSequence().filter { it.finding }.forEach { finding ->
            sentences(finding.detail.orEmpty()).forEach { sentence ->
                val key = normalized(sentence)
                if (useful(sentence) && !communicated.contains(sentence) && seen.none { it == key || key in it }) {
                    // A later, longer statement of the same fact replaces the shorter one.
                    seen.filter { it in key }.forEach { shorter ->
                        seen.remove(shorter)
                        candidates.removeAll { normalized(it.first) == shorter }
                    }
                    seen += key
                    candidates += sentence to finding.id
                }
            }
        }
        if (candidates.isEmpty()) return null
        if (candidates.size < MINIMUM_SENTENCES) obstacle(activities)?.let { candidates += it }
        val selected = select(candidates)
        val text = lines(selected.map { it.first }) ?: return null
        return PreviewSummary(
            id = "$groupId:summary",
            groupId = groupId,
            text = text,
            evidence = selected.map { it.second }.distinct(),
            fingerprint = normalized(text)
        )
    }

    /** Whole sentences of a finished text that the reader has not seen yet, or null when too little is left. */
    fun fitted(text: String, communicated: CommunicatedText = CommunicatedText()): String? {
        val kept = ArrayList<String>()
        sentences(text).filter { it.length <= MAXIMUM_CHARACTERS && !communicated.contains(it) }.forEach { sentence ->
            if (kept.size < MAXIMUM_SENTENCES && kept.sumOf { it.length + 1 } + sentence.length <= MAXIMUM_CHARACTERS) kept += sentence
        }
        return lines(kept)
    }

    private fun lines(sentences: List<String>): String? {
        val text = sentences.joinToString(" ")
        return when {
            text.length > ONE_LINE -> text
            sentences.size >= MINIMUM_SENTENCES -> sentences.joinToString("\n")
            else -> null
        }
    }

    fun firstSentence(text: String): String = sentences(text).firstOrNull() ?: text.lineSequence().firstOrNull(String::isNotBlank).orEmpty().trim()

    /** An opening promise states intent. It is not a finding, whoever wrote it. */
    fun isOpening(text: String): Boolean = sentences(text).let { parts -> parts.isNotEmpty() && parts.all { intention.containsMatchIn(it) } }

    /** Prose only. Tables, code and headings stay in the timeline, where there is room for them. */
    fun sentences(text: String): List<String> {
        val prose = fencedCode.replace(text, "\n").lineSequence()
            .map(String::trim)
            .filterNot { it.isEmpty() || it.startsWith("|") || it.startsWith("#") || it.startsWith("![") || rule.matches(it) }
            .map { line -> listMarker.replace(line, "").replace(link, "$1").replace(emphasis, "").trim() }
            .filter(String::isNotEmpty)
        val result = ArrayList<String>()
        val pending = StringBuilder()
        fun close() {
            val value = pending.toString().trim()
            pending.setLength(0)
            if (value.isNotEmpty()) split(value).forEach { result += finished(it) }
        }
        prose.forEach { line ->
            if (pending.isNotEmpty()) pending.append(' ')
            pending.append(line)
            // Each complete line or list entry is its own statement; wrapped prose continues.
            if (line.last() in terminal || line.length < WRAPPED_LINE) close()
        }
        close()
        return result.filter { sentence -> sentence.any(Char::isLetter) }
    }

    fun normalized(text: String): String = GitHubProgressPresentation.summaryKey(text).filter { it.isLetterOrDigit() || it == ' ' || it in "./_-#" }
        .trim().trimEnd('.')

    private fun split(text: String): List<String> {
        val parts = ArrayList<String>()
        var start = 0
        sentenceEnd.findAll(text).forEach { match ->
            val head = text.substring(start, match.range.first + 1)
            if (abbreviation.containsMatchIn(head)) return@forEach
            parts += text.substring(start, match.range.first + match.groupValues[1].length)
            start = match.range.last + 1
        }
        parts += text.substring(start)
        return parts.map(String::trim).filter(String::isNotEmpty)
    }

    private fun finished(sentence: String): String {
        val value = sentence.replace(whitespace, " ").trim().trimEnd(':', ';', ',', '…').trim()
        return if (value.isNotEmpty() && value.last() !in terminal) "$value." else value
    }

    private fun useful(sentence: String): Boolean = sentence.length in 12..MAXIMUM_CHARACTERS &&
        !intention.containsMatchIn(sentence) &&
        !narration.containsMatchIn(sentence) &&
        !GitHubProgressPresentation.isEmptySummary(sentence) &&
        !GitHubProgressPresentation.isGenericProgress(sentence)

    private fun obstacle(activities: List<MiniPreviewActivity>): Pair<String, String>? {
        val steps = activities.filter { it.toolName != null }
        val failed = steps.filter { it.state == PreviewTaskState.FAILED && !it.recovered }
        if (failed.isEmpty() || steps.size < 2) return null
        val reason = failed.mapNotNull { it.detail }.distinct().singleOrNull()?.takeIf { it != PreviewFailureText.explain(null) }
        val count = if (failed.size == 1) "One of the ${steps.size} steps" else "${failed.size} of the ${steps.size} steps"
        return (if (reason == null) "$count did not finish." else "$count did not finish: ${reason.replaceFirstChar { it.lowercase(Locale.ROOT) }}") to failed.first().id
    }

    /** Keep the order, prefer outcomes and caveats, and drop whole sentences rather than parts of one. */
    private fun select(candidates: List<Pair<String, String>>): List<Pair<String, String>> {
        val ranked = candidates.indices.sortedWith(compareByDescending<Int> { weight(candidates[it].first) }.thenByDescending { it })
        val chosen = ranked.take(MAXIMUM_SENTENCES).toMutableList()
        while (chosen.size > 1 && chosen.sumOf { candidates[it].first.length + 1 } > MAXIMUM_CHARACTERS) chosen.removeAt(chosen.lastIndex)
        return chosen.sorted().map(candidates::get)
    }

    private fun weight(sentence: String): Int =
        (if (caveat.containsMatchIn(sentence)) 3 else 0) +
            (if (outcome.containsMatchIn(sentence)) 2 else 0) +
            (if (specific.containsMatchIn(sentence)) 1 else 0)

    private const val WRAPPED_LINE = 60
    private val terminal = charArrayOf('.', '!', '?')
    private val whitespace = Regex("\\s+")
    private val fencedCode = Regex("(?s)```.*?(?:```|$)")
    private val rule = Regex("[-*_=]{3,}")
    private val listMarker = Regex("^(?:[-*+•]|\\d{1,3}[.)]|>|\\[[ xX]])\\s+(?:\\[[ xX]]\\s+)?")
    private val link = Regex("\\[([^]\\n]+)]\\([^)\\n]*\\)")
    private val emphasis = Regex("\\*{1,3}|`+|(?<![A-Za-z0-9])_{1,2}(?=\\S)|(?<=\\S)_{1,2}(?![A-Za-z0-9])")
    private val sentenceEnd = Regex("([.!?][\"”’)]?)\\s+(?=[\"“‘(]?[\\p{Lu}\\d])")
    private val abbreviation = Regex("(?i)(?:^|[\\s(])(?:e\\.g|i\\.e|vs|etc|approx|no|fig|dr|mr|mrs|ms|st|inc|ltd|co)\\.$|(?:^|\\s)\\p{Lu}\\.$")
    private val intention = Regex("(?i)^(?:next,?\\s+)?(?:i[’']ll|i will|i[’']m going to|i am going to|let me|now i|i plan to|next i)\\b")
    private val narration = Regex("(?i)\\breturned a result(?: for inspection)?\\b|\\bis available from saved results\\b|^the remaining task still needs verification")
    private val caveat = Regex("(?i)\\b(?:not|no|never|failed|failing|failure|missing|blocked|unverified|pending|incomplete|unavailable|error|cannot|could not|only|until|however|but)\\b")
    private val outcome = Regex("(?i)\\b(?:found|confirmed|identified|caused|causes|because|passed|completed|shows?|indicates?|requires?|contains?|fixed|resolved|points to|returned|matches)\\b")
    private val specific = Regex("\\d|[A-Za-z0-9_/-]+\\.[A-Za-z]{1,5}\\b|#\\d+")
}

/** What the user can already read. A sentence counts as said when its wording or its content is there. */
internal class CommunicatedText private constructor(private val texts: ArrayList<String>, private val wordSets: ArrayList<Set<String>>) {
    constructor(answer: String? = null) : this(ArrayList(), ArrayList()) {
        answer?.takeIf(String::isNotBlank)?.let(::add)
    }

    /** Lets one parsed answer serve every later projection. */
    fun branch(): CommunicatedText = CommunicatedText(ArrayList(texts), ArrayList(wordSets))

    fun add(text: String) {
        texts += PreviewSummaryEngine.normalized(text)
        PreviewSummaryEngine.sentences(text).forEach { wordSets += words(it) }
    }

    fun contains(sentence: String): Boolean {
        val key = PreviewSummaryEngine.normalized(sentence)
        if (key.isEmpty() || texts.any { key in it }) return true
        val words = words(sentence)
        if (words.size < MINIMUM_WORDS) return false
        return wordSets.any { said -> words.count(said::contains) >= words.size * SIMILAR }
    }

    /** Numbers and negation stay, so a different result is never treated as a repeat. */
    private fun words(sentence: String): Set<String> = wordPattern.findAll(sentence.lowercase(Locale.ROOT)).map { it.value }
        .filter { it.length > 3 || it.any(Char::isDigit) || it in negations }.toSet()

    private companion object {
        const val MINIMUM_WORDS = 4
        const val SIMILAR = 0.9
        val wordPattern = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}_./#-]*")
        val negations = setOf("not", "no")
    }
}
