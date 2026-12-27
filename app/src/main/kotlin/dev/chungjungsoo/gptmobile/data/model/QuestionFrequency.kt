package dev.chungjungsoo.gptmobile.data.model

/** A preference for optional clarifications. Permission gates are enforced independently. */
@kotlinx.serialization.Serializable
enum class QuestionFrequency(val label: String, val summary: String) {
    FEWER("Fewer", "Use sensible defaults. Ask only when essential."),
    BALANCED("Balanced", "Ask when a choice would materially change the result."),
    MORE("More", "Offer choices early for designs, comparisons, plans and other open questions.");

    fun instruction(contextTokens: Int = Int.MAX_VALUE): String {
        // Tool-free writers can express either kind of choice as ordinary text.
        val modes = "'? Choose one:' or '? Select one or more:'"
        if (contextTokens <= 2048) {
            val compact = when (this) {
                FEWER -> "\nSkip optional questions."
                BALANCED -> "\nClarify consequential choices."
                MORE -> "\nAsk about unresolved preferences."
            }
            // Preserve the continuation reserve for the smallest local contexts.
            if (contextTokens <= 1024 || this == FEWER) return compact
            return "$compact End one question with $modes then list 2–4 numbered options, one per line."
        }
        val policy = when (this) {
            FEWER -> "Skip optional questions. Use a reversible default and state it briefly."
            BALANCED -> "Clarify only unresolved choices that materially affect the result."
            MORE -> "Proactively ask about unresolved preferences before committing to a design style, feature set, comparison scope or plan."
        }
        return "\n$policy Honor clear requests, exact formats and previous answers. " +
            "When asking, use a matching decision tool if available. Otherwise ask one focused question in the user's language " +
            "ending with $modes for compatible choices. List 2–4 numbered options, one per line. " +
            "Optionally add ' — detail' or '(recommended)'. Wait for the reply, then proceed without re-asking. Required approvals always apply."
    }
}
