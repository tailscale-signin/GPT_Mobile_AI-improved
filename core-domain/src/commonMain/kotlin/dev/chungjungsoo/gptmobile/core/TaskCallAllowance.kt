package dev.chungjungsoo.gptmobile.core

/** Reconcile counters from one task after the owning store validates its identity. */
data class TaskCallAllowance(val limit: Int?, val remaining: Int?, val source: Source) {
    enum class Source { LIVE_EXECUTION_LEDGER, RECORDED_EXECUTION_HIGH_WATER, RETAINED_EXECUTION_CHECKPOINT, NOT_RECORDED }

    companion object {
        fun resolve(
            acceptedLimit: Int?,
            liveRemaining: Int?,
            receiptLimit: Int?,
            maximumSpent: Int?,
            savedLimit: Int?,
            savedRemaining: Int?
        ): TaskCallAllowance {
            val limit = listOfNotNull(acceptedLimit, receiptLimit, savedLimit).filter { it >= 0 }.minOrNull()
            if (liveRemaining != null && (limit == null || liveRemaining <= limit)) {
                return TaskCallAllowance(limit, liveRemaining.coerceAtLeast(0), Source.LIVE_EXECUTION_LEDGER)
            }
            val receipt = maximumSpent?.takeIf { it >= 0 && receiptLimit != null && receiptLimit >= 0 }
            val saved = if (savedLimit != null && savedRemaining != null && savedRemaining in 0..savedLimit) {
                savedLimit - savedRemaining
            } else {
                null
            }
            val spent = listOfNotNull(receipt, saved).maxOrNull()
            if (spent == null || limit == null) return TaskCallAllowance(limit, null, Source.NOT_RECORDED)
            val source = if (spent == saved) Source.RETAINED_EXECUTION_CHECKPOINT else Source.RECORDED_EXECUTION_HIGH_WATER
            return TaskCallAllowance(limit, (limit - spent).coerceAtLeast(0), source)
        }
    }
}
