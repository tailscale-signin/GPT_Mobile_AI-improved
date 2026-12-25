package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2

/** Passive mirror tests run in the background and must never contact the owner. */
class GatewayControlRepository {
    suspend fun refreshExistingOwner(profile: PlatformV2): GatewayControlState? = error("Unexpected owner refresh")
}
enum class GatewayControlPhase { REVOKED, LIVE }
data class GatewayControlSnapshot(val principalId: String, val installationId: String)
data class GatewayControlState(
    val phase: GatewayControlPhase,
    val snapshot: GatewayControlSnapshot?,
    val writable: Boolean,
    val engineeringBindingConfirmed: Boolean
)
fun canRememberGatewayOwner(endpoint: String, principal: String): Boolean = error("Unexpected owner check")
