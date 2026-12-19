package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig

/** Implemented by the existing paired connection owner; it never transfers a write lease. */
internal interface GatewayReadRouteRegistry {
    suspend fun qualifiedReadRoutes(config: ProviderRequestConfig): List<GatewayQualifiedReadRoute>
    suspend fun prepareReadHandoff(config: ProviderRequestConfig, scope: GatewayReadRouteScope, routeId: String, revision: Int, cursor: Int): GatewayReadRouteHandoff
    suspend fun requireReadHandoff(config: ProviderRequestConfig)
}
