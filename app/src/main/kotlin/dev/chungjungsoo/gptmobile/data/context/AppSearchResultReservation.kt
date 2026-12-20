package dev.chungjungsoo.gptmobile.data.context

/** App-owned acquisition needs result space even when the writer advertises no tools. */
internal object AppSearchResultReservation {
    /** Protect one useful evidence packet before optional history fills the writer. */
    fun minimumTokens(settings: TokenBudgetSettings): Int {
        val capacity = settings.normalized().contextTokens
        return if (capacity in 1 until Int.MAX_VALUE) minOf(2048, capacity / 4) else 0
    }

    fun bytes(plan: ContextPlan, settings: TokenBudgetSettings, appAcquisition: Boolean = false): Int {
        // This is initial admission, never a second allowance or a new capacity claim.
        if (plan.toolResultBytes != 0 || plan.multipass != null) return 0
        val capacity = plan.capacity ?: return 0
        val safety = plan.planningSafetyTokens?.takeIf { it >= 0 } ?: return 0
        val admitted = capacity.applyTo(settings)
        val ceiling = admitted.contextTokens
        if (ceiling !in 1 until Int.MAX_VALUE) return 0
        // Repository preparation freezes a positive output allowance. Standalone
        // planner callers can retain null, whose reserve has this same definition.
        val output = plan.outputTokens?.takeIf { it > 0 }
            ?: admitted.outputTokens.takeIf { it > 0 }
            ?: minOf(4096, ceiling / 4)
        val measured = ContextBudgetService.breakdown(plan.turns, plan.system, plan.tools).total.toLong()
        val input = maxOf(measured, plan.promptTokens.toLong())
        val available = ceiling.toLong() - output
        // Preserve the accepted fixed safety floor as well as the larger safety
        // estimate for the future input. Neither reply nor history is borrowed.
        val promptCeiling = minOf(RequestAdmission.maximumEstimatedPrompt(available), available - safety)
        // The app writer has no tool schemas or tool protocol to replay. Use the
        // spare input for compact evidence, bounded by the same safety check.
        val tokens = minOf(if (appAcquisition && plan.tools.isEmpty()) ceiling / 2L else ceiling / 8L, if (appAcquisition) 32_768L else 8192L, (promptCeiling - input).coerceAtLeast(0L))
        return (tokens * 3).toInt()
    }
}
