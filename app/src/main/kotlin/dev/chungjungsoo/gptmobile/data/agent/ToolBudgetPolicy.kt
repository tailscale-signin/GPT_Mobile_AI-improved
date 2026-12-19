package dev.chungjungsoo.gptmobile.data.agent

/**
 * Pure domain policy governing tool budgeting, wrap-up steering prompts, and limit notices.
 */
object ToolBudgetPolicy {

    fun executionLimit(limits: AgentRunLimits): Int =
        if (limits.maxToolCalls == Int.MAX_VALUE) {
            Int.MAX_VALUE
        } else {
            (limits.maxToolCalls.toLong() - limits.finalResponseToolCallReserve.coerceAtLeast(0).toLong()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        }

    fun wrapUpThreshold(limits: AgentRunLimits): Int =
        (limits.maxToolCalls / 5).coerceAtLeast(1)

    fun remainingAllowance(executionLimit: Int, toolCallCount: Int): Int =
        if (executionLimit == Int.MAX_VALUE) {
            Int.MAX_VALUE
        } else {
            (executionLimit.coerceAtLeast(0).toLong() - toolCallCount.coerceAtLeast(0).toLong()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        }

    fun shouldEmitWrapUpNotice(
        executionLimit: Int,
        limits: AgentRunLimits,
        toolCallCount: Int,
        wrapUpNoticeEmitted: Boolean
    ): Boolean {
        if (executionLimit == Int.MAX_VALUE || limits.maxToolCalls <= 2 || wrapUpNoticeEmitted) {
            return false
        }
        val remaining = remainingAllowance(executionLimit, toolCallCount)
        return remaining in 1..wrapUpThreshold(limits)
    }

    fun shouldInjectWrapUpPrompt(
        executionLimit: Int,
        limits: AgentRunLimits,
        toolCallCount: Int
    ): Boolean {
        if (executionLimit == Int.MAX_VALUE || limits.maxToolCalls <= 2) {
            return false
        }
        val remaining = remainingAllowance(executionLimit, toolCallCount)
        return remaining in 1..wrapUpThreshold(limits)
    }

    fun buildWrapUpPrompt(remainingAllowance: Int, combined: Boolean = false): String =
        "You have $remainingAllowance tool call(s) remaining before your hard limit. " +
            "Prioritize only essential remaining calls and avoid starting broad new research. " +
            "If the available evidence is already sufficient, stop calling tools and synthesize the final answer now. " +
            if (combined) {
                "Preserve completed evidence and report any concrete unresolved requirement to the Combined verifier. Required corrections are planned by the turn controller; do not request routine permission to renew an effort tranche."
            } else {
                "Preserve the completed evidence and the exact remaining work. Continue the authorized task from its checkpoint when the execution controller admits continuation. " +
                    "If continuation is unavailable, report the specific blocker and retained progress without requesting routine confirmation."
            }
}
