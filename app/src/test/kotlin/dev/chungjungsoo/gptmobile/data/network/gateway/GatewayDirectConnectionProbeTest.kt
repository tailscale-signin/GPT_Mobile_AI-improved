package dev.chungjungsoo.gptmobile.data.network.gateway

import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GatewayDirectConnectionProbeTest {
    @Test fun automaticPreflightOnlyAcceptsLiteralPrivateHttpRoutes() {
        for (route in listOf("http://192.168.1.2:8090/v1", "http://100.82.14.26:8090/v1", "http://[fd7a::1]:8090/v1", "http://127.0.0.1/v1")) {
            requireNotNull(gatewayPrivateHttpListener(route))
        }
        for (route in listOf("https://192.168.1.2/v1", "http://example.com/v1", "http://8.8.8.8/v1", "http://user@10.0.0.1/v1")) {
            assertNull(gatewayPrivateHttpListener(route))
        }
    }

    @Test fun reachableListenerDoesNotRequireModelReadiness() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            assertNull(probeGatewayDirect(URI("http://127.0.0.1:${listener.localPort}/v1")))
        }
    }

    @Test fun closedListenerIsReportedAsRefused() = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertEquals(GatewayDirectFailure.REFUSED, probeGatewayDirect(URI("http://127.0.0.1:$port/v1")))
    }
}
