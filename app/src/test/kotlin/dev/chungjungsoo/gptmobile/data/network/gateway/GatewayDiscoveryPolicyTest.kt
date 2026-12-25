package dev.chungjungsoo.gptmobile.data.network.gateway

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayDiscoveryPolicyTest {
    @Test fun suggestionsOnlyUsePrivateIpv4ServiceAndPort() {
        val address = InetAddress.getByName("192.168.1.12")
        val pc = requireNotNull(NearbyGateway.from("Studio", "_gptmobile._tcp.local.", address, 8090))
        assertEquals("Studio", pc.label)
        assertEquals("192.168.1.12:8090", pc.address)
        assertEquals("Windows Gateway", NearbyGateway.from("Confirm now\n", GATEWAY_SERVICE_TYPE, address, 8090)?.label)
        for (ip in listOf("8.8.8.8", "127.0.0.1", "100.65.0.1", "169.254.1.2", "::1")) {
            assertNull(NearbyGateway.from("Test", GATEWAY_SERVICE_TYPE, InetAddress.getByName(ip), 8090))
        }
        for (port in listOf(-1, 0, 443, 65536)) {
            assertNull(NearbyGateway.from("Test", GATEWAY_SERVICE_TYPE, address, port))
        }
        assertNull(NearbyGateway.from("Test", "_http._tcp", address, 8090))
        assertNull(NearbyGateway.from("Test", GATEWAY_SERVICE_TYPE, null, 8090))
    }

    @Test fun aLanAdvertisementCannotAssertTailnetOrLocalOwnership() {
        val local = "http://192.168.2.9:8090/v1"
        val tailnet = "http://100.90.1.2:8090/v1"
        val owner = "tailnet:device-owner"
        assertFalse(canRememberGatewayOwner(local, owner))
        assertFalse(canRememberGatewayOwner(local, "local:single-user"))
        assertFalse(canRememberGatewayOwner(tailnet, "network:shared"))
        assertFalse(canRememberGatewayOwner("https://pc.ts.net.fake.org/v1", owner))
        assertTrue(canRememberGatewayOwner(tailnet, owner))
        assertTrue(canRememberGatewayOwner("https://pc.private.ts.net/v1", owner))
        assertTrue(canRememberGatewayOwner("http://[fd7a:115c:a1e0::2]:8090/v1", owner))
    }

    @Test fun approvalTextIsBoundToPcTicketAndDeviceKey() {
        val code = gatewayApprovalText("pc", "pin", "ask_ticket", "device")
        assertTrue(code.matches(Regex("[A-F0-9]{4} [A-F0-9]{4} [A-F0-9]{4}")))
        assertNotEquals(code, gatewayApprovalText("pc2", "pin", "ask_ticket", "device"))
        assertNotEquals(code, gatewayApprovalText("pc", "new pin", "ask_ticket", "device"))
        assertNotEquals(code, gatewayApprovalText("pc", "pin", "ask_ticket2", "device"))
        assertNotEquals(code, gatewayApprovalText("pc", "pin", "ask_ticket", "device2"))
    }
}
