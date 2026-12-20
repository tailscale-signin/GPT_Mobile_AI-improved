package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository

object GatewayChatProfilePolicy {
    fun supportsConnection(profile: PlatformV2) = profile.enabled
}
suspend fun SettingRepository.rememberVerifiedGateway(profile: PlatformV2, gatewayId: String, principalId: String): Unit =
    error("Unexpected owner update")
suspend fun SettingRepository.forgetVerifiedGateway(profile: PlatformV2): Unit = error("Unexpected owner update")
