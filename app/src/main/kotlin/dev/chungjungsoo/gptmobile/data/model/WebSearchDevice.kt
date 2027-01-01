package dev.chungjungsoo.gptmobile.data.model

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.SystemClock

/** Read only system-reported transport and power state. No network probe or location access. */
fun WebSearchOptions.deviceLimited(context: Context): Boolean = deviceLimitReasons(context).isNotEmpty()

internal fun WebSearchOptions.deviceLimitReasons(context: Context): List<String> = buildList {
    if (narrowMobile || narrowMetered) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = runCatching { manager?.let { it.getNetworkCapabilities(it.activeNetwork) } }.getOrNull()
        if (narrowMobile && network?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) add("mobile data")
        if (narrowMetered && network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true && !network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) add("metered Wi-Fi")
    }
    if (narrowBattery && (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true) add("battery saver")
}

/** Coarse transport only; never reads network names, addresses, identifiers or location. */
internal class WebSearchNetworkContext(context: Context) {
    private val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var validUntil = 0L
    private var value = "unknown"

    @Synchronized fun current(): String {
        val now = SystemClock.elapsedRealtime()
        if (now < validUntil) return value
        value = runCatching {
            val active = manager?.activeNetwork ?: return@runCatching "offline"
            val capabilities = manager.getNetworkCapabilities(active) ?: return@runCatching "unknown"
            when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                else -> "unknown"
            }
        }.getOrDefault("unknown")
        validUntil = now + 2_000L
        return value
    }
}
