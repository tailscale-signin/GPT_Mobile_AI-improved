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

/** Local scheduling observations only; remote job payloads cannot supply these conditions. */
@Singleton
class GatewayEngineeringObservationConditions @Inject constructor(@param:ApplicationContext private val context: Context) {
    internal fun observe(): GatewayObservationPolicy.Decision {
        val (route, metered) = try {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val active = manager?.activeNetwork
            val capabilities = active?.let { manager?.getNetworkCapabilities(it) }
            when {
                manager == null -> null to null
                active == null -> false to null
                capabilities == null -> null to null
                else -> capabilities.hasGatewayIndexRoute() to !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null to null
        }
        val hardware = try {
            DeviceHardwareGovernor.inspectHardwareState(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DeviceHardwareState()
        }
        val runtime = Runtime.getRuntime()
        val constrained = GatewayObservationPolicy.lowHeap(runtime.maxMemory(), runtime.totalMemory(), runtime.freeMemory())
        return GatewayObservationPolicy.evaluate(route, metered, hardware, lowMemory = constrained)
    }
}
