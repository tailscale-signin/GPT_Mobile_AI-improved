package dev.chungjungsoo.gptmobile.data.context

/** A reply cap is a ceiling; filling the context down to one token does not make a useful task turn. */
internal object UsefulOutputBudget {
    fun taskTurn(role: String, hasTools: Boolean): Boolean = role in setOf(
        "github-task-resume",
        "github-execution-continuation",
        "github-output-continuation",
        "github-visible-output-continuation"
    ) ||
        role == "primary" &&
        hasTools

    /** Explicit user/provider output ceilings remain authoritative, even when intentionally short. */
    fun minimum(role: String, requested: Long?, providerCeiling: Long?, hasTools: Boolean, reasoningMayRun: Boolean, intelligenceTurn: Boolean = false): Long {
        val useful = when {
            taskTurn(role, hasTools) -> if (reasoningMayRun) 1024L else 512L
            intelligenceTurn && role in setOf("primary", "provider_output_limit_continuation") -> if (reasoningMayRun) 1024L else 512L
            role in setOf("intelligence-plan", "intelligence-review", "intelligence-repair") -> if (reasoningMayRun) 512L else 256L
            role.startsWith("github-review") || role in setOf("github-intent-plan", "github-claim-extraction") -> 256L
            else -> 1L
        }
        return minOf(useful, requested?.takeIf { it > 0 } ?: useful, providerCeiling?.takeIf { it > 0 } ?: useful)
    }

    /** AUTO may prefer a verified non-thinking next action; explicit ON/OFF and maximum effort do not change. */
    fun preferBoundedReasoning(role: String, hasTools: Boolean, context: Long?, requested: Long?, mode: ReasoningMode, allowed: Boolean, maximize: Boolean): Boolean =
        taskTurn(role, hasTools) &&
            mode == ReasoningMode.AUTO &&
            allowed &&
            !maximize &&
            context != null &&
            context in 1..8192 &&
            (requested?.takeIf { it > 0 } ?: minOf(4096L, context / 4)) <= 2048
}
