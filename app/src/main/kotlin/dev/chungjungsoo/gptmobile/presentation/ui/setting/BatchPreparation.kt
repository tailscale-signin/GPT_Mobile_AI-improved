package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.BATCH_MODE_MAX_CHARS
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.MAX_BATCH_DRAFT_ROWS
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptRow
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptText
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.json.Json

// Effort controls local preparation and the explicit planner request. Never change raw prompts or destinations here.
internal fun batchEffort(level: Int) = IntelligenceEffort.entries[level.coerceIn(0, IntelligenceEffort.entries.lastIndex)]

internal val IntelligenceEffort.batchGuidance: String
    get() = when (this) {
        IntelligenceEffort.INSTANT -> "Check duplicates, missing values and dependencies"
        IntelligenceEffort.FAST -> "Preview cleanup and flag similar wording"
        IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> "Group similar prompts and suggest a template"
        IntelligenceEffort.DEEP -> "Check standalone context and expected output format"
        IntelligenceEffort.PRO -> "Plan, check coverage, compare costs and analyse results"
        IntelligenceEffort.ULTRA -> "Compare plans, test edge cases and flag conflicting answers"
    }

internal fun batchPlannerRequest(goal: String, count: Int, level: Int): String? {
    if (goal.isBlank() || goal.length > 8192 || count !in 1..100) return null
    val effort = batchEffort(level)
    return buildString {
        append("Create exactly $count independent prompts for the objective below. ")
        append("Return plain text, one prompt per line, without numbering, bullets, code fences or commentary. ")
        append("Never ask a prompt to refer to a previous result. Do not perform the tasks. ")
        if (effort.rank >= IntelligenceEffort.FAST.rank) append("Remove duplicates and fix ambiguous wording. ")
        if (effort.rank >= IntelligenceEffort.BALANCED.rank) append("Group related topics and use consistent wording for similar tasks. ")
        if (effort.rank >= IntelligenceEffort.DEEP.rank) append("Resolve dependencies by restating necessary context. Include constraints and output format. ")
        if (effort.isProOrUltra) append("Check coverage against the objective and specify verifiable acceptance criteria in every prompt. ")
        if (effort == IntelligenceEffort.ULTRA) append("Compare alternative decompositions, cover edge cases and audit for overlap before returning the strongest set. ")
        append("Objective: ")
        append(goal.lineSequence().joinToString(" ") { it.trim() })
    }
}

/** Reject the entire expansion on overflow. Bound repeated replacements before allocating them. */
internal fun expandBatchTemplate(instruction: String, subjects: String): String? {
    val prefix = instruction.trim()
    if (prefix.isEmpty() || prefix.length > 8192 || prefix.any { it == '\r' || it == '\n' } || subjects.length > BATCH_MODE_MAX_CHARS) return null
    val marker = "{subject}"
    val slots = prefix.windowedSequence(marker.length).count { it == marker }
    val result = StringBuilder()
    for (line in subjects.lineSequence()) {
        val subject = line.trim()
        if (subject.isEmpty()) continue
        val size = if (slots == 0) prefix.length + 1L + subject.length else prefix.length + slots.toLong() * (subject.length - marker.length)
        if (result.length.toLong() + size + (if (result.isEmpty()) 0 else 1) > BATCH_MODE_MAX_CHARS) return null
        if (result.isNotEmpty()) result.append('\n')
        if (slots > 0) result.append(prefix.replace(marker, subject)) else result.append(prefix).append(' ').append(subject)
    }
    return result.toString().takeIf { it.isNotBlank() }
}

private val terms = Regex("""[\p{L}\p{N}]+""")
private val linkage = Regex("""\b(previous (answer|result|response|row|prompt)|as above|from (step|row) \d+|the above|last response)\b""", RegexOption.IGNORE_CASE)
private val unfinished = Regex("""\{subject\}|\{\{[^{}]{1,80}\}\}|\[(insert|todo)[^\]]{0,60}\]""", RegexOption.IGNORE_CASE)

internal data class BatchChecks(
    val count: Int,
    val duplicates: List<Int>,
    val similar: List<Int>,
    val groups: Int,
    val example: String?,
    val dependent: List<Int>,
    val placeholders: List<Int>,
    val unclear: List<Int>,
    val longRows: List<Int> = emptyList()
)

internal fun BatchChecks.issueAt(line: Int): String? = when (line) {
    in placeholders -> "Missing value"
    in dependent -> "Needs context"
    in duplicates -> "Duplicate"
    in longRows -> "Check length"
    in similar -> "Similar wording"
    in unclear -> "Check details"
    else -> null
}

