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

    fun estimate(
        downstream: Int,
        measurement: GitHubNextActionPolicy.RouteMeasurement?,
        readOnly: Boolean
    ): Long {
        val observed = measurement?.takeIf { it.samples >= 3 }
        val reliability = observed?.successPermille ?: DEFAULT_RELIABILITY_PERMILLE
        val latency = (observed?.latencyMillis?.takeIf { it >= 0 } ?: DEFAULT_LATENCY_MS).coerceIn(250L, 30_000L)
        val riskMultiplier = if (readOnly) 1 else 2
        val gain = downstream.coerceIn(0, 512) + 1L
        return gain * reliability * 1000L / (latency * riskMultiplier)
    }
}
