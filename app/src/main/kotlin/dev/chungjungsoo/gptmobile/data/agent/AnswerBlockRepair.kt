package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.data.model.TimelinePanels
import dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter

/** One unambiguous rejected fence. Never give the correction writer ownership of neighboring prose. */
internal class AnswerBlockRepair private constructor(private val draft: String, private val start: Int, private val end: Int) {
    val block: String get() = draft.substring(start, end)

    fun apply(replacement: String): String? {
        val text = replacement.trim()
        if (AnswerDatasetProjection.visualRanges(text).singleOrNull() != text.indices) return null
        return draft.substring(0, start) + text + (if (block.endsWith('\n')) "\n" else "") + draft.substring(end)
    }

    companion object {
        fun eligible(failures: List<String>): Boolean = "INVALID_OR_INCOMPLETE_VISUAL" in failures &&
            failures.all { it in setOf("INVALID_OR_INCOMPLETE_VISUAL", "REQUESTED_TIMELINE_MISSING", "REQUESTED_GRAPH_MISSING") }

        fun plan(draft: String, failures: List<String>): AnswerBlockRepair? {
            if (!eligible(failures)) return null
            var found: AnswerBlockRepair? = null
            AnswerDatasetProjection.scan(draft) { start, end, first, last ->
                if (last - first !in 2..32768 || VisualFenceAdapter.parse(null, draft.substring(first, last)) == null) {
                    if (found != null || end - start > 33000) return null
                    found = AnswerBlockRepair(draft, start, end)
                }
            }
            return found
        }

        fun instruction(block: String): String {
            val detail = TimelinePanels.problem(block)
            return "Return only one corrected gptmobile-visual fenced JSON block. Preserve all supported values and sources. $detail Do not include surrounding prose or tools."
        }
    }
}
