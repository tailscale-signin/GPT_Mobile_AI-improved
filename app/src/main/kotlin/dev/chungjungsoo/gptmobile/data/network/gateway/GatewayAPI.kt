package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface GatewayAPI {
    suspend fun getCrawlerCapabilities(config: ProviderRequestConfig, forceRefresh: Boolean = false): GatewayCrawlerCapabilities? = null

    /** Explicit probes may refresh a remembered unsupported route; ordinary requests reuse it. */
    suspend fun getCapabilities(config: ProviderRequestConfig, forceRefresh: Boolean = false): GatewayCapabilities?

    fun resumeEvents(
        jobId: String,
        afterSequence: Int,
        timeoutSeconds: Int,
        config: ProviderRequestConfig,
        expectedGeneration: String? = null
    ): Flow<GatewayProgress>

    suspend fun getJobResult(
        jobId: String,
        config: ProviderRequestConfig
    ): GatewayJobResult?

    /** Resume only an already accepted job; this operation cannot submit work or replay tools. */
    suspend fun observeSavedJobResult(
        jobId: String,
        afterSequence: Int,
        config: ProviderRequestConfig,
        validateAuthority: suspend () -> Unit = {}
    ): GatewayJobResult? {
        validateAuthority()
        return getJobResult(jobId, config).also { validateAuthority() }
    }

    fun jobObservation(jobId: String, config: ProviderRequestConfig): GatewayJobObservation = GatewayJobObservation()

    /** No network dispatch. Ages describe the instant the snapshot is projected. */
    fun observeJobState(jobId: String, config: ProviderRequestConfig): Flow<GatewayJobObservation> = flowOf(jobObservation(jobId, config))

    suspend fun cancelJob(
        jobId: String,
        config: ProviderRequestConfig
    ): GatewayCancelResult?
}
