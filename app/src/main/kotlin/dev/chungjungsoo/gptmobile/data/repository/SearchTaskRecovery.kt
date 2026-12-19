package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchFailureRecovery

internal enum class TaskRecoveryDecision {
    REUSE_FRESH_EVIDENCE,
    READ_RETAINED_SOURCE,
    TRY_AUTHORIZED_ALTERNATIVE,
    RETRY_WHEN_ELIGIBLE,
    QUALIFIED_ANSWER,
    PARTIAL_COMPLETION,
    RECONCILIATION_REQUIRED,
    TERMINAL_BLOCK
}

/** A search receipt can prohibit replay without prohibiting qualified synthesis. */
internal object SearchTaskRecovery {
    fun decide(result: AgentToolResult): TaskRecoveryDecision =
        if (SearchFailureRecovery.requiresReconciliation(result)) {
            TaskRecoveryDecision.RECONCILIATION_REQUIRED
        } else {
            // The aggregate owns authorized provider substitution. This boundary never replays a tool.
            TaskRecoveryDecision.QUALIFIED_ANSWER
        }

    /** The same contract is used by the evidence packet and writer prompt. */
    fun noSourceInstruction(allowHistoricalStatus: Boolean): String =
        if (allowHistoricalStatus) {
            "If no independent evidence is available, you may give a qualified answer only about a confidently known, widely documented historical death of a public figure. Explicitly say live verification failed and that the statement is from existing knowledge. Never infer that someone is alive from missing evidence, guess a death, invent a date or cite unseen sources. If uncertain, explain the limitation and a practical retry step."
        } else {
            "If no independent evidence is available, explain that the answer could not be verified, state the observed search limitation, and give a practical retry step. Do not answer the requested factual or current question from memory or invent sources."
        }
}
