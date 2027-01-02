package dev.chungjungsoo.gptmobile.data.agent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable

/**
 * User-facing permission to spend optional effort, not a latency guarantee,
 * model selection, authorization, or reason to omit a required task criterion.
 * Stable enum names are persisted; ordinal is only used for the effort picker.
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
    FAST("Fast", 5L..15L, 5, 0, 1),
    BALANCED("High", 15L..45L, 16, 1, 1),
    DEEP("Extra High", 45L..180L, 64, 3, 2),
    PRO("PRO", 180L..900L, 256, 5, 3),
    ULTRA("Ultra mode", 180L..900L, 256, 5, 3),
    MEDIUM("Medium", 10L..30L, 16, 1, 1);

    // Persisted ordinals remain stable. Use rank for effort comparisons.
    internal val rank: Int get() = when (this) {
        INSTANT -> 0
        FAST -> 1
        MEDIUM -> 2
        BALANCED -> 3
        DEEP -> 4
        PRO -> 5
        ULTRA -> 6
    }

    internal val sliderIndex: Int get() = rank

    /** Maximum cumulative reasoning tokens for the Gateway slider. */
    internal val reasoningCeiling: Int get() = when (this) {
        INSTANT -> 0
        FAST -> 4_000
        MEDIUM -> 16_000
        BALANCED -> 32_000
        DEEP -> 64_000
        PRO -> 256_000
        ULTRA -> 1_000_000
    }

    val isProOrUltra: Boolean get() = this == PRO || this == ULTRA

    fun availableWhen(ultraEnabled: Boolean): IntelligenceEffort = if (this == ULTRA && !ultraEnabled) PRO else this

    internal val budget: EffortBudget
        get() = when (this) {
            // Attempts stop at the first useful result. The allowance only matters when engines
            // fail, and three failures must not hide a fourth engine that works.
            INSTANT -> EffortBudget(4, 8, 2, 4_096, 1_024, 3_000L, 1, 0, acquisitionMillis = 3_000L)
            // Two calls: a check is only worth its time when its correction can follow.
            FAST -> EffortBudget(4, 12, 4, 8_192, 2_048, 6_000L, 2, 2, acquisitionMillis = 6_000L)
            MEDIUM -> EffortBudget(5, 16, 4, 12_288, 3_072, 8_000L, 2, 2, acquisitionMillis = 20_000L)
            BALANCED -> EffortBudget(6, 20, 5, 16_384, 4_096, 10_000L, 3, 2, acquisitionMillis = 30_000L)
            DEEP -> EffortBudget(12, 40, 12, 32_768, 8_192, 12_000L, 4, 3, acquisitionMillis = 60_000L)
            PRO -> EffortBudget(32, 100, 100, 65_536, 16_384, 12_000L, 6, 4, acquisitionMillis = 120_000L)
            // Independent researchers share one three-minute acquisition window and the PRO call ceilings.
            // Individual requests keep shorter deadlines; useful evidence can be delivered early.
            ULTRA -> EffortBudget(32, 100, 100, 65_536, 16_384, 8_000L, 12, 4, acquisitionMillis = 180_000L)
        }

    /** Stable Combined policy stops, independent of enum ordering. */
    internal val combinedStop: Int get() = when (this) {
        INSTANT -> 0
        FAST -> 25
        MEDIUM -> 40
        BALANCED -> 50
        DEEP -> 75
        PRO, ULTRA -> 100
    }

    // Preserve persisted nominal limits for accepted plans. Fresh ordinary chats
    // reserve enough general calls for acquisition and an optional page fallback.
    internal val ordinaryToolCalls: Int get() = when (this) {
        INSTANT -> 3
        FAST -> 5
        MEDIUM -> 10
        BALANCED -> 16
        DEEP -> 32
        PRO, ULTRA -> 256
    }

    val targetLabel: String
        get() = when (this) {
            INSTANT -> "1–3 sec target (simple tasks)"
            FAST -> "2–5 sec target (simple tasks)"
            MEDIUM, BALANCED -> "4–8 sec target (simple tasks)"
            DEEP -> "6–12 sec target (simple tasks)"
            PRO -> "8–18 sec target (simple tasks)"
            ULTRA -> "6–15 sec target (simple tasks)"
        }

    val description: String
        get() = when (this) {
            INSTANT -> "Get a short answer. Two model calls can race on supported questions."
            FAST -> "Get the answer first, with a brief explanation and targeted checks."
            MEDIUM -> "Get background, examples and a check of the main claims."
            BALANCED -> "Compare sources and see one relevant photo when useful."
            DEEP -> "Explore competing explanations and see up to two relevant photos."
            PRO -> "One lead agent investigates the evidence and checks conflicts. Up to three photos when useful."
            ULTRA -> "Parallel researchers compare evidence and community views, label speculation and can include up to eight photos."
        }

    companion object {
        val orderedLevels = listOf(INSTANT, FAST, MEDIUM, BALANCED, DEEP, PRO, ULTRA)
        val standardLevels = orderedLevels.filter { it != ULTRA }

        fun availableLevels(ultraEnabled: Boolean): List<IntelligenceEffort> = if (ultraEnabled) orderedLevels else standardLevels

        fun fromSlider(value: Int, ultraEnabled: Boolean = false): IntelligenceEffort {
            val levels = availableLevels(ultraEnabled)
            return levels[value.coerceIn(0, levels.lastIndex)]
        }
    }
}

