package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
import dev.chungjungsoo.gptmobile.data.network.gateway.GATEWAY_EXCLUSIVE_TOOLS_CONTRACT
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilities
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayAutomaticPolicyTest {
    private val profile = PlatformV2(uid = "pc", name = "PC", compatibleType = ClientType.LLAMA, apiUrl = "http://192.168.1.4:8090/v1", model = "selected")
    private val owner = "paired:" + "a".repeat(32)
    private val key = gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl)
    private val trusted = AppFeatureSettings(gatewayVerifiedConnections = mapOf(key to gatewayIdentityKey("pc", owner)))
    private val live = GatewayCapabilities(
        gatewayId = "pc",
        principalId = owner,
        contracts = mapOf("exclusiveTools" to listOf(GATEWAY_EXCLUSIVE_TOOLS_CONTRACT)),
        features = mapOf("automatic_gateway_v1" to JsonPrimitive(true), "conversation_sync_v1" to JsonPrimitive(true))
    )

    @Test fun upgradesEnableAutomaticAndRespectAnExplicitOptOut() {
        assertTrue(AppFeatureSettings().gatewayAutomatic)
        val existing = FeatureSettingsJson.decode("{}")
        assertTrue(existing.gatewayAutomatic)
        val raw = FeatureSettingsJson.merge("{}", existing, existing.copy(gatewayAutomatic = false))
        val optedOut = FeatureSettingsJson.decode(raw)
        assertFalse(optedOut.gatewayAutomatic)
        assertFalse(FeatureSettingsJson.decode(FeatureSettingsJson.merge(raw, optedOut, optedOut.copy(compactChatList = true))).gatewayAutomatic)
    }

    @Test fun discoveryAloneCannotGrantOwnershipOrOverrideToolChoices() {
        assertFalse(AppFeatureSettings().automaticChatAvailable(profile, live))
        assertTrue(trusted.automaticChatAvailable(profile, live))
        assertFalse(trusted.copy(gatewayAutomatic = false).automaticChatAvailable(profile, live))
        assertFalse(trusted.automaticChatCandidate(profile.copy(disableAllTools = true)))
        assertFalse(trusted.automaticChatCandidate(profile.copy(disableRemoteTools = true)))
        assertFalse(trusted.automaticChatCandidate(profile.copy(enabled = false)))
        assertFalse(trusted.automaticChatCandidate(profile.copy(apiUrl = "http://192.168.1.5:8090/v1")))
        assertFalse(trusted.copy(gatewayExclusiveConnections = setOf(key)).automaticChatCandidate(profile))
    }

    @Test fun proofRequiresMatchingAccountAndDurableExclusiveCapabilities() {
        assertFalse(trusted.automaticChatAvailable(profile, live.copy(contracts = emptyMap())))
        assertFalse(trusted.automaticChatAvailable(profile, live.copy(features = mapOf("conversation_sync_v1" to JsonPrimitive(true)))))
        assertFalse(trusted.automaticChatAvailable(profile, live.copy(features = mapOf("automatic_gateway_v1" to JsonPrimitive(true)))))
        assertTrue(runCatching { trusted.automaticChatAvailable(profile, live.copy(gatewayId = "other")) }.isFailure)
        assertTrue(runCatching { trusted.automaticChatAvailable(profile, live.copy(principalId = "network:shared")) }.isFailure)
        assertTrue(runCatching { trusted.automaticChatAvailable(profile, null) }.isFailure)
    }
}
