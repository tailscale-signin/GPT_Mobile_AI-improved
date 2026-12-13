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
    val answeredFromCache: Boolean = false,
    /** Cumulative planned stage ceiling for this run, including observed child transport attempts. */
    val effectiveEngineLimit: Int? = null,
    /** Cumulative planned page ceiling; remains within pageLimit and never below pageAttempts. */
    val effectivePageLimit: Int? = null,
    val evidence: SearchEvidenceReceipt? = null
)
