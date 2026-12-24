package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.agent.CurrentRequestContract
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType

/**
 * The two kinds of text the app places between task rows: one opening for the request, and a summary
 * under the last of a few finished tasks. Both are ordinary saved notices with a reserved identity,
 * so they follow the message through restarts, retention and deletion.
 */
internal data class PreviewNotes(
    val opening: String?,
    /** Text by the sequence number of the step it follows. */
    val summaries: Map<Int, String>
) {
    companion object {
        const val OPENING_ID = "preview:opening"
        private const val SUMMARY_PREFIX = "preview:summary:"
        private const val QUOTED_CHARACTERS = 110

        fun summaryId(afterSequence: Int): String = SUMMARY_PREFIX + afterSequence

        fun isNote(progressId: String?): Boolean = progressId == OPENING_ID || progressId?.startsWith(SUMMARY_PREFIX) == true

        fun read(timeline: List<AssistantTimelineItem>): PreviewNotes {
            var opening: String? = null
            val summaries = LinkedHashMap<Int, String>()
            timeline.forEach { item ->
                if (item.type != AssistantTimelineItemType.NOTICE || !isNote(item.progressId) || item.content.isBlank()) return@forEach
                if (item.progressId == OPENING_ID) {
                    opening = opening ?: item.content
                } else {
                    item.progressId?.removePrefix(SUMMARY_PREFIX)?.toIntOrNull()?.let { summaries[it] = item.content }
                }
            }
            return PreviewNotes(opening, summaries)
        }

        /** Written by the app from the request alone, so it can appear before any work starts. */
        fun opening(request: String): String? {
            val text = fence.replace(request, " ").replace(space, " ").trim()
            if (text.isEmpty() || text.split(' ').size < 3 || CurrentRequestContract.from(request).conversational) return null
            val quoted = if (text.length <= QUOTED_CHARACTERS) text else text.take(QUOTED_CHARACTERS).substringBeforeLast(' ').trimEnd(',', ';', ':', '.') + "…"
            val plan = when {
                problem.containsMatchIn(text) -> "I’ll look for the cause first, then work out what to do about it."
                comparison.containsMatchIn(text) -> "I’ll gather the options first, then compare them."
                writing.containsMatchIn(text) -> "I’ll draft it first, then check it against what you asked for."
                explanation.containsMatchIn(text) -> "I’ll go through the details first, then set out the main points."
                else -> "I’ll work through it step by step and share what I find along the way."
            }
            return "Starting on “$quoted” $plan"
        }

        private val fence = Regex("(?s)```.*?(?:```|$)")
        private val space = Regex("\\s+")
        private val problem = Regex("(?i)\\b(?:fix|debug|broken|crash(?:es|ing)?|error|fail(?:s|ed|ing)?|not working|doesn[’']?t work|no longer)\\b")
        private val comparison = Regex("(?i)\\b(?:compare|comparison|versus|vs|best|cheapest|which|alternatives?)\\b")
        private val writing = Regex("(?i)^(?:please\\s+)?(?:write|draft|compose|rewrite)\\b")
        private val explanation = Regex("(?i)\\b(?:explain|summari[sz]e|how does|how do|why)\\b")
    }
}
