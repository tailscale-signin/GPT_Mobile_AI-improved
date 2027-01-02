package dev.chungjungsoo.gptmobile.data.agent

/** The same priorities guide the answering model and the local ranking of the visible answer. */
internal enum class ReplyFocus(val instruction: String) {
    PRACTICAL("a concrete next step or worked example"),
    VERIFY("a quick check and its expected result"),
    EXPLAIN("why a specific result happens"),
    COMPARE("trade-offs between realistic alternatives"),
    EVIDENCE("the strongest evidence and its limits"),
    CHALLENGE("what would change the conclusion or disprove a key assumption")
}

internal class ReplyPolicy private constructor(vararg priorities: ReplyFocus) {
    val focus = priorities.toList()
    val limit = focus.size

    fun instruction(): String {
        val count = if (limit == 1) "at most one bullet" else "up to $limit bullets"
        return "\nFinish the answer first. Only if useful, add 'Next questions:' on a separate line and $count like '- **Specific topic:** Complete question?'. " +
            "Write as the user in their language. Tie each distinct unanswered question to the user's goal and a detail in this answer. " +
            "Favor ${focus.joinToString(", then ") { it.instruction }}. " +
            "Never assume user facts, consent or access. Omit for short facts, failures, pending decisions and exact formats."
    }

    companion object {
        private val instant = ReplyPolicy(ReplyFocus.PRACTICAL)
        private val fast = ReplyPolicy(ReplyFocus.VERIFY, ReplyFocus.PRACTICAL)
        private val high = ReplyPolicy(ReplyFocus.EXPLAIN, ReplyFocus.PRACTICAL, ReplyFocus.VERIFY)
        private val extraHigh = ReplyPolicy(ReplyFocus.COMPARE, ReplyFocus.VERIFY, ReplyFocus.EXPLAIN)
        private val pro = ReplyPolicy(ReplyFocus.EVIDENCE, ReplyFocus.COMPARE, ReplyFocus.VERIFY)
        private val ultra = ReplyPolicy(ReplyFocus.CHALLENGE, ReplyFocus.EVIDENCE, ReplyFocus.VERIFY)

        fun forEffort(effort: IntelligenceEffort?): ReplyPolicy = when (effort) {
            IntelligenceEffort.INSTANT -> instant
            IntelligenceEffort.FAST -> fast
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED, null -> high
            IntelligenceEffort.DEEP -> extraHigh
            IntelligenceEffort.PRO -> pro
            IntelligenceEffort.ULTRA -> ultra
        }
    }
}
