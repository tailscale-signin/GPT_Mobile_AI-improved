package dev.chungjungsoo.gptmobile.data.network.gateway

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

internal const val GATEWAY_SERVICE_TYPE = "_gptmobile._tcp"

/** A suggestion for the address field only. No service data is an identity, credential or grant. */
internal class NearbyGateway private constructor(val label: String, val address: String) {
    companion object {
        fun from(name: String, type: String, ip: InetAddress?, port: Int): NearbyGateway? {
            if (type.trim('.').removeSuffix(".local") != GATEWAY_SERVICE_TYPE) return null
            if (port !in 1024..65535 || ip !is Inet4Address || !ip.isSiteLocalAddress) return null
            val label = name.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,63}")) } ?: "Windows Gateway"
            return NearbyGateway(label, ip.hostAddress + ":" + port)
        }
    }
}

/** Never accept an untrusted LAN response's assertion that it is a local or Tailscale owner. */
internal fun canRememberGatewayOwner(endpoint: String, principal: String): Boolean {
    if (principal.startsWith("paired:")) return true // Requires authenticated control binding and pinned TLS.
    if (!principal.startsWith("tailnet:device-")) return false
    val host = runCatching { URI(endpoint).host?.trim('[', ']') }.getOrNull() ?: return false
    val parts = host.split('.')
    if (parts.size == 4 &&
        parts.first() == "100" &&
        (parts[1].toIntOrNull() ?: -1) in 64..127 &&
        parts.all { (it.toIntOrNull() ?: -1) in 0..255 }
    ) {
        return true
    }
    return host.startsWith("fd7a:115c:a1e0:", ignoreCase = true) || host.endsWith(".ts.net", ignoreCase = true)
}

/** Same comparison text as desktop.phone_approval, without displaying the approval ticket. */
internal fun gatewayApprovalText(installationId: String, fingerprint: String, ticket: String, publicKey: String): String {
    val value = listOf(installationId, fingerprint, gatewayControlDigest(ticket), publicKey).joinToString("\n")
    return gatewayControlDigest(value).take(12).uppercase().chunked(4).joinToString(" ")
}
