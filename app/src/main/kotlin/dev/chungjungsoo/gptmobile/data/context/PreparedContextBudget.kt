package dev.chungjungsoo.gptmobile.data.context

/** Optional repository context never displaces admitted user input or tool evidence. */
internal object PreparedContextBudget {
    /** Reserve a result and the next tool turn before adding optional engineering instructions. */
    fun needsCompactEngineeringPrompt(context: Int, output: Int, mandatory: Int): Boolean {
        if (context !in 1 until Int.MAX_VALUE || mandatory < 0) return false
        val reply = output.takeIf { it > 0 } ?: minOf(4096, context / 4)
        val available = RequestAdmission.maximumEstimatedPrompt(context.toLong() - reply)
        return mandatory.toLong() + 2L * ReplayAllowance.MINIMUM_GITHUB_CYCLE_REPLAY > available
    }

    data class RepositorySections(val memory: String, val source: String, val text: String) {
        /** Recount exactly once without optional memory. No new lookup or truncated source. */
        suspend fun admit(tryPlan: suspend (String) -> Boolean): Boolean {
            if (text.isBlank()) return false
            if (tryPlan(text)) return true
            if (memory.isBlank() || source.isBlank()) return false
            val pinned = "\n$source"
            return pinned.length < text.length && tryPlan(pinned)
        }
    }

    fun optionalTokens(plan: ContextPlan, contextTokens: Int, requestedOutput: Int): Int {
        val ceiling = minOf(contextTokens, plan.capacity?.tokens ?: Int.MAX_VALUE)
        if (ceiling !in 1 until Int.MAX_VALUE || plan.promptTokens < 0 || plan.toolResultBytes < 0) return 0
        val output = plan.outputTokens?.takeIf { it > 0 } ?: requestedOutput.takeIf { it > 0 } ?: minOf(4096, ceiling / 4)
        val input = ceiling.toLong() - output
        val reserved = (plan.toolResultBytes.toLong() + 2) / 3
        val available = minOf(RequestAdmission.maximumEstimatedPrompt(input), input - (plan.planningSafetyTokens ?: 0)) - reserved - plan.promptTokens
        // The first optional section adds a heading and separators to the prompt.
        return (available - 64).coerceIn(0, 4000).toInt()
    }

    /** Keep whole bounded evidence sections and their revision/coverage metadata. */
    fun sections(candidates: List<String>, availableTokens: Int): String {
        var remaining = availableTokens.coerceAtLeast(0)
        return buildString {
            for (section in candidates.distinct()) {
                if (section.isBlank()) continue
                val text = "\n$section"
                val cost = ContextBudgetService.estimate(text)
                if (cost > remaining) continue
                append(text)
                remaining -= cost
            }
        }
    }

    /** Capture current decisions/feedback, then spend the remaining optional space on pinned source. */
    suspend fun repositorySections(
        availableTokens: Int,
        prepareMemory: suspend (Int) -> String,
        prepareSource: suspend (Int) -> String
    ): RepositorySections {
        if (availableTokens < 256) return RepositorySections("", "", "")
        // Retain the minimum useful source window even when the residual is small.
        val memoryAllowance = minOf(availableTokens / 4, availableTokens - 256)
        fun admit(section: String, allowance: Int) = section.takeIf { it.isNotBlank() && ContextBudgetService.estimate("\n$it") <= allowance }.orEmpty()
        val memory = admit(prepareMemory(memoryAllowance), memoryAllowance)
        val used = if (memory.isEmpty()) 0 else ContextBudgetService.estimate("\n$memory")
        val sourceAllowance = availableTokens - used
        val source = admit(prepareSource(sourceAllowance), sourceAllowance)
        return RepositorySections(memory, source, sections(listOf(memory, source), availableTokens))
    }
}
