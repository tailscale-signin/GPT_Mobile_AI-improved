package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class GatewayCrawlerCapabilities(
    val schemaVersion: Int,
    val protocol: String,
    val acquisitionWorkers: Int,
    val inferenceSlots: Int,
    val persistentJobs: Boolean,
    val supportedStrategies: List<String> = emptyList(),
    val cloudProfiles: List<String> = emptyList()
) {
    val supported: Boolean get() = schemaVersion == 1 &&
        protocol == "crawler-intelligence-v1" &&
        acquisitionWorkers in 1..8 &&
        inferenceSlots in 1..2 &&
        persistentJobs
}

/** A dedicated, idempotent route; it never falls through to ordinary chat/completions. */
internal interface GatewayCrawlerTransport {
    suspend fun capabilities(config: ProviderRequestConfig): GatewayCrawlerCapabilities?
    suspend fun observe(config: ProviderRequestConfig, operationId: String): JsonObject?
    suspend fun infer(config: ProviderRequestConfig, request: JsonObject): JsonObject
    suspend fun cancel(config: ProviderRequestConfig, operationId: String): JsonObject?
}
