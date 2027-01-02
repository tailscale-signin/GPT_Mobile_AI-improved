package dev.chungjungsoo.gptmobile.data.queue

import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailability
import java.net.URI
import kotlinx.serialization.Serializable

internal enum class LegacyGatewayInstanceAdmission { VERIFIED, WAITING, DIFFERENT }

/** The accepted destination survives offline sends without persisting credential contents. */
@Serializable
data class GatewayQueuedSelection(
    val profileUid: String,
    val model: String,
    val endpoint: String,
    val providerType: String,
    val profileRevision: String,
    val gatewayId: String? = null,
    val principalId: String? = null,
    val instanceId: String? = null
) {
    /** A saved owner can predate queue admission. Never replace its binding with a newly selected route. */
    fun exclusiveRouteBlocker(savedKey: String?): String? {
        if (savedKey == null || savedKey == dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey(profileUid, endpoint)) return null
        return "Restore the original Gateway connection for this chat or start a new Gateway chat with the selected connection."
    }

    /** A missing or retained instance ID is not proof that the original installation changed. */
    internal fun legacyInstanceAdmission(observation: GatewayAvailability?, now: Long): LegacyGatewayInstanceAdmission {
        // Stable installation/account bindings are independently checked by the queue store.
        if (gatewayId != null || instanceId == null) return LegacyGatewayInstanceAdmission.VERIFIED
        if (observation == null ||
            observation.gatewayProfileUid != profileUid ||
            !observation.isConnected ||
            observation.freshnessRemainingMillis(now) == 0L ||
            observation.instanceId.isNullOrBlank()
        ) {
            return LegacyGatewayInstanceAdmission.WAITING
        }
        return if (observation.instanceId == instanceId) LegacyGatewayInstanceAdmission.VERIFIED else LegacyGatewayInstanceAdmission.DIFFERENT
    }

    fun validate(profile: PlatformV2): String? = when {
        profile.uid != profileUid -> "The original Gateway profile is unavailable."
        !profile.enabled -> "The original Gateway profile is disabled. Enable it to resume the queue."
        profile.compatibleType.name != providerType || profile.apiUrl.trimEnd('/') != endpoint ->
            "The Gateway destination changed. Restore the original profile to resume its saved queue."
        ConfiguredDispatchAuthority.profileRevision(profile.copy(model = model)) != profileRevision ->
            "The Gateway profile configuration changed. Restore its accepted settings or remove the queued message."
        else -> null
    }

    companion object {
        fun capture(profile: PlatformV2, model: String, gatewayId: String? = null, principalId: String? = null, instanceId: String? = null): GatewayQueuedSelection {
            require((gatewayId == null) == (principalId == null)) { "Gateway identity must include its account." }
            require(profile.uid.isNotBlank() && profile.enabled) { "Select an enabled Gateway profile." }
            require(model.isNotBlank() && model == model.trim() && model.length <= 512 && model.none(Char::isISOControl)) {
                "Select a valid Gateway model."
            }
            val endpoint = profile.apiUrl.trimEnd('/')
            val uri = runCatching { URI(endpoint) }.getOrNull()
            require(uri != null && uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null) {
                "Configure a valid Gateway endpoint."
            }
            return GatewayQueuedSelection(profile.uid, model, endpoint, profile.compatibleType.name, ConfiguredDispatchAuthority.profileRevision(profile.copy(model = model)), gatewayId, principalId, instanceId)
        }
    }
}