/** Requested ceilings. A result count or a latency target is never a quota to fill. */
internal data class EffortBudget(
    val searches: Int,
    val results: Int,
    val pages: Int,
    val context: Int,
    val output: Int,
    val searchMillis: Long,
    val parallelism: Int,
    val advisoryCalls: Int,
    /** One total acquisition window; each query and page retains its smaller timeout. */
    val acquisitionMillis: Long = searchMillis
) {
    /** A status answer still needs space for evidence, uncertainty and citations. */
    fun lookupOutput(limit: Int, detail: ResponseDetail): Int {
        val demand = when (detail) {
            ResponseDetail.CONCISE -> 512
            ResponseDetail.NORMAL -> 768
            ResponseDetail.DETAILED -> 1536
        }
        return minOf(limit.takeIf { it > 0 } ?: output, output, demand)
    }

    fun generation(contextLimit: Int, outputLimit: Int, requiredInput: Int, requiredWords: Int = 0, concise: Boolean = false, detailed: Boolean = false, reserveReasoning: Boolean = false): Pair<Int, Int> {
        val preferred = when {
            concise && reserveReasoning -> output
            concise -> output / 2
            detailed -> output * 2
            else -> output
        }
        // Allow a large current request or explicit length to grow the soft target.
        val requested = maxOf(preferred.toLong(), requiredWords.toLong() * 2L)
            .coerceAtMost((outputLimit.takeIf { it > 0 } ?: Int.MAX_VALUE).toLong())
        // Tool schemas and follow-up receipts arrive after this estimate.
        // Preserve the route's full planning allowance at every effort level.
        val window = contextLimit
        // The estimated current request must fit before optional output is allocated.
        // Keep a positive planning cap even if input already exhausts the window:
        // zero means unspecified elsewhere; final serialized admission still decides fit.
        val remainingAfterInput = (window.toLong() - requiredInput.toLong()).coerceAtLeast(1L)
        val cap = minOf(requested, maxOf(1L, window / 3L), remainingAfterInput).toInt()
        return window to cap
    }
}

/** Pure policy. Execution owners retain their hard limits, costs and grants. */
internal object IntelligenceEffortController {
    enum class ProfileWorkers { PRIMARY_ONLY, STANDARD, TEAM_ELIGIBLE }

    /** Repository scope is a source boundary, not a grant for another profile. */
    fun preparationWorkers(
        effort: IntelligenceEffort?,
        structuredWorkflow: Boolean,
        explicitDelegation: Boolean,
        acceptedSteps: Boolean,
        resumed: Boolean,
        requiredPreparation: Boolean
    ): ProfileWorkers = profileWorkers(effort, structuredWorkflow || explicitDelegation || acceptedSteps, resumed, requiredPreparation)

    /** Only narrow automatic profile delegation. Same-model readers and tool searches
     * have separate admission. An existing plan must retain all review obligations. */
    fun profileWorkers(
        effort: IntelligenceEffort?,
        explicitPlan: Boolean,
        resumed: Boolean,
        requiredPreparation: Boolean
    ): ProfileWorkers = when {
        effort == null || explicitPlan || resumed || requiredPreparation -> ProfileWorkers.TEAM_ELIGIBLE
        effort == IntelligenceEffort.INSTANT || effort == IntelligenceEffort.PRO -> ProfileWorkers.PRIMARY_ONLY
        effort == IntelligenceEffort.ULTRA -> ProfileWorkers.TEAM_ELIGIBLE
        else -> ProfileWorkers.STANDARD
    }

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
