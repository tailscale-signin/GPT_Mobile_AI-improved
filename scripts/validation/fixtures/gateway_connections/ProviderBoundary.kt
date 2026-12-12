package dev.chungjungsoo.gptmobile.data.network

/** Immutable provider selection and unexecuted app-health/error ports, not transport owners. */
data class ProviderRequestConfig(
    val apiUrl: String,
    val token: String?,
    val profileUid: String? = null,
    val gatewayOwnerControl: Boolean = false,
    val extraHeaders: Map<String, String> = emptyMap(),
    val gatewayReadRoute: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteSelection? = null
)

internal object LocalServiceHealth {
    val networkEpoch: Long get() = 0
}
internal class ProviderHttpFailure : java.io.IOException()
internal class LocalServiceUnavailableException : java.io.IOException()
