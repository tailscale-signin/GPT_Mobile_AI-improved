package dev.chungjungsoo.gptmobile.data.readiness

import dev.chungjungsoo.gptmobile.data.agent.explicitlyRequiredToolNames
import java.util.Locale

internal enum class PreparationKind { DIRECT, CONTEXTUAL, REQUIRED_WORK }
internal data class PreparationPlan(val kind: PreparationKind, val optionalBudgetMillis: Long) {
    fun remainingMillis(startedNanos: Long, nowNanos: Long = System.nanoTime()): Long =
        (optionalBudgetMillis - ((nowNanos - startedNanos) / 1_000_000).coerceAtLeast(0)).coerceAtLeast(0)
}

/** Whole accepted message only. Readiness never overrides a required workflow or recovery. */
internal object SendPreparationPlanner {
    private val arithmetic = Regex("""(?i)^(?:(?:what is|what's|calculate|evaluate)\s+)?[\d(][\d\s().+*/%×÷-]{1,96}[\d)]\??$""")

    fun selfContained(text: String): Boolean =
        arithmetic.matches(text.trim()) || dev.chungjungsoo.gptmobile.data.agent.RoutineTaskPolicy.classify(text) != null

    fun classify(text: String, hasAttachments: Boolean = false, hasHistory: Boolean = false, requiredWorkflow: Boolean = false, recovery: Boolean = false, synthesis: Boolean = false, instant: Boolean = false): PreparationPlan {
        if (requiredWorkflow || hasAttachments || recovery || synthesis || explicitlyRequiredToolNames(text).isNotEmpty()) return PreparationPlan(PreparationKind.REQUIRED_WORK, 0)
        val normalized = text.replace(Regex("[\\p{Z}\\s]+"), " ").trim().trim('!', '.', '?').trim().lowercase(Locale.ROOT)
        val direct = instant && !hasHistory && selfContained(text) || normalized in setOf("hi", "hello", "hey", "good morning", "good afternoon", "good evening", "thanks", "thank you")
        return PreparationPlan(if (direct) PreparationKind.DIRECT else PreparationKind.CONTEXTUAL, if (direct) 0 else 250)
    }
}
