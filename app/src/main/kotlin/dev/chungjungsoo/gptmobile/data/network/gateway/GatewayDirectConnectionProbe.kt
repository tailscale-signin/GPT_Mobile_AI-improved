package dev.chungjungsoo.gptmobile.data.network.gateway

import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class GatewayDirectFailure(val guidance: String) {
    DNS("The PC address could not be resolved. Enter its IP address."),
    NO_ROUTE("No network route to the PC. Check Wi-Fi or your VPN connection."),
    REFUSED("The PC refused the connection. Start Gateway and check its listening address and port."),
    TIMEOUT("The PC did not respond. Check the Gateway listener, Windows Firewall and VPN routing."),
    TRANSPORT("The connection could not be opened. Check the PC address and network.")
}

internal class GatewayDirectConnectionException(val failure: GatewayDirectFailure) : IOException(failure.guidance)

/** Tests only the entered listener. A TCP connection establishes no server identity or authorization. */
internal suspend fun probeGatewayDirect(uri: URI, timeoutMillis: Int = 2_000): GatewayDirectFailure? = withContext(Dispatchers.IO) {
    require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null)
    require(timeoutMillis in 1..5_000)
    val port = if (uri.port != -1) {
        uri.port
    } else if (uri.scheme == "https") {
        443
    } else {
        80
    }
    val host = uri.host.removeSurrounding("[", "]")
    val failure = try {
        Socket().use { socket -> socket.connect(InetSocketAddress(host, port), timeoutMillis) }
        null
    } catch (_: UnknownHostException) {
        GatewayDirectFailure.DNS
    } catch (_: NoRouteToHostException) {
        GatewayDirectFailure.NO_ROUTE
    } catch (_: SocketTimeoutException) {
        GatewayDirectFailure.TIMEOUT
    } catch (_: ConnectException) {
        GatewayDirectFailure.REFUSED
    } catch (_: IOException) {
        GatewayDirectFailure.TRANSPORT
    }
    currentCoroutineContext().ensureActive()
    failure
}

/** Limit automatic TCP preflight to literal private HTTP routes. Other routes may require a proxy. */
internal fun gatewayPrivateHttpListener(raw: String): URI? {
    return runCatching {
        val uri = URI(raw)
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        if (uri.scheme != "http" || uri.userInfo != null || uri.query != null || uri.fragment != null || '%' in host) return null
        val ipv4 = host.split('.').let { parts ->
            parts.size == 4 && parts.all { it.isNotEmpty() && it.all(Char::isDigit) && (it.toIntOrNull() ?: -1) in 0..255 }
        }
        if (!ipv4 && ':' !in host) return null
        val address = java.net.InetAddress.getByName(host)
        val bytes = address.address
        val overlay = bytes.size == 4 && (bytes[0].toInt() and 255) == 100 && (bytes[1].toInt() and 255) in 64..127
        if (!address.isLoopbackAddress &&
            !address.isSiteLocalAddress &&
            !address.isLinkLocalAddress &&
            !(bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc) &&
            !overlay
        ) {
            return null
        }
        URI("http", null, uri.host, if (uri.port == -1) 80 else uri.port, null, null, null)
    }.getOrNull()
}
