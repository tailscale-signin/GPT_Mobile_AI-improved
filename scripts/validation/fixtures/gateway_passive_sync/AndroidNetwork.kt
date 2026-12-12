package android.net

data class Network(val identity: Int)
data class LinkProperties(val identity: Int)

class NetworkCapabilities(
    val capabilities: Set<Int> = setOf(NET_CAPABILITY_NOT_METERED),
    val transports: Set<Int> = setOf(TRANSPORT_WIFI)
) {
    fun hasCapability(value: Int) = value in capabilities
    fun hasTransport(value: Int) = value in transports
    companion object {
        const val NET_CAPABILITY_VALIDATED = 16
        const val NET_CAPABILITY_NOT_METERED = 11
        const val TRANSPORT_WIFI = 1
        const val TRANSPORT_ETHERNET = 3
        const val TRANSPORT_VPN = 4
    }
}

class ConnectivityManager {
    @Volatile var activeNetwork: Network? = Network(1)

    @Volatile var capabilities: NetworkCapabilities? = NetworkCapabilities()

    @Volatile var callback: NetworkCallback? = null

    @Volatile var failure: Exception? = null
    fun getNetworkCapabilities(network: Network): NetworkCapabilities? {
        failure?.let { throw it }
        return capabilities
    }
    fun registerDefaultNetworkCallback(value: NetworkCallback) {
        callback = value
    }
    open class NetworkCallback {
        open fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = Unit
        open fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = Unit
        open fun onLost(network: Network) = Unit
    }
}
