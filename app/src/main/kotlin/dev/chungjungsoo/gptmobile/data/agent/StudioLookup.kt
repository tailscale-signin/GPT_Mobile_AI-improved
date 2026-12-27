package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * One ledger per answer. Never share URLs, tool results or access decisions between
 * profiles. Research uses its own acquisition policy. A retry of just the artwork
 * never creates an answer budget.
 */
internal class StudioLookup private constructor() {
    private val searches = mutableSetOf<String>()
    private val pages = mutableSetOf<String>()

    @Synchronized
    fun admit(tool: String, args: JsonObject): Boolean {
        val field = when (tool) {
            "web_search" -> "query"
            "read_url" -> "url"
            else -> return true
        }
        val raw = (args[field] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        if (field == "query") {
            val key = raw.lowercase().replace(Regex("""\s+"""), " ")
            return searches.size < 2 && searches.add(key)
        }
        // Preserve case-sensitive paths. Fragments do not change the requested document.
        val key = raw.substringBefore('#')
        return pages.size < 4 && pages.add(key)
    }

    companion object {
        const val INSTRUCTION = "\n\nGive a short factual answer with reliable sources. Start with one focused lookup if needed. " +
            "Stop once corroborated, skip blocked or duplicate pages and state anything uncertain. Text only."

        fun forRequest(prompt: String, research: Boolean): StudioLookup? {
            if (research || !prompt.trimEnd().endsWith(INSTRUCTION)) return null
            val question = prompt.trimEnd().removeSuffix(INSTRUCTION)
            if (question.isBlank() || Regex("""(?i)\b(?:deep research|in.depth research|comprehensive research)\b""").containsMatchIn(question)) return null
            return StudioLookup()
        }
    }
}
