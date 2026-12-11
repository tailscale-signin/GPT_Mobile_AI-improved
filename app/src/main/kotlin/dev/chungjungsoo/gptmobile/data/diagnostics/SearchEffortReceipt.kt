package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.Serializable

@Serializable
data class SearchEffortReceipt(
    val effort: IntelligenceEffort,
    val allowed: Boolean,
    val engineLimit: Int,
    val pageLimit: Int,
    val engineAttempts: Int,
    val pageAttempts: Int,
    val cacheHits: Int,
    val previousDispatchesAvoided: Int,
    val answeredFromCache: Boolean = false
)
