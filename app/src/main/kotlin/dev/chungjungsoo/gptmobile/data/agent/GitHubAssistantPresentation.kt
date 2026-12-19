package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Presentation only. Decoded text cannot create a call, receipt, claim or permission. */
internal object GitHubAssistantPresentation {
    data class Projection(val answer: String, val progress: List<String>)

    fun candidate(draft: String, task: String): String = project(draft, task).answer

    fun project(text: String, task: String = "", preserveStructuredText: Boolean = false): Projection {
        if (preserveStructuredText || ToolControlOutput.requestedJson(task)) return Projection(text, emptyList())
        val decoded = paragraphs(text) { block ->
            val trimmed = block.trim()
            if (trimmed.length !in 2..MAX_ENVELOPE_CHARACTERS || !trimmed.startsWith('{') || !flatObject(trimmed)) return@paragraphs block
            val record = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return@paragraphs block
            val value = (record["text"] as? JsonPrimitive)?.takeIf { it.isString }
            if (record.keys == setOf("schema", "type", "text") &&
                record["schema"] == JsonPrimitive("message.part.v1") &&
                record["type"] == JsonPrimitive("text") &&
                value != null
            ) {
                value.content
            } else {
                block
            }
        }
        val plans = linkedMapOf<String, String>()
        val preservePlans = requestedPlan.containsMatchIn(task)
        val answer = paragraphs(decoded) { block ->
            val trimmed = block.trim()
            val tagged = publicBlock.matchEntire(trimmed)?.groupValues?.get(1)?.takeUnless { "<progress_update>" in it || "</progress_update>" in it }?.trim()
            val plan = if (!preservePlans && progressPlan.matches(trimmed)) trimmed else null
            val progress = tagged ?: plan
            if (progress != null) {
                if (progress.isNotBlank()) plans.putIfAbsent(planIdentity(progress), progress.take(MAX_PROGRESS_CHARACTERS))
                ""
            } else {
                block
            }
        }
        return Projection(if (plans.isEmpty()) answer else answer.trim(), plans.values.toList())
    }

    /** A text envelope has one flat object; reject nested containers before tree allocation. */
    private fun flatObject(value: String): Boolean {
        var quoted = false
        var escaped = false
        var depth = 0
        for (character in value) {
            if (quoted) {
                if (escaped) {
                    escaped = false
                } else if (character == '\\') {
                    escaped = true
                } else if (character == '"') {
                    quoted = false
                }
            } else {
                when (character) {
                    '"' -> quoted = true
                    '{' -> if (++depth > 1) return false
                    '}' -> if (--depth < 0) return false
                    '[', ']' -> return false
                }
            }
        }
        return !quoted && depth == 0
    }

    /** Preserve fenced examples and their exact bytes, including blank lines inside them. */
    private fun paragraphs(text: String, transform: (String) -> String): String {
        val out = StringBuilder(text.length)
        var start = 0
        var fence: Char? = null
        var fenceLength = 0
        fun append(block: String) {
            var protected = fence != null || block.lineSequence().firstOrNull { it.isNotBlank() }?.let { it.startsWith("    ") || it.startsWith('\t') } == true
            block.lineSequence().forEach { line ->
                val marker = fenceLine.matchEntire(line)?.groupValues?.get(1)
                if (marker != null) {
                    protected = true
                    if (fence == null) {
                        fence = marker.first()
                        fenceLength = marker.length
                    } else if (marker.first() == fence && marker.length >= fenceLength && line.trim().all { it == fence }) {
                        fence = null
                        fenceLength = 0
                    }
                }
            }
            out.append(if (protected) block else transform(block))
        }
        for (separator in paragraphBreak.findAll(text)) {
            append(text.substring(start, separator.range.first))
            out.append(separator.value)
            start = separator.range.last + 1
        }
        append(text.substring(start))
        return out.toString()
    }

    private fun planIdentity(text: String): String = text.lowercase(java.util.Locale.ROOT)
        .replace(planPrefix, "")
        .replace(Regex("\\s+as instructed[.!]?$"), "")
        .replace(Regex("\\s+"), " ").trim().trimEnd('.', '!')

    private const val MAX_ENVELOPE_CHARACTERS = 65_536
    private const val MAX_PROGRESS_CHARACTERS = 2400
    private val paragraphBreak = Regex("\\r?\\n[ \\t]*\\r?\\n(?:[ \\t]*\\r?\\n)*")
    private val fenceLine = Regex(" {0,3}(`{3,}|~{3,})[^\\r\\n]*")
    private val publicBlock = Regex("<progress_update>([\\s\\S]*)</progress_update>")
    private val planPrefix = Regex("(?i)^(?:i|we)(?:['’]ll| will)\\s+(?:start|begin|continue|resume)\\s+(?:by\\s+)?")
    private val progressPlan = Regex("(?i)^(?:i|we)(?:['’]ll| will)\\s+(?:start|begin|continue|resume)\\s+(?:by\\s+)?(?:read(?:ing)?|inspect(?:ing)?|check(?:ing)?|review(?:ing)?|investigat(?:e|ing)|examin(?:e|ing))\\b[^.!?\\r\\n]{0,400}[.!]?$")
    private val requestedPlan = Regex("(?i)\\b(?:give|show|write|provide|create|outline|describe|explain)\\b[^.!?\\n]{0,50}\\b(?:plan|steps|approach)\\b|\\b(?:what|how)\\b[^.!?\\n]{0,30}\\b(?:will you|would you|do you plan)\\b")
}
