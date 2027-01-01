package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort

/** A preference for optional clarifications. Permission gates are enforced independently. */
@kotlinx.serialization.Serializable
enum class QuestionFrequency(val label: String, val summary: String) {
    FEWER("Fewer", "Use sensible defaults. Ask only when essential."),
    BALANCED("Balanced", "Ask when a choice would materially change the result."),
    MORE("More", "Offer choices early for designs, comparisons, plans and other open questions.");

    fun instruction(
        contextTokens: Int = Int.MAX_VALUE,
        request: String = "",
        effort: IntelligenceEffort? = null,
        voice: Boolean = false
    ): String {
        if (ClarificationAnswer.provided(request)) {
            return if (contextTokens <= 1024) "\nApply the stated preferences." else "\nApply the supplied preferences to the task. Do not repeat the question. Required approvals always apply."
        }
        // Tool-free writers can express either kind of choice as ordinary text.
        val modes = "'? Choose one:' or '? Select one or more:'"
        // Effort changes the depth of a decision, never whether a question is warranted.
        val count = when (effort) {
            IntelligenceEffort.INSTANT -> "2"
            IntelligenceEffort.FAST -> "2–3"
            else -> "2–4"
        }
        if (contextTokens <= 2048) {
            val compact = when (this) {
                FEWER -> "\nSkip optional questions."
                BALANCED -> "\nClarify consequential choices."
                MORE -> "\nAsk about unresolved preferences."
            }
            // Preserve the continuation reserve for the smallest local contexts.
            if (contextTokens <= 1024 || this == FEWER) return compact
            if (voice) return "$compact In the reply language, ask $modes then give 2 brief numbered lines. No Markdown."
            return "$compact End one question with $modes then list $count numbered options, one per line."
        }
        val policy = when (this) {
            FEWER -> "Skip optional questions. Use a reversible default and state it briefly."
            BALANCED -> "Clarify only unresolved choices that materially affect the result."
            MORE -> "Proactively ask about unresolved preferences before committing to a design style, feature set, comparison scope or plan."
        }
        val format = if (voice) {
            "ask one short spoken question ending with $modes. Give two brief numbered choices, one per line. " +
                "Use the selected reply language for both the question and choices. No Markdown."
        } else {
            val detail = when (effort) {
                IntelligenceEffort.INSTANT -> "Use short labels only."
                IntelligenceEffort.FAST -> "Keep labels concise and mark a clear default '(recommended)'."
                IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED, null -> "Optionally add ' — detail' or '(recommended)'."
                IntelligenceEffort.DEEP -> "Show the key trade-off after each label using ' — detail'."
                IntelligenceEffort.PRO -> "Prioritize the costliest unresolved decision. Show each option's impact using ' — detail'."
                IntelligenceEffort.ULTRA -> "Resolve the choice that changes the most downstream decisions. Show trade-offs using ' — detail' and mark a justified default '(recommended)'."
            }
            "ask one focused question in the user's language ending with $modes. " +
                "Use multiple selection for compatible features or priorities. " +
                "For real limits use 'Choose exactly 2:', 'Select up to 2:' or 'Select 2–3:'. Match the actual limits and leave a meaningful choice. " +
                "Give $count concrete numbered options, one per line. $detail"
        }
        return "\n$policy Honor clear requests, exact formats and previous answers. " +
            "When asking, use a matching decision tool if available. Otherwise $format " +
            "Wait for the reply, then proceed without re-asking. Required approvals always apply."
    }
}

/** Shared by the composer and writer. This changes only optional questions, never permissions. */
internal object ClarificationAnswer {
    const val CHOICE = "For the previous question, I choose "
    const val CUSTOM = "For the previous question, my answer is "
    const val DESIGN = "Design direction"
    const val COMPARISON = "Comparison scope"
    const val PLAN = "Plan priorities"
    const val REVIEW = "Review focus"
    const val RESEARCH = "Research preference"

    fun provided(request: String): Boolean =
        request.startsWith(CHOICE) ||
            request.startsWith(CUSTOM) ||
            "\n\n$DESIGN: " in request ||
            "\n\n$COMPARISON: " in request ||
            "\n\n$PLAN: " in request ||
            "\n\n$REVIEW: " in request ||
            "\n\n$RESEARCH: " in request
}
