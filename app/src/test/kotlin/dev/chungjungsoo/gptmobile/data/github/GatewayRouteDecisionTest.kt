package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayRouteDecisionTest {
    @Test fun handshakeDoesNotProveToolOrInferenceOwnership() {
        val connected = GatewayRouteDecision("run", "profile", "model", GatewayExecutionPolicy.GATEWAY_PREFERRED, "read", "GATEWAY", "JOB_ACCEPTED", capabilityVerified = true)
        assertTrue(connected.toolOwnerExplanation().contains("not confirmed"))
        assertTrue(connected.copy(jobId = "job", dispatched = true).toolOwnerExplanation().contains("own response evidence"))
        assertEquals("Tool execution: disabled for this request.", connected.copy(reason = "TOOLS_DISABLED").toolOwnerExplanation())
    }

    @Test fun claimedGatewayOwnerRequiresAnAcceptedJobReceipt() {
        val route = GatewayRouteDecision("run", "profile", "model", GatewayExecutionPolicy.GATEWAY_PREFERRED, "read", "GATEWAY", "JOB_ACCEPTED", capabilityVerified = true)
        assertEquals("Gateway acceptance unconfirmed", route.summary())
        org.junit.Assert.assertFalse(route.hasAcceptedGatewayJob())
        org.junit.Assert.assertTrue(route.explanation().contains("not confirmed"))
        assertEquals("Gateway job accepted", route.copy(jobId = "job", dispatched = true).summary())
        assertEquals("Gateway acceptance unconfirmed", route.copy(jobId = "job", dispatched = null).summary())
    }

    @Test fun unsupportedProfileIsVisibleWithoutOpeningTheDetailedRoute() {
        val route = GatewayRouteDecision("run", "profile", "model", GatewayExecutionPolicy.SELECTED_PROFILE, "read", "CLIENT", "PROFILE_UNSUPPORTED")
        assertEquals("Client execution · Gateway unsupported for this profile", route.summary())
        org.junit.Assert.assertFalse(route.hasAcceptedGatewayJob())
        assertEquals("Application report from retained evidence", route.copy(owner = "APPLICATION", reason = "LOCAL_AUDIT").summary())
    }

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
