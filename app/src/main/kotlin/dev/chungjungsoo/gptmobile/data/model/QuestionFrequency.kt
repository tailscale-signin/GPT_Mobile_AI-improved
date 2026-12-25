package dev.chungjungsoo.gptmobile.data.model

/** A preference for optional clarifications. Permission gates are enforced independently. */
@kotlinx.serialization.Serializable
enum class QuestionFrequency(val label: String, val summary: String) {
    FEWER("Fewer", "Use sensible defaults. Ask only when essential."),
    BALANCED("Balanced", "Ask when a choice would materially change the result."),
    MORE("More", "Offer choices early, including preferences about style and scope.");

    fun instruction(contextTokens: Int = Int.MAX_VALUE): String {
        // Preserve the continuation reserve on constrained local models.
        if (contextTokens <= 2048) {
            return when (this) {
                FEWER -> "\nSkip optional questions."
                BALANCED -> "\nClarify consequential choices."
                MORE -> "\nAsk about unresolved preferences."
            }
        }
        val policy = when (this) {
            FEWER -> "Skip optional questions. Use a reversible default and state it briefly."
            BALANCED -> "Clarify only unresolved choices that materially affect the result."
            MORE -> "Proactively ask about unresolved preferences such as scope, style or output format before committing to a direction. Offer 2–4 concrete choices and a recommendation."
        }
        return "\n$policy Use the available question dialog tool for choices. Group related questions. Respect explicit instructions, never repeat answered questions, and continue independent work. Required approvals always apply."
    }
}