/** Only identical rows can be dropped. Fuzzy matches and dependencies remain advisory. */
internal fun checkBatch(text: String, level: Int): BatchChecks {
    val effort = batchEffort(level)
    val seen = HashSet<String>()
    val formatted = HashSet<String>()
    val partial = HashMap<String, String>()
    val stems = linkedMapOf<String, Int>()
    val repeated = mutableListOf<Int>()
    val similar = mutableListOf<Int>()
    val dependent = mutableListOf<Int>()
    val placeholders = mutableListOf<Int>()
    val unclear = mutableListOf<Int>()
    val longRows = mutableListOf<Int>()
    var count = 0
    text.lineSequence().forEachIndexed { index, raw ->
        val row = raw.trim()
        if (row.isEmpty()) return@forEachIndexed
        count++
        val id = index + 1
        if (!seen.add(raw)) {
            repeated.add(id)
        } else if (effort.rank >= IntelligenceEffort.FAST.rank) {
            val key = terms.findAll(row.lowercase()).joinToString(" ") { it.value }
            val words = key.split(' ')
            val near = if (words.size in 6..160) {
                val start = "first:" + words.take(3).joinToString(" ")
                val end = "last:" + words.takeLast(3).joinToString(" ")
                val a = partial.put(start, key)
                val b = partial.put(end, key)
                listOfNotNull(a, b).any { prior ->
                    val other = prior.split(' ')
                    words.size == other.size && words.indices.count { words[it] != other[it] } <= 1
                }
            } else {
                false
            }
            if (key.isNotEmpty() && (!formatted.add(key) || near)) similar.add(id)
        }
        if (effort.rank >= IntelligenceEffort.BALANCED.rank) {
            val stem = row.substringBefore(' ').lowercase()
            stems[stem] = (stems[stem] ?: 0) + 1
        }
        if (linkage.containsMatchIn(row)) dependent.add(id)
        if (unfinished.containsMatchIn(row)) placeholders.add(id)
        if (row.length > 8192) longRows.add(id)
        if (effort == IntelligenceEffort.ULTRA && row.length < 8) unclear.add(id)
    }
    val common = stems.maxByOrNull { it.value }?.takeIf { it.value > 1 }?.key
    val groups = if (effort.rank >= IntelligenceEffort.BALANCED.rank) batchTopics(text).size else 0
    return BatchChecks(count, repeated, similar, groups, common, dependent, placeholders, unclear, longRows)
}

private val instructionWords = setOf(
    "what", "how", "for", "with", "from", "into", "about", "the", "and", "this", "that", "these", "each", "are", "can",
    "check", "write", "find", "name", "explain", "review", "compare", "inspect", "answer", "give", "show", "list", "make",
    "return", "only", "please", "should", "using", "json", "format", "table", "create", "provide", "summarize", "describe"
)

private fun subjectTerms(text: String): Set<String> = terms.findAll(text.lowercase()).map { it.value }
    .filter { it.length in 3..64 && it !in instructionWords }.take(32).toSet()

/** Prefer shared subject words across different instructions. Keep each occurrence and stable group order. */
private fun batchTopics(text: String): Map<String, List<String>> {
    val rows = text.lineSequence().filter { it.isNotBlank() }.toList()
    val subjects = rows.map { subjectTerms(it) }
    val counts = subjects.flatten().groupingBy { it }.eachCount()
    val topics = linkedMapOf<String, MutableList<String>>()
    rows.forEachIndexed { index, row ->
        val shared = subjects[index].filter { counts.getValue(it) > 1 }
        val topic = shared.maxByOrNull { counts.getValue(it) } ?: row.trim().substringBefore(' ').lowercase()
        topics.getOrPut(topic) { mutableListOf() }.add(row)
    }
    return topics
}

internal fun groupBatch(text: String): String = batchTopics(text).values.flatten().joinToString("\n")

internal fun cleanBatch(text: String, deduplicate: Boolean): String {
    val rows = text.lineSequence().filter { it.isNotBlank() }
    return if (deduplicate) rows.distinct().joinToString("\n") else rows.joinToString("\n") { it.trim() }
}

