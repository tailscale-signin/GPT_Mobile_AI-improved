package dev.chungjungsoo.gptmobile.data.network.gateway

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

internal const val GATEWAY_SERVICE_TYPE = "_gptmobile._tcp"

/** The short code is used once inside a signed claim, never as the TLS credential. */
internal fun gatewayPairingCode(raw: String): String? = raw.trim().takeIf { value ->
    value.length == 4 && value.all { it in 'A'..'Z' || it in 'a'..'z' || it in '2'..'9' }
}?.uppercase()?.takeIf { 'I' !in it && 'O' !in it }

internal fun gatewayCodeOffer(raw: String, installationId: String, profileEndpoint: String, nowSeconds: Long): GatewayPairingLink =
    GatewayPairingLink.parse(raw, nowSeconds).also {
        require(it.installationId == installationId && it.profileEndpoint == profileEndpoint)
        require(it.code.matches(Regex("ask_${it.expiresAt}_[a-f0-9]{24}_[a-f0-9]{64}")))
    }

internal class GatewayPairingCodeRejected(val reason: Reason) : IllegalStateException() {
    enum class Reason { INVALID, LOCKED, REVOKED, PENDING_LIMIT }
}

internal class GatewayPairingRequestRejected(val reason: Reason) : IllegalStateException() {
    enum class Reason { UNAVAILABLE, BUSY, ALREADY_PENDING, CHANGED }
}

/** Show only the Android model, never a user-assigned name, account, or device identifier. */
internal fun gatewayPairingDeviceName(model: String): String =
    model.take(80).filter { it in ' '..'~' }.trim().ifEmpty { "Nexus AI Android" }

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
