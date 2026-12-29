package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.Serializable

@Serializable
data class SearchRecoveryReceipt(
    val decision: String,
    val failureCode: String?,
    val dispatched: Boolean,
    val replayAllowed: Boolean
)

/** Content-free observations from the selected search aggregate. */
@Serializable
data class SearchSourceHealth(
    val index: Int,
    val outcome: String,
    val dispatched: Boolean,
    val cooldownUntilMillis: Long? = null
)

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
    val evidence: SearchEvidenceReceipt? = null,
    val logicalQueries: Int = 0,
    val engineEvaluations: Int = 0,
    val physicalDispatches: Int = 0,
    val preflightSkips: Int = 0,
    val dispatchUnknown: Int = 0,
    val resultLimit: Int? = null,
    val workingContextTarget: Int? = null,
    val outputTarget: Int? = null,
    val searchTimeoutMillis: Long? = null,
    val acceptedWorkingContext: Int? = null,
    val acceptedOutput: Int? = null,
    val generalToolLimit: Int? = null,
    val serializedOutput: Int? = null,
    val providerRequestEffort: IntelligenceEffort? = null,
    val reasoningControlSent: Boolean? = null,
    val acknowledgedReasoning: String? = null,
    val recovery: SearchRecoveryReceipt? = null,
    val sourceHealth: List<SearchSourceHealth> = emptyList(),
    /** Total physical acquisition ceiling, distinct from each query's timeout. */
    val acquisitionTimeoutMillis: Long? = null,
    val firstUsefulSourceMillis: Long? = null,
    val searchCandidates: Int = 0,
    val searchDuplicates: Int = 0,
    val searchPublishers: Int = 0,
    val searchEvidenceBytes: Long = 0,
    val searchErrors: Int = 0,
    val resourceLimited: Boolean = false
)