/** For the three built-in cleanups, repeated prompts keep their original occurrence order. */
internal fun cleanedBatchSources(text: String, next: String, sources: Map<String, String>): Map<String, String> {
    if (sources.isEmpty() || next.isBlank()) return emptyMap()
    val trim = next == cleanBatch(text, false)
    val originals = text.lineSequence().withIndex().filter { it.value.isNotBlank() }
        .groupBy { if (trim) it.value.trim() else it.value }
    val offsets = mutableMapOf<String, Int>()
    return next.lineSequence().mapIndexedNotNull { index, prompt ->
        val offset = offsets[prompt] ?: 0
        offsets[prompt] = offset + 1
        val old = originals[prompt]?.getOrNull(offset) ?: return@mapIndexedNotNull null
        sources["row-${old.index + 1}"]?.let { "row-${index + 1}" to it }
    }.toMap()
}

// Use explicit separator lines only in the bulk editor. Adding a single prompt
// never interprets its content as multiple billable requests.
internal fun batchPastedRows(text: String): String {
    val lines = text.lines()
    if ("---" !in lines) return text
    val rows = mutableListOf<String>()
    var start = 0
    for ((index, line) in lines.withIndex()) {
        if (line != "---") continue
        if (index > start) rows += lines.subList(start, index).joinToString("\n")
        start = index + 1
    }
    if (start < lines.size) rows += lines.subList(start, lines.size).joinToString("\n")
    return rows.joinToString("\n") { batchPromptRow(it) }
}

private data class BatchTokens(val input: Long, val output: Long)

private fun batchTokens(text: String, output: Int): BatchTokens? {
    if (output !in 1..1_000_000) return null
    var input = 0L
    var count = 0L
    for (line in text.lineSequence()) {
        if (line.isBlank()) continue
        input += 4L + (batchPromptText(line).encodeToByteArray().size + 3L) / 4
        count++
    }
    return if (count == 0L) null else BatchTokens(input, count * output)
}

private fun BatchModeModel.price(tokens: BatchTokens): BigDecimal? {
    fun rate(s: String) = s.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 && it.scale() in -40..40 }
    val input = rate(inputPrice) ?: return null
    val output = rate(outputPrice) ?: return null
    return (input * tokens.input.toBigDecimal() + output * tokens.output.toBigDecimal()).movePointLeft(6)
}

internal fun batchForecastAmount(text: String, model: BatchModeModel, outputPerPrompt: Int): BigDecimal? =
    batchTokens(text, outputPerPrompt)?.let { model.price(it) }

internal fun batchForecast(text: String, model: BatchModeModel, outputPerPrompt: Int): String {
    val tokens = batchTokens(text, outputPerPrompt) ?: return "Estimate unavailable"
    val price = model.price(tokens) ?: return "Estimate unavailable"
    val amount = price.setScale(6, RoundingMode.UP).stripTrailingZeros().toPlainString()
    return "≈ USD $amount · ~${tokens.input} input + ${tokens.output} output tokens"
}

/** Two output scenarios, not an upper billing limit. Tiny nonzero rates round up. */
internal fun batchCostRange(text: String, model: BatchModeModel, outputPerPrompt: Int): Pair<String, String>? {
    val full = batchTokens(text, outputPerPrompt) ?: return null
    val half = full.copy(output = (full.output + 1) / 2)
    fun amount(tokens: BatchTokens) = model.price(tokens)?.setScale(6, RoundingMode.UP)?.stripTrailingZeros()?.toPlainString()
    return (amount(half) ?: return null) to (amount(full) ?: return null)
}

internal fun bestBatchRate(text: String, models: List<BatchModeModel>, outputPerPrompt: Int): BatchModeModel? {
    val tokens = batchTokens(text, outputPerPrompt) ?: return null
    return models.mapNotNull { model -> model.price(tokens)?.let { model to it } }.minByOrNull { it.second }?.first
}

internal fun batchResultInsights(results: List<String>, level: Int): String {
    if (results.isEmpty()) return "No successful outputs to analyse."
    val effort = batchEffort(level)
    val notes = mutableListOf("${results.size} results · ${results.count { it.isBlank() }} empty")
    if (effort.rank >= IntelligenceEffort.FAST.rank) notes += "${results.size - results.toSet().size} repeated"
    if (effort.rank >= IntelligenceEffort.BALANCED.rank) {
        val lengths = results.map { it.length }.sorted()
        val median = (lengths[lengths.lastIndex / 2].toLong() + lengths[lengths.size / 2]) / 2
        notes += "Median length $median characters"
    }
    if (effort.rank >= IntelligenceEffort.DEEP.rank) notes += "${results.count { it.isNotBlank() && it.trim().length < 24 }} short"
    if (effort.isProOrUltra) notes += "${results.count { unfinished.containsMatchIn(it) }} with placeholders"
    if (effort == IntelligenceEffort.ULTRA) notes += "${results.count { linkage.containsMatchIn(it) }} refer to other rows"
    return notes.joinToString(" · ")
}

