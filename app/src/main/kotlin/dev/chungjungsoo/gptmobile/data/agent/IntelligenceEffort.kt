package dev.chungjungsoo.gptmobile.data.agent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable

/**
 * User-facing permission to spend optional effort, not a latency guarantee,
 * model selection, authorization, or reason to omit a required task criterion.
 * Stable enum names are persisted; ordinal is only used for the five-stop UI.
 */
@Serializable
enum class IntelligenceEffort(
    val title: String,
    val targetSeconds: LongRange,
    val optionalToolCalls: Int,
    val optionalSpecialists: Int,
    val optionalVerificationPasses: Int
) {
    INSTANT("Instant", 1L..5L, 2, 0, 0),
    FAST("Fast", 5L..15L, 5, 0, 0),
    BALANCED("Balanced", 15L..45L, 16, 1, 1),
    DEEP("Deep", 45L..180L, 64, 3, 2),
    PRO("Pro", 180L..900L, 256, 5, 3);

    val targetLabel: String
        get() = when (this) {
            INSTANT -> "1–5 sec"
            FAST -> "5–15 sec"
            BALANCED -> "15–45 sec"
            DEEP -> "45 sec–3 min"
            PRO -> "3–15+ min"
        }

    val description: String
        get() = when (this) {
            INSTANT -> "Prioritize a direct answer."
            FAST -> "Use lightweight reasoning and targeted checks."
            BALANCED -> "Adapt effort to the task."
            DEEP -> "Allow more planning, evidence and review."
            PRO -> "Allow extended planning, evidence and answer checking. Independent review requires a configured reviewer."
        }

    companion object {
        fun fromSlider(value: Int): IntelligenceEffort = entries[value.coerceIn(0, entries.lastIndex)]
    }
}

/** Pure policy. Execution owners retain their hard limits, costs and grants. */
internal object IntelligenceEffortController {
    /**
     * A ceiling on optional work, preserving the required allowance without
     * increasing the original hard limit. Used for fresh admissions only.
     */
    fun toolAllowance(effort: IntelligenceEffort, hardLimit: Int, requiredCalls: Int): Int {
        require(hardLimit >= 0 && requiredCalls >= 0)
        val optional = effort.optionalToolCalls.toLong() + requiredCalls
        return minOf(hardLimit.toLong(), optional).toInt()
    }

    fun specialists(effort: IntelligenceEffort, authorized: Int, required: Int): Int {
        require(authorized >= 0 && required >= 0)
        return minOf(authorized.toLong(), required.toLong() + effort.optionalSpecialists).toInt()
    }

    fun reviewPasses(effort: IntelligenceEffort, authorized: Int, required: Int): Int {
        require(authorized >= 0 && required >= 0)
        return minOf(authorized.toLong(), required.toLong() + effort.optionalVerificationPasses).toInt()
    }

    /** Early completion is allowed at every level only once required work is settled. */
    fun shouldContinueOptionalWork(
        effort: IntelligenceEffort,
        elapsedMillis: Long,
        requiredWorkSettled: Boolean,
        usefulAnswerReady: Boolean,
        additionalWorkUseful: Boolean
    ): Boolean {
        require(elapsedMillis >= 0)
        if (!requiredWorkSettled || !usefulAnswerReady) return true
        return additionalWorkUseful && elapsedMillis < effort.targetSeconds.last * 1000L
    }
}

/** Immutable metadata of this accepted run, not the mutable composer preference or an authority grant. */
internal class AcceptedIntelligenceEffortScope(
    val effort: IntelligenceEffort?,
    profileReasoningPreferences: Map<String, dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference>? = null
) : AbstractCoroutineContextElement(Key) {
    val profileReasoningPreferences = profileReasoningPreferences?.toMap()

    companion object Key : CoroutineContext.Key<AcceptedIntelligenceEffortScope>
}
