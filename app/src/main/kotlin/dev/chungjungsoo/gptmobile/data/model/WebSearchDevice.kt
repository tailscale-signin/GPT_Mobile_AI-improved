package dev.chungjungsoo.gptmobile.data.model

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager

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
