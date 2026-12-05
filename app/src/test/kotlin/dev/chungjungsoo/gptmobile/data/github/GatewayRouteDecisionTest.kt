package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayRouteDecisionTest {
    @Test fun savedRequiredRouteRetainsItsSelectedIdentityAndBlocker() {
        val before = GatewayRouteDecision("run", "profile", "model", GatewayExecutionPolicy.GATEWAY_REQUIRED, "plan", "BLOCKED", "DURABLE_CHAT_UNSUPPORTED", "host")
        val after = Json.decodeFromString<GatewayRouteDecision>(Json.encodeToString(before))
        assertEquals(before, after)
        assertEquals(false, after.dispatched)
        assertTrue(after.explanation().contains("No client task was started"))
        assertTrue(after.explanation().contains("does not support saved conversations"))
    }

    @Test fun ordinaryClientRouteCannotClaimHostExecution() {
        val route = GatewayRouteDecision("run", "profile", "model", GatewayExecutionPolicy.GATEWAY_PREFERRED, "read", "CLIENT", "GATEWAY_UNSELECTED")
        assertFalse(route.capabilityVerified)
        assertTrue(route.explanation().startsWith("The selected profile owns"))
        assertTrue(route.explanation().contains("Select a Gateway connection"))
    }
}
