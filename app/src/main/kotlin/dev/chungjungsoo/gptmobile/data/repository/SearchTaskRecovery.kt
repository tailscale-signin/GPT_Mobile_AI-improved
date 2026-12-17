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

/** A search receipt can prohibit replay without prohibiting a limitations-only response. */
internal object SearchTaskRecovery {
    fun decide(result: AgentToolResult): TaskRecoveryDecision =
        if (SearchFailureRecovery.requiresReconciliation(result)) {
            TaskRecoveryDecision.RECONCILIATION_REQUIRED
        } else {
            // The aggregate owns authorized provider substitution. This boundary never replays a tool.
            TaskRecoveryDecision.QUALIFIED_ANSWER
        }
}
