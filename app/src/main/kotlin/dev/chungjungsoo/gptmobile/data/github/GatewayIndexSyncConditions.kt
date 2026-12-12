package dev.chungjungsoo.gptmobile.data.github

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareGovernor
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/** Reads current conditions; the existing monitor and WorkManager remain the only schedulers. */
@Singleton
class GatewayIndexSyncConditions @Inject constructor(@param:ApplicationContext private val context: Context) {
    internal fun observe(allowMetered: Boolean): GatewayIndexSyncPolicy.Decision {
        val (route, metered) = network()
        val hardware = try {
            // Reuse the hardware governor's bounded two-second observation cache.
            DeviceHardwareGovernor.inspectHardwareState(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DeviceHardwareState()
        }
        return GatewayIndexSyncPolicy.evaluate(route, metered, hardware, allowMetered)
    }

    private fun network(): Pair<Boolean?, Boolean?> = try {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (manager == null) {
            null to null
        } else {
            val active = manager.activeNetwork
            val capabilities = active?.let(manager::getNetworkCapabilities)
            when {
                active == null -> false to null
                capabilities == null -> null to null
                else -> capabilities.hasGatewayIndexRoute() to !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null to null
    }
}

/** Local Wi-Fi, Ethernet and VPN Gateways need not have a validated Internet route. */
internal fun NetworkCapabilities.hasGatewayIndexRoute(): Boolean = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
    hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
    hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
    hasTransport(NetworkCapabilities.TRANSPORT_VPN)
