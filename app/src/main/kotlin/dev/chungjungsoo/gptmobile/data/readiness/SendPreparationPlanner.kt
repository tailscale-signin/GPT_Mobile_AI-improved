package dev.chungjungsoo.gptmobile.data.readiness

import dev.chungjungsoo.gptmobile.data.agent.explicitlyRequiredToolNames
import java.util.Locale

internal enum class PreparationKind { DIRECT, CONTEXTUAL, REQUIRED_WORK }
internal data class PreparationPlan(
    val kind: PreparationKind,
    val optionalBudgetMillis: Long,
    /** Tools decide what the answer can do. Dropping them saves a moment here and costs a whole model round later. */
    val toolBudgetMillis: Long = optionalBudgetMillis
) {
    fun remainingMillis(startedNanos: Long, nowNanos: Long = System.nanoTime()): Long = remaining(optionalBudgetMillis, startedNanos, nowNanos)

    fun remainingToolMillis(startedNanos: Long, nowNanos: Long = System.nanoTime()): Long =
        remaining(maxOf(toolBudgetMillis, optionalBudgetMillis), startedNanos, nowNanos)

    private fun remaining(budget: Long, startedNanos: Long, nowNanos: Long) =
        (budget - ((nowNanos - startedNanos) / 1_000_000).coerceAtLeast(0)).coerceAtLeast(0)
}

/** Whole accepted message only. Readiness never overrides a required workflow or recovery. */
internal object SendPreparationPlanner {
    private const val OPTIONAL_MILLIS = 250L

    // Reading the saved tool settings takes about half a second on a phone. No network is involved at this point.
    private const val TOOL_MILLIS = 1_500L
    private const val REQUESTED_PHOTO_MILLIS = 5_000L

    private val arithmetic = Regex("""(?i)^(?:(?:what is|what's|calculate|evaluate)\s+)?[\d(][\d\s().+*/%×÷-]{1,96}[\d)]\??$""")

    fun selfContained(text: String): Boolean =
        arithmetic.matches(text.trim()) || dev.chungjungsoo.gptmobile.data.agent.RoutineTaskPolicy.classify(text) != null

    fun classify(text: String, hasAttachments: Boolean = false, hasHistory: Boolean = false, requiredWorkflow: Boolean = false, recovery: Boolean = false, synthesis: Boolean = false, instant: Boolean = false, photosRequested: Boolean = false): PreparationPlan {
        if (requiredWorkflow || hasAttachments || recovery || synthesis || explicitlyRequiredToolNames(text).isNotEmpty()) return PreparationPlan(PreparationKind.REQUIRED_WORK, 0)
        val normalized = text.replace(Regex("[\\p{Z}\\s]+"), " ").trim().trim('!', '.', '?').trim().lowercase(Locale.ROOT)
        val direct = instant && !hasHistory && selfContained(text) || normalized in setOf("hi", "hello", "hey", "good morning", "good afternoon", "good evening", "thanks", "thank you")
        if (direct) return PreparationPlan(PreparationKind.DIRECT, 0)
        val tools = when {
            photosRequested -> REQUESTED_PHOTO_MILLIS
            instant -> OPTIONAL_MILLIS
            else -> TOOL_MILLIS
        }
        return PreparationPlan(PreparationKind.CONTEXTUAL, OPTIONAL_MILLIS, tools)
    }
}
