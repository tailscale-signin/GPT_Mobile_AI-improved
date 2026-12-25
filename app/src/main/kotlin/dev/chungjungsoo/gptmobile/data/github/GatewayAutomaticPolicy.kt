package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.network.gateway.GATEWAY_EXCLUSIVE_TOOLS_CONTRACT
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilities
import dev.chungjungsoo.gptmobile.data.network.gateway.canRememberGatewayOwner
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository

private val PlatformV2.connectionKey get() = gatewayExclusiveConnectionKey(uid, apiUrl)

/** Only called after successful owner admission on the private overlay or pinned control channel. */
internal suspend fun SettingRepository.rememberVerifiedGateway(profile: PlatformV2, gatewayId: String, principalId: String) {
    if (!GatewayChatProfilePolicy.supportsConnection(profile) || !canRememberGatewayOwner(profile.apiUrl, principalId)) return
    requireGatewayIdentity(gatewayId, principalId)
    val digest = gatewayIdentityKey(gatewayId, principalId)
    if (getFeatureSettings().gatewayVerifiedConnections[profile.connectionKey] == digest) return
    if (fetchPlatformV2s().singleOrNull { it.uid == profile.uid } != profile) return
    mutateFeatureSettings { current ->
        current.copy(gatewayVerifiedConnections = current.gatewayVerifiedConnections + (profile.connectionKey to digest))
    }
}

internal suspend fun SettingRepository.forgetVerifiedGateway(profile: PlatformV2) {
    mutateFeatureSettings { current ->
        current.copy(gatewayVerifiedConnections = current.gatewayVerifiedConnections - profile.connectionKey)
    }
}

/** The owner's route proof is separate from tool grants and only applies to new work. */
internal fun AppFeatureSettings.verifiedAutomaticGateway(profile: PlatformV2, gatewayId: String?, principalId: String?): Boolean =
    gatewayAutomatic &&
        GatewayChatProfilePolicy.supportsConnection(profile) &&
        !gatewayId.isNullOrBlank() &&
        !principalId.isNullOrBlank() &&
        canRememberGatewayOwner(profile.apiUrl, principalId) &&
        gatewayVerifiedConnections[profile.connectionKey] == gatewayIdentityKey(gatewayId, principalId)

internal fun AppFeatureSettings.automaticChatCandidate(profile: PlatformV2): Boolean =
    gatewayAutomatic &&
        profile.connectionKey in gatewayVerifiedConnections &&
        GatewayChatProfilePolicy.configured(profile) &&
        GitHubAutonomousEngineeringPolicy.supportsSavedJobs(profile) &&
        !profile.disableAllTools &&
        !profile.disableRemoteTools &&
        profile.connectionKey !in gatewayExclusiveConnections

/** A failed identity check on a remembered PC must never send the draft to a different owner. */
internal fun AppFeatureSettings.automaticChatAvailable(profile: PlatformV2, live: GatewayCapabilities?): Boolean {
    if (!automaticChatCandidate(profile)) return false
    check(live != null && verifiedAutomaticGateway(profile, live.gatewayId, live.principalId)) {
        "The saved Gateway owner could not be verified. Check the connection in Settings. Your draft is kept."
    }
    return live.supportsFeature("automatic_gateway_v1") &&
        live.supportsFeature("conversation_sync_v1") &&
        live.supportsContract("exclusiveTools", GATEWAY_EXCLUSIVE_TOOLS_CONTRACT)
}
