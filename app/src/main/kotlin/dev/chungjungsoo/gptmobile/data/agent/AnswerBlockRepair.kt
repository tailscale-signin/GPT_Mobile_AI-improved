package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.data.model.TimelinePanels
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection
import dev.chungjungsoo.gptmobile.data.model.UiDemoSpec
import dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter

/** One unambiguous rejected fence. Never give the correction writer ownership of neighboring prose. */
internal class AnswerBlockRepair private constructor(private val draft: String, private val start: Int, private val end: Int, val isDemo: Boolean = false) {
    val block: String get() = draft.substring(start, end)

    fun apply(replacement: String): String? {
        val text = replacement.trim()
        if (isDemo) {
            if (UiDemoProjection.range(text) != text.indices || UiDemoProjection.find(text) == null) return null
        } else if (AnswerDatasetProjection.visualRanges(text).singleOrNull() != text.indices) {
            return null
        }
        return draft.substring(0, start) + text + (if (block.endsWith('\n')) "\n" else "") + draft.substring(end)
    }

    /**
     * A chart decorates the answer; it is not the answer. When its one correction is unusable, keep every
     * word of the original draft and replace only the rejected fence with a plain note.
     */
    fun withoutVisual(): String? =
        if (isDemo) null else draft.substring(0, start) + OMITTED_VISUAL + (if (block.endsWith('\n')) "\n" else "") + draft.substring(end)

    /** Only the isolated visual may change. Never rebase onto another draft, even if the same label appears. */
    fun permitsRetry(published: String, corrected: String): Boolean {
        if (isDemo || draft != published || corrected == published) return false
        val until = corrected.length - (draft.length - end)
        if (until - start !in 2..33000) return false
        return apply(corrected.substring(start, until)) == corrected
    }

    companion object {
        const val INVALID_DEMO = "INVALID_OR_INCOMPLETE_UI_DEMO"
        const val OMITTED_VISUAL = "*One chart is left out because its data did not fit the chart format. The text of the answer is complete.*"

        fun eligible(failures: List<String>): Boolean = "INVALID_OR_INCOMPLETE_VISUAL" in failures &&
            failures.all { it in setOf("INVALID_OR_INCOMPLETE_VISUAL", "REQUESTED_TIMELINE_MISSING", "REQUESTED_GRAPH_MISSING") }

        fun plan(draft: String, failures: List<String>): AnswerBlockRepair? {
            if (failures.singleOrNull() == INVALID_DEMO) {
                val fence = UiDemoProjection.single(draft) ?: return null
                if (fence.end - fence.start > UiDemoSpec.MAX_BYTES + 128 || fence.decode(draft) != null) return null
                return AnswerBlockRepair(draft, fence.start, fence.end, isDemo = true)
            }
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
