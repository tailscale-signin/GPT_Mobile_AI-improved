package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.DiscoveryRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.network.gateway.GATEWAY_SERVICE_TYPE
import dev.chungjungsoo.gptmobile.data.network.gateway.NearbyGateway
import dev.chungjungsoo.gptmobile.util.PERMISSION_ACCESS_LOCAL_NETWORK
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Resolve one candidate at a time on older NSD implementations. Never probe a host here. */
@Suppress("DEPRECATION")
private fun nearbyGateways(context: Context, picker: Boolean) = callbackFlow<List<NearbyGateway>> {
    val manager = context.getSystemService(NsdManager::class.java) ?: run {
        close()
        return@callbackFlow
    }
    val executor = context.mainExecutor
    val pending = ArrayDeque<NsdServiceInfo>()
    val observed = mutableMapOf<String, NsdServiceInfo>()
    val found = mutableMapOf<String, NearbyGateway>()
    var resolving = false
    var disposed = false
    var stopped = false
    fun publish() {
        trySend(found.values.distinctBy { it.address }.sortedBy { it.label })
    }

    fun resolveNext() {
        if (disposed || resolving || pending.isEmpty()) return
        val candidate = pending.removeFirst()
        resolving = true
        fun complete(info: NsdServiceInfo?) = executor.execute {
            if (!disposed) {
                resolving = false
                if (info != null && observed[candidate.serviceName] === candidate) {
                    val addresses = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)
                    addresses.firstNotNullOfOrNull {
                        NearbyGateway.from(candidate.serviceName, candidate.serviceType, it, info.port)
                    }?.let {
                        found[candidate.serviceName] = it
                        publish()
                    }
                }
                resolveNext()
                if (stopped && !resolving) close()
            }
        }
        try {
            manager.resolveService(
                candidate,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = complete(null)
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) = complete(serviceInfo)
                }
            )
        } catch (_: RuntimeException) {
            complete(null)
        }
    }
    val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) = Unit

        override fun onServiceFound(info: NsdServiceInfo) = executor.execute {
            if (!disposed && observed.size < 12 && info.serviceName !in observed) {
                observed[info.serviceName] = info
                pending.addLast(info)
                resolveNext()
            }
        }

        override fun onServiceLost(info: NsdServiceInfo) = executor.execute {
            if (!disposed) {
                observed.remove(info.serviceName)
                pending.removeAll { it.serviceName == info.serviceName }
                found.remove(info.serviceName)
                publish()
            }
        }

        override fun onDiscoveryStopped(type: String) = executor.execute {
            stopped = true
            if (!resolving) close()
        }
        override fun onStartDiscoveryFailed(type: String, code: Int) {
            close()
        }
        override fun onStopDiscoveryFailed(type: String, code: Int) {
            close()
        }
    }
    try {
        if (Build.VERSION.SDK_INT >= 37 && picker) {
            val request = DiscoveryRequest.Builder(GATEWAY_SERVICE_TYPE).setFlags(DiscoveryRequest.FLAG_SHOW_PICKER).build()
            manager.discoverServices(request, executor, listener)
        } else {
            manager.discoverServices(GATEWAY_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    } catch (_: RuntimeException) {
        close()
    }
    awaitClose {
        disposed = true
        if (!stopped) runCatching { manager.stopServiceDiscovery(listener) }
    }
}

@Composable
internal fun NearbyGatewayPicker(automatic: Boolean, busy: Boolean, connect: (NearbyGateway, Boolean) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val picker = Build.VERSION.SDK_INT >= 37 &&
        ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
    var request by remember(automatic, picker) { mutableIntStateOf(if (automatic && !picker) 1 else 0) }
    var found by remember(automatic, picker) { mutableStateOf(emptyList<NearbyGateway>()) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(request, lifecycle, picker, automatic) {
        if (request == 0) return@LaunchedEffect
        var consumed = false
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (consumed) return@repeatOnLifecycle
            consumed = true
            found = emptyList()
            searching = true
            try {
                withTimeoutOrNull(if (picker) 60_000L else 12_000L) {
                    nearbyGateways(context, picker).collect { found = it }
                }
            } finally {
                searching = false
            }
        }
    }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Nearby PCs", style = MaterialTheme.typography.titleMedium)
            if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
            for (pc in found) {
                NearbyGatewayChoice(pc, busy, connect)
            }
            if (found.isEmpty()) {
                Text(
                    when {
                        searching -> "Looking for your PC…"
                        request == 0 -> "Choose a PC on your private Wi-Fi network."
                        else -> "No PC found. Check that Windows Gateway is open, or enter its address below."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (!searching) {
                if (request == 0) {
                    Button(onClick = { request++ }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Find my PC") }
                } else {
                    TextButton(onClick = { request++ }, enabled = !busy) { Text("Search again") }
                }
            }
        }
    }
}

@Composable
internal fun NearbyGatewayChoice(pc: NearbyGateway, busy: Boolean, connect: (NearbyGateway, Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Button(
            onClick = { connect(pc, false) },
            enabled = !busy,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag("gateway_discovery_connect")
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text("Pair with " + pc.label, style = MaterialTheme.typography.titleSmall)
                Text(pc.address, style = MaterialTheme.typography.bodySmall)
            }
        }
        TextButton(onClick = { connect(pc, true) }, enabled = !busy, modifier = Modifier.testTag("gateway_discovery_code")) {
            Text("Use a pairing code instead")
        }
    }
}
