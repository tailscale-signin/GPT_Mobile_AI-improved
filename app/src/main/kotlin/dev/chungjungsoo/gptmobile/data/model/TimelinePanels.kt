package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Split only native fences. Every output panel must pass the actual renderer, including source indices. */
internal object TimelinePanels {
    const val COLUMNS = 2
    const val MIN = 2
    const val MAX = 12
    const val DATE = 80
    const val EVENT = 200
    const val INSTRUCTION = "Use $COLUMNS columns, $MIN to $MAX rows per panel, at most $DATE characters per date and $EVENT per event. For short answers prefer 4 to 6 milestones."

    private val explicit = Regex("""(?i)\b(?:timelines?|chronolog\w+|graphs?|charts?|tables?|diagrams?|visual\w*|gpt-ui|gptmobile-visual|code|examples? of json)\b""")
    private val requested = Regex("""(?i)\b(?:give|show|make|draw|create|include|provide|build|produce|as|on|using|with|want|need)\s+(?:me\s+)?(?:a\s+|the\s+|an\s+)?(?:short\s+|brief\s+|detailed\s+)?timeline\b|^\s*timeline\b""")

    private val negated = Regex("""(?i)\b(?:no|without|avoid|omit|do not|don['’]t|never)\s+(?:(?:give|show|make|draw|create|include|provide|build|produce|use|add|me|a|the|an|any|short|brief|detailed)\s+)*timeline\b""")

    fun required(request: String) =
        AnswerDataset.allowsAutomaticVisuals(request) && requested.containsMatchIn(negated.replace(request, " "))

    data class Repair(val text: String, val detail: String, val omitted: Boolean)

    fun repair(request: String, text: String): Repair? {
        if (!text.contains("gpt", true)) return null
        val result = StringBuilder()
        var through = 0
        var omitted = false
        val changes = mutableListOf<String>()
        var prose = 0
        AnswerDatasetProjection.scan(text) { start, end, first, last ->
            val before = text.substring(through, start)
            prose += before.count(Char::isLetter)
            result.append(before)
            through = end
            val raw = if (last - first in 2..32768) text.substring(first, last).trim() else ""
            if (VisualFenceAdapter.parse(null, raw) != null) {
                result.append(text, start, end)
            } else {
                if (changes.size >= 8) return null
                val data = decode(raw)
                val panels = data?.let(::panels)
                if (panels != null) {
                    changes += "timeline.rows=${data.rows.size}, limit=$MAX, panels=${panels.size}"
                    result.append(panels.joinToString("\n\n") { "```gptmobile-visual\n$it\n```" })
                } else {
                    // The original revision remains available. Never discard an unterminated
                    // fence (which may contain prose) or substitute prose for an explicit request.
                    if (last < 0 || explicit.containsMatchIn(request) || AdaptiveAnswerLayout.plan(request) != AdaptiveAnswerLayout.Layout.TIMELINE) return null
                    changes += "optional visual unavailable"
                    omitted = true
                }
                if (text[end - 1] == '\n') result.append('\n')
            }
        }
        if (changes.isEmpty()) return null
        val tail = text.substring(through)
        if (omitted && prose + tail.count(Char::isLetter) < 80) return null
        return Repair(result.append(tail).toString(), changes.joinToString(), omitted)
    }

    fun problem(block: String): String {
        var problem = "The visual failed syntax or schema validation. Diagram labels must be unique steps of 1 to ${AnswerDataset.DIAGRAM_LABEL} characters, with at most 16 distinct labels and 32 rows. Table cells hold at most 256 characters."
        AnswerDatasetProjection.scan(block) { _, _, first, last ->
            if (last - first in 2..32768) {
                val data = decode(block.substring(first, last).trim())
                if (data != null) {
                    val date = data.rows.maxOf { it.firstOrNull().orEmpty().length }
                    val event = data.rows.maxOf { it.getOrNull(1).orEmpty().length }
                    problem = "Observed rows=${data.rows.size}, columns=${data.columns.size}, longest date=$date and event=$event. $INSTRUCTION"
                }
            }
        }
        return problem
    }

    private fun decode(raw: String): AnswerDataset? {
        if (!raw.endsWith('}')) return null
        // Only a missing final array terminator is recoverable without inventing a value.
        val fixed = if (AnswerDataset.boundedNesting(raw)) raw else raw.dropLast(1) + "]}"
        if (!AnswerDataset.boundedNesting(fixed)) return null
        return try {
            Json.decodeFromString(AnswerDataset.serializer(), fixed).takeIf {
                it.type == "timeline" && it.version == 1 && it.rows.size in MIN..96
            }
        } catch (_: SerializationException) {
            null
        }
    }

    private fun panels(data: AnswerDataset): List<String>? {
        val count = data.rows.size
        if (listOf(data.units.size, data.notes.size, data.rowSources.size).any { it != 0 && it != count }) return null
        val parts = (count + MAX - 1) / MAX
        return (0 until parts).map { index ->
            val from = index * count / parts
            val to = (index + 1) * count / parts
            fun <T> slice(items: List<T>) = if (items.isEmpty()) items else items.subList(from, to)
            val panel = data.copy(rows = slice(data.rows), units = slice(data.units), notes = slice(data.notes), rowSources = slice(data.rowSources))
            val encoded = Json.encodeToString(AnswerDataset.serializer(), panel)
            if (AnswerDataset.parse(encoded) == null) return null
            encoded
        }
    }
}