private val jsonRequest = Regex("""\b(json only|(?:return|output|respond with|produce|as|in)\s+(?:valid\s+)?json)\b""", RegexOption.IGNORE_CASE)
private val lineRequest = Regex("""\bexactly\s+(\d{1,4})\s+(?:separate\s+)?lines\b""", RegexOption.IGNORE_CASE)
private val negation = setOf("no", "never", "not", "cannot")
private val statementEnd = Regex("""[.!?\n]+""")

/** Advisory checks only. Never change the provider counts, draft text or retry eligibility. */
internal fun reviewBatchAnswers(
    rows: List<BatchOutput>,
    prompts: Map<String, String>,
    level: Int,
    sources: Map<String, String> = emptyMap()
): List<BatchOutput> {
    val effort = batchEffort(level)
    val notes = mutableMapOf<String, MutableSet<String>>()
    val statements = mutableMapOf<String, Pair<String, Boolean>>()
    val seen = mutableMapOf<String, String>()
    fun flag(id: String, issue: String) {
        val issues = notes.getOrPut(id) { linkedSetOf() }
        if (issues.size < 4) issues.add(issue)
    }
    for (row in rows) {
        if (row.failed) continue
        val answer = row.text.trim()
        val prompt = prompts[row.id].orEmpty()
        if (effort.rank >= IntelligenceEffort.FAST.rank && answer.length >= 24) {
            val other = seen.putIfAbsent(answer, row.id)
            if (other != null && prompt != prompts[other]) flag(row.id, "Same answer as $other")
        }
        if (effort.rank >= IntelligenceEffort.BALANCED.rank && unfinished.containsMatchIn(answer)) flag(row.id, "Unfilled placeholder")
        if (effort.rank >= IntelligenceEffort.DEEP.rank) {
            val lines = lineRequest.find(prompt)?.groupValues?.get(1)?.toIntOrNull()
            if (lines != null && answer.lineSequence().count { it.isNotBlank() } != lines) flag(row.id, "Expected $lines lines")
            if (jsonRequest.containsMatchIn(prompt) && answer.length <= BATCH_MODE_MAX_CHARS) {
                try {
                    Json.parseToJsonElement(answer)
                } catch (_: IllegalArgumentException) {
                    flag(row.id, "Check requested JSON format")
                }
            }
        }
        if (effort.isProOrUltra) {
            val topics = subjectTerms(prompt)
            val words = subjectTerms(answer.take(4096))
            if (topics.size >= 2 && words.none { it in topics }) flag(row.id, "Check topic coverage")
        }
        if (effort == IntelligenceEffort.ULTRA) {
            // Bound the index and require an otherwise identical assertion. Negation alone is weak evidence.
            val sentences = statementEnd.split(answer.take(2048), limit = 9)
            for (sentence in sentences.take(8)) {
                val words = terms.findAll(sentence.lowercase()).map { it.value }.take(33).toList()
                if (words.size !in 3..32) continue
                val core = words.filterNot { it in negation }
                if (core.size < 3 || core.size < words.size - 1) continue
                val negative = core.size != words.size
                val other = statements.putIfAbsent(core.joinToString(" "), row.id to negative)
                if (other != null && other.first != row.id && other.second != negative) {
                    flag(row.id, "Possible conflict with " + other.first)
                    flag(other.first, "Possible conflict with " + row.id)
                }
            }
        }
    }
    return rows.map { row ->
        row.copy(source = sources[row.id], advice = notes[row.id]?.joinToString(" · "))
    }
}

internal fun retryBatchReferences(rows: List<BatchOutput>): Map<String, String> =
    rows.mapIndexedNotNull { index, row -> row.source?.let { "row-${index + 1}" to it } }.toMap()

internal class BatchDraftReview(
    input: String,
    val title: String,
    val useAsPrompts: Boolean = false,
    val checkUsage: Boolean = false,
    val rowSources: Map<String, String> = emptyMap()
) {
    val content = if (useAsPrompts && input.length <= BATCH_MODE_MAX_CHARS) batchPastedRows(input) else input
    val count = content.lineSequence().filter { it.isNotBlank() }.take(MAX_BATCH_DRAFT_ROWS + 1).count()
    val fits = count in 1..MAX_BATCH_DRAFT_ROWS && content.length <= BATCH_MODE_MAX_CHARS
}
