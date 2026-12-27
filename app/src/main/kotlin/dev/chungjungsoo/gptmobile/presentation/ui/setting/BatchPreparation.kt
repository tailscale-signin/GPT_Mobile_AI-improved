package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.BATCH_MODE_MAX_CHARS
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.MAX_BATCH_DRAFT_ROWS
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptRow
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptText
import java.math.BigDecimal
import java.math.RoundingMode

// Effort controls local preparation and the explicit planner request. Never change raw prompts or destinations here.
internal fun batchEffort(level: Int) = IntelligenceEffort.entries[level.coerceIn(0, IntelligenceEffort.entries.lastIndex)]

internal val IntelligenceEffort.batchGuidance: String
    get() = when (this) {
        IntelligenceEffort.INSTANT -> "Validate the prompt list"
        IntelligenceEffort.FAST -> "Clean up spacing and flag repeated prompts"
        IntelligenceEffort.BALANCED -> "Group similar prompts and suggest a template"
        IntelligenceEffort.DEEP -> "Clarify constraints and flag dependencies"
        IntelligenceEffort.PRO -> "Plan, check coverage, compare costs and analyse results"
        IntelligenceEffort.ULTRA -> "Compare plans, test edge cases and audit results"
    }

internal fun batchPlannerRequest(goal: String, count: Int, level: Int): String? {
    if (goal.isBlank() || goal.length > 8192 || count !in 1..100) return null
    val effort = batchEffort(level)
    return buildString {
        append("Create exactly $count independent prompts for the objective below. ")
        append("Return plain text, one prompt per line, without numbering, bullets, code fences or commentary. ")
        append("Never ask a prompt to refer to a previous result. Do not perform the tasks. ")
        if (effort >= IntelligenceEffort.FAST) append("Remove duplicates and fix ambiguous wording. ")
        if (effort >= IntelligenceEffort.BALANCED) append("Group related topics and use consistent wording for similar tasks. ")
        if (effort >= IntelligenceEffort.DEEP) append("Resolve dependencies by restating necessary context. Include constraints and output format. ")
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
    val unclear: List<Int>
)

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
    var count = 0
    text.lineSequence().forEachIndexed { index, raw ->
        val row = raw.trim()
        if (row.isEmpty()) return@forEachIndexed
        count++
        val id = index + 1
        if (effort >= IntelligenceEffort.FAST) {
            if (!seen.add(raw)) {
                repeated.add(id)
            } else {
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
        }
        if (effort >= IntelligenceEffort.BALANCED) {
            val stem = row.substringBefore(' ').lowercase()
            stems[stem] = (stems[stem] ?: 0) + 1
        }
        if (effort >= IntelligenceEffort.DEEP && linkage.containsMatchIn(row)) dependent.add(id)
        if (effort.isProOrUltra && unfinished.containsMatchIn(row)) placeholders.add(id)
        if (effort == IntelligenceEffort.ULTRA && row.length < 8) unclear.add(id)
    }
    val common = stems.maxByOrNull { it.value }?.takeIf { it.value > 1 }?.key
    return BatchChecks(count, repeated, similar, stems.size, common, dependent, placeholders, unclear)
}

internal fun groupBatch(text: String): String = text.lineSequence().filter { it.isNotBlank() }
    .groupBy { it.trim().substringBefore(' ').lowercase() }.values.flatten().joinToString("\n")

internal fun cleanBatch(text: String, deduplicate: Boolean): String {
    val rows = text.lineSequence().filter { it.isNotBlank() }
    return if (deduplicate) rows.distinct().joinToString("\n") else rows.joinToString("\n") { it.trim() }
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
    if (effort >= IntelligenceEffort.FAST) notes += "${results.size - results.toSet().size} repeated"
    if (effort >= IntelligenceEffort.BALANCED) {
        val lengths = results.map { it.length }.sorted()
        val median = (lengths[lengths.lastIndex / 2].toLong() + lengths[lengths.size / 2]) / 2
        notes += "Median length $median characters"
    }
    if (effort >= IntelligenceEffort.DEEP) notes += "${results.count { it.isNotBlank() && it.trim().length < 24 }} short"
    if (effort.isProOrUltra) notes += "${results.count { unfinished.containsMatchIn(it) }} with placeholders"
    if (effort == IntelligenceEffort.ULTRA) notes += "${results.count { linkage.containsMatchIn(it) }} refer to other rows"
    return notes.joinToString(" · ")
}

internal class BatchDraftReview(input: String, val title: String, val useAsPrompts: Boolean = false) {
    val content = if (useAsPrompts && input.length <= BATCH_MODE_MAX_CHARS) batchPastedRows(input) else input
    val count = content.lineSequence().filter { it.isNotBlank() }.take(MAX_BATCH_DRAFT_ROWS + 1).count()
    val fits = count in 1..MAX_BATCH_DRAFT_ROWS && content.length <= BATCH_MODE_MAX_CHARS
}
