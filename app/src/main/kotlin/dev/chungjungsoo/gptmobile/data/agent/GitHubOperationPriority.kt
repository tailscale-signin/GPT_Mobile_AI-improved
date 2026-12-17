package dev.chungjungsoo.gptmobile.data.agent

/**
 * Estimate scheduling utility, not evidence or execution authority.
 *
 * Dependency gain is an observable graph proxy for information value. Unknown
 * route telemetry receives a neutral prior; three observations are required
 * before using measurements. The cost floor avoids overvaluing cached or
 * near-zero-duration responses. Unclassified and mutating routes have a
 * conservative risk multiplier. Hard recovery, authorization and reserve
 * gates, and the planner's stage ranks, are evaluated before this estimate.
 */
internal object GitHubOperationPriority {
    private const val DEFAULT_RELIABILITY_PERMILLE = 800
    private const val DEFAULT_LATENCY_MS = 2000L

    /** Estimates order already-admitted actions. It never grants execution authority. */
    data class ActionValue(
        val usefulProgressPermille: Int,
        val acceptanceValue: Int,
        val urgency: Int,
        val costMillis: Long,
        val riskCostMillis: Long
    )

    fun score(value: ActionValue): Long {
        val probability = value.usefulProgressPermille.coerceIn(0, 1000)
        val gain = value.acceptanceValue.coerceIn(0, 513).toLong()
        val urgency = value.urgency.coerceIn(1, 8)
        val cost = value.costMillis.coerceIn(250L, 30_000L)
        val risk = value.riskCostMillis.coerceIn(0L, 30_000L)
        return gain * probability * urgency * 1000L / (cost + risk)
    }

    fun estimate(
        downstream: Int,
        measurement: GitHubNextActionPolicy.RouteMeasurement?,
        readOnly: Boolean,
        urgency: Int = 1
    ): Long {
        val observed = measurement?.takeIf { it.samples >= 3 }
        val reliability = observed?.successPermille ?: DEFAULT_RELIABILITY_PERMILLE
        val latency = (observed?.latencyMillis?.takeIf { it >= 0 } ?: DEFAULT_LATENCY_MS).coerceIn(250L, 30_000L)
        return score(
            ActionValue(
                usefulProgressPermille = reliability,
                acceptanceValue = downstream.coerceIn(0, 512) + 1,
                urgency = urgency,
                costMillis = latency,
                riskCostMillis = if (readOnly) 0 else latency
            )
        )
    }
}
