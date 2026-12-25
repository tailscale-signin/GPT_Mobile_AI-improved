package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityWaitCheckpoint
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderWaitCheckpointSchemaTest {
    private val codec = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val capability = GatewayCapabilityWaitCheckpoint(
        routeDigest = "a".repeat(64),
        profileDigest = "b".repeat(64),
        modelDigest = "c".repeat(64),
        observedNetworkEpoch = 1,
        taskDeadlineMillis = 90_000
    )

    private fun saved(): ProviderWaitCheckpoint = ProviderWaitCheckpoint(
        version = 3, chatId = 1, platform = PlatformV2(uid = "profile", name = "Profile", model = "model"),
        registeredRevision = "profile-revision", policyRevision = "policy", permissionRevision = "permission",
        users = listOf(1), replies = emptyList(), inputDigest = "input", tools = null, stage = null, participants = listOf("profile"),
        decision = ProviderLimitDecision(
            provider = "LLAMA", profileUid = "profile", model = "model", retryAt = 30_000, scope = capability.scope,
            category = "GATEWAY_CAPABILITY_UNAVAILABLE", knownNotAccepted = true, retrySource = "GATEWAY_CAPABILITY_WAIT",
            gatewayCapabilityCheckpoint = capability
        ),
        gatewayCapability = capability, gatewayToolCheckpoint = MemoryToolCheckpoint("task", emptyMap())
    )

    @Test fun gatewayBindingRoundTripsWithANewVersionAndRejectsLegacyDowngrade() {
        val saved = saved()
        val restored = codec.decodeFromString<ProviderWaitCheckpoint>(codec.encodeToString(saved))
        assertEquals(3, restored.version)
        assertEquals(capability, restored.gatewayCapability)
        assertTrue(restored.supportsResumeSchema(capability.scope))
        assertFalse(restored.copy(version = 2).supportsResumeSchema(capability.scope))
        assertFalse(restored.copy(version = 4).supportsResumeSchema(capability.scope))
    }

    @Test fun missingConflictingAndNoninitialGatewayBindingsCannotResume() {
        val saved = saved()
        assertFalse(saved.copy(gatewayCapability = null).supportsResumeSchema(capability.scope))
        assertFalse(saved.copy(gatewayToolCheckpoint = null).supportsResumeSchema(capability.scope))
        assertFalse(saved.copy(gatewayCapability = capability.copy(taskDeadlineMillis = 100_000)).supportsResumeSchema(capability.scope))
        assertFalse(saved.copy(mode = ProviderWaitMode.TEXT_CONTINUATION).supportsResumeSchema(capability.scope))
        assertFalse(saved.supportsResumeSchema("gateway-capability:changed"))
    }

    @Test fun aLegacyGatewayScopeWithoutTypedEvidenceIsNeverAnOrdinaryWait() {
        val saved = saved()
        val legacy = saved.copy(
            version = 2,
            gatewayCapability = null,
            gatewayToolCheckpoint = null,
            decision = requireNotNull(saved.decision).copy(gatewayCapabilityCheckpoint = null)
        )
        assertFalse(legacy.supportsResumeSchema(capability.scope))
        assertFalse(legacy.supportsResumeSchema("provider:quota"))
    }

    @Test fun quotaWaitRetainsGatewayVersionAndFencesWhileOrdinaryLegacyWaitsRemainSupported() {
        val saved = saved()
        val quota = saved.copy(
            decision = requireNotNull(saved.decision).copy(
                scope = "provider:quota",
                category = "PROVIDER_RATE_LIMITED",
                retrySource = null,
                gatewayCapabilityCheckpoint = null
            )
        )
        assertTrue(quota.supportsResumeSchema("provider:quota"))
        assertFalse(quota.copy(version = 2).supportsResumeSchema("provider:quota"))
        assertFalse(quota.copy(gatewayCapability = null).supportsResumeSchema("provider:quota"))
        val legacy = quota.copy(version = 2, gatewayCapability = null, gatewayToolCheckpoint = null)
        assertTrue(legacy.supportsResumeSchema("provider:quota"))
    }
}
